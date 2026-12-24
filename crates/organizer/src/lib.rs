mod backup;
mod classification;
mod cleanup;
mod delivery;
mod missed_call;
mod otp;
mod rail;
mod search;
mod transaction;

pub use classification::{Category, classify};
pub use otp::CleanupCandidate;
pub use search::SearchResults;
use serde::{Deserialize, Serialize};
use siphasher::sip::SipHasher13;
use std::{
    collections::{HashMap, HashSet},
    hash::Hasher,
    sync::{Arc, Mutex},
};

uniffi::setup_scaffolding!();

/// One received or sent SMS from Android, identified by the provider's original row ID.
#[derive(uniffi::Record)]
pub struct PhoneSms {
    pub id: i64,
    pub address: String,
    pub body: String,
    pub time: i64,
    pub outgoing: bool,
    pub unread: bool,
}

struct Message {
    id: i64,
    address: String,
    body: String,
    time: i64,
    outgoing: bool,
    unread: bool,
    category: Category,
    group: Option<String>,
    separate_folder: bool,
}

impl From<PhoneSms> for Message {
    fn from(sms: PhoneSms) -> Self {
        Self::from_snapshot(sms, None, None)
    }
}

impl Message {
    // Provider IDs can be reused after a delete. Ignore read state, which can change in place.
    fn identity(&self) -> u64 {
        let mut hash = SipHasher13::new();
        hash.write(&self.time.to_le_bytes());
        hash.write_u8(u8::from(self.outgoing));
        hash.write(self.address.as_bytes());
        hash.write_u8(0xff);
        hash.write(self.body.as_bytes());
        hash.finish()
    }

    fn from_snapshot(sms: PhoneSms, previous: Option<&Inbox>, indexed: Option<Category>) -> Self {
        let category = if sms.outgoing {
            Category::Personal
        } else if let Some(category) = indexed {
            category
        } else if let Some(header) = classification::header_category(&sms.address) {
            header
        } else {
            // Thread history is sorted by (time, ID). Reuse only the original
            // classification of an identical incoming text, never a manual move.
            previous
                .and_then(|inbox| inbox.thread(&sms.address))
                .and_then(|thread| {
                    let index = thread
                        .messages
                        .binary_search_by_key(&(sms.time, sms.id), |m| (m.time, m.id))
                        .ok()?;
                    let old = &thread.messages[index];
                    (!old.outgoing && old.address == sms.address && old.body == sms.body)
                        .then_some(old.category)
                })
                .unwrap_or_else(|| classification::classify_body(&sms.address, &sms.body))
        };
        Self {
            id: sms.id,
            address: sms.address,
            body: sms.body,
            time: sms.time,
            outgoing: sms.outgoing,
            unread: sms.unread && !sms.outgoing,
            category,
            group: None,
            separate_folder: false,
        }
    }

    fn folder_category(&self, changes: &Changes, grouped: Option<Category>) -> Category {
        if self.separate_folder {
            changes.category(self)
        } else {
            grouped.unwrap_or_else(|| changes.category(self))
        }
    }
}

struct Thread {
    automatic: Category,
    unified: bool,
    messages: Vec<Message>,
}

impl Thread {
    fn folder(&self, changes: &Changes, mailbox: Option<Mailbox>) -> Option<Category> {
        if !self.unified {
            return None;
        }
        let mut messages = self
            .messages
            .iter()
            .rev()
            .filter(|sms| !sms.separate_folder && changes.mailbox(sms) == mailbox);
        let latest = messages.next()?;
        let anchor = if latest.outgoing {
            messages.find(|sms| !sms.outgoing).unwrap_or(latest)
        } else {
            latest
        };
        Some(changes.category(anchor))
    }

    fn matches_sender(&self, query: &str) -> bool {
        self.messages
            .iter()
            .any(|sms| sms.address.to_lowercase().contains(query))
    }
}

