use crate::{
    Changes, Inbox, Mailbox, Message, Source, classification::registered_header,
    otp::CleanupCandidate,
};

/// Require an alphabetic sender ID. Numeric short codes and ambiguous addresses stay out.
pub(crate) fn sender_id(address: &str) -> Option<String> {
    let (id, _) = registered_header(address).unwrap_or((address.trim(), None));
    (id.len() <= 11
        && id.bytes().all(|byte| byte.is_ascii_alphanumeric())
        && id.bytes().filter(u8::is_ascii_alphabetic).count() >= 2)
        .then(|| id.to_ascii_uppercase())
}

#[uniffi::export]
pub fn business_sender_id(address: String) -> Option<String> {
    sender_id(&address)
}

impl Changes {
    pub(super) fn protected_from_cleanup(&self, sms: &Message) -> bool {
        self.starred(sms)
            || self.archive_at(&sms.address, sms.group.as_deref()) == Some(Mailbox::Archive)
    }
}

#[uniffi::export]
impl Inbox {
    pub fn business_cleanup_candidates(&self) -> Vec<CleanupCandidate> {
        if self.source != Source::Phone {
            return Vec::new();
        }
        let changes = self.changes.lock().unwrap().clone();
        let mut rows = self
            .threads
            .values()
            .flat_map(|thread| &thread.messages)
            .filter(|sms| {
                !sms.outgoing
                    && changes.mailbox(sms).is_none()
                    && !changes.starred(sms)
                    && sender_id(&sms.address).is_some()
            })
            .map(|sms| CleanupCandidate {
                id: sms.id,
                address: sms.address.clone(),
                body: sms.body.clone(),
                time: sms.time,
            })
            .collect::<Vec<_>>();
        rows.sort_unstable_by_key(|sms| std::cmp::Reverse((sms.time, sms.id)));
        rows
    }

    pub fn cleanup_protected(&self, id: i64, address: String, time: i64) -> bool {
        let Some(thread) = self.thread(&address) else {
            return true;
        };
        let Ok(index) = thread
            .messages
            .binary_search_by_key(&(time, id), |sms| (sms.time, sms.id))
        else {
            return true;
        };
        let sms = &thread.messages[index];
        sms.address != address || self.changes.lock().unwrap().protected_from_cleanup(sms)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{Mailbox, PhoneSms, open_phone_inbox};

    #[test]
    fn business_cleanup_excludes_numeric_and_non_inbox_messages() {
        let inbox = open_phone_inbox(
            [
                "AX-PAYTMB-P",
                "bx-paytmh-s",
                "+91 (90000) 00001",
                "9000000001",
                "12345",
                "AX-123456-P",
                "AX-STAR-S",
                "AX-ARCH-S",
                "AX-BLOCK-S",
                "AX-SENT-S",
            ]
            .into_iter()
            .enumerate()
            .map(|(i, address)| PhoneSms {
                id: i as i64 + 1,
                address: address.into(),
                body: "Synthetic message".into(),
                time: i as i64,
                outgoing: i == 9,
                unread: false,
            })
            .collect(),
            String::new(),
        );
        inbox.toggle_star(7);
        inbox.set_mailbox("AX-ARCH-S".into(), Some(Mailbox::Archive));
        inbox.set_sender_blocked("AX-BLOCK-S".into(), true);
        assert_eq!(
            inbox
                .business_cleanup_candidates()
                .iter()
                .map(|sms| sms.id)
                .collect::<Vec<_>>(),
            [2, 1]
        );
        assert_eq!(sender_id("bx-paytmh-s").as_deref(), Some("PAYTMH"));
        assert_eq!(sender_id("myBrand").as_deref(), Some("MYBRAND"));
        assert_eq!(sender_id("1-800-FLOWERS"), None);
    }
}
