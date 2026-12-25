use crate::call_alert::{CallPreview, call_preview};
use crate::delivery::{DeliveryPreview, delivery_preview};
use crate::rail::{TicketPreview, ticket_preview};
use crate::transaction::{TransactionPreview, transaction_preview};
use regex::{Regex, RegexSet, RegexSetBuilder};
use serde::{Deserialize, Serialize};
use std::sync::LazyLock;

#[derive(uniffi::Enum, Serialize, Deserialize, Clone, Copy, PartialEq, Eq, Hash, Debug)]
pub enum Category {
    Personal,
    Transactions,
    Promotions,
}

fn rules(patterns: &[&str]) -> RegexSet {
    RegexSetBuilder::new(patterns)
        .case_insensitive(true)
        .dot_matches_new_line(true)
        .build()
        .expect("valid classification rules")
}

static AMOUNT: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(r"(?i)(?:₹|\b(?:rs\.?|inr))\s*\d").unwrap());
static MOVEMENT: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(r"(?i)\b(?:debited|credited|deducted)\b").unwrap());
static PAYMENT_STATUS: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"(?is)\bpayment\b.{0,32}\b(?:successful|received|confirmed|failed|declined)\b")
        .unwrap()
});
static BANK_MOVEMENT: LazyLock<RegexSet> = LazyLock::new(|| {
    rules(&[
        r"\b(?:debited|credited|deducted|withdrawn|transferred|trf|spent|reversed|refunded|remitted)\b",
        r"\b(?:loan|emi)\b.{0,72}\b(?:due|overdue|paid)\b",
        r"\b(?:account|a/c|wallet)\s+balance\b",
        r"\bcontribution\b.{0,72}\b(?:received|deposited)\b",
    ])
});

const CODE_LABEL: &str = r"\b(?:otp|(?:verification|authentication|delivery(?:\s+authentication)?)\s+code|delivery\s+(?:pin|passcode)|one[-\s]time\s+(?:password|passcode|code))\b";
static CODE_AFTER_LABEL: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(&format!(
        r"(?ix){CODE_LABEL}
        (?:\b\s+for\s+[^.!?:\n]{{1,64}}?\s+is\b|\s+for\s+(?:login|sign[-\s]in|payment)|\s+to\s+(?:start|end)\s+your\s+ride|\s+to\s+(?:receive|accept)\s+(?:(?:your|this|the)\s+)?(?:order|package|parcel|shipment|delivery))?
        (?:\s+is\b)?\s*[:=-]?\s*([0-9]{{4,8}})\b"
    )).unwrap()
});
static CODE_BEFORE_LABEL: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(&format!(
        r"(?i)\b([0-9]{{4,8}})\s+is\s+(?:(?:your|the)\s+)?{CODE_LABEL}"
    ))
    .unwrap()
});
static BUSINESS_PASSCODE: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(
        r"(?i)\b(?:your\s+)?(?:security\s+code|passcode)(?:\s+is\b)?\s*[:=-]?\s*([0-9]{4,8})\b",
    )
    .unwrap()
});
static ACCOUNT_PASSWORD: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"(?i)\b([0-9]{4,8})\s+is\s+(?:your|the)\s+(?:account\s+password|password\s+for\s+your\b[^.!?]{1,40}\baccount)\b").unwrap()
});
pub(super) const GOOGLE_LABEL: &str = r"Google\s+(?:verification|security|sign[-\s]in)\s+code";
static GOOGLE_CODE_FIRST: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(&format!(
        r"(?i)\bG-([0-9]{{6}})\s+is\s+(?:your|the)\s+{GOOGLE_LABEL}\b"
    ))
    .unwrap()
});
static GOOGLE_CODE_LAST: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(&format!(
        r"(?i)\b{GOOGLE_LABEL}\b(?:\s+is\b)?\s*[:=]?\s*G-([0-9]{{6}})\b"
    ))
    .unwrap()
});
static GOOGLE_TOKEN: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(r"(?i)^\s*G-([0-9]{6})\s*$").unwrap());