#[derive(Clone, Default, Serialize, Deserialize)]
struct Changes {
    categories: HashMap<String, Category>,
    stars: HashSet<i64>,
    opened: HashSet<String>,
    #[serde(default)]
    read_messages: HashSet<i64>,
    #[serde(default)]
    mailboxes: HashMap<String, Mailbox>,
    #[serde(default, skip_serializing_if = "HashSet::is_empty")]
    blocked: HashSet<String>,
    #[serde(default, skip_serializing_if = "HashSet::is_empty")]
    blocked_promotions: HashSet<String>,
    #[serde(default)]
    unread_messages: HashSet<i64>,
    #[serde(default)]
    message_categories: HashMap<i64, Category>,
    #[serde(default)]
    identities: HashMap<i64, u64>,
}

impl Changes {
    fn mailbox(&self, sms: &Message) -> Option<Mailbox> {
        self.mailbox_at(&sms.address, sms.group.as_deref())
    }

    fn mailbox_at(&self, address: &str, group: Option<&str>) -> Option<Mailbox> {
        let listed = |senders: &HashSet<String>| {
            senders.contains(address) || group.is_some_and(|key| senders.contains(key))
        };
        if listed(&self.blocked)
            || (listed(&self.blocked_promotions)
                && classification::header_category(address) == Some(Category::Promotions))
        {
            Some(Mailbox::Blocked)
        } else {
            self.archive_at(address, group)
        }
    }

    fn archive_at(&self, address: &str, group: Option<&str>) -> Option<Mailbox> {
        self.mailboxes
            .get(group.unwrap_or(address))
            .or_else(|| self.mailboxes.get(address))
            .copied()
    }

    fn sender_category(&self, sms: &Message) -> Option<Category> {
        self.categories
            .get(sms.group.as_deref().unwrap_or(&sms.address))
            .or_else(|| self.categories.get(&sms.address))
            .copied()
    }

    fn matches(&self, sms: &Message) -> bool {
        self.identities
            .get(&sms.id)
            .is_none_or(|saved| *saved == sms.identity())
    }

    fn starred(&self, sms: &Message) -> bool {
        self.stars.contains(&sms.id) && self.matches(sms)
    }

    fn check_identity(&mut self, sms: &Message) {
        let id = sms.id;
        if let Some(&saved) = self.identities.get(&id) {
            if saved != sms.identity() {
                self.stars.remove(&id);
                self.read_messages.remove(&id);
                self.unread_messages.remove(&id);
                self.message_categories.remove(&id);
                self.identities.remove(&id);
            }
        } else if self.stars.contains(&id) || self.read_messages.contains(&id) {
            // Adopt marks from older saves on their first matching provider row.
            self.identities.insert(id, sms.identity());
        }
    }

    fn category(&self, sms: &Message) -> Category {
        self.message_categories
            .get(&sms.id)
            .filter(|_| self.matches(sms))
            .copied()
            .or_else(|| self.sender_category(sms))
            .unwrap_or(sms.category)
    }

    fn unread(&self, sms: &Message) -> bool {
        (self.unread_messages.contains(&sms.id) && self.matches(sms))
            || (sms.unread
                && !(self.read_messages.contains(&sms.id) && self.matches(sms))
                && !self.opened.contains(&sms.address))
    }

    fn mark_read(&mut self, sms: &Message) {
        self.check_identity(sms);
        self.unread_messages.remove(&sms.id);
        if sms.unread && self.read_messages.insert(sms.id) {
            self.identities.insert(sms.id, sms.identity());
        }
    }

    fn restore(saved: &str) -> Arc<Mutex<Self>> {
        Arc::new(Mutex::new(Self::from_saved(saved)))
    }

    fn from_saved(saved: &str) -> Self {
        let mut changes: Self = serde_json::from_str(saved).unwrap_or_default();
        changes.adopt_legacy_blocks();
        changes
    }

    fn adopt_legacy_blocks(&mut self) {
        self.mailboxes.retain(|address, mailbox| {
            if *mailbox != Mailbox::Blocked {
                return true;
            }
            self.blocked.insert(address.clone());
            false
        });
        // These entries matched one promotional address before business IDs were grouped.
        let promotions = &mut self.blocked_promotions;
        self.blocked.retain(|address| {
            if classification::header_category(address) != Some(Category::Promotions) {
                return true;
            }
            promotions.insert(address.clone());
            false
        });
    }

