use regex::{Regex, RegexSet};
use std::sync::LazyLock;

mod bill;

#[derive(uniffi::Enum, Debug, PartialEq, Eq)]
pub enum TransactionKind {
    Debit,
    Credit,
    Refund,
    Payment,
    Failed,
    BillDue,
}

#[derive(uniffi::Record, Debug, PartialEq, Eq)]
pub struct TransactionPreview {
    pub kind: TransactionKind,
    pub amount: String,
    pub balance: Option<String>,
    pub account_ending: Option<String>,
    pub due_date: Option<String>,
    pub minimum_due: Option<String>,
}

pub(super) const AMOUNT_DIGITS: &str = r"[0-9]+(?:,[0-9]+)*(?:\.[0-9]+)?";
pub(super) static MONEY: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(&format!(
        r"(?i)(₹|\b(?:rs\.?|inr|usd|eur|gbp))\s*:?\s*({AMOUNT_DIGITS})"
    ))
    .unwrap()
});
const BALANCE_LABEL: &str =
    r"\b(?:(?:avl|avail|available|remaining|closing|current)\.?\s*)?(?:bal|balance)\.?";
static BALANCE: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(&format!(
        r"(?ix){BALANCE_LABEL}(?:\s+(?:for|in|after)\s+[^.!?\n]{{1,48}})?\s*(?:is\s*)?[:=-]?\s*$"
    ))
    .unwrap()
});
static BARE_BALANCE: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(&format!(
        r"(?ix){BALANCE_LABEL}\s+(?:is\s+)?(?:[:=]\s*|-\s+)?({AMOUNT_DIGITS})"
    ))
    .unwrap()
});
static BARE_MOVEMENT_AMOUNT: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(&format!(
        r"(?i)\b(?:debited|credited)\s+(?:by|with)\s+({AMOUNT_DIGITS})"
    ))
    .unwrap()
});
static AVAILABLE_LIMIT: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"(?ix)\b(?:avl|avail|available|remaining)\.?\s*(?:(?:credit|spend|cash)\s+)?(?:limit|lmt)\.?\s*(?:is\s*)?[:=]?\s*$").unwrap()
});
static ACCOUNT_ENDING: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(
        r"(?ix)\b(?:(?:a/c|acct|account|card)\s*(?:no\.?\s*)?[:\#-]?\s*
        (?:[x*•]+\s*|ending\s+(?:in\s+)?)|card\s+)([0-9]{4})\b",
    )
    .unwrap()
});
static MOVEMENT: LazyLock<RegexSet> = LazyLock::new(|| {
    RegexSet::new([
        r"(?is)\b(?:debited|withdrawn|deducted|spent|(?:amt|amount)\s+sent)\b|\bused\s+(?:₹|rs\.?|inr)\s*[0-9][0-9,.]*\s+on\b.{0,40}\bcard\b",
        r"(?i)\b(?:credited|deposited)\b",
        r"(?i)\b(?:refunded|reversed)\b",
        r"(?i)\b(?:payment|txn|transaction)\b.{0,48}\b(?:failed|declined|unsuccessful)\b",
        r"(?i)\bpayment\b.{0,48}\b(?:successful|received|confirmed|completed)\b",
        r"(?ix)\b(?:(?:will|would|may|shall|to)\s+(?:not\s+)?be|not(?:\s+been)?|never)\s+(?:debited|credited|withdrawn|deducted|deposited|refunded|reversed)\b",
    ])
    .unwrap()
});

fn transaction_kind(body: &str) -> Option<TransactionKind> {
    let events = MOVEMENT.matches(body);
    let debit = events.matched(0);
    let credit = events.matched(1);
    let refund = events.matched(2);
    let failed = events.matched(3);
    let paid = events.matched(4);
    if events.matched(5)
        || debit && (credit || refund)
        || failed && (debit || credit || refund || paid)
    {
        return None;
    }
    if failed {
        Some(TransactionKind::Failed)
    } else if refund {
        Some(TransactionKind::Refund)
    } else if debit {
        Some(TransactionKind::Debit)
    } else if credit {
        Some(TransactionKind::Credit)
    } else if paid {
        Some(TransactionKind::Payment)
    } else {
        None
    }
}

pub(super) fn transaction_preview(body: &str) -> Option<TransactionPreview> {
    let Some(kind) = transaction_kind(body) else {
        return bill::preview(body);
    };
    let mut amount = None;
    let mut balance = None;
    for currency_amount in MONEY.captures_iter(body) {
        let token = currency_amount.get(0)?;
        let label = &body[..token.start()];
        if AVAILABLE_LIMIT.is_match(label) {
            continue;
        }
        let digits = &currency_amount[2];
        let money = format_amount(Some(&currency_amount[1]), digits, &body[token.end()..])?;
        let field = if BALANCE.is_match(label) {
            &mut balance
        } else {
            &mut amount
        };
        // Multiple amounts without distinct labels would make the preview misleading.
        if field.replace(money).is_some() {
            return None;
        }
    }
    for (pattern, field) in [
        (&*BARE_MOVEMENT_AMOUNT, &mut amount),
        (&*BARE_BALANCE, &mut balance),
    ] {
        for raw in pattern.captures_iter(body) {
            let digits = raw.get(1)?;
            let money = format_amount(None, digits.as_str(), &body[digits.end()..])?;
            if field.replace(money).is_some() {
                return None;
            }
        }
    }
    let amount = amount?;
    Some(TransactionPreview {
        kind,
        amount,
        balance,
        account_ending: account_ending(body),
        due_date: None,
        minimum_due: None,
    })
}

