use crate::{Message, PhoneSms};
use quick_xml::{Reader, events::Event};
use std::{borrow::Cow, collections::HashMap};

const MAX_BYTES: usize = 8 * 1024 * 1024;
const INVALID: &str = "Invalid SMS backup";

#[derive(uniffi::Record)]
pub struct XmlSms {
    pub id: i64,
    pub address: String,
    pub body: String,
    pub received_at: i64,
    pub sent_at: i64,
    pub outgoing: bool,
    pub read: bool,
    pub locked: bool,
}

#[uniffi::export]
pub fn read_sms_backup_xml(bytes: Vec<u8>) -> Option<Vec<XmlSms>> {
    read_xml(&bytes).ok()
}

pub fn read_backup(bytes: &[u8]) -> Result<Vec<Message>, &'static str> {
    read_xml(bytes).map(|rows| {
        rows.into_iter()
            .map(|sms| {
                PhoneSms {
                    id: sms.id,
                    address: sms.address,
                    body: sms.body,
                    time: sms.received_at,
                    outgoing: sms.outgoing,
                    unread: !sms.read,
                }
                .into()
            })
            .collect()
    })
}

/// Read a UTF-8 SMS Backup & Restore file without following external references.
/// IDs count all top-level records, including those skipped during import.
fn read_xml(bytes: &[u8]) -> Result<Vec<XmlSms>, &'static str> {
    if bytes.len() > MAX_BYTES {
        return Err("Backup exceeds 8 MiB");
    }
    let mut reader = Reader::from_str(std::str::from_utf8(bytes).map_err(|_| INVALID)?);
    reader.config_mut().expand_empty_elements = true;
    reader.config_mut().check_comments = true;
    reader.config_mut().trim_text(true);

    let mut messages = Vec::new();
    let mut ordinal = 0;
    let mut depth = 0;
    let mut in_mms = false;
    let mut closed = false;
    loop {
        let first = reader.buffer_position() == 0;
        match reader.read_event().map_err(|_| INVALID)? {
            Event::Decl(decl) if first => {
                let encoding = decl.encoding().transpose().map_err(|_| INVALID)?;
                if decl.version().map_err(|_| INVALID)?.as_ref() != b"1.0"
                    || encoding.is_some_and(|name| !name.eq_ignore_ascii_case(b"UTF-8"))
                {
                    return Err(INVALID);
                }
            }
            // Some backups include a stylesheet hint. Never open it.
            Event::PI(pi) if depth == 0 && !closed && pi.target() == b"xml-stylesheet" => {}
            Event::Comment(_) => {}
            Event::Start(tag) => {
                depth += 1;
                match (depth, tag.name().as_ref()) {
                    (1, b"smses") if !closed => {}
                    (2, b"sms" | b"mms") => {
                        ordinal += 1;
                        if ordinal > 10_000 {
                            return Err("Backup exceeds 10,000 records");
                        }
                        in_mms = tag.name().as_ref() == b"mms";
                    }
                    (3 | 4, _) if in_mms => {}
                    _ => return Err(INVALID),
                }
                let mut fields = HashMap::new();
                for (index, attr) in tag.attributes().enumerate() {
                    let attr = attr.map_err(|_| INVALID)?;
                    let Cow::Borrowed(raw) = attr.value else {
                        return Err(INVALID);
                    };
                    if index >= 128 || raw.contains(&b'<') {
                        return Err(INVALID);
                    }
                    let key = std::str::from_utf8(attr.key.into_inner()).map_err(|_| INVALID)?;
                    // Keep literal line breaks in SMS bodies as well as escaped ones.
                    let raw = std::str::from_utf8(raw).map_err(|_| INVALID)?;
                    let value = quick_xml::escape::unescape(raw).map_err(|_| INVALID)?;
                    if !value.chars().all(xml_character) {
                        return Err(INVALID);
                    }
                    fields.insert(key, value);
                }
                if depth == 2 && !in_mms {
                    messages.extend(sms(ordinal, fields)?);
                }
            }
            Event::End(_) => {
                depth -= 1;
                closed = depth == 0;
            }
            Event::Eof if closed && !messages.is_empty() => return Ok(messages),
            // Reject DTDs, entity declarations, content outside attributes and incomplete files.
            _ => return Err(INVALID),
        }
    }
}

// XML 1.0 also restricts characters introduced by numeric references.
fn xml_character(c: char) -> bool {
    matches!(c, '\t' | '\n' | '\r' | ' '..='\u{fffd}' | '\u{10000}'..)
}

fn sms(id: i64, mut fields: HashMap<&str, Cow<'_, str>>) -> Result<Option<XmlSms>, &'static str> {
    if fields.get("s_chat").is_some_and(|chat| chat == "1") {
        return Ok(None);
    }
    let mut field = |name: &str| fields.remove(name).ok_or(INVALID);
    let outgoing = match field("type")?.parse::<u32>().map_err(|_| INVALID)? {
        1 => false,
        2 => true,
        _ => return Ok(None),
    };
    let read = match field("read")?.as_ref() {
        "0" => false,
        "1" => true,
        _ => return Err(INVALID),
    };
    let address = field("address")?;
    let body = field("body")?;
    let received_at = timestamp(&field("date")?)?;
    let sent_at = match fields.get("date_sent").map(Cow::as_ref) {
        None | Some("null") => 0,
        Some(value) => timestamp(value)?,
    };
    let locked = match fields.get("locked").map(Cow::as_ref) {
        None | Some("0" | "null") => false,
        Some("1") => true,
        _ => return Err(INVALID),
    };
    if address.trim().is_empty() || address.chars().count() > 256 || body.chars().count() > 16_384 {
        return Err(INVALID);
    }
    Ok(Some(XmlSms {
        id,
        address: address.into_owned(),
        body: body.into_owned(),
        received_at,
        sent_at,
        outgoing,
        read,
        locked,
    }))
}

fn timestamp(raw: &str) -> Result<i64, &'static str> {
    let value = raw.parse().map_err(|_| INVALID)?;
    (0..=253_402_300_799_999)
        .contains(&value)
        .then_some(value)
        .ok_or(INVALID)
}