    fn group_mailboxes(&mut self, aliases: &HashMap<String, String>) {
        let key = |address: String| aliases.get(&address).cloned().unwrap_or(address);
        self.mailboxes = std::mem::take(&mut self.mailboxes)
            .into_iter()
            .map(|(address, mailbox)| (key(address), mailbox))
            .collect();
        for senders in [&mut self.blocked, &mut self.blocked_promotions] {
            *senders = std::mem::take(senders).into_iter().map(key).collect();
        }
        self.blocked_promotions
            .retain(|sender| !self.blocked.contains(sender));
    }

    fn group_categories(&mut self, inbox: &Inbox) {
        let mut aliases = Vec::new();
        self.categories.retain(|address, category| {
            if let Some(key) = inbox.aliases.get(address).filter(|key| *key != address) {
                aliases.push((address.clone(), key.clone(), *category));
                false
            } else {
                true
            }
        });
        if aliases.is_empty() {
            return;
        }
        let legacy: HashMap<_, _> = aliases
            .iter()
            .map(|(address, _, category)| (address, *category))
            .collect();
        // Keep the canonical rule if it exists. Otherwise use the newest historical alias with a rule.
        let groups: HashSet<_> = aliases.iter().map(|(_, key, _)| key).collect();
        for key in groups {
            if let Some(category) = inbox.threads.get(key).and_then(|thread| {
                thread
                    .messages
                    .iter()
                    .rev()
                    .find_map(|sms| legacy.get(&sms.address))
            }) {
                self.categories.entry(key.clone()).or_insert(*category);
            }
        }
        aliases.sort_unstable_by(|a, b| a.0.cmp(&b.0));
        for (_, key, category) in aliases {
            self.categories.entry(key).or_insert(category);
        }
    }
}

/// Local filing by sender. Android continues to receive messages from these addresses.
#[derive(uniffi::Enum, Serialize, Deserialize, Clone, Copy, PartialEq, Eq, Hash, Debug)]
pub enum Mailbox {
    Archive,
    Blocked,
}

#[derive(uniffi::Object)]
pub struct Inbox {
    threads: HashMap<String, Thread>,
    aliases: HashMap<String, String>,
    classifications: Vec<u8>,
    changes: Arc<Mutex<Changes>>,
}

#[derive(uniffi::Record)]
pub struct IndexedMessage {
    pub id: i64,
    pub conversation: String,
    pub category: Category,
    pub mailbox: Option<Mailbox>,
    pub unread: bool,
    pub starred: bool,
}

#[derive(uniffi::Record)]
pub struct Row {
    pub address: String,
    pub category: Category,
    pub preview: String,
    pub time: i64,
    pub unread: bool,
    pub starred: bool,
    pub match_id: i64,
    pub unread_count: u32,
}

#[derive(uniffi::Record)]
pub struct Bubble {
    pub id: i64,
    pub address: String,
    pub body: String,
    pub verification_code: Option<String>,
    pub time: i64,
    pub outgoing: bool,
    pub starred: bool,
}

#[derive(uniffi::Record)]
pub struct Conversation {
    pub address: String,
    pub automatic: Category,
    pub correction: Option<Category>,
    pub messages: Vec<Bubble>,
}

impl Inbox {
    fn thread(&self, address: &str) -> Option<&Thread> {
        let key = self.aliases.get(address).map_or(address, String::as_str);
        self.threads.get(key)
    }