// A neighbouring digit group can be another part of the same formatted number.
fn continues_number(mut chars: impl Iterator<Item = char>) -> bool {
    chars
        .next()
        .is_some_and(|c| c.is_whitespace() || matches!(c, '-' | '.' | ','))
        && chars.next().is_some_and(|c| c.is_ascii_digit())
}

static OTP_WORD: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(?i)\botp\b").unwrap());

fn mentions_otp(body: &str) -> bool {
    OTP_WORD.is_match(body)
}

pub(crate) fn verification_code<'a>(address: &str, body: &'a str) -> Option<&'a str> {
    let header = registered_header(address);
    let google_sender = address.trim().eq_ignore_ascii_case("GOOGLE")
        || header.is_some_and(|(id, _)| id.eq_ignore_ascii_case("GOOGLE"));
    extract_code(body, google_sender, header.is_some())
}

fn extract_code(body: &str, google_token: bool, passcode: bool) -> Option<&str> {
    let patterns = [
        Some(&*CODE_AFTER_LABEL),
        Some(&*CODE_BEFORE_LABEL),
        Some(&*GOOGLE_CODE_FIRST),
        Some(&*GOOGLE_CODE_LAST),
        google_token.then(|| &*GOOGLE_TOKEN),
        passcode.then(|| &*BUSINESS_PASSCODE),
        mentions_otp(body).then(|| &*ACCOUNT_PASSWORD),
    ];
    let mut found = None;
    for pattern in patterns.into_iter().flatten() {
        for captures in pattern.captures_iter(body) {
            let number = captures.get(1)?;
            if continues_number(body[..number.start()].chars().rev())
                || continues_number(body[number.end()..].chars())
                || found.is_some_and(|previous| previous != number.as_str())
            {
                return None;
            }
            found = Some(number.as_str());
        }
    }
    found
}

static UPDATES: LazyLock<RegexSet> = LazyLock::new(|| {
    rules(&[
        r"\bbill\b.{0,32}\b(?:due|overdue|paid)\b",
        r"\border\b.{0,32}\b(?:confirmed|shipped|dispatched|out\s+for\s+delivery|delivered)\b",
        r"\b(?:booking|reservation|ticket)\b.{0,32}\b(?:confirmed|cancelled|rescheduled)\b",
        r"\b(?:recharge|plan|subscription)\b.{0,32}\b(?:successful|expires|expired|renewed)\b",
    ])
});

static OFFERS: LazyLock<RegexSet> = LazyLock::new(|| {
    rules(&[
        r"\b\d{1,3}\s*%\s*(?:off|discount|cashback)\b",
        r"(?:₹|\b(?:rs\.?|inr))\s*\d[\d,]*\s+off\b",
        r"\b(?:flash\s+sale|limited[-\s]time\s+offer|exclusive\s+offer|coupon\s+code|promo\s+code)\b",
    ])
});

static REGISTERED_OFFERS: LazyLock<RegexSet> = LazyLock::new(|| {
    rules(&[
        r"\b(?:special|limited|festive|introductory)\s+offer\b",
        r"\b(?:shop|order|book|buy|recharge)\s+now\b.{0,36}\b(?:save|discount|cashback|free)\b",
        r"\brecharge\b.{0,60}\b(?:and\s+)?get\s+(?:up\s+to\s+)?(?:free|extra|double)\b",
        r"\b(?:get|claim|earn|win|unlock)\b.{0,40}\b(?:cashback|free\s+data|discounts?|rewards?|gift\s+cards?)\b",
        r"\b(?:festive|mega|clearance|season[-\s]end)\s+sale\b",
        r"\b(?:offer|sale)\b.{0,40}\b(?:ends\s+(?:today|soon|tonight)|limited\s+period|shop\s+now)\b",
    ])
});

