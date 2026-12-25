use crate::classification::registered_header;
use regex::{Captures, Regex};
use std::sync::LazyLock;

#[derive(uniffi::Record, Debug, PartialEq, Eq)]
pub struct CallPreview {
    pub caller: String,
    pub event: CallEvent,
    pub direct: bool,
}

#[derive(uniffi::Enum, Debug, PartialEq, Eq)]
pub enum CallEvent {
    Available,
    Missed {
        year: Option<i32>,
        month: i32,
        day: i32,
        hour: i32,
        minute: i32,
    },
}

// Networks put the caller in the body, or send the alert from the caller's own
// number ("from me"). Match a complete alert, including the call's own time.
const PHONE: &str = r"\+?[0-9][0-9\x20-]{6,25}[0-9]";
const CLOCK: &str =
    r"(?P<hour>[0-9]{1,2})[:.](?P<minute>[0-5][0-9])(?::[0-5][0-9])?(?:\s*(?P<period>am|pm))?";
const DATE: &str = r"(?P<day>[0-9]{1,2})(?:st|nd|rd|th)?[-/ ](?P<month>[a-z]{3,9}|[0-9]{1,2})(?:[-/ ](?P<year>[0-9]{4}))?";
const ISO_DATE: &str = r"(?P<year>[0-9]{4})-(?P<month>[0-9]{2})-(?P<day>[0-9]{2})";

static AVAILABLE: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(&format!(
        r"(?i)\A(?:dear\s+customer,\s*)?(?P<caller>{PHONE})\s+is\s+now\s+available\s+to\s+take\s+calls\.?\z"
    )).unwrap()
});

static MISSED: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(&format!(
        r"(?ixs)\A(?:dear\s+customer,\s*)?(?:missed\s+call\s+alert:\s*)?
        (?:you\s+(?:have\s+)?(?:a\s+|[1-9][0-9]{{0,3}}\s+)?missed\s+calls?
          |you\s+missed\s+(?:a|[1-9][0-9]{{0,3}})\s+calls?
          |missed\s+calls?)\s+from\s+(?P<caller>me|{PHONE})\s*\.?\s+
        (?:(?:the\s+)?last\s+(?:missed\s+)?call\s+(?:was\s+)?|called\s+)?
        (?P<when>.+?)\s*\.?
        (?:\s*thank\s*you,\s+team\s+jio\.?|\s*it\s+may\s+be\s+important\s+to\s+call\s+back\.|\s*no\s+message\s+was\s+left\.)?\z"
    )).unwrap()
});

static TIMESTAMPS: LazyLock<[Regex; 3]> = LazyLock::new(|| {
    [
        format!(r"at\s+{CLOCK}\s+on\s+{DATE}"),
        format!(r"on\s+{DATE}\s+at\s+{CLOCK}"),
        format!(r"(?:latest\s+by|at|on)\s+{ISO_DATE}\s+(?:at\s+)?{CLOCK}"),
    ]
    .map(|pattern| Regex::new(&format!(r"(?i)\A{pattern}\z")).unwrap())
});

pub(super) fn call_preview(address: &str, body: &str) -> Option<CallPreview> {
    let sender = registered_header(address).map_or(address.trim(), |(id, _)| id);
    let body = body.trim();
    let (raw, event) = if let Some(alert) = AVAILABLE.captures(body) {
        (alert.name("caller")?.as_str(), CallEvent::Available)
    } else {
        let alert = MISSED.captures(body)?;
        (alert.name("caller")?.as_str(), missed_at(&alert["when"])?)
    };
    let local_format = ["MissedCall", "Missed Call", "MCA"]
        .iter()
        .any(|id| sender.eq_ignore_ascii_case(id));
    let carrier = [
        "JIO", "JIOINF", "JIOSVC", "MYJIO", "MCALRT", "BSNL", "BSNLIN", "MTNL", "AIRTEL", "AIRMIS",
        "AIRALT", "AIRINF", "AIRSVC", "VICARE", "VFCARE", "CALMGR",
    ]
    .iter()
    .any(|id| sender.eq_ignore_ascii_case(id));
    // International MCA services can send a national number without a country code.
    let caller = if raw.eq_ignore_ascii_case("me") {
        phone_number(sender)?
    } else if local_format
        && (8..=11).contains(&raw.len())
        && raw.bytes().all(|digit| digit.is_ascii_digit())
        && !raw.starts_with("00")
    {
        raw.to_owned()
    } else {
        phone_number(raw)?
    };
    // A forwarded alert can describe a call without authorizing a callback.
    let direct = carrier || local_format || phone_number(sender).as_deref() == Some(&caller);
    Some(CallPreview {
        caller,
        event,
        direct,
    })
}

