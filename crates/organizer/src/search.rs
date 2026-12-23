use crate::{Category, Changes, Inbox, Mailbox, Message, Row, search_excerpt};
use std::{
    cmp::{Ordering, Reverse},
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

#[derive(Clone, Copy, Eq, Ord, PartialEq, PartialOrd)]
enum Relevance {
    Typo,
    Keywords,
    Exact,
}

struct Hit<'a> {
    sms: &'a Message,
    offset: usize,
    relevance: Relevance,
    unread_count: u32,
    category: Category,
}

fn page(mut hits: Vec<Hit>, limit: u32, changes: &Changes) -> (Vec<Row>, bool) {
    let best = |hit: &Hit<'_>| Reverse((hit.relevance, hit.sms.time, hit.sms.id));
    let limit = limit as usize;
    let more = hits.len() > limit;
    if more {
        hits.select_nth_unstable_by_key(limit, best);
        hits.truncate(limit);
    }
    hits.sort_unstable_by_key(best);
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

fn words(text: &str) -> impl Iterator<Item = &str> {
    text.split(|c: char| !c.is_alphanumeric())
        .filter(|word| !word.is_empty())
}

fn body_match(body: &str, query: &str, terms: &[&str]) -> Option<(Relevance, usize)> {
    if let Some(offset) = body.find(query) {
        return Some((Relevance::Exact, offset));
    }
    if terms.is_empty() {
        return None;
    }
    let mut offset = usize::MAX;
    let mut relevance = Relevance::Keywords;
    for &term in terms {
        let matched = words(body).find(|word| *word == term).or_else(|| {
            if relevance == Relevance::Typo
                || term.len() < 5
                || !term.bytes().all(|byte| byte.is_ascii_alphabetic())
            {
                return None;
            }
            let matched = words(body).find(|word| {
                word.len().abs_diff(term.len()) <= 1
                    && word.bytes().all(|byte| byte.is_ascii_alphabetic())
                    && one_edit(term.as_bytes(), word.as_bytes())
            })?;
            relevance = Relevance::Typo;
            Some(matched)
        })?;
        // The matched word is a slice of the lowercased body.
        offset = offset.min(matched.as_ptr() as usize - body.as_ptr() as usize);
    }
    Some((relevance, offset))
}

/// Accept one insertion, deletion, substitution or adjacent transposition.
fn one_edit(left: &[u8], right: &[u8]) -> bool {
    let prefix = left.iter().zip(right).take_while(|(a, b)| a == b).count();
    let left = &left[prefix..];
    let right = &right[prefix..];
    match left.len().cmp(&right.len()) {
        Ordering::Less => right.get(1..) == Some(left),
        Ordering::Greater => left.get(1..) == Some(right),
        Ordering::Equal => {
            left.get(1..) == right.get(1..)
                || (left.len() >= 2
                    && left[0] == right[1]
                    && left[1] == right[0]
                    && left[2..] == right[2..])
        }
    }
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
        // Keep reference and phone numbers literal, including spacing and punctuation.
        let mut terms: Vec<_> = words(&query).collect();
        if !terms
            .iter()
            .any(|term| term.chars().any(char::is_alphabetic))
        {
            terms.clear();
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
                        relevance: Relevance::Exact,
                        unread_count: 0,
                        category,
                    });
                    // Threads are stored oldest first. Preview the most recent SMS in this folder.
                    hit.sms = sms;
                    hit.unread_count += u32::from(is_unread);
                }
                if (!unread || is_unread)
                    && let Some((relevance, offset)) =
                        body_match(&sms.body.to_lowercase(), &query, &terms)
                {
                    message_hits.push(Hit {
                        sms,
                        offset,
                        relevance,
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

#[cfg(test)]
mod tests {
    use crate::{Mailbox, PhoneSms, open_phone_inbox};

    #[test]
    fn ranks_literal_text_above_keywords_and_typos_when_paging() {
        let inbox = open_phone_inbox(
            [
                "Electricity paid yesterday",
                "Paid the December electricity bill",
                "Paid the electrcity bill",
                "Paid the gas bill",
                "Electricity billed",
                "Electricity paid by the archived account",
            ]
            .into_iter()
            .enumerate()
            .map(|(index, body)| PhoneSms {
                id: index as i64 + 1,
                address: format!("Store{index}"),
                body: body.into(),
                time: index as i64,
                outgoing: false,
                unread: true,
            })
            .collect(),
            String::new(),
        );
        inbox.set_mailbox("Store5".into(), Some(Mailbox::Archive));
        let search = |limit| {
            inbox.search_messages("electricity paid".into(), false, 10, limit, vec![], false)
        };
        let top = search(2);
        assert!(top.more_messages);
        assert_eq!(
            top.messages
                .iter()
                .map(|row| row.match_id)
                .collect::<Vec<_>>(),
            [1, 2]
        );
        let all = search(10);
        assert!(!all.more_messages);
        assert_eq!(
            all.messages
                .iter()
                .map(|row| row.match_id)
                .collect::<Vec<_>>(),
            [1, 2, 3]
        );
        assert!(all.messages[2].preview.contains("electrcity"));
    }

    #[test]
    fn recognizes_a_single_edit_but_keeps_numbers_literal() {
        use super::{Relevance, body_match};

        for word in ["recipt", "receiipt", "recexpt", "reciept"] {
            assert!(
                matches!(
                    body_match(&format!("your {word}"), "receipt", &["receipt"]),
                    Some((Relevance::Typo, 5))
                ),
                "{word} should be a one-edit match",
            );
        }
        assert!(body_match("your recipt 56789", "receipt 56788", &["receipt", "56788"]).is_none());
        assert!(
            body_match(
                "your recipt is paid",
                "receipt paidd",
                &["receipt", "paidd"]
            )
            .is_none()
        );
        assert!(body_match("receipt 12345", "12346", &[]).is_none());
    }
}