    fn grouped(
        messages: impl IntoIterator<Item = Message>,
        changes: Arc<Mutex<Changes>>,
        aliases: HashMap<String, String>,
    ) -> Self {
        let mut threads = HashMap::<String, Thread>::new();
        let mut classifications = Vec::new();
        for mut message in messages {
            classifications.push(match message.category {
                Category::Personal => 1,
                Category::Transactions => 2,
                Category::Promotions => 3,
            });
            let alias = aliases.get(&message.address);
            message.group = alias.cloned();
            // Only phone numbers inherit the latest ordinary message's folder.
            // Business aliases share a thread but each SMS keeps its own classification.
            let unified =
                alias.is_some_and(|key| key.bytes().all(|b| b == b'+' || b.is_ascii_digit()));
            // Promotions and OTPs have their own folder even for a shared phone number.
            message.separate_folder = unified
                && !message.outgoing
                && (message.category == Category::Promotions
                    || (message.category == Category::Transactions
                        && classification::verification_code(&message.address, &message.body)
                            .is_some()));
            threads
                .entry(alias.unwrap_or(&message.address).clone())
                .or_insert_with(|| Thread {
                    automatic: Category::Personal,
                    unified,
                    messages: Vec::new(),
                })
                .messages
                .push(message);
        }
        let mut sender_categories = HashMap::new();
        for thread in threads.values_mut() {
            thread.messages.sort_by_key(|m| (m.time, m.id));
            for message in &mut thread.messages {
                if message.outgoing {
                    message.category = if thread.unified {
                        sender_categories
                            .get(&message.address)
                            .copied()
                            .unwrap_or(Category::Personal)
                    } else {
                        thread.automatic
                    };
                } else if !message.separate_folder {
                    thread.automatic = message.category;
                    if thread.unified {
                        sender_categories.insert(message.address.clone(), message.category);
                    }
                }
            }
        }
        Self {
            threads,
            aliases,
            classifications,
            changes,
        }
    }
}

#[uniffi::export]
pub fn open_phone_inbox(messages: Vec<PhoneSms>, saved: String) -> Arc<Inbox> {
    open_indexed_phone_inbox(messages, saved, Vec::new())
}

#[uniffi::export]
pub fn saved_blocked_senders(saved: String) -> Vec<String> {
    Changes::from_saved(&saved).blocked.into_iter().collect()
}

#[uniffi::export]
pub fn saved_blocked_promotions(saved: String) -> Vec<String> {
    Changes::from_saved(&saved)
        .blocked_promotions
        .into_iter()
        .collect()
}

#[uniffi::export]
pub fn saved_archived_senders(saved: String) -> Vec<String> {
    Changes::from_saved(&saved)
        .mailboxes
        .into_iter()
        .filter_map(|(address, mailbox)| (mailbox == Mailbox::Archive).then_some(address))
        .collect()
}

#[uniffi::export]
pub fn saved_sender_rule_addresses(saved: String) -> Vec<String> {
    let edits = Changes::from_saved(&saved);
    edits
        .blocked
        .into_iter()
        .chain(edits.blocked_promotions)
        .chain(edits.mailboxes.into_keys())
        .chain(edits.categories.into_keys())
        .collect()
}

/// The Android index verifies the full ordered provider snapshot before passing cached labels.
#[uniffi::export]
pub fn open_indexed_phone_inbox(
    messages: Vec<PhoneSms>,
    saved: String,
    labels: Vec<u8>,
) -> Arc<Inbox> {
    open_grouped_phone_inbox(messages, saved, labels, HashMap::new())
}

#[uniffi::export]
pub fn open_grouped_phone_inbox(
    messages: Vec<PhoneSms>,
    saved: String,
    labels: Vec<u8>,
    aliases: HashMap<String, String>,
) -> Arc<Inbox> {
    let inbox = Inbox::grouped(
        phone_messages(messages, None, labels),
        Changes::restore(&saved),
        aliases,
    );
    // Only the initial load may migrate saved edits. A background refresh
    // shares the live edits and may be cancelled before publication.
    if !saved.is_empty() {
        let mut edits = inbox.changes.lock().unwrap();
        edits.group_mailboxes(&inbox.aliases);
        edits.group_categories(&inbox);
        for sms in inbox.threads.values().flat_map(|thread| &thread.messages) {
            edits.check_identity(sms);
        }
    }
    Arc::new(inbox)
}

fn phone_messages(
    messages: Vec<PhoneSms>,
    previous: Option<&Inbox>,
    labels: Vec<u8>,
) -> impl Iterator<Item = Message> {
    let mut ids = HashSet::new();
    let valid = labels.len() == messages.len() && labels.iter().all(|v| (1..=3).contains(v));
    messages
        .into_iter()
        .filter(move |sms| !sms.address.trim().is_empty() && ids.insert(sms.id))
        .enumerate()
        .map(move |(index, sms)| {
            let cached = valid.then(|| match labels[index] {
                1 => Category::Personal,
                2 => Category::Transactions,
                _ => Category::Promotions,
            });
            Message::from_snapshot(sms, previous, cached)
        })
}