pub(super) fn format_amount(currency: Option<&str>, digits: &str, suffix: &str) -> Option<String> {
    if suffix.starts_with(char::is_alphanumeric)
        || digits
            .split_once('.')
            .is_some_and(|(_, cents)| cents.len() > 2)
    {
        return None;
    }
    Some(match currency.map(str::to_ascii_uppercase).as_deref() {
        Some("₹" | "RS" | "RS." | "INR") => format!("₹{digits}"),
        Some(code) => format!("{code} {digits}"),
        None => digits.to_owned(),
    })
}

fn account_ending(body: &str) -> Option<String> {
    let mut endings = ACCOUNT_ENDING
        .captures_iter(body)
        .map(|capture| capture.extract::<1>().1[0]);
    endings
        .next()
        .filter(|first| endings.all(|other| other == *first))
        .map(str::to_owned)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::classification::arrival_notice;

    #[test]
    fn separates_transaction_amount_balance_and_masked_account() {
        let debit = transaction_preview(
            "A/c XX4218 debited by INR 1,25,000.80 on UPI. Avl. Bal: Rs. 8,500.50. Ref 487322.",
        )
        .unwrap();
        assert_eq!(debit.kind, TransactionKind::Debit);
        assert_eq!(debit.amount, "₹1,25,000.80");
        assert_eq!(debit.balance.as_deref(), Some("₹8,500.50"));
        assert_eq!(debit.account_ending.as_deref(), Some("4218"));

        let card = transaction_preview(
            "Rs. 1,250.00 spent on card XX4218 at Example. Avl credit limit INR 45,000.00.",
        )
        .unwrap();
        assert_eq!(card.amount, "₹1,250.00");
        assert_eq!(card.balance, None);
        assert_eq!(card.account_ending.as_deref(), Some("4218"));

        let bare =
            transaction_preview("A/C X4218 debited by 450.0 via UPI. Avl Bal 1422.21.").unwrap();
        assert_eq!(bare.amount, "450.0");
        assert_eq!(bare.balance.as_deref(), Some("1422.21"));
        assert_eq!(
            account_ending("On Example Bank Card 4218"),
            Some("4218".into())
        );
        assert_eq!(
            account_ending("On Example Bank Card 1234567890124218"),
            None
        );

        for (body, kind, amount) in [
            (
                "INR1200 credited to A/C x4218.",
                TransactionKind::Credit,
                "₹1200",
            ),
            (
                "USD 23.40 refunded to your card ending in 4321.",
                TransactionKind::Refund,
                "USD 23.40",
            ),
            (
                "Payment of Rs. 450 received.",
                TransactionKind::Payment,
                "₹450",
            ),
            (
                "Payment of ₹450 was declined.",
                TransactionKind::Failed,
                "₹450",
            ),
            (
                "Amt Sent Rs:166.50\nFrom A/C *4218\nTo Example",
                TransactionKind::Debit,
                "₹166.50",
            ),
            (
                "Used Rs30.00\nOn Example Bank Card 4218",
                TransactionKind::Debit,
                "₹30.00",
            ),
            (
                "INR 500 debited. Avl Bal- INR 2,000.",
                TransactionKind::Debit,
                "₹500",
            ),
        ] {
            let receipt = transaction_preview(body).unwrap();
            assert_eq!(receipt.kind, kind, "{body}");
            assert_eq!(receipt.amount, amount, "{body}");
        }
    }

    #[test]
    fn leaves_advisories_and_unclear_amounts_as_plain_sms() {
        for body in [
            "Your Avl Bal: INR 10,500.50.",
            "Rs. 500 will be debited tomorrow.",
            "Your account has not been debited by Rs. 500.",
            "₹500 debited; ₹600 also debited.",
            "₹1,200 credited and debited.",
            "Avl Bal: INR 8,500.50. Your last transaction was credited.",
            "Your A/c XX4218 was debited. Avl balance for A/c XX4218 is INR 8,500.50.",
            "You spent Rs. 100.0000 on your card.",
        ] {
            assert!(transaction_preview(body).is_none(), "{body}");
        }
    }

    #[test]
    fn keeps_otp_promotions_and_regular_messages_out_of_transaction_previews() {
        let otp = arrival_notice("AX-BANK-T".into(), "OTP: 012345. ₹450 debited.".into());
        assert_eq!(otp.otp.as_deref(), Some("012345"));
        assert!(otp.transaction.is_none());
        let promo = arrival_notice("AX-BANK-P".into(), "₹450 credited.".into());
        assert!(promo.transaction.is_none());
        let personal = arrival_notice("+15550101011".into(), "You spent ₹450 yesterday.".into());
        assert!(personal.transaction.is_none());
    }
}
