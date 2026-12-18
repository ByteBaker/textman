use crate::{Category, Changes, Inbox, Mailbox, Message, Row, search_excerpt};
use std::{
    cmp::Reverse,
    collections::{HashMap, HashSet},
};

// Match contact aliases across display punctuation without guessing a country or local prefix.
fn number_key(raw: &str) -> Option<String> {
    let mut key = String::new();
    for c in raw.trim().chars() {
        match c {
            '0'..='9' => key.push(c),
            '+' if key.is_empty() => key.push(c),
            ' ' | '-' | '(' | ')' | '.' => {}
            _ => return None,
        }
    }
    key.ends_with(|c: char| c.is_ascii_digit()).then_some(key)
}

#[derive(uniffi::Record, Default)]
pub struct SearchResults {
    pub senders: Vec<Row>,
    pub messages: Vec<Row>,
    pub more_senders: bool,
    pub more_messages: bool,
}

pub(super) fn keep_newest<T>(
    hits: &mut Vec<T>,
    limit: usize,
    key: impl Fn(&T) -> (i64, i64),
) -> bool {
    let newest = |hit: &T| Reverse(key(hit));
    let more = hits.len() > limit;
    if more {
        hits.select_nth_unstable_by_key(limit, newest);
        hits.truncate(limit);
    }
    hits.sort_unstable_by_key(newest);
    more
}

struct Hit<'a> {
    sms: &'a Message,
    offset: usize,
    unread_count: u32,
    category: Category,
}

fn page(mut hits: Vec<Hit>, limit: u32, changes: &Changes) -> (Vec<Row>, bool) {
    let more = keep_newest(&mut hits, limit as usize, |hit| (hit.sms.time, hit.sms.id));
    let rows = hits
        .into_iter()
        .map(|hit| Row {
            address: hit.sms.address.clone(),
            category: hit.category,
            preview: search_excerpt(&hit.sms.body, hit.offset),
            time: hit.sms.time,
            unread: hit.unread_count > 0,
            unread_count: hit.unread_count,
            starred: changes.starred(hit.sms),
            match_id: hit.sms.id,
        })
        .collect();
    (rows, more)
}

#[uniffi::export]
impl Inbox {
    /// Search never marks a match as read.
    pub fn search_messages(
        &self,
        query: String,
        unread: bool,
        sender_limit: u32,
        message_limit: u32,
        contact_numbers: Vec<String>,
        include_archive: bool,
    ) -> SearchResults {
        let query = query.trim().to_lowercase();
        if query.is_empty() {
            return SearchResults::default();
        }
        // Avoid holding the edits mutex while scanning message bodies.
        let changes = self.changes.lock().unwrap().clone();
        let contacts: HashSet<_> = contact_numbers
            .iter()
            .filter_map(|n| number_key(n))
            .collect();
        let mut sender_hits = Vec::new();
        let mut message_hits = Vec::new();
        let visible = |mailbox: Option<Mailbox>| {
            mailbox.is_none() || (include_archive && mailbox == Some(Mailbox::Archive))
        };
        for thread in self.threads.values() {
            let sender_match = thread.messages.iter().any(|sms| {
                visible(changes.mailbox(sms))
                    && (sms.address.to_lowercase().contains(&query)
                        || (!contacts.is_empty()
                            && number_key(&sms.address).is_some_and(|n| contacts.contains(&n))))
            });
            let mut conversations = HashMap::new();
            let active = thread.folder(&changes, None);
            let archived = include_archive
                .then(|| thread.folder(&changes, Some(Mailbox::Archive)))
                .flatten();
            for sms in &thread.messages {
                let mailbox = changes.mailbox(sms);
                if !visible(mailbox) {
                    continue;
                }
                let category = sms
                    .folder_category(&changes, if mailbox.is_none() { active } else { archived });
                let is_unread = changes.unread(sms);
                if sender_match {
                    let hit = conversations.entry((category, mailbox)).or_insert(Hit {
                        sms,
                        offset: 0,
                        unread_count: 0,
                        category,
                    });
                    // Threads are stored oldest first. Preview the most recent SMS in this folder.
                    hit.sms = sms;
                    hit.unread_count += u32::from(is_unread);
                }
                if (!unread || is_unread)
                    && let Some(offset) = sms.body.to_lowercase().find(&query)
                {
                    message_hits.push(Hit {
                        sms,
                        offset,
                        unread_count: u32::from(is_unread),
                        category,
                    });
                }
            }
            sender_hits.extend(
                conversations
                    .into_values()
                    .filter(|hit| !unread || hit.unread_count > 0),
            );
        }
        let (senders, more_senders) = page(sender_hits, sender_limit, &changes);
        let (messages, more_messages) = page(message_hits, message_limit, &changes);
        SearchResults {
            senders,
            messages,
            more_senders,
            more_messages,
        }
    }
}
