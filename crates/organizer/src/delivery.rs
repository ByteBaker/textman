use regex::Regex;
use std::sync::LazyLock;

#[derive(uniffi::Record, Debug, PartialEq, Eq)]
pub struct DeliveryPreview {
    pub out_for_delivery: bool,
    pub merchant: Option<String>,
    pub courier: Option<String>,
    pub item: Option<String>,
    pub phone: Option<String>,
}

static OUT_FOR_DELIVERY: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"(?i)\b(?:out\s+(?:for\s+delivery|to\s+deliver)|(?:arriving|arrives|will\s+be\s+delivered)\s+today|on\s+(?:the|its)\s+way\s+to\s+deliver|on\s+(?:(?:the|a|fedex)\s+)?vehicle\s+for\s+delivery)\b").unwrap()
});
static INACTIVE: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"(?ix)\b(?:
        (?:not\s+(?:yet\s+)?|no\s+longer\s+|was\s+|(?:will|may|should)\s+be\s+)out\s+for\s+delivery
        |out\s+for\s+delivery\s+(?:tomorrow|soon|next\s+week)
        |(?:when|once)\s+(?:your|the)\s+(?:order|package|parcel|shipment)\s+(?:is|goes)\s+out\s+for\s+delivery
        |(?:delivery|shipment|order|parcel|package)\s+(?:(?:was|is|has\s+been)\s+)?(?:failed|cancelled|canceled|rescheduled|delivered)
        |(?:could\s+not|unable\s+to)\s+(?:be\s+)?deliver(?:ed)?
        |(?:return|exchange)\s+pickup
    )\b").unwrap()
});
static ADDRESSED_SHIPMENT: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"(?i)\b(?:your\s+(?:order|package|parcel|shipment|consignment|item|article)|(?:item|article|shipment|awb|waybill)\s*:)")
        .unwrap()
});
static DELIVERY_AUTH: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"(?ix)\b(?:
        delivery\s+(?:authentication\s+)?(?:otp|code|pin|passcode)
        |(?:otp|code|passcode|password)\b[^.!?\n]{0,46}\b(?:receive|accept)\s+(?:(?:the|this|your)\s+)?(?:order|package|parcel|shipment|delivery)
        |(?:otp|code|passcode|password)\b[^.!?\n]{0,46}\b(?:for\s+delivery|with\s+(?:(?:the|your)\s+)?delivery\s+(?:agent|partner|executive|associate|driver|person))
    )\b").unwrap()
});
static OTHER_AUTH: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"(?ix)\b(?:log[-\s]?in|sign[-\s]?in|reset\s+(?:your\s+)?password|password\s+reset|(?:authori[sz]e|approve|otp\s+for)\s+(?:a\s+|the\s+|your\s+)?(?:payment|transaction))\b").unwrap()
});
static MERCHANT: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(
        r"(?i)\b(amazon(?:\.in|\.com)?|flipkart(?:\.com)?|myntra|meesho|ajio|nykaa|tata\s+cliq)\b",
    )
    .unwrap()
});
static COURIER: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"(?i)\b(india\s*post|blue\s*dart|fedex|delhivery|ekart|dtdc|xpress\s*bees|shiprocket|ecom\s*express|shadowfax|dhl|aramex)\b").unwrap()
});
static SELLER: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"(?i)\b(?:order|parcel|shipment|package)\b[^.;!?\n]{0,48}?\bfrom\s+([\p{L}][\p{L}\p{N} &'’]{1,38}?)\s+(?:(?:is\s+)?out\s+for\s+delivery\b|[-–]\s)").unwrap()
});
static ITEM_FROM: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"(?i)^\s*([^;!?\n]{2,60}?)\s+from\s+([\p{L}][\p{L}\p{N} &'’]{1,38}?)\s*\(\s*(?:awb|tracking)\b").unwrap()
});
static ITEM_LABEL: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"(?i)\b(?:(?:(?:item|product)(?:\s+name)?|out\s+for\s+delivery(?:\s*\(replacement\))?|arriving\s+today)\s*:\s*|(?:order\s+for|(?:package|shipment)\s+containing)\s+)").unwrap()
});
static DASH_ITEM: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"(?i)\border\s+from\s+[^;!?\n]{1,42}?\s+[-–]\s+([^;!?\n]{1,72}?)\s+[-–]\s+(?:is\s+)?out\s+for\s+delivery\b").unwrap()
});
static ITEM_END: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"(?ix)
        [;\n]|[.!?]\s|\s+(?:
            with\s+(?:order|tracking|awb|waybill)\b|from\b|(?:is\s+)?out\s+for\s+delivery\b
            |will\s+be\s+delivered\b|arriving\s+today\b|(?:order|tracking|shipment|waybill)\s+(?:id|no\.?|number)\b|awb\b
            |(?:delivery\s+)?(?:otp|passcode|pin)\b|https?://
        )").unwrap()
});
static GENERIC_ITEM: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"(?i)^(?:(?:your|the|this)\s+)?(?:order|parcel|package|shipment|item|product|tracking|awb|waybill|delivery)\b")
        .unwrap()
});
static REFERENCE: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"(?i)(?:\b(?:[a-z]{1,8}[-_]?)?[0-9]{6,}[a-z0-9_-]*\b|^[#:]?[a-z]{1,8}[0-9][a-z0-9_-]{5,}$|https?://|@)").unwrap()
});
static COURIER_PHONE: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"(?ix)\b(?:delivery\s+(?:executive|partner|agent|associate|person|driver|rider)|wish\s*master|courier\s+driver|amazon\s+agent|out\s+for\s+delivery\s+by\s+(?:an?\s+)?agent)\b
        \s*(?:['’]s\s*)?(?:(?:name|phone|contact|mobile|number|no\.|is|at|on)\s*){0,3}
        [:=-]?\s*(?:\p{L}{2,24}\s+){0,4}\(?\s*(?:(?:call|phone|contact|at|on)\s*[:=-]?\s*)?
        (\+[1-9](?:[\x20\t-]?[0-9]){7,14}|(?:0\s*)?[6-9](?:[\x20\t-]?[0-9]){9})\b").unwrap()
});

pub(super) fn delivery_preview(body: &str, has_otp: bool) -> Option<DeliveryPreview> {
    let out_for_delivery = OUT_FOR_DELIVERY.is_match(body);
    let delivery_code = has_otp && DELIVERY_AUTH.is_match(body);
    if !(out_for_delivery || delivery_code)
        || INACTIVE.is_match(body)
        || has_otp && OTHER_AUTH.is_match(body)
    {
        return None;
    }
    let shipping_label = ITEM_FROM.captures(body);
    let merchant = shipping_label
        .as_ref()
        .and_then(|m| description(&m[2]))
        .or_else(|| SELLER.captures(body).and_then(|m| description(&m[1])))
        .or_else(|| known_brand(&MERCHANT, body));
    let courier = known_brand(&COURIER, body);
    let item = shipping_label
        .and_then(|m| description(&m[1]))
        .or_else(|| DASH_ITEM.captures(body).and_then(|m| description(&m[1])))
        .or_else(|| {
            ITEM_LABEL.find_iter(body).find_map(|label| {
                let candidate = ITEM_END.split(&body[label.end()..]).next()?;
                description(candidate)
            })
        });
    let phone = courier_phone(body);
    if merchant.is_none()
        && courier.is_none()
        && item.is_none()
        && phone.is_none()
        && !ADDRESSED_SHIPMENT.is_match(body)
        && !delivery_code
    {
        return None;
    }
    Some(DeliveryPreview {
        out_for_delivery,
        merchant,
        courier,
        item,
        phone,
    })
}

fn description(candidate: &str) -> Option<String> {
    let text = candidate
        .trim()
        .trim_matches(|c: char| matches!(c, ',' | ':' | '"' | '\'' | '-' | '–'))
        .trim();
    if text.chars().take(61).count() > 60
        || !text.chars().any(char::is_alphabetic)
        || GENERIC_ITEM.is_match(text)
        || REFERENCE.is_match(text)
    {
        return None;
    }
    Some(text.to_owned())
}

fn known_brand(pattern: &Regex, body: &str) -> Option<String> {
    let found = pattern.find(body)?.as_str().to_ascii_lowercase();
    let compact: String = found.chars().filter(|c| !c.is_whitespace()).collect();
    Some(
        match compact.as_str() {
            "amazon" | "amazon.in" | "amazon.com" => "Amazon",
            "flipkart" | "flipkart.com" => "Flipkart",
            "myntra" => "Myntra",
            "meesho" => "Meesho",
            "ajio" => "Ajio",
            "nykaa" => "Nykaa",
            "tatacliq" => "Tata CliQ",
            "indiapost" => "India Post",
            "bluedart" => "Blue Dart",
            "fedex" => "FedEx",
            "delhivery" => "Delhivery",
            "ekart" => "Ekart",
            "dtdc" => "DTDC",
            "xpressbees" => "Xpressbees",
            "shiprocket" => "Shiprocket",
            "ecomexpress" => "Ecom Express",
            "shadowfax" => "Shadowfax",
            "dhl" => "DHL",
            "aramex" => "Aramex",
            _ => return None,
        }
        .to_owned(),
    )
}

fn courier_phone(body: &str) -> Option<String> {
    let mut numbers = COURIER_PHONE.captures_iter(body).filter_map(|m| {
        let number = m.get(1)?;
        let tail = body[number.end()..].trim_start_matches([' ', '\t', '-']);
        if tail.starts_with(|c: char| c.is_ascii_digit()) {
            return None;
        }
        Some(
            number
                .as_str()
                .chars()
                .filter(|c| c.is_ascii_digit() || *c == '+')
                .collect::<String>(),
        )
    });
    let first = numbers.next()?;
    numbers.all(|other| other == first).then_some(first)
}

#[cfg(test)]
mod tests {
    use crate::{Category, classification::arrival_notice};

    #[test]
    fn delivery_formats_keep_names_items_and_courier_numbers() {
        let cases = [
            (
                "AX-INPOST-S",
                "Item: EA111222333IN is out for delivery. Delivery will be attempted by - Example Person (BEAT_01) - on 2026-12-23 - IndiaPost",
                (None, Some("India Post"), None, None),
            ),
            (
                "AX-FLPKRT-S",
                "Out for Delivery: Cotton bath mat with tracking ID FMPP1010203040 from flipkart.com, will be delivered today by an EKART Wish Master (call 07500001234, PIN 135).",
                (
                    Some("Flipkart"),
                    Some("Ekart"),
                    Some("Cotton bath mat"),
                    Some("07500001234"),
                ),
            ),
            (
                "AX-DLHVRY-S",
                "Your order from Cedar Shop - running gloves - is out for delivery today. Delivery executive: Mira (98765 43210). - Delhivery",
                (
                    Some("Cedar Shop"),
                    Some("Delhivery"),
                    Some("running gloves"),
                    Some("9876543210"),
                ),
            ),
            (
                "FEDEX",
                "Your FedEx package is on FedEx vehicle for delivery. For help call 9876543210.",
                (None, Some("FedEx"), None, None),
            ),
            (
                "AX-BLUDRT-S",
                "Blue Dart shipment AWB 9876543210 is out for delivery. COD Rs 825 will be collected.",
                (None, Some("Blue Dart"), None, None),
            ),
        ];
        for (sender, body, expected) in cases {
            let notice = arrival_notice(sender.into(), body.into());
            assert_eq!(notice.category, Category::Transactions, "{body}");
            assert!(notice.otp.is_none(), "{body}");
            assert!(notice.transaction.is_none(), "{body}");
            let preview = notice.delivery.expect(body);
            assert!(preview.out_for_delivery, "{body}");
            assert_eq!(
                (
                    preview.merchant.as_deref(),
                    preview.courier.as_deref(),
                    preview.item.as_deref(),
                    preview.phone.as_deref(),
                ),
                expected,
                "{body}"
            );
        }
    }

    #[test]
    fn delivery_otp_uses_handover_context_and_preserves_leading_zeroes() {
        let forwarded = arrival_notice("+15550100222".into(), "Delivery OTP: 004281.".into());
        assert_eq!(forwarded.otp.as_deref(), Some("004281"));
        assert!(!forwarded.delivery.unwrap().out_for_delivery);
        for (body, out_for_delivery, phone) in [
            (
                "Arriving Today: Your package from Cedar Shop is out for delivery by an Amazon agent (+918000000123 PIN: 135). Provide OTP 004281 at handover to receive your package.",
                true,
                Some("+918000000123"),
            ),
            (
                "Your one-time passcode to receive your package is 004281. - Amazon",
                false,
                None,
            ),
        ] {
            let notice = arrival_notice("AX-AMAZON-S".into(), body.into());
            let preview = notice.delivery.expect(body);
            assert_eq!(notice.otp.as_deref(), Some("004281"));
            assert_eq!(preview.out_for_delivery, out_for_delivery);
            assert_eq!(preview.phone.as_deref(), phone);
        }

        let login = arrival_notice(
            "AX-AMAZON-S".into(),
            "Amazon OTP: 004281 for login. Your parcel is out for delivery.".into(),
        );
        assert_eq!(login.otp.as_deref(), Some("004281"));
        assert!(login.delivery.is_none());

        let combined = arrival_notice(
            "AX-DLHVRY-S".into(),
            "Vitamin tablets from PharmEasy (AWB 9140000000001) is out for delivery by agent 07500001234. Share OTP 0417 for delivery - Delhivery".into(),
        );
        let preview = combined.delivery.unwrap();
        assert!(preview.out_for_delivery);
        assert_eq!(combined.otp.as_deref(), Some("0417"));
        assert_eq!(preview.merchant.as_deref(), Some("PharmEasy"));
        assert_eq!(preview.courier.as_deref(), Some("Delhivery"));
        assert_eq!(preview.item.as_deref(), Some("Vitamin tablets"));
        assert_eq!(preview.phone.as_deref(), Some("07500001234"));
    }

    #[test]
    fn other_shipment_states_and_personal_texts_keep_regular_alerts() {
        for (sender, body) in [
            (
                "AX-FLPKRT-S",
                "Your Flipkart order was out for delivery but delivery failed.",
            ),
            (
                "AX-FLPKRT-S",
                "Your Flipkart order will be out for delivery tomorrow.",
            ),
            (
                "AX-FLPKRT-S",
                "Your Flipkart order is out for delivery soon.",
            ),
            (
                "AX-AMAZON-S",
                "We will send an OTP once your package is out for delivery.",
            ),
            ("AX-FLPKRT-S", "Your Flipkart parcel has been delivered."),
            (
                "AX-FLPKRT-S",
                "Your Flipkart return pickup is out for delivery.",
            ),
            (
                "AX-FLPKRT-P",
                "Your Flipkart package is out for delivery. Shop more today!",
            ),
            ("+15550100222", "My order is out for delivery."),
        ] {
            assert!(
                arrival_notice(sender.into(), body.into())
                    .delivery
                    .is_none(),
                "{body}"
            );
        }
    }
}