#[uniffi::export]
impl Inbox {
    pub fn phone_classifications(&self) -> Vec<u8> {
        self.classifications.clone()
    }

    /// Export resolved folder and display state by provider ID. The index has no row-order contract.
    pub fn phone_index(&self) -> Vec<IndexedMessage> {
        let changes = self.changes.lock().unwrap().clone();
        let mut index = Vec::with_capacity(self.classifications.len());
        for (address, thread) in &self.threads {
            let active = thread.folder(&changes, None);
            let archived = thread.folder(&changes, Some(Mailbox::Archive));
            let blocked = thread.folder(&changes, Some(Mailbox::Blocked));
            index.extend(thread.messages.iter().map(|sms| {
                let mailbox = changes.mailbox(sms);
                let folder = match mailbox {
                    None => active,
                    Some(Mailbox::Archive) => archived,
                    Some(Mailbox::Blocked) => blocked,
                };
                IndexedMessage {
                    id: sms.id,
                    conversation: address.clone(),
                    category: sms.folder_category(&changes, folder),
                    mailbox,
                    unread: changes.unread(sms),
                    starred: changes.starred(sms),
                }
            }));
        }
        index
    }

    pub fn phone_changes(&self) -> Option<String> {
        serde_json::to_string(&*self.changes.lock().unwrap()).ok()
    }

    /// User edits on either snapshot remain visible while Android reloads the provider.
    pub fn refresh_phone(&self, messages: Vec<PhoneSms>) -> Arc<Inbox> {
        self.refresh_grouped_phone(messages, self.aliases.clone())
    }

    pub fn refresh_grouped_phone(
        &self,
        messages: Vec<PhoneSms>,
        aliases: HashMap<String, String>,
    ) -> Arc<Inbox> {
        Arc::new(Self::grouped(
            phone_messages(messages, Some(self), Vec::new()),
            Arc::clone(&self.changes),
            aliases,
        ))
    }

    pub fn rows(
        &self,
        category: Option<Category>,
        starred: bool,
        unread: bool,
        search: String,
    ) -> Vec<Row> {
        self.filtered_rows(None, category, starred, unread, search)
    }

    pub fn mailbox_rows(&self, mailbox: Mailbox, unread: bool, search: String) -> Vec<Row> {
        self.filtered_rows(Some(mailbox), None, false, unread, search)
    }

    /// Capture which provider rows the selected conversations represent before asking for confirmation.
    pub fn phone_messages_for_selection(
        &self,
        addresses: Vec<String>,
        category: Option<Category>,
        mailbox: Option<Mailbox>,
        message_ids: Option<Vec<i64>>,
    ) -> Vec<PhoneSms> {
        let ids = message_ids.map(|ids| ids.into_iter().collect::<HashSet<_>>());
        let changes = self.changes.lock().unwrap();
        let mut messages = Vec::new();
        let mut seen = HashSet::new();
        for address in &addresses {
            let key = self.aliases.get(address).unwrap_or(address);
            if !seen.insert(key) || self.sender_mailbox(&changes, address) != mailbox {
                continue;
            }
            let Some(thread) = self.threads.get(key) else {
                continue;
            };
            let folder = thread.folder(&changes, mailbox);
            messages.extend(thread.messages.iter().filter_map(|sms| {
                if changes.mailbox(sms) != mailbox
                    || category.is_some_and(|c| sms.folder_category(&changes, folder) != c)
                    || ids.as_ref().is_some_and(|ids| !ids.contains(&sms.id))
                {
                    return None;
                }
                Some(PhoneSms {
                    id: sms.id,
                    address: sms.address.clone(),
                    body: sms.body.clone(),
                    time: sms.time,
                    outgoing: sms.outgoing,
                    unread: sms.unread,
                })
            }));
        }
        messages
    }

