use crate::transaction::{AMOUNT_DIGITS, MONEY, format_amount};
use regex::Regex;
use std::sync::LazyLock;

#[derive(uniffi::Enum, Debug, PartialEq, Eq)]
pub enum TicketKind {
    Booked,
    Waitlisted,
    WaitlistRefund,
    Rac,
    ChartPrepared,
    StatusUpdate,
    Cancelled,
    PartlyCancelled,
    TrainCancelled,
}

#[derive(uniffi::Record, Debug, PartialEq, Eq)]
pub struct TicketPreview {
    pub kind: TicketKind,
    pub pnr: String,
    pub train: Option<String>,
    pub route: Option<String>,
    pub date: Option<String>,
    pub departure: Option<String>,
    pub boarding: Option<String>,
    pub passengers: Vec<String>,
    pub refund: Option<String>,
    pub no_refund: bool,
}

const PNR_LABEL: &str = r"\bpnr(?:\s+(?:no\.?|number))?\s*[:\#.,=-]?\s*";
const CONFIRMED_CANCELLATION: &str = r"\s+(?:(?:has\s+been|have\s+been|is|are|was|were|successfully|automatically|partially|fully)\s+)*cancell?ed\b";
static PNR: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(&format!(r"(?i){PNR_LABEL}([0-9]{{10}})\b")).unwrap());
static TRAIN: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"(?i)\b(?:trn|train)(?:\s+(?:no\.?|number))?\s*[:=-]?\s*([0-9]{5})\b").unwrap()
});
static DATE: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"(?i)\b(?:dt|doj|(?:date\s+of\s+)?journey(?:\s+date)?|boarding\s+date)\s*[:=-]?\s*([0-9]{1,2}[-/](?:[0-9]{1,2}|[A-Z]{3})[-/](?:[0-9]{4}|[0-9]{2}))\b").unwrap()
});
static DEPARTURE: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"(?i)\b(?:dep(?:arture)?\.?\s*(?:time)?|time|dp)\s*[:=-]?\s*((?:[01]?[0-9]|2[0-3]):[0-5][0-9])\b").unwrap()
});
static ROUTE: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(
        r"(?x)(?:\b(?i:frm|from)\s*:?\s*|(?:^|[,;\n])\s*(?:(?:[123]A|SL|2S|CC|EC|FC)[,\s]+)?)
        ([A-Z]{2,5})\s*(?:(?i:\bto\b)|[-–→])\s*([A-Z]{2,5})\b",
    )
    .unwrap()
});
static BOARDING: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"\b(?i:boarding\s+(?:allowed\s+from|at))\s*:?\s*([A-Z]{2,5})\b").unwrap()
});
static PASSENGER: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(
        r"(?ix)
        (?:\bp[0-9]+\s*[-:]\s*(?:cnf[/,\s]+)?|\bcnf[/,\s]+|[,;\n]\s*)
            ([a-z]{1,2}[0-9]{1,2})[/,\s]+([0-9]{1,3})\b
        | \bp[0-9]+\s*[-:]\s*(cnf|rac|[a-z]{0,2}wl)\b(?:[/,\s]+([0-9]{1,3})\b)?",
    )
    .unwrap()
});
static BOOKING: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"(?i)\b(?:(?:booking|ticket)\s+(?:is\s+|has\s+been\s+)?(?:confirmed|booked)|successfully\s+booked)\b").unwrap()
});
static CHART: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(r"(?i)\bchart\s+(?:(?:has\s+been|is)\s+)?prepared\b").unwrap());
static WAITLIST_REFUND: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"(?i)\bautomatic\s+refund\s+(?:has\s+been\s+)?processed\b").unwrap()
});
static WAITLISTED: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"(?i)\b(?:wait[- ]?listed|(?:[a-z]{0,2}wl)(?:\s*[/, ]\s*[0-9]+)?|tickets?\s+(?:(?:is|are)\s+)?not\s+confirmed)\b").unwrap()
});
static RAC: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(?i)\brac\b").unwrap());
static CONFIRMED: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(?i)\bcnf\b").unwrap());
static SERVICE_UPDATE: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"(?i)\b(?:late\s+by|rescheduled|diverted|will\s+not\s+pass|boarding\s+point\s+changed|food|meal|order)\b").unwrap()
});
static CANCELLED: LazyLock<Regex> = LazyLock::new(|| {
    let labeled_pnr = format!(r"{PNR_LABEL}[0-9]{{10}}");
    Regex::new(&format!(
        r"(?i)(?:\b(?:e[- ]?)?(?:tickets?|tkt)(?:\s+(?:with|against|for)\s+{labeled_pnr})?|{labeled_pnr}){CONFIRMED_CANCELLATION}"
    )).unwrap()
});
static PARTIAL: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(r"(?i)\bpartial(?:ly\s+cancell?ed|\s+cancellation)\b").unwrap());
static TRAIN_CANCELLED: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(&format!(
        r"(?i)\b(?:trn|train)(?:\s+(?:no\.?|number))?\s*[:=-]?\s*[0-9]{{5}}{CONFIRMED_CANCELLATION}",
    )).unwrap()
});
static REFUND_LABEL: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"(?i)\brefund(?:able)?(?:\s+(?:amount|amt))?\s*(?:is\s+|of\s+)?[:=-]?\s*$").unwrap()
});
static REFUND_FOLLOWS: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"(?i)^\s+(?:(?:will|shall)\s+be\s+refunded|(?:has\s+been|was)\s+refunded)\b")
        .unwrap()
});
static BARE_REFUND: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(&format!(
        r"(?i)\b(refund(?:able)?(?:\s+(?:amount|amt))?|amt|amount)\s*(?:is\s+|of\s+)?[:=]?\s*({AMOUNT_DIGITS})",
    )).unwrap()
});
static NO_REFUND: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"(?i)\b(?:no\s+(?:amount\s+(?:will|shall)\s+be\s+refunded|refund\b)|refund\s+not\s+applicable)\b").unwrap()
});