static SERVICE_UPDATES: LazyLock<RegexSet> = LazyLock::new(|| {
    rules(&[
        r"\b(?:pnr|train\s+(?:no\.?|number))\s*[:#-]?\s*[0-9]{5,10}\b",
        r"\b(?:web\s+)?check[- ]in\b.{0,32}\b(?:open|available|closes|completed)\b",
        r"\b(?:daily\s+)?(?:data\s+)?(?:quota|allowance|data\s+pack)\b.{0,40}\b(?:used|consumed|exhausted|expires?)\b",
        r"\b\d{1,3}\s*%\s+(?:of\s+(?:your\s+)?(?:daily\s+)?)?(?:data\s+)?(?:has\s+been\s+)?(?:used|consumed)\b",
        r"\b(?:account|device)\b.{0,30}\b(?:login|sign[- ]in|security)\b.{0,30}\b(?:alert|detected|change)\b",
    ])
});

/// The older header has no type suffix. Its registered ID still identifies the sender.
pub(super) fn registered_header(address: &str) -> Option<(&str, Option<&str>)> {
    let mut parts = address.trim().splitn(3, '-');
    let prefix = parts.next()?;
    let sender = parts.next()?;
    let kind = parts.next();
    if prefix.len() != 2
        || !prefix.bytes().all(|b| b.is_ascii_alphabetic())
        || !(1..=6).contains(&sender.len())
        || !sender.bytes().all(|b| b.is_ascii_alphanumeric())
        || kind.is_some_and(|kind| {
            kind.len() != 1
                || !matches!(
                    kind.as_bytes()[0].to_ascii_uppercase(),
                    b'S' | b'T' | b'G' | b'P'
                )
        })
    {
        return None;
    }
    Some((sender, kind))
}

/// Only a complete TRAI header supplies a category.
pub(super) fn header_category(address: &str) -> Option<Category> {
    let (sender, kind) = registered_header(address)?;
    match kind.map(|value| value.as_bytes()[0].to_ascii_uppercase()) {
        Some(b'P') => Some(Category::Promotions),
        Some(b'S' | b'T' | b'G') => Some(Category::Transactions),
        None if sender.len() == 6 && sender.bytes().all(|byte| byte.is_ascii_digit()) => {
            Some(Category::Promotions)
        }
        _ => None,
    }
}

/// A receipt can include an ad. Give the update priority and leave unknown messages in Personal.
pub fn classify(body: &str) -> Category {
    classify_body("", body)
}

pub(super) fn financial_update(body: &str) -> bool {
    PAYMENT_STATUS.is_match(body) || (AMOUNT.is_match(body) && BANK_MOVEMENT.is_match(body))
}

pub(super) fn classify_body(address: &str, body: &str) -> Category {
    let address = address.trim();
    let registered = registered_header(address).is_some();
    if (MOVEMENT.is_match(body) && AMOUNT.is_match(body))
        || PAYMENT_STATUS.is_match(body)
        || UPDATES.is_match(body)
        || verification_code(address, body).is_some()
        || (registered && (financial_update(body) || SERVICE_UPDATES.is_match(body)))
    {
        Category::Transactions
    } else if OFFERS.is_match(body) || (registered && REGISTERED_OFFERS.is_match(body)) {
        Category::Promotions
    } else if registered
        || ((1..9).contains(&address.len()) && address.bytes().all(|b| b.is_ascii_digit()))
    {
        Category::Transactions
    } else {
        Category::Personal
    }
}

#[derive(uniffi::Record)]
pub struct ArrivalNotice {
    pub category: Category,
    pub otp: Option<String>,
    pub transaction: Option<TransactionPreview>,
    pub ticket: Option<TicketPreview>,
    pub delivery: Option<DeliveryPreview>,
    pub call: Option<CallPreview>,
}