    /// The launch preference considers the latest incoming personal or transactional SMS.
    pub fn last_received_folder(&self) -> Option<Category> {
        let changes = self.changes.lock().unwrap();
        self.threads
            .values()
            .filter_map(|thread| {
                let folder = thread.folder(&changes, None);
                thread.messages.iter().rev().find_map(|message| {
                    let category = message.folder_category(&changes, folder);
                    (!message.outgoing
                        && changes.mailbox(message).is_none()
                        && category != Category::Promotions)
                        .then_some(((message.time, message.id), category))
                })
            })
            .max_by_key(|(order, _)| *order)
            .map(|(_, category)| category)
    }

    pub fn set_mailbox(&self, address: String, mailbox: Option<Mailbox>) {
        if mailbox == Some(Mailbox::Blocked)
            || self.mailbox_for_address(address.clone()) == Some(Mailbox::Blocked)
        {
            self.set_sender_blocked(address, mailbox == Some(Mailbox::Blocked));
            return;
        }
        if self.thread(&address).is_none() {
            return;
        }
        let key = self.aliases.get(&address).cloned().unwrap_or(address);
        let mut changes = self.changes.lock().unwrap();
        if let Some(mailbox) = mailbox {
            changes.mailboxes.insert(key, mailbox);
        } else {
            changes.mailboxes.remove(&key);
        }
    }

    pub fn mailbox_for_address(&self, address: String) -> Option<Mailbox> {
        self.sender_mailbox(&self.changes.lock().unwrap(), &address)
    }

    pub fn blocklist(&self) -> Vec<String> {
        let mut blocked = self
            .changes
            .lock()
            .unwrap()
            .blocked
            .iter()
            .cloned()
            .collect::<Vec<_>>();
        blocked.sort_unstable();
        blocked
    }

    pub fn promotion_blocklist(&self) -> Vec<String> {
        let changes = self.changes.lock().unwrap();
        let mut blocked = changes
            .blocked_promotions
            .iter()
            .cloned()
            .collect::<Vec<_>>();
        blocked.sort_unstable();
        blocked
    }

    /// Service, transactional and government texts from the same business stay visible.
    pub fn block_promotions(&self, address: String) {
        let key = self.aliases.get(&address).cloned().unwrap_or(address);
        let mut changes = self.changes.lock().unwrap();
        changes.blocked.remove(&key);
        changes.blocked_promotions.insert(key);
    }

    pub fn set_sender_blocked(&self, address: String, blocked: bool) {
        let key = self.aliases.get(&address).cloned().unwrap_or(address);
        let mut changes = self.changes.lock().unwrap();
        changes.blocked_promotions.remove(&key);
        if blocked {
            changes.blocked.insert(key);
        } else {
            changes.blocked.remove(&key);
        }
    }

    pub fn mark_all_read(&self) {
        self.mark_mailbox_read(None);
    }

    pub fn mark_mailbox_read(&self, mailbox: Option<Mailbox>) {
        let mut changes = self.changes.lock().unwrap();
        for thread in self.threads.values() {
            for sms in &thread.messages {
                if changes.mailbox(sms) == mailbox {
                    changes.mark_read(sms);
                }
            }
        }
    }

    pub fn acknowledge_phone_read(
        &self,
        id: i64,
        address: String,
        body: String,
        time: i64,
    ) -> bool {
        let Some(message) = self.thread(&address).and_then(|thread| {
            thread.messages.iter().find(|sms| {
                sms.id == id
                    && sms.address == address
                    && sms.body == body
                    && sms.time == time
                    && !sms.outgoing
            })
        }) else {
            return false;
        };
        let mut changes = self.changes.lock().unwrap();
        if !changes.unread(message) {
            return false;
        }
        changes.mark_read(message);
        true
    }

    pub fn set_rows_read(&self, addresses: Vec<String>, folder: Option<Category>, read: bool) {
        let mut changes = self.changes.lock().unwrap();
        for address in addresses {
            let Some(thread) = self.thread(&address) else {
                continue;
            };
            let mailbox = self.sender_mailbox(&changes, &address);
            let grouped_category = thread.folder(&changes, mailbox);
            for sms in &thread.messages {
                if sms.outgoing
                    || changes.mailbox(sms) != mailbox
                    || folder.is_some_and(|c| sms.folder_category(&changes, grouped_category) != c)
                {
                    continue;
                }
                if read {
                    changes.mark_read(sms);
                } else {
                    changes.check_identity(sms);
                    changes.read_messages.remove(&sms.id);
                    changes.unread_messages.insert(sms.id);
                    changes.identities.insert(sms.id, sms.identity());
                }
            }
        }
    }