fn missed_at(when: &str) -> Option<CallEvent> {
    let parts = TIMESTAMPS
        .iter()
        .find_map(|pattern| pattern.captures(when))?;
    let year = number(&parts, "year");
    let month = match number(&parts, "month") {
        Some(month) if year.is_some() => month,
        _ => named_month(&parts["month"])?,
    };
    let day = number(&parts, "day")?;
    let hour = number(&parts, "hour")?;
    let hour = match parts.name("period") {
        Some(period) if (1..=12).contains(&hour) => {
            hour % 12 + 12 * i32::from(period.as_str().eq_ignore_ascii_case("pm"))
        }
        None if hour < 24 => hour,
        _ => return None,
    };
    let minute = number(&parts, "minute")?;
    // A yearless date may be February 29. Android resolves the year at receipt.
    valid_date(year.unwrap_or(2000), month, day).then_some(CallEvent::Missed {
        year,
        month,
        day,
        hour,
        minute,
    })
}

fn number(parts: &Captures<'_>, name: &str) -> Option<i32> {
    parts.name(name)?.as_str().parse().ok()
}

fn phone_number(raw: &str) -> Option<String> {
    let compact: String = raw
        .trim()
        .chars()
        .filter(|c| !matches!(c, ' ' | '-'))
        .collect();
    let digits = compact.strip_prefix('+').unwrap_or(&compact);
    if !digits.bytes().all(|c| c.is_ascii_digit()) {
        return None;
    }
    let international = if compact.starts_with('+') {
        ((8..=15).contains(&digits.len()) && !digits.starts_with('0')).then_some(compact)?
    } else {
        match digits.len() {
            10 => format!("+91{digits}"),
            11 if digits.starts_with('0') => format!("+91{}", &digits[1..]),
            12 if digits.starts_with("91") => format!("+{digits}"),
            _ => return None,
        }
    };
    if let Some(local) = international.strip_prefix("+91")
        && (local.len() != 10 || local.starts_with('0'))
    {
        return None;
    }
    Some(international)
}

fn named_month(raw: &str) -> Option<i32> {
    Some(match raw.to_ascii_lowercase().as_str() {
        "jan" | "january" => 1,
        "feb" | "february" => 2,
        "mar" | "march" => 3,
        "apr" | "april" => 4,
        "may" => 5,
        "jun" | "june" => 6,
        "jul" | "july" => 7,
        "aug" | "august" => 8,
        "sep" | "sept" | "september" => 9,
        "oct" | "october" => 10,
        "nov" | "november" => 11,
        "dec" | "december" => 12,
        _ => return None,
    })
}