#[uniffi::export]
pub fn arrival_notice(address: String, body: String) -> ArrivalNotice {
    let category = header_category(&address).unwrap_or_else(|| classify_body(&address, &body));
    let otp = if category == Category::Promotions {
        None
    } else {
        // A forwarded code can be copied without making it eligible for cleanup.
        extract_code(&body, true, true).map(str::to_owned)
    };
    let delivery = if category != Category::Promotions {
        delivery_preview(&body, otp.is_some())
    } else {
        None
    };
    let ticket = if category != Category::Promotions && otp.is_none() && delivery.is_none() {
        ticket_preview(&body)
    } else {
        None
    };
    let category = if ticket.is_some() || delivery.is_some() {
        Category::Transactions
    } else {
        category
    };
    let transaction = if category != Category::Promotions
        && otp.is_none()
        && ticket.is_none()
        && delivery.is_none()
    {
        transaction_preview(&body)
    } else {
        None
    };
    let call = if category != Category::Promotions
        && otp.is_none()
        && ticket.is_none()
        && delivery.is_none()
        && transaction.is_none()
    {
        call_preview(&address, &body)
    } else {
        None
    };
    ArrivalNotice {
        category,
        otp,
        transaction,
        ticket,
        delivery,
        call,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn arrivals_follow_sender_tags_and_copy_only_identified_codes() {
        let promo = arrival_notice("XX-OFFERS-P".into(), "OTP: 01234".into());
        assert_eq!(promo.category, Category::Promotions);
        assert_eq!(promo.otp, None);
        let service = arrival_notice("XX-SHOP-S".into(), "25% off today. OTP: 0428".into());
        assert_eq!(service.category, Category::Transactions);
        assert_eq!(service.otp.as_deref(), Some("0428"));
    }

    #[test]
    fn only_bare_numbers_shorter_than_nine_digits_default_to_transactions() {
        for address in ["1", "12345", "5676766", " 50350555 "] {
            assert_eq!(
                classify_body(address, "Hello"),
                Category::Transactions,
                "{address}"
            );
        }
        for address in ["", "   ", "+6835000", "503A0555", "123456789", "9876543210"] {
            assert_eq!(
                classify_body(address, "Hello"),
                Category::Personal,
                "{address}"
            );
        }
        let promo = arrival_notice("5676766".into(), "Get 30% off today".into());
        assert_eq!(promo.category, Category::Promotions);
    }

    #[test]
    fn receipts_take_priority_over_appended_offers() {
        for body in [
            "A/c XX4218 debited by ₹840 via UPI. Save 10% off your next order.",
            "INR\u{a0}1,200 CREDITED to your account.",
            "Rs.45 deducted from your wallet.",
        ] {
            assert_eq!(classify(body), Category::Transactions, "{body}");
        }
    }

    #[test]
    fn recognises_service_updates_and_codes_in_either_order() {
        for body in [
            "Payment of ₹599 failed. Please retry.",
            "Your electricity bill of ₹1,250 is due on 20 Dec.",
            "Your order #321 is out for delivery.",
            "Booking confirmed. PNR 7462810931.",
            "Your mobile plan expires tomorrow.",
            "Your verification code is 482106.",
            "OTP for login: 0123",
            "075091 is your one-time password.",
        ] {
            assert_eq!(classify(body), Category::Transactions, "{body}");
        }
    }

    #[test]
    fn copies_only_the_labelled_code_and_preserves_leading_zeroes() {
        for (body, expected) in [
            (
                "Ref 987654. OTP for login: 004281. Amount ₹2,500.",
                Some("004281"),
            ),
            ("0123 is your one-time password.", Some("0123")),
            ("Your verification code is 00000000.", Some("00000000")),
            ("Order 123456. Amount ₹2,500.", None),
            ("Never share an OTP. Ref 123456.", None),
            (
                "Your one-time code is 012345. Do not share your OTP.",
                Some("012345"),
            ),
            ("OTP: 1234 5678", None),
            ("OTP 123456789", None),
            ("OTP: 1234-5678", None),
            ("1234-5678 is your OTP", None),
            ("OTP 1234. New OTP 5678.", None),
        ] {
            assert_eq!(verification_code("", body), expected, "{body}");
        }
    }

    #[test]
    fn extracts_codes_from_older_verification_templates() {
        for body in [
            "<#> DO NOT SHARE: 0428 is the ACCOUNT PASSWORD for your OlaCabs account. Keep this OTP to yourself for account safety.AbcDefGh123",
            "otp to end your ride is 0428.",
            "0428 is OTP for approving a transfer.",
            "Your delivery code is 0428. Share it at the door.",
        ] {
            assert_eq!(classify(body), Category::Transactions, "{body}");
            assert_eq!(verification_code("", body), Some("0428"), "{body}");
        }
    }

    #[test]
    fn recognises_google_codes_in_context() {
        for (address, body) in [
            ("12345", "G-004281 is your Google verification code."),
            ("12345", "Your Google verification code is G-004281."),
            ("AX-GOOGLE", "G-004281"),
            ("BX-GOOGLE-S", "G-004281"),
        ] {
            let notice = arrival_notice(address.into(), body.into());
            assert_eq!(notice.category, Category::Transactions);
            assert_eq!(notice.otp.as_deref(), Some("004281"));
        }
        for (address, body) in [
            ("AX-STORE", "G-004281"),
            ("12345", "G-004281"),
            ("AX-GOOGLE", "Order G-004281 has shipped."),
            (
                "AX-GOOGLE",
                "G-004281 is your Google verification code. OTP: 1234",
            ),
        ] {
            assert_eq!(verification_code(address, body), None, "{body}");
        }
    }

    #[test]
    fn older_templates_distinguish_codes_promotions_and_general_service() {
        let classify = |address: &str, body: &str| arrival_notice(address.into(), body.into());
        for body in [
            "Your delivery authentication code for the grocery delivery is 002517.",
            "OTP for adding a new beneficiary is 002517.",
            "Your security code is 002517.",
        ] {
            let result = classify("AZ-STOREA", body);
            assert_eq!(result.category, Category::Transactions);
            assert_eq!(result.otp.as_deref(), Some("002517"), "{body}");
        }
        for body in ["Your security code is 002517.", "G-002517"] {
            let forwarded = classify("+15550100222", body);
            assert_eq!(forwarded.category, Category::Personal);
            assert_eq!(forwarded.otp.as_deref(), Some("002517"));
            assert_eq!(verification_code("+15550100222", body), None);
        }
        for (address, body) in [
            (
                "AZ-STOREA",
                "Recharge on your favorite plan and get extra data. Valid this week.",
            ),
            ("AZ-567890", "Shop the weekend collection. View it today."),
        ] {
            let result = classify(address, body);
            assert_eq!(result.category, Category::Promotions, "{body}");
        }
        assert_eq!(
            classify("AZ-STOREA", "Your request is ready for review.").category,
            Category::Transactions
        );
    }

    #[test]
    fn legacy_registered_headers_supply_context_for_business_templates() {
        for (address, body, category) in [
            (
                "AX-BANK",
                "INR 450 trf from A/c xx1201.",
                Category::Transactions,
            ),
            (
                "AX-RAIL",
                "PNR: 1234567890. Your train has been delayed.",
                Category::Transactions,
            ),
            (
                "AX-MOBILE",
                "90% of your daily data has been used.",
                Category::Transactions,
            ),
            (
                "AX-STORE",
                "Festive offer this weekend.",
                Category::Promotions,
            ),
            (
                "AX-BANK-P",
                "INR 450 trf from A/c xx1201.",
                Category::Promotions,
            ),
        ] {
            assert_eq!(classify(body), Category::Personal, "{body}");
            assert_eq!(
                arrival_notice(address.into(), body.into()).category,
                category,
                "{body}"
            );
        }
    }

    #[test]
    fn discounts_can_mention_an_amount_or_order() {
        for body in [
            "Get 25% off your next order above ₹500!",
            "No OTP needed. Save ₹1,200 off today.",
            "Flash\nsale ends at 7 pm.",
        ] {
            assert_eq!(classify(body), Category::Promotions, "{body}");
        }
    }

    #[test]
    fn leaves_ambiguous_and_unknown_messages_in_personal() {
        for body in [
            "",
            "चाय पिएँ? ☕",
            "I paid ₹840 for dinner. See you at 7?",
            "Did the payment go through?",
            "I credited you in the notes.",
            "The OTPService process will restart at 1234.",
            "Your security code is 0428.",
            "Meet near platform 1234.",
            "Want to order pizza?",
        ] {
            assert_eq!(classify(body), Category::Personal, "{body}");
        }
    }
}