    /// Folder actions affect existing messages. A sender rule is a separate, explicit action.
    pub fn move_rows(
        &self,
        addresses: Vec<String>,
        folder: Option<Category>,
        target: Option<Category>,
    ) {
        let mut changes = self.changes.lock().unwrap();
        for address in addresses {
            let Some(thread) = self.thread(&address) else {
                continue;
            };
            let mailbox = self.sender_mailbox(&changes, &address);
            let grouped_category = thread.folder(&changes, mailbox);
            for sms in &thread.messages {
                if changes.mailbox(sms) != mailbox
                    || folder.is_some_and(|c| sms.folder_category(&changes, grouped_category) != c)
                {
                    continue;
                }
                let sender_rule = changes.sender_category(sms);
                let next = target.unwrap_or(sms.category);
                changes.check_identity(sms);
                if next == sender_rule.unwrap_or(sms.category) {
                    changes.message_categories.remove(&sms.id);
                } else {
                    changes.message_categories.insert(sms.id, next);
                    changes.identities.insert(sms.id, sms.identity());
                }
            }
        }
    }
}

impl Inbox {
    fn sender_mailbox(&self, changes: &Changes, address: &str) -> Option<Mailbox> {
        changes.mailbox_at(address, self.aliases.get(address).map(String::as_str))
    }

    fn filtered_rows(
        &self,
        mailbox: Option<Mailbox>,
        category: Option<Category>,
        starred: bool,
        unread: bool,
        search: String,
    ) -> Vec<Row> {
        let changes = self.changes.lock().unwrap();
        let query = search.trim().to_lowercase();
        let mut rows = Vec::new();
        for thread in self.threads.values() {
            let grouped_category = thread.folder(&changes, mailbox);
            let row_category = |sms: &Message| sms.folder_category(&changes, grouped_category);
            let members = thread.messages.iter().filter(|m| {
                changes.mailbox(m) == mailbox && category.is_none_or(|c| c == row_category(m))
            });
            let thread_unread = if starred {
                0
            } else {
                members.clone().filter(|m| changes.unread(m)).count() as u32
            };
            if !starred && unread && thread_unread == 0 {
                continue;
            }
            let by_address = query.is_empty() || thread.matches_sender(&query);
            for hit in members.rev() {
                let is_starred = changes.starred(hit);
                let unread_count = if starred {
                    if !is_starred || (unread && !changes.unread(hit)) {
                        continue;
                    }
                    u32::from(changes.unread(hit))
                } else {
                    thread_unread
                };
                let preview = if by_address {
                    hit.body.chars().take(160).collect()
                } else if let Some(offset) = hit.body.to_lowercase().find(&query) {
                    search_excerpt(&hit.body, offset)
                } else {
                    continue;
                };
                rows.push(Row {
                    address: hit.address.clone(),
                    category: row_category(hit),
                    preview,
                    time: hit.time,
                    unread: unread_count > 0,
                    unread_count,
                    starred: is_starred,
                    match_id: hit.id,
                });
                if !starred {
                    break;
                }
            }
        }
        drop(changes);
        rows.sort_by_key(|row| std::cmp::Reverse((row.time, row.match_id)));
        rows
    }
}

#[uniffi::export]
impl Inbox {
    pub fn open(&self, address: String) -> Option<Conversation> {
        self.open_conversation(address, None)
    }