fn unique<'a>(pattern: &Regex, body: &'a str) -> Option<&'a str> {
    let mut values = pattern
        .captures_iter(body)
        .filter_map(|matches| matches.get(1).map(|first| first.as_str()));
    let first = values.next()?;
    values
        .all(|next| next.eq_ignore_ascii_case(first))
        .then_some(first)
}

pub(super) fn ticket_preview(body: &str) -> Option<TicketPreview> {
    let pnr = unique(&PNR, body)?;
    let train = unique(&TRAIN, body);
    let date = unique(&DATE, body);
    let route = ROUTE.captures(body).map(|r| r.extract::<2>().1);
    let mut passengers = Vec::new();
    let (mut confirmed, mut waitlisted, mut rac) = (false, false, false);
    for p in PASSENGER.captures_iter(body) {
        if let Some(coach) = p.get(1) {
            confirmed = true;
            passengers.push(format!("{}/{}", coach.as_str().to_ascii_uppercase(), &p[2]));
            continue;
        }
        let status = p[3].to_ascii_uppercase();
        match status.as_str() {
            "CNF" => confirmed = true,
            "RAC" => rac = true,
            _ => waitlisted = true,
        }
        passengers.push(match p.get(4) {
            Some(position) => format!("{status} {}", position.as_str()),
            None => status,
        });
    }
    let chart = CHART.is_match(body);
    let kind = if CANCELLED.is_match(body) {
        if PARTIAL.is_match(body) {
            TicketKind::PartlyCancelled
        } else {
            TicketKind::Cancelled
        }
    } else if TRAIN_CANCELLED.is_match(body) {
        TicketKind::TrainCancelled
    } else if SERVICE_UPDATE.is_match(body) {
        return None;
    } else if train.is_some()
        && (chart
            || BOOKING.is_match(body)
            || date.is_some() && (route.is_some() || !passengers.is_empty()))
    {
        // A station code (for example WL) can also be a passenger status.
        if passengers.is_empty() {
            confirmed = CONFIRMED.is_match(body);
            waitlisted = WAITLISTED.is_match(body);
            rac = RAC.is_match(body);
        }
        if waitlisted && !confirmed && !rac {
            if chart && WAITLIST_REFUND.is_match(body) {
                TicketKind::WaitlistRefund
            } else {
                TicketKind::Waitlisted
            }
        } else if rac && !confirmed && !waitlisted {
            TicketKind::Rac
        } else if chart {
            TicketKind::ChartPrepared
        } else if waitlisted || rac {
            TicketKind::StatusUpdate
        } else {
            TicketKind::Booked
        }
    } else {
        return None;
    };
    let has_refund = matches!(
        kind,
        TicketKind::Cancelled
            | TicketKind::PartlyCancelled
            | TicketKind::TrainCancelled
            | TicketKind::Waitlisted
    );
    let no_refund = has_refund && NO_REFUND.is_match(body);
    let refund = if has_refund && !no_refund {
        refund_amount(body)
    } else {
        None
    };
    let boarding =
        unique(&BOARDING, body).filter(|station| route.is_none_or(|[from, _]| *station != from));
    Some(TicketPreview {
        kind,
        pnr: pnr.to_owned(),
        train: train.map(str::to_owned),
        route: route.map(|[from, to]| format!("{from} → {to}")),
        date: date.map(str::to_owned),
        departure: unique(&DEPARTURE, body).map(str::to_owned),
        boarding: boarding.map(str::to_owned),
        passengers,
        refund,
        no_refund,
    })
}