#[cfg(test)]
mod tests {
    use super::*;

    const SMS: &str = r#"<sms address="+15550100" date="1700000000123" type="1" read="0" body="Tea &amp; coffee? ☕"/>"#;

    #[test]
    fn keeps_duplicates_file_order_and_milliseconds_and_skips_non_sms() {
        let xml = format!(
            r#"<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <!-- Synthetic example --><?xml-stylesheet type="text/xsl" href="sms.xsl"?>
            <smses count="6">
                {SMS}
                <sms type="3"/>
                <sms type="1" s_chat="1"/>
                <mms><parts><part data="AA=="/></parts><addrs/></mms>
                <sms address="Shop" date="123" type="2" read="1" body="Done"></sms>
                {SMS}
            </smses>"#
        );
        let rows = read_backup(xml.as_bytes()).unwrap();
        assert_eq!(rows.iter().map(|row| row.id).collect::<Vec<_>>(), [1, 5, 6]);
        assert_eq!(rows[0].address, "+15550100");
        assert_eq!(rows[0].time, 1_700_000_000_123);
        assert_eq!(rows[0].body, "Tea & coffee? ☕");
        assert!(rows[0].unread && !rows[0].outgoing);
        assert!(rows[1].outgoing && !rows[1].unread);
        assert_eq!(rows[2].body, rows[0].body);
    }

    #[test]
    fn keeps_the_original_sender_and_uses_its_header_for_imported_sms() {
        let xml = format!("<smses>{}</smses>", SMS.replace("+15550100", "JD-SHOPID-P"));
        let rows = read_backup(xml.as_bytes()).unwrap();
        assert_eq!(rows[0].address, "JD-SHOPID-P");
        assert_eq!(rows[0].category, crate::Category::Promotions);
    }

    #[test]
    fn xml_restore_keeps_provider_flags_and_both_dates() {
        let row = SMS.replace(" read=", " date_sent=\"1700000000000\" locked=\"1\" read=");
        let xml = format!("<smses>{row}{SMS}<mms/></smses>");
        let rows = read_sms_backup_xml(xml.into_bytes()).unwrap();
        assert_eq!(rows.len(), 2);
        assert_eq!(rows[0].received_at, 1_700_000_000_123);
        assert_eq!(rows[0].sent_at, 1_700_000_000_000);
        assert!(rows[0].locked);
        assert!(!rows[0].read);
        assert_eq!(rows[1].sent_at, 0);
        assert!(!rows[1].locked);
        assert!(
            read_sms_backup_xml(format!("<smses>{row}<sms type='1'/></smses>").into_bytes())
                .is_none()
        );
    }

    #[test]
    fn preserves_literal_and_escaped_whitespace_in_message_bodies() {
        let sms = SMS.replace(
            "Tea &amp; coffee? ☕",
            "Line one\t&amp;\nline two&#10;line three",
        );
        let xml = format!("<smses>{sms}</smses>");
        let rows = read_backup(xml.as_bytes()).unwrap();
        assert_eq!(rows[0].body, "Line one\t&\nline two\nline three");
    }

    #[test]
    fn rejects_invalid_files_without_returning_partial_results() {
        for xml in [
            "<smses><sms type='3'/></smses>".to_owned(),
            format!("<calls>{SMS}</calls>"),
            format!("<smses>{SMS}"),
            format!("<smses>{SMS}</smses><smses/>"),
            format!("<smses>{SMS}<sms type='1'/></smses>"),
            format!(
                "<smses>{SMS}{}</smses>",
                SMS.replace("1700000000123", "bad")
            ),
            format!(
                "<smses>{SMS}{}</smses>",
                SMS.replace("read=\"0\"", "read=\"2\"")
            ),
            format!("<!DOCTYPE smses SYSTEM 'example.dtd'><smses>{SMS}</smses>"),
            format!("<?xml version='1.0' encoding='UTF-16'?><smses>{SMS}</smses>"),
            format!("<smses>{}</smses>", SMS.replace("&amp;", "&unknown;")),
            format!("<smses>{}</smses>", SMS.replace("Tea", "&#1;")),
            format!("<smses><mms>{SMS}</mms></smses>"),
        ] {
            assert!(read_backup(xml.as_bytes()).is_err(), "{xml}");
        }
    }

    #[test]
    fn bounds_bytes_records_and_retained_fields() {
        let mut bytes = format!("<smses>{SMS}</smses>").into_bytes();
        bytes.resize(MAX_BYTES, b' ');
        assert!(read_backup(&bytes).is_ok());
        bytes.push(b' ');
        assert!(read_backup(&bytes).is_err());
        let records = format!("<smses>{SMS}{}</smses>", "<mms/>".repeat(10_000));
        assert!(read_backup(records.as_bytes()).is_err());
        let long = SMS.replace("Tea", &"a".repeat(16_385));
        assert!(read_backup(format!("<smses>{long}</smses>").as_bytes()).is_err());
    }
}
