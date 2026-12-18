use crate::{
    Category, Changes, Inbox, Mailbox, Message, PhoneSms, Source,
    classification::{GOOGLE_LABEL, header_category, verification_code},
};
use regex::Regex;
use std::collections::HashMap;
use std::sync::LazyLock;

#[derive(uniffi::Record)]
pub struct CleanupCandidate {
    pub id: i64,
    pub address: String,
    pub body: String,
    pub time: i64,
}

// Automatic deletion requires a complete, single-purpose verification notice.
static SIMPLE_NOTICE: LazyLock<Regex> = LazyLock::new(|| {
    let label = r"(?:otp|verification\s+code|one[-\s]time\s+(?:password|code))";
    Regex::new(&format!(
        r"(?ix)^\s*(?:
            (?:your\s+)?{label}(?:\s+for\s+(?:login|sign[-\s]in))?(?:\s+is)?\s*[:=\-]?\s*[0-9]{{4,8}}
            |[0-9]{{4,8}}\s+is\s+(?:your|the)\s+{label}
            |G-[0-9]{{6}}(?:\s+is\s+(?:your|the)\s+{GOOGLE_LABEL})?
            |(?:your\s+)?{GOOGLE_LABEL}(?:\s+is)?\s*[:=]?\s*G-[0-9]{{6}}
        )[.!]?\s*(?:(?:do\s+not|never)\s+share\s+(?:it|this\s+(?:code|otp))(?:\s+with\s+anyone)?[.!]?)?\s*$"
    )).expect("valid OTP notice")
});

#[uniffi::export]
impl Inbox {
    pub fn otp_candidates(&self, cutoff: i64) -> Vec<CleanupCandidate> {
        if self.source != Source::Phone {
            return Vec::new();
        }
        let changes = self.changes.lock().unwrap().clone();
        let mut found = Vec::new();
        for thread in self.threads.values() {
            for message in &thread.messages {
                if message.outgoing
                    || message.time > cutoff
                    || changes.protected_from_cleanup(message)
                {
                    continue;
                }
                if message.category == Category::Promotions
                    || verification_code(&message.address, &message.body).is_none()
                {
                    continue;
                }
                found.push(CleanupCandidate {
                    id: message.id,
                    address: message.address.clone(),
                    body: message.body.clone(),
                    time: message.time,
                });
            }
        }
        found.sort_unstable_by_key(|row| std::cmp::Reverse((row.time, row.id)));
        found
    }
}