    /// An anchor keeps the same SMS in view after a sender correction changes its folder.
    pub fn open_conversation(
        &self,
        address: String,
        folder_anchor: Option<i64>,
    ) -> Option<Conversation> {
        let thread = self.thread(&address)?;
        let mut changes = self.changes.lock().unwrap();
        let anchor = match folder_anchor {
            Some(id) => Some(
                thread
                    .messages
                    .iter()
                    .find(|m| m.id == id && m.address == address)?,
            ),
            None => None,
        };
        let mailbox = self.sender_mailbox(&changes, &address);
        let folder = thread.folder(&changes, mailbox);
        let anchor_category = anchor.map(|sms| sms.folder_category(&changes, folder));
        let members = thread
            .messages
            .iter()
            .filter(|m| {
                changes.mailbox(m) == mailbox
                    && anchor_category.is_none_or(|c| c == m.folder_category(&changes, folder))
            })
            .collect::<Vec<_>>();
        // The newest SMS supplies the default reply number in a combined conversation.
        let last = members.last()?;
        let reply = last.address.clone();
        let correction = changes.sender_category(last);
        let automatic = anchor_category.or(folder).unwrap_or(thread.automatic);
        for sms in &members {
            changes.mark_read(sms);
        }
        Some(Conversation {
            correction,
            address: reply,
            automatic,
            messages: members
                .into_iter()
                .map(|m| Bubble {
                    id: m.id,
                    address: m.address.clone(),
                    body: m.body.clone(),
                    verification_code: if m.outgoing {
                        None
                    } else {
                        classification::verification_code(&m.address, &m.body).map(str::to_owned)
                    },
                    time: m.time,
                    outgoing: m.outgoing,
                    starred: changes.starred(m),
                })
                .collect(),
        })
    }

    pub fn move_thread(&self, address: String, category: Option<Category>) {
        let Some(thread) = self.thread(&address) else {
            return;
        };
        let mut changes = self.changes.lock().unwrap();
        let mailbox = self.sender_mailbox(&changes, &address);
        for sms in &thread.messages {
            if changes.mailbox(sms) == mailbox {
                changes.message_categories.remove(&sms.id);
            }
        }
        let key = self.aliases.get(&address).unwrap_or(&address);
        if let Some(category) = category {
            changes.categories.insert(key.clone(), category);
        } else {
            changes.categories.remove(key);
        }
    }

    pub fn toggle_star(&self, id: i64) {
        if let Some(sms) = self
            .threads
            .values()
            .flat_map(|t| &t.messages)
            .find(|m| m.id == id)
        {
            let mut changes = self.changes.lock().unwrap();
            changes.check_identity(sms);
            if !changes.stars.remove(&id) {
                changes.stars.insert(id);
                changes.identities.insert(id, sms.identity());
            }
        }
    }

    pub fn unstar_messages(&self, ids: Vec<i64>) {
        self.set_stars(ids, false);
    }

    pub fn set_stars(&self, ids: Vec<i64>, starred: bool) -> bool {
        let ids: HashSet<_> = ids.into_iter().collect();
        let mut changes = self.changes.lock().unwrap();
        let mut changed = false;
        for sms in self
            .threads
            .values()
            .flat_map(|thread| &thread.messages)
            .filter(|sms| ids.contains(&sms.id))
        {
            changes.check_identity(sms);
            if starred {
                if changes.stars.insert(sms.id) {
                    changes.identities.insert(sms.id, sms.identity());
                    changed = true;
                }
            } else {
                changed |= changes.stars.remove(&sms.id);
            }
        }
        changed
    }
}

/// Keep the hit near the leading edge, including in one-line previews.
fn search_excerpt(body: &str, lowercase_byte_offset: usize) -> String {
    // Lowercasing can expand a scalar (for example İ). Map the byte offset
    // back to an original character before taking a Unicode-safe window.
    let mut lower_bytes = 0;
    let before_hit = body
        .chars()
        .take_while(|c| {
            lower_bytes += c.to_lowercase().map(char::len_utf8).sum::<usize>();
            lower_bytes <= lowercase_byte_offset
        })
        .count();
    let start = before_hit.saturating_sub(12);
    let mut excerpt = String::new();
    if start != 0 {
        excerpt.push('…');
    }
    excerpt.extend(
        body.chars()
            .skip(start)
            .take(160 - usize::from(start != 0))
            .map(|c| if c.is_whitespace() { ' ' } else { c }),
    );
    excerpt
}

#[cfg(test)]
mod tests;