fn valid_date(year: i32, month: i32, day: i32) -> bool {
    let leap_year = year % 4 == 0 && (year % 100 != 0 || year % 400 == 0);
    let days = match month {
        2 => 28 + i32::from(leap_year),
        4 | 6 | 9 | 11 => 30,
        1 | 3 | 5 | 7 | 8 | 10 | 12 => 31,
        _ => return false,
    };
    year > 0 && (1..=days).contains(&day)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::classification::{Category, arrival_notice};

    #[test]
    fn only_direct_availability_alerts_allow_callbacks() {
        let body = "Dear Customer, +919000000123 is now available to take calls.";
        for sender in ["919000000123", "JD-JIOINF-S"] {
            let call = arrival_notice(sender.into(), body.into()).call.unwrap();
            assert_eq!(call.caller, "+919000000123");
            assert_eq!(call.event, CallEvent::Available);
            assert!(call.direct);
        }
        for sender in ["+919000000456", "AB-FKSHOP-S"] {
            let call = arrival_notice(sender.into(), body.into()).call.unwrap();
            assert_eq!(call.caller, "+919000000123");
            assert!(!call.direct);
        }
        assert!(
            arrival_notice("JD-JIOINF-P".into(), body.into())
                .call
                .is_none()
        );
        assert!(call_preview("JD-JIOINF-S", &format!("{body} Call 9000000456.")).is_none());
    }

    #[test]
    fn jio_and_bsnl_keep_the_date_and_time_stated_in_the_sms() {
        let examples = [
            (
                "9000000123",
                "Dear Customer, You have a missed call from +919000000123 . The last missed call was at 11:18 PM on 14-Oct-2025. Thankyou, Team Jio.",
                (2025, 10, 14, 23, 18),
            ),
            (
                "JD-JIOINF-S",
                "Dear Customer, you have 2 missed calls from +91 90000 00123 at 12:00 am on 29-February-2024. Thank you, Team Jio",
                (2024, 2, 29, 0, 0),
            ),
            (
                "BT-MCALRT-S",
                "You have 1 missed call from +919000000123 latest by 2026-06-30 20:25:53.",
                (2026, 6, 30, 20, 25),
            ),
        ];
        for (address, body, date) in examples {
            let notice = arrival_notice(address.into(), body.into());
            let preview = notice.call.unwrap();
            assert_eq!(preview.caller, "+919000000123");
            let (year, month, day, hour, minute) = date;
            assert_eq!(
                preview.event,
                CallEvent::Missed {
                    year: Some(year),
                    month,
                    day,
                    hour,
                    minute
                }
            );
        }
    }

    #[test]
    fn vodafone_uses_the_sending_number_for_yearless_first_person_alerts() {
        let body = "You missed a call from me at 11.43 am on 13th March";
        let notice = arrival_notice("+919000000123".into(), body.into());
        assert_eq!(
            notice.call,
            Some(CallPreview {
                caller: "+919000000123".into(),
                direct: true,
                event: CallEvent::Missed {
                    year: None,
                    month: 3,
                    day: 13,
                    hour: 11,
                    minute: 43
                },
            })
        );
        assert!(call_preview("VM-ViCARE-S", body).is_none());
        assert!(call_preview("121", body).is_none());
    }

    #[test]
    fn shared_carrier_formats_keep_one_caller_and_an_explicit_time() {
        for (address, body, caller) in [
            (
                "AD-AIRMIS-S",
                "Missed call alert: You missed a call from 9000000123 on 19/02/2022 at 10:52AM.",
                "+919000000123",
            ),
            (
                "VM-ViCARE-S",
                "You have 2 missed calls from 9000000123. Last call at 10:52 on 19 Feb 2022.",
                "+919000000123",
            ),
            (
                "MT-MTNL",
                "Missed call from 09000000123 on 19-02-2022 at 10:52",
                "+919000000123",
            ),
            (
                "MissedCall",
                "You have missed call from 9840000123 at 2022-02-19 10:52:01",
                "9840000123",
            ),
            (
                "MCA",
                "You have Missed Calls from +97517000123 Called At 10:52 On 19/02/2022.It May be important to call back.",
                "+97517000123",
            ),
            (
                "+61400000000",
                "You missed a call from +61400000000 on 19/02/2022 at 10:52AM. No message was left.",
                "+61400000000",
            ),
        ] {
            let notice = arrival_notice(address.into(), body.into());
            assert_eq!(
                notice.call,
                Some(CallPreview {
                    caller: caller.into(),
                    direct: true,
                    event: CallEvent::Missed {
                        year: Some(2022),
                        month: 2,
                        day: 19,
                        hour: 10,
                        minute: 52
                    },
                }),
                "{address}"
            );
        }
    }

    #[test]
    fn forwarded_calls_still_require_a_complete_notice_and_one_caller() {
        let jio = "Dear Customer, You have a missed call from +919000000123 at 01:00 pm on 20-April-2021. Thank you, Team Jio";
        assert!(!call_preview("+919000000456", jio).unwrap().direct);
        assert!(!call_preview("AB-FKSHOP-S", jio).unwrap().direct);
        for body in [
            "You have missed calls. Check the Airtel app to see who called you.",
            "You missed a call from 9000000123 on 19/02/2022 at 10:52AM. Pay to call back.",
            "You missed a call from 9000000123 on 19/02 at 10:52AM.",
            "You missed a call from 9000000123 on 19/02/2022 at 10:52AM. Call 9000000456.",
            "Your missed call alert service for 9000000123 was activated on 19/02/2022 at 10:52AM.",
        ] {
            assert!(call_preview("AD-AIRMIS-S", body).is_none(), "{body}");
        }
        for body in [
            jio.replace("on 20-April-2021", "today"),
            jio.replace("20-April-2021", "31-April-2021"),
            jio.replace("20-April-2021", "29-February-2025"),
            jio.replace("01:00 pm", "00:00 pm"),
            jio.replace("01:00 pm", "24:00"),
            jio.replace("+919000000123", "+910000000000"),
            jio.replace("+919000000123", "+919000000123 and +919000000456"),
            "Your missed call alert service is enabled. Call +919000000123 to change settings."
                .into(),
        ] {
            assert!(call_preview("JD-JIOINF-S", &body).is_none(), "{body}");
        }
        let promoted = arrival_notice("JD-JIOINF-P".into(), jio.into());
        assert_eq!(promoted.category, Category::Promotions);
        assert!(promoted.call.is_none());
    }
}