fn refund_amount(body: &str) -> Option<String> {
    let currency_values = MONEY.captures_iter(body).filter_map(|capture| {
        let token = capture.get(0)?;
        let suffix = &body[token.end()..];
        if !REFUND_LABEL.is_match(&body[..token.start()]) && !REFUND_FOLLOWS.is_match(suffix) {
            return None;
        }
        format_amount(Some(&capture[1]), &capture[2], suffix)
    });
    let bare_values = BARE_REFUND.captures_iter(body).filter_map(|capture| {
        let digits = capture.get(2)?;
        let suffix = &body[digits.end()..];
        if !capture[1].to_ascii_lowercase().starts_with("refund")
            && !REFUND_FOLLOWS.is_match(suffix)
        {
            return None;
        }
        format_amount(None, digits.as_str(), suffix)
    });
    let mut values = currency_values.chain(bare_values);
    let first = values.next()?;
    values.all(|other| other == first).then_some(first)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::classification::arrival_notice;

    #[test]
    fn booking_and_chart_messages_extract_the_ticket_fields() {
        let body = "PNR-0123456789\nTrn:12345\nDt:28-12-26 Dep.Time-07:05 Hrs.\nFrm ABC to XYZ\nCls:3A\nP1-B2,21\nP2-B2,24\nBoarding allowed from DEF only";
        let ticket = ticket_preview(body).unwrap();
        assert_eq!(ticket.kind, TicketKind::Booked);
        assert_eq!(ticket.pnr, "0123456789");
        assert_eq!(ticket.train.as_deref(), Some("12345"));
        assert_eq!(ticket.route.as_deref(), Some("ABC → XYZ"));
        assert_eq!(ticket.date.as_deref(), Some("28-12-26"));
        assert_eq!(ticket.departure.as_deref(), Some("07:05"));
        assert_eq!(ticket.boarding.as_deref(), Some("DEF"));
        assert_eq!(ticket.passengers, ["B2/21", "B2/24"]);

        let chart = ticket_preview(&format!("{body}\nChart Prepared")).unwrap();
        assert_eq!(chart.kind, TicketKind::ChartPrepared);
        let older = arrival_notice(
            "IRCTCI".into(),
            "PNR:0123456789,TRAIN:12345,DOJ:28-12-2026,3A,ABC-XYZ,TIME:07:05,CNF B2 21".into(),
        )
        .ticket
        .unwrap();
        assert_eq!(older.route.as_deref(), Some("ABC → XYZ"));
        assert_eq!(older.passengers, ["B2/21"]);
    }

    #[test]
    fn forwarded_tickets_need_a_specific_update_for_one_pnr() {
        let body = "TextMan test. PNR-0000000000 Trn:00000 Dt:28-12-26 Dep.Time-07:05 Hrs. Frm ABC to XYZ Cls:3A P1-B2,21 Boarding allowed from ABC only. Chart Prepared";
        let original = arrival_notice("JD-IRSMSA-S".into(), body.into())
            .ticket
            .unwrap();
        assert_eq!(original.kind, TicketKind::ChartPrepared);
        for sender in ["+15550101011", "AX-OTHER-S", "12345"] {
            let forwarded = arrival_notice(sender.into(), body.into());
            assert_eq!(forwarded.ticket.as_ref(), Some(&original));
        }
        for other in [
            "Can you check PNR 0123456789 for train 12345?",
            "Chart prepared for Train 12345",
            "PNR 0123456789 Trn:12345 Chart not prepared yet",
        ] {
            assert!(ticket_preview(other).is_none(), "{other}");
        }
    }

    #[test]
    fn chart_preserves_mixed_seats_and_statuses_in_passenger_order() {
        let body = "PNR-0123456789 Trn:12345 Dt:28-12-26 Frm WL to XYZ Cls:3A ";
        let chart = ticket_preview(&format!(
            "{body}P1-CNF/B2/21 P2-B3,18 P3-RAC,4 P4-GNWL/2 Chart is prepared."
        ))
        .unwrap();
        assert_eq!(chart.kind, TicketKind::ChartPrepared);
        assert_eq!(chart.passengers, ["B2/21", "B3/18", "RAC 4", "GNWL 2"]);
        let rac = ticket_preview(&format!("{body}P1-RAC,4 Chart Prepared")).unwrap();
        assert_eq!(rac.kind, TicketKind::Rac);
        let refund = ticket_preview(&format!(
            "{body}P1-WL,2 Chart Prepared\nYour Tickets are not confirmed, automatic refund processed."
        )).unwrap();
        assert_eq!(refund.kind, TicketKind::WaitlistRefund);
        assert_eq!(refund.refund, None);
    }

    #[test]
    fn cancellations_keep_refunds_separate_from_fares_and_fees() {
        let cancelled = ticket_preview(
            "PNR 0123456789 ticket cancelled. Rs 1,250.50 will be refunded within 3-7 days.",
        )
        .unwrap();
        assert_eq!(cancelled.kind, TicketKind::Cancelled);
        assert_eq!(cancelled.refund.as_deref(), Some("₹1,250.50"));
        let bare = ticket_preview(
            "PNR 0123456789 ticket cancelled. Amt 1,250.50 will be refunded within 3-7 days.",
        )
        .unwrap();
        assert_eq!(bare.refund.as_deref(), Some("1,250.50"));

        let partly = ticket_preview("Your ticket with PNR no. 0123456789 has been partially cancelled. Fee Rs 100. Refund amount: INR 450.").unwrap();
        assert_eq!(partly.kind, TicketKind::PartlyCancelled);
        assert_eq!(partly.refund.as_deref(), Some("₹450"));

        let no_refund = ticket_preview(
            "Your ticket has been cancelled. PNR:0123456789. No amount will be refunded.",
        )
        .unwrap();
        assert!(no_refund.no_refund);
        let train_cancelled = ticket_preview(
            "PNR:0123456789 Trn:12345 has been cancelled due to operational reasons.",
        )
        .unwrap();
        assert_eq!(train_cancelled.kind, TicketKind::TrainCancelled);
    }

    #[test]
    fn waitlist_and_service_texts_do_not_claim_a_confirmed_booking() {
        let body = "PNR-0123456789,Trn:12345,Dt:28-12-26,Frm ABC to XYZ,Cls:3A,";
        let waitlisted = ticket_preview(&format!(
            "{body}P1-WL,2 P2-WL,3. Chart Prepared. Your ticket not confirmed."
        ))
        .unwrap();
        assert_eq!(waitlisted.kind, TicketKind::Waitlisted);
        let rac = ticket_preview(&format!("{body}P1-RAC,4")).unwrap();
        assert_eq!(rac.kind, TicketKind::Rac);
        let mixed = ticket_preview(&format!("{body}P1-CNF P2-WL,2 P3-WL,3")).unwrap();
        assert_eq!(mixed.kind, TicketKind::StatusUpdate);
        assert_eq!(mixed.passengers, ["CNF", "WL 2", "WL 3"]);
        for other in [
            "PNR:0123456789 Trn:12345 is running late by 01:10 hrs at present.",
            "PNR:0123456789 Trn:12345 will not pass through the original boarding station.",
            "PNR:0123456789: Order food on your train.",
            "PNR:0123456789: Your ticket can be cancelled by calling support.",
            "PNR:0123456789: Your ticket was not cancelled.",
            "PNR:0123456789 PNR:9876543210 ticket cancelled.",
        ] {
            assert!(ticket_preview(other).is_none(), "{other}");
        }

        let receipt = arrival_notice(
            "AX-IRCTCI-S".into(),
            "OTP: 012345. PNR 0123456789 ticket cancelled.".into(),
        );
        assert_eq!(receipt.otp.as_deref(), Some("012345"));
        assert!(receipt.ticket.is_none());
        assert!(
            arrival_notice("AX-IRCTCI-P".into(), body.into())
                .ticket
                .is_none()
        );
    }
}