#[uniffi::export]
pub fn otp_cleanup_candidates(
    messages: Vec<PhoneSms>,
    saved: String,
    cutoff: i64,
    aliases: HashMap<String, String>,
) -> Vec<PhoneSms> {
    let mut changes = if saved.is_empty() {
        Changes::default()
    } else {
        let Ok(changes) = serde_json::from_str::<Changes>(&saved) else {
            return Vec::new();
        };
        changes
    };
    changes.adopt_legacy_blocks();
    changes.group_mailboxes(&aliases);
    messages
        .into_iter()
        .filter_map(|sms| {
            if sms.outgoing
                || sms.time > cutoff
                || header_category(&sms.address) == Some(Category::Promotions)
                || !SIMPLE_NOTICE.is_match(&sms.body)
                || verification_code(&sms.address, &sms.body).is_none()
            {
                return None;
            }
            let message = Message::from(sms);
            (!changes.starred(&message)
                && changes.archive_at(
                    &message.address,
                    aliases.get(&message.address).map(String::as_str),
                ) != Some(Mailbox::Archive))
            .then_some(PhoneSms {
                id: message.id,
                address: message.address,
                body: message.body,
                time: message.time,
                outgoing: message.outgoing,
                unread: message.unread,
            })
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::otp_cleanup_candidates;
    use crate::{
        Category, Mailbox, PhoneSms, open_backup, open_phone_inbox, tests::BACKUP_FIXTURE,
    };

    fn incoming(id: i64, body: &str, time: i64) -> PhoneSms {
        PhoneSms {
            id,
            body: body.into(),
            address: "Alerts".into(),
            time,
            unread: true,
            outgoing: false,
        }
    }

    #[test]
    fn google_codes_require_sender_or_message_context_and_expire_only_on_their_own() {
        let messages = || {
            [
                ("AX-GOOGLE", "G-000281"),
                (
                    "12345",
                    "G-000282 is your Google verification code. Never share it.",
                ),
                ("AX-STORE", "G-000283"),
                (
                    "AX-GOOGLE",
                    "G-000284 is your Google verification code. Payment received.",
                ),
                ("AX-GOOGLE-P", "G-000285"),
                ("12345", "Your Google verification code is G-000286."),
            ]
            .into_iter()
            .enumerate()
            .map(|(i, (address, body))| PhoneSms {
                address: address.into(),
                ..incoming(i as i64 + 1, body, 1)
            })
            .collect::<Vec<_>>()
        };
        let inbox = open_phone_inbox(messages(), String::new());
        assert_eq!(
            inbox
                .otp_candidates(10)
                .iter()
                .map(|sms| sms.id)
                .collect::<Vec<_>>(),
            [6, 4, 2, 1]
        );
        assert_eq!(
            otp_cleanup_candidates(messages(), String::new(), 10, Default::default())
                .iter()
                .map(|sms| sms.id)
                .collect::<Vec<_>>(),
            [1, 2, 6]
        );
    }

    #[test]
    fn review_keeps_identity_and_time_bounds_across_folder_corrections() {
        let cutoff = 86_400_010;
        let messages = || {
            vec![
                incoming(1, "OTP: 003123", 10),
                incoming(2, "OTP: 003123", 11),
                incoming(3, "Your verification code is 0215. Never share it.", cutoff),
                incoming(4, "OTP: 0987", cutoff + 1),
                incoming(5, "OTP: 521094 for payment. INR 50 credited.", 1),
                incoming(6, "Ref: 123456", 1),
                PhoneSms {
                    outgoing: true,
                    ..incoming(7, "OTP: 0513", 1)
                },
                incoming(8, "OTP 1234. New OTP 5678.", 1),
                incoming(9, "Booking confirmed, verification code: 0082.", 1),
                incoming(10, "Keep this OTP to yourself. Ref: 123456.", 1),
                PhoneSms {
                    address: "AX-NPCI-S".into(),
                    ..incoming(12, "Keep your OTP private.", 1)
                },
                PhoneSms {
                    address: "BX-YESBNK-S".into(),
                    ..incoming(13, "An OTP will be sent by SMS.", 1)
                },
                incoming(14, "OTP: 123", 1),
                PhoneSms {
                    address: "Archived".into(),
                    ..incoming(11, "OTP: 002805", 1)
                },
            ]
        };
        let inbox = open_phone_inbox(messages(), String::new());
        inbox.move_thread("Alerts".into(), Some(Category::Personal));
        inbox.toggle_star(1);
        inbox.set_mailbox("Archived".into(), Some(Mailbox::Archive));
        inbox.set_sender_blocked("Archived".into(), true);
        let rows = inbox.otp_candidates(i64::MAX);
        assert_eq!(
            rows.iter().map(|r| r.id).collect::<Vec<_>>(),
            [4, 3, 2, 9, 5]
        );
        assert!(inbox.cleanup_protected(1, "Alerts".into(), 10));
        assert!(inbox.cleanup_protected(11, "Archived".into(), 1));
        assert!(!inbox.cleanup_protected(2, "Alerts".into(), 11));
        assert_eq!(
            otp_cleanup_candidates(
                messages(),
                inbox.phone_changes().unwrap(),
                cutoff,
                Default::default()
            )
            .iter()
            .map(|sms| sms.id)
            .collect::<Vec<_>>(),
            [2, 3]
        );
        assert!(
            otp_cleanup_candidates(messages(), "malformed".into(), cutoff, Default::default())
                .is_empty()
        );
        assert!(
            open_backup(BACKUP_FIXTURE.to_vec())
                .unwrap()
                .otp_candidates(i64::MAX)
                .is_empty()
        );
    }
}
