use super::{MONEY, TransactionKind, TransactionPreview, account_ending, format_amount};
use regex::Regex;
use std::sync::LazyLock;

static BILL: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(r"(?i)\b(?:bill|invoice|emi|credit\s+card)\b").unwrap());
static DUE_DATE: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(
        r"(?ix)\b(?:due\s+date|(?:due|payable)\s+(?:by|on)|pay\s+by)\b\s*[:=-]?\s*
        ((?:0?[1-9]|[12][0-9]|3[01])
            (?:[-/.](?:0?[1-9]|1[0-2])|[-/\s]+(?:jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|
            may|jun(?:e)?|jul(?:y)?|aug(?:ust)?|sep(?:t(?:ember)?)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?))
            (?:[-/.\s]+(?:[0-9]{4}|[0-9]{2}))?)\b",
    )
    .unwrap()
});
static TOTAL_DUE: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"(?ix)\b(?:(?:total|full)\s+(?:of|(?:(?:amount|amt|payment)\s+)?due)|(?:amount|amt|payment)\s+(?:due|payable)|tad)\b(?:\s*\(tad\))?\s*[:=-]?\s*$").unwrap()
});
static MINIMUM_DUE: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"(?ix)\b(?:(?:minimum|min\.?)\s+(?:of|(?:(?:amount|amt|payment)\s+)?due)|mad)\b(?:\s*\(mad\))?\s*[:=-]?\s*$").unwrap()
});
static BILL_AMOUNT: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(r"(?i)\b(?:bill|invoice|emi)(?:\s+amount)?\s+of\s*$").unwrap());
static AMOUNT_IS_DUE: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(r"(?i)^\s*(?:is\s+)?(?:due|payable)\s+(?:by|on)\b").unwrap());
static CREDIT_SUFFIX: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(r"(?i)^\s*(?:cr|credit)\b").unwrap());

pub(super) fn preview(body: &str) -> Option<TransactionPreview> {
    if !BILL.is_match(body) {
        return None;
    }
    let mut dates = DUE_DATE
        .captures_iter(body)
        .map(|date| date.extract::<1>().1[0]);
    let due_date = dates.next()?;
    if dates.any(|other| !other.eq_ignore_ascii_case(due_date)) {
        return None;
    }

    let mut total = None;
    let mut minimum = None;
    let mut bill_amount = None;
    let mut amounts = 0;
    for capture in MONEY.captures_iter(body) {
        let token = capture.get(0)?;
        let label = &body[..token.start()];
        let suffix = &body[token.end()..];
        let digits = &capture[2];
        amounts += 1;
        let field = if MINIMUM_DUE.is_match(label) {
            &mut minimum
        } else if TOTAL_DUE.is_match(label) {
            &mut total
        } else if BILL_AMOUNT.is_match(label) || AMOUNT_IS_DUE.is_match(suffix) {
            &mut bill_amount
        } else {
            continue;
        };
        if CREDIT_SUFFIX.is_match(suffix) {
            return None;
        }
        let money = format_amount(Some(&capture[1]), digits, suffix)?;
        if field.replace(money).is_some() {
            return None;
        }
    }
    let amount = if amounts == 1 {
        total.or(bill_amount)
    } else {
        total
    }?;
    if !amount.bytes().any(|digit| (b'1'..=b'9').contains(&digit)) {
        return None;
    }
    Some(TransactionPreview {
        kind: TransactionKind::BillDue,
        amount,
        balance: None,
        account_ending: account_ending(body),
        due_date: Some(due_date.to_owned()),
        minimum_due: minimum,
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::classification::arrival_notice;

    #[test]
    fn a_card_statement_uses_total_due_even_if_the_minimum_comes_first() {
        for body in [
            "Credit Card XX4812 Statement. Total of Rs 12,500.00 or minimum of Rs 580.00 is due by 28-DEC-26.",
            "Credit Card XX4812. Statement date 12-Dec. Minimum Amount Due: Rs 580.00. Total Amount Due: Rs 12,500.00. Payment Due Date: 28-DEC-26.",
        ] {
            let bill = arrival_notice("JK-ICICIT-S".into(), body.into())
                .transaction
                .unwrap();
            assert_eq!(bill.kind, TransactionKind::BillDue);
            assert_eq!(bill.amount, "₹12,500.00");
            assert_eq!(bill.minimum_due.as_deref(), Some("₹580.00"));
            assert_eq!(bill.due_date.as_deref(), Some("28-DEC-26"));
            assert_eq!(bill.account_ending.as_deref(), Some("4812"));
        }
    }

    #[test]
    fn a_single_utility_bill_amount_can_be_due_without_a_total_label() {
        let bill = preview("Your electricity bill of ₹1,250 is due on 20 Dec.").unwrap();
        assert_eq!(bill.amount, "₹1,250");
        assert_eq!(bill.due_date.as_deref(), Some("20 Dec"));
        assert_eq!(bill.minimum_due, None);
    }

    #[test]
    fn minimum_due_and_unrelated_amounts_do_not_become_the_bill_total() {
        for body in [
            "Credit card statement. Minimum amount due ₹500. Pay by 20 Jan.",
            "Credit card statement. Total due Rs 0.00. Due date 20 Jan.",
            "Credit card statement. Total amount due INR 1,500 CR. Due date 20 Jan.",
            "Card payment of ₹1,250 received. Your bill's due date was 20 Dec.",
            "Your bill amount is ₹500; another charge is ₹700. Due on 20 Dec.",
            "Your bill has total amount due ₹500. Due by 20 Dec. Corrected due by 25 Dec.",
            "Credit card statement. Total amount due ₹500. Statement date 20 Dec.",
        ] {
            assert!(preview(body).is_none(), "{body}");
        }
    }
}
