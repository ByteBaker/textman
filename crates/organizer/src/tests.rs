use super::*;

#[test]
fn business_aliases_keep_their_individual_folders() {
    let receipt = "AX-ICICIB-T";
    let other = "ICICIT";
    let aliases = HashMap::from([
        (receipt.into(), "ICBANK".into()),
        (other.into(), "ICBANK".into()),
    ]);
    let inbox = open_grouped_phone_inbox(
        vec![
            phone_sms(1, receipt, "Payment"),
            phone_sms(2, other, "Hello"),
        ],
        String::new(),
        vec![],
        aliases,
    );
    for (category, id) in [(Category::Transactions, 1), (Category::Personal, 2)] {
        let rows = inbox.rows(Some(category), false, false, String::new());
        assert_eq!(rows.len(), 1);
        assert_eq!(rows[0].match_id, id);
    }
    // Starred lists individual messages and can pass several aliases for one thread.
    let selected = inbox.phone_messages_for_selection(
        vec![receipt.into(), other.into()],
        None,
        None,
        Some(vec![1, 2]),
    );
    assert_eq!(
        selected.iter().map(|sms| sms.id).collect::<Vec<_>>(),
        [1, 2]
    );
}

#[test]
fn combined_threads_keep_chronological_history_and_original_provider_addresses() {
    let first = "+12025550123";
    let second = "2025550123";
    let messages = || {
        vec![
            phone_sms(3, second, "Meet at six"),
            phone_sms(1, first, "INR 500 credited"),
            phone_sms(2, first, "See you soon"),
        ]
    };
    let aliases = HashMap::from([(first.into(), first.into()), (second.into(), first.into())]);
    let inbox = open_grouped_phone_inbox(messages(), String::new(), vec![], aliases.clone());
    let rows = inbox.rows(Some(Category::Personal), false, false, String::new());
    assert_eq!(rows.len(), 1);
    assert_eq!(rows[0].address, second);
    assert_eq!(rows[0].match_id, 3);
    assert_eq!(rows[0].unread_count, 3);
    assert!(
        inbox
            .rows(Some(Category::Transactions), false, false, String::new())
            .is_empty()
    );
    let thread = inbox.open_conversation(first.into(), Some(1)).unwrap();
    assert_eq!(thread.address, second);
    assert_eq!(
        thread
            .messages
            .iter()
            .map(|sms| (sms.id, sms.address.as_str()))
            .collect::<Vec<_>>(),
        vec![(1, first), (2, first), (3, second)]
    );
    assert_eq!(
        inbox
            .search_messages(first.into(), false, 10, 10, vec![], true)
            .senders
            .len(),
        1
    );
    let targets = inbox.phone_messages_for_selection(
        vec![second.into()],
        Some(Category::Personal),
        None,
        None,
    );
    assert_eq!(
        targets
            .iter()
            .map(|m| (m.id, m.address.as_str()))
            .collect::<Vec<_>>(),
        vec![(1, first), (2, first), (3, second)]
    );

    let legacy = open_phone_inbox(messages(), String::new());
    legacy.set_mailbox(first.into(), Some(Mailbox::Blocked));
    let filed = legacy.refresh_grouped_phone(messages(), aliases);
    assert!(filed.rows(None, false, false, String::new()).is_empty());
    assert_eq!(
        filed
            .mailbox_rows(Mailbox::Blocked, false, String::new())
            .len(),
        1
    );
    filed.set_sender_blocked(second.into(), false);
    assert_eq!(filed.open(second.into()).unwrap().messages.len(), 3);
}

#[test]
fn otps_and_promotions_have_their_own_folders_within_the_same_number() {
    let number = "+12025550123";
    let local = "2025550123";
    let aliases = HashMap::from([
        (number.into(), number.into()),
        (local.into(), number.into()),
    ]);
    let personal = phone_sms(1, local, "Meet at six");
    let inbox = open_grouped_phone_inbox(vec![personal], String::new(), vec![], aliases.clone());
    let next = inbox.refresh_grouped_phone(
        vec![
            phone_sms(1, local, "Meet at six"),
            phone_sms(2, number, "OTP: 004281"),
            PhoneSms {
                outgoing: true,
                ..phone_sms(3, number, "See you then")
            },
            phone_sms(4, local, "Flash sale: 20% off today."),
        ],
        aliases,
    );
    let personal = next.rows(Some(Category::Personal), false, false, String::new());
    let transactions = next.rows(Some(Category::Transactions), false, false, String::new());
    assert_eq!(
        personal.iter().map(|row| row.match_id).collect::<Vec<_>>(),
        [3]
    );
    assert_eq!(
        transactions
            .iter()
            .map(|row| row.match_id)
            .collect::<Vec<_>>(),
        [2]
    );
    assert_eq!(next.last_received_folder(), Some(Category::Transactions));
    let opened = next.open_conversation(number.into(), Some(3)).unwrap();
    assert_eq!(
        opened.messages.iter().map(|sms| sms.id).collect::<Vec<_>>(),
        [1, 3]
    );
    let opened = next.open_conversation(number.into(), Some(2)).unwrap();
    assert_eq!(
        opened.messages.iter().map(|sms| sms.id).collect::<Vec<_>>(),
        [2]
    );
    let promos = next.rows(Some(Category::Promotions), false, false, String::new());
    assert_eq!(
        promos.iter().map(|row| row.match_id).collect::<Vec<_>>(),
        [4]
    );
    let selected = next.phone_messages_for_selection(
        vec![number.into()],
        Some(Category::Transactions),
        None,
        None,
    );
    assert_eq!(selected.iter().map(|sms| sms.id).collect::<Vec<_>>(), [2]);
    let index = next
        .phone_index()
        .into_iter()
        .map(|sms| (sms.id, sms.category))
        .collect::<HashMap<_, _>>();
    assert_eq!(
        index,
        HashMap::from([
            (1, Category::Personal),
            (2, Category::Transactions),
            (3, Category::Personal),
            (4, Category::Promotions)
        ])
    );
}

#[test]
fn legacy_archive_and_move_follow_an_unseen_equivalent_number() {
    let local = "2025550123";
    let international = "+12025550123";
    let latest = || phone_sms(2, international, "OTP: 004281");
    let aliases = HashMap::from([
        (local.into(), international.into()),
        (international.into(), international.into()),
    ]);
    let legacy = open_phone_inbox(vec![phone_sms(1, local, "Meet at six")], String::new());
    legacy.set_mailbox(local.into(), Some(Mailbox::Archive));
    legacy.move_thread(local.into(), Some(Category::Promotions));
    let saved = legacy.phone_changes().unwrap();
    assert!(saved_sender_rule_addresses(saved.clone()).contains(&local.into()));
    let restored = open_grouped_phone_inbox(vec![latest()], saved.clone(), vec![], aliases.clone());
    assert!(restored.rows(None, false, false, "".into()).is_empty());
    assert!(
        restored
            .search_messages("OTP".into(), false, 5, 5, vec![], false)
            .messages
            .is_empty()
    );
    assert!(restored.otp_candidates(i64::MAX).is_empty());
    assert!(
        otp::otp_cleanup_candidates(vec![latest()], saved, i64::MAX, aliases.clone()).is_empty()
    );
    restored.set_mailbox(international.into(), None);
    let reopened = open_grouped_phone_inbox(
        vec![latest()],
        restored.phone_changes().unwrap(),
        vec![],
        aliases,
    );
    assert_eq!(
        reopened.rows(Some(Category::Promotions), false, false, "".into())[0].match_id,
        2
    );
    assert_eq!(reopened.mailbox_for_address(local.into()), None);
}

#[test]
fn sender_wide_rules_apply_to_new_aliases_during_provider_refresh() {
    let local = "2025550123";
    let international = "+12025550123";
    let inbox = open_grouped_phone_inbox(
        vec![phone_sms(1, local, "Meet at six")],
        String::new(),
        vec![],
        HashMap::from([(local.into(), international.into())]),
    );
    inbox.set_mailbox(local.into(), Some(Mailbox::Archive));
    inbox.move_thread(local.into(), Some(Category::Promotions));
    let aliases = HashMap::from([(international.into(), international.into())]);
    let next =
        inbox.refresh_grouped_phone(vec![phone_sms(2, international, "Meet tomorrow")], aliases);
    assert_eq!(
        next.mailbox_for_address(international.into()),
        Some(Mailbox::Archive)
    );
    assert_eq!(
        next.mailbox_rows(Mailbox::Archive, false, "".into())[0].match_id,
        2
    );
    next.set_mailbox(international.into(), None);
    assert_eq!(
        next.rows(Some(Category::Promotions), false, false, "".into())[0].match_id,
        2
    );
}

#[test]
fn equivalent_legacy_rules_keep_the_canonical_move_and_protect_archive() {
    let local = "2025550123";
    let canonical = "+12025550123";
    let aliases = HashMap::from([
        (local.into(), canonical.into()),
        (canonical.into(), canonical.into()),
    ]);
    let legacy = open_phone_inbox(
        vec![
            phone_sms(1, local, "Read me"),
            phone_sms(2, canonical, "Read this too"),
        ],
        String::new(),
    );
    legacy.move_thread(local.into(), Some(Category::Promotions));
    legacy.move_thread(canonical.into(), Some(Category::Transactions));
    legacy.set_mailbox(local.into(), Some(Mailbox::Archive));
    let restored = open_grouped_phone_inbox(
        vec![phone_sms(3, canonical, "Another text")],
        legacy.phone_changes().unwrap(),
        vec![],
        aliases,
    );
    assert_eq!(
        restored.mailbox_for_address(canonical.into()),
        Some(Mailbox::Archive)
    );
    assert_eq!(
        restored.mailbox_rows(Mailbox::Archive, false, "".into())[0].category,
        Category::Transactions
    );
}

#[test]
fn batched_stars_change_only_requested_current_rows() {
    let rows = || {
        (1..=101)
            .map(|id| phone_sms(id, "Mira", "Message"))
            .collect()
    };
    let inbox = open_phone_inbox(rows(), String::new());
    let ids = (1..=100).chain([1, 999]).collect::<Vec<_>>();
    assert!(inbox.set_stars(ids.clone(), true));
    assert!(!inbox.set_stars(ids.clone(), true));
    let restored = open_phone_inbox(rows(), inbox.phone_changes().unwrap());
    let starred = restored.rows(None, true, false, "".into());
    assert_eq!(starred.len(), 100);
    assert_eq!(starred[0].match_id, 100);
    assert!(restored.set_stars(ids, false));
    assert!(restored.rows(None, true, false, "".into()).is_empty());
}

#[test]
fn alert_read_clears_only_the_exact_incoming_override() {
    let messages = || {
        vec![
            phone_sms(1, "Leon", "One"),
            phone_sms(2, "Leon", "Two"),
            phone_sms(3, "Else", "Three"),
        ]
    };
    let inbox = open_phone_inbox(messages(), String::new());
    inbox.set_rows_read(vec!["Leon".into()], None, false);
    inbox.toggle_star(1);
    assert!(!inbox.acknowledge_phone_read(1, "Leon".into(), "Different".into(), 1234));
    assert!(inbox.acknowledge_phone_read(1, "Leon".into(), "One".into(), 1234));
    assert!(!inbox.acknowledge_phone_read(1, "Leon".into(), "One".into(), 1234));
    let facts: HashMap<_, _> = inbox
        .phone_index()
        .into_iter()
        .map(|row| (row.id, (row.unread, row.starred)))
        .collect();
    assert_eq!(
        facts,
        HashMap::from([(1, (false, true)), (2, (true, false)), (3, (true, false))])
    );
}

#[test]
fn blocklist_keeps_senders_with_no_history_and_adopts_older_blocks() {
    let number = "+12025550123";
    let old = r#"{"categories":{},"stars":[],"opened":[],"mailboxes":{"2025550123":"Blocked"}}"#;
    assert_eq!(saved_blocked_senders(old.into()), ["2025550123"]);
    let aliases = HashMap::from([
        ("2025550123".into(), number.into()),
        (number.into(), number.into()),
    ]);
    let inbox = open_grouped_phone_inbox(vec![], old.into(), vec![], aliases.clone());
    assert_eq!(inbox.blocklist(), [number]);
    inbox.set_sender_blocked("AD-TESTAB-P".into(), true);
    let refreshed = open_grouped_phone_inbox(
        vec![phone_sms(1, number, "New text")],
        inbox.phone_changes().unwrap(),
        vec![],
        aliases,
    );
    assert_eq!(refreshed.blocklist(), [number, "AD-TESTAB-P"]);
    assert!(refreshed.rows(None, false, false, String::new()).is_empty());
    refreshed.set_sender_blocked(number.into(), false);
    assert_eq!(refreshed.rows(None, false, false, String::new()).len(), 1);
}

#[test]
fn selected_phone_messages_respect_category_mailbox_and_individual_ids() {
    let body = "See you tomorrow. ".repeat(20);
    let inbox = open_phone_inbox(
        vec![
            phone_sms(1, "Shop", "Exclusive offer: save 20%"),
            phone_sms(2, "Shop", "INR 100 credited"),
            phone_sms(3, "Shop", &body),
            phone_sms(4, "Station", "Meet on the platform"),
        ],
        String::new(),
    );
    let shop = vec!["Shop".to_owned()];
    let selection =
        inbox.phone_messages_for_selection(shop.clone(), Some(Category::Personal), None, None);
    assert_eq!(selection.len(), 1);
    assert_eq!(selection[0].id, 3);
    assert_eq!(selection[0].body, body);
    let selection = inbox.phone_messages_for_selection(shop.clone(), None, None, Some(vec![2, 4]));
    assert_eq!(
        selection.iter().map(|sms| sms.id).collect::<Vec<_>>(),
        vec![2]
    );
    inbox.set_mailbox("Shop".into(), Some(Mailbox::Archive));
    assert!(
        inbox
            .phone_messages_for_selection(shop.clone(), None, None, None)
            .is_empty()
    );
    let selection = inbox.phone_messages_for_selection(shop, None, Some(Mailbox::Archive), None);
    assert_eq!(
        selection.iter().map(|sms| sms.id).collect::<Vec<_>>(),
        vec![1, 2, 3]
    );
}

fn fixture_inbox(xml: &[u8], saved: String) -> Arc<Inbox> {
    let rows = backup::read_xml(xml)
        .unwrap()
        .into_iter()
        .map(|sms| PhoneSms {
            id: sms.id,
            address: sms.address,
            body: sms.body,
            time: sms.received_at,
            outgoing: sms.outgoing,
            unread: !sms.read,
        })
        .collect();
    open_phone_inbox(rows, saved)
}

fn fixture_phone(saved: String) -> Arc<Inbox> {
    fixture_inbox(include_bytes!("../tests/fixtures/inbox.xml"), saved)
}

#[test]
fn search_preview_shows_a_late_case_insensitive_hit_in_its_original_text() {
    let body = format!(
        "{}{}\nAsk अजय about Dock 42 tomorrow.",
        "İ🪴".repeat(130),
        " ".repeat(14)
    );
    let inbox = open_phone_inbox(
        vec![
            phone_sms(4, "Depot", &body),
            phone_sms(5, "Depot", "Newer unrelated text"),
        ],
        String::new(),
    );
    let rows = inbox.rows(Some(Category::Personal), false, false, "dOcK 42".into());
    assert_eq!(rows.len(), 1);
    assert_eq!(rows[0].match_id, 4);
    assert!(rows[0].preview.starts_with('…'));
    let prefix = rows[0].preview.split_once("Dock 42").unwrap().0;
    assert!(prefix.chars().count() <= 13);
    assert!(!rows[0].preview.contains('\n'));
    let detail = inbox
        .open_conversation(rows[0].address.clone(), Some(rows[0].match_id))
        .unwrap();
    assert_eq!(detail.messages[0].body, body);

    let short = inbox.rows(None, false, false, "newer".into());
    assert_eq!(short[0].preview, "Newer unrelated text");
    assert_eq!(
        inbox.rows(None, false, false, "depot".into())[0].match_id,
        5
    );
}

#[test]
fn correction_is_scoped_to_one_address_and_can_be_reset_after_restart() {
    let inbox = fixture_phone("bad state".into());
    let bank = "River Bank".to_owned();
    inbox.move_thread(bank.clone(), Some(Category::Personal));
    let restored = fixture_phone(inbox.phone_changes().unwrap());
    let rows = restored.rows(Some(Category::Personal), false, false, "river".into());
    assert_eq!(rows.len(), 1);
    assert_eq!(rows[0].address, bank);
    assert_eq!(
        restored
            .rows(Some(Category::Transactions), false, false, "".into())
            .len(),
        2
    );
    restored.move_thread(bank.clone(), None);
    let thread = restored.open(bank).unwrap();
    assert_eq!(thread.correction, None);
    assert_eq!(thread.automatic, Category::Transactions);
}

#[test]
fn search_and_star_match_the_same_sms_and_read_state_is_independent() {
    let inbox = fixture_phone(String::new());
    let rows = inbox.rows(None, false, true, "  BOOKSHOP ".into());
    assert_eq!(rows.len(), 1);
    assert_eq!(rows[0].match_id, 1);
    let detail = inbox.open(rows[0].address.clone()).unwrap();
    assert_eq!(detail.messages.len(), 3);
    assert!(detail.messages[1].outgoing);
    inbox.toggle_star(rows[0].match_id);
    let restored = fixture_phone(inbox.phone_changes().unwrap());
    assert!(restored.rows(None, false, true, "Mira".into()).is_empty());
    assert!(
        restored
            .rows(None, true, false, "blue door".into())
            .is_empty()
    );
    let starred = restored.rows(None, true, false, "".into());
    assert_eq!(starred.len(), 1);
    assert_eq!(starred[0].match_id, 1);
    restored.toggle_star(1);
    assert!(restored.rows(None, true, false, "".into()).is_empty());
}

#[test]
fn latest_incoming_wins_despite_replies_and_timestamp_ties() {
    let xml = r#"<smses>
        <sms address="Shop" type="2" date="200" read="1" body="Thanks"/>
        <sms address="Shop" type="1" date="100" read="0" body="Flash sale"/>
        <sms address="Shop" type="1" date="100" read="0" body="Order delivered"/>
        <sms address="SHOP" type="1" date="150" read="0" body="Flash sale"/>
    </smses>"#;
    let inbox = fixture_inbox(xml.as_bytes(), String::new());
    let rows = inbox.rows(None, false, false, "".into());
    assert_eq!(rows.len(), 2);
    assert_eq!(rows[0].category, Category::Transactions);
    assert_eq!(rows[0].preview, "Thanks");
    assert_eq!(rows[1].category, Category::Promotions);
    inbox.move_thread("Shop".into(), Some(Category::Personal));
    assert_eq!(
        inbox.rows(Some(Category::Promotions), false, false, "".into())[0].address,
        "SHOP"
    );
}

#[test]
fn folder_views_keep_receipts_and_offers_from_one_sender_separate() {
    let xml = r#"<smses>
        <sms address="Bank" type="1" date="12" read="0" body="Flash sale"/>
        <sms address="Bank" type="2" date="11" read="1" body="Thanks"/>
        <sms address="Bank" type="1" date="10" read="0" body="INR 500 credited"/>
    </smses>"#;
    let inbox = fixture_inbox(xml.as_bytes(), String::new());
    let rows = |category, unread, query: &str| inbox.rows(category, false, unread, query.into());
    let transactions = Some(Category::Transactions);
    let promotions = Some(Category::Promotions);
    assert_eq!(rows(transactions, true, "")[0].preview, "Thanks");
    assert!(rows(transactions, false, "sale").is_empty());
    assert_eq!(rows(promotions, true, "")[0].match_id, 1);
    let open_receipt = || inbox.open_conversation("Bank".into(), Some(3)).unwrap();
    let receipt = open_receipt();
    assert_eq!(
        receipt.messages.iter().map(|m| m.id).collect::<Vec<_>>(),
        [3, 2]
    );
    assert!(rows(transactions, true, "").is_empty());
    assert_eq!(rows(promotions, true, "").len(), 1);
    inbox.move_thread("Bank".into(), Some(Category::Personal));
    assert_eq!(open_receipt().messages.len(), 3);
    inbox.move_thread("Bank".into(), None);
    assert_eq!(open_receipt().messages.len(), 2);
    assert_eq!(inbox.open("Bank".into()).unwrap().messages.len(), 3);
    assert!(rows(None, true, "").is_empty());
}

#[test]
fn phone_read_state_survives_restart_and_accepts_older_saves() {
    let legacy = r#"{"categories":{},"stars":[1],"opened":["Mira"]}"#;
    let inbox = fixture_phone(legacy.into());
    assert!(inbox.rows(None, false, true, "Mira".into()).is_empty());
    assert_eq!(inbox.rows(None, true, false, "Mira".into()).len(), 1);
    inbox
        .open_conversation("River Bank".into(), Some(4))
        .unwrap();
    let restored = fixture_phone(inbox.phone_changes().unwrap());
    assert!(
        restored
            .rows(
                Some(Category::Transactions),
                false,
                true,
                "River Bank".into()
            )
            .is_empty()
    );
    assert_eq!(
        restored
            .rows(Some(Category::Promotions), false, true, "River Bank".into())
            .len(),
        1
    );
}

fn phone_sms(id: i64, address: &str, body: &str) -> PhoneSms {
    PhoneSms {
        id,
        address: address.into(),
        body: body.into(),
        time: 1234,
        outgoing: false,
        unread: true,
    }
}

#[test]
fn indian_header_types_sort_incoming_messages_before_body_rules() {
    let inbox = open_phone_inbox(
        vec![
            phone_sms(1, "AD-123456-P", "Payment confirmed."),
            phone_sms(2, "VM-ABC1DE-S", "Flash sale"),
            phone_sms(3, "JD-BANKID-T", "कल मिलेंगे।"),
            phone_sms(4, "AX-101-G", "Public notice"),
            phone_sms(5, "Mira-P", "Tea tomorrow?"),
            phone_sms(6, "AP", "Meet after work"),
            phone_sms(7, "+915555555555", "Call me"),
            phone_sms(8, "VD-CARDCO", "Order delivered"),
            phone_sms(9, "AD-BRANDX-P-extra", "See you soon"),
            phone_sms(10, "AD-LONGNAME-P", "Hi"),
            phone_sms(11, "AD--P", "Hi"),
            phone_sms(12, "A1-123456-P", "Hi"),
            phone_sms(13, "AD-FRI!ND-P", "Hi"),
            phone_sms(14, "AD-BRANDX-X", "Coupon code for today"),
        ],
        String::new(),
    );
    let ids = |category| {
        inbox
            .rows(Some(category), false, false, String::new())
            .iter()
            .map(|row| row.match_id)
            .collect::<Vec<_>>()
    };
    assert_eq!(ids(Category::Promotions), [14, 1]);
    assert_eq!(ids(Category::Transactions), [8, 4, 3, 2]);
    assert_eq!(ids(Category::Personal), [13, 12, 11, 10, 9, 7, 6, 5]);

    let sender = "AD-123456-P".to_owned();
    inbox.move_thread(sender.clone(), Some(Category::Personal));
    assert_eq!(ids(Category::Personal).last(), Some(&1));
    inbox.move_thread(sender, None);
    assert_eq!(ids(Category::Promotions), [14, 1]);
}

#[test]
fn phone_rows_keep_distinct_provider_ids_and_skip_missing_senders() {
    // Both IDs have the same low 32 bits. Identical bodies also occur in real inboxes.
    let id = (1_i64 << 32) + 7;
    let messages = vec![
        phone_sms(id, "   ", "No sender"),
        phone_sms(id, "Bank", "INR 500 credited"),
        phone_sms(7, "Bank", "INR 500 credited"),
        phone_sms(id, "Bank", "INR 500 credited"),
    ];
    let inbox = open_phone_inbox(messages, String::new());
    let rows = inbox.rows(Some(Category::Transactions), false, true, String::new());
    assert_eq!(rows.len(), 1);
    assert_eq!(rows[0].match_id, id);
    let detail = inbox.open_conversation("Bank".into(), Some(id)).unwrap();
    assert_eq!(
        detail.messages.iter().map(|m| m.id).collect::<Vec<_>>(),
        [7, id]
    );
    assert!(inbox.open("   ".into()).is_none());
}

#[test]
fn phone_restart_restores_stars_moves_and_read_state_without_message_bodies() {
    let id = i64::MAX;
    let inbox = open_phone_inbox(
        vec![phone_sms(id, "Shop", "Order delivered")],
        String::new(),
    );
    inbox.open("Shop".into()).unwrap();
    inbox.toggle_star(id);
    inbox.move_thread("Shop".into(), Some(Category::Personal));
    let saved = inbox.phone_changes().unwrap();
    assert!(!saved.contains("Order delivered"));
    let next = open_phone_inbox(vec![phone_sms(id, "Shop", "Order delivered")], saved);
    let folder = Some(Category::Personal);
    assert_eq!(
        next.rows(folder, true, false, String::new())[0].match_id,
        id
    );
    assert!(next.rows(folder, false, true, String::new()).is_empty());
    let empty = open_phone_inbox(Vec::new(), next.phone_changes().unwrap());
    assert!(empty.rows(folder, false, false, String::new()).is_empty());
}

#[test]
fn phone_refresh_shares_edits_until_the_new_rows_are_displayed() {
    let old = open_phone_inbox(vec![phone_sms(3, "Shop", "Old text")], String::new());
    let fresh = old.refresh_phone(vec![
        phone_sms(4, "Shop", "New text"),
        phone_sms(3, "Shop", "Old text"),
    ]);
    old.open("Shop".into()).unwrap();
    old.move_thread("Shop".into(), Some(Category::Promotions));
    old.toggle_star(3);
    let folder = Some(Category::Promotions);
    assert_eq!(
        fresh.rows(folder, true, false, String::new())[0].match_id,
        3
    );
    assert_eq!(
        fresh.rows(folder, false, true, String::new())[0].match_id,
        4
    );
    fresh.open("Shop".into()).unwrap();
    assert!(fresh.rows(folder, false, true, String::new()).is_empty());
    let cleared = fresh.refresh_phone(Vec::new());
    assert!(cleared.rows(None, false, false, String::new()).is_empty());
}

#[test]
fn local_mailboxes_and_mark_all_read_preserve_future_unread_and_stars() {
    let messages = || {
        vec![
            phone_sms(1, "Bank", "Flash sale"),
            phone_sms(2, "Bank", "INR 5 credited"),
            phone_sms(3, "Friend", "Hi"),
            phone_sms(4, "Friend", "Late?"),
        ]
    };
    let inbox = open_phone_inbox(messages(), String::new());
    assert_eq!(
        inbox.rows(Some(Category::Personal), false, false, "".into())[0].unread_count,
        2
    );
    inbox.toggle_star(1);
    inbox.set_mailbox("Bank".into(), Some(Mailbox::Archive));
    inbox.mark_all_read();
    assert!(inbox.rows(None, false, true, "".into()).is_empty());
    assert!(inbox.rows(None, true, false, "".into()).is_empty());
    assert_eq!(
        inbox.mailbox_rows(Mailbox::Archive, true, "".into())[0].unread_count,
        2
    );
    inbox.set_mailbox("Bank".into(), Some(Mailbox::Blocked));
    let mut updated = messages();
    updated.push(phone_sms(5, "Friend", "Tomorrow?"));
    updated.push(phone_sms(6, "Bank", "Another sale"));
    let fresh = open_phone_inbox(updated, inbox.phone_changes().unwrap());
    assert!(
        fresh
            .mailbox_rows(Mailbox::Archive, false, "".into())
            .is_empty()
    );
    assert_eq!(
        fresh.mailbox_rows(Mailbox::Blocked, true, "sale".into())[0].unread_count,
        3
    );
    assert_eq!(fresh.rows(None, false, true, "".into())[0].unread_count, 1);
    fresh.set_mailbox("Bank".into(), None);
    assert_eq!(
        fresh.mailbox_for_address("Bank".into()),
        Some(Mailbox::Archive)
    );
    fresh.set_mailbox("Bank".into(), None);
    assert_eq!(fresh.rows(None, true, false, "".into())[0].match_id, 1);
}

#[test]
fn starred_lists_each_sms_even_after_a_sender_move_and_filters_by_its_own_read_state() {
    let inbox = open_phone_inbox(
        vec![
            phone_sms(1, "Shop", "Order delivered"),
            phone_sms(2, "Shop", "Flash sale today"),
        ],
        String::new(),
    );
    inbox.toggle_star(1);
    inbox.toggle_star(2);
    inbox.open_conversation("Shop".into(), Some(2)).unwrap();
    inbox.move_thread("Shop".into(), Some(Category::Personal));
    let starred = |unread, query: &str| inbox.rows(None, true, unread, query.into());
    let rows = starred(false, "Shop");
    assert_eq!(
        rows.iter()
            .map(|r| (r.match_id, r.unread_count))
            .collect::<Vec<_>>(),
        [(2, 0), (1, 1)]
    );
    assert_eq!(starred(false, "delivered")[0].match_id, 1);
    assert_eq!(starred(true, "").len(), 1);
    assert_eq!(starred(true, "")[0].match_id, 1);
    assert_eq!(inbox.rows(None, false, false, "".into()).len(), 1);
    inbox.unstar_messages(vec![2, 2, 99]);
    inbox.unstar_messages(vec![2]);
    assert_eq!(
        starred(false, "")
            .iter()
            .map(|r| r.match_id)
            .collect::<Vec<_>>(),
        [1]
    );
    inbox.unstar_messages(vec![1, 2]);
    assert!(starred(false, "").is_empty());
}

#[test]
fn global_search_hides_blocked_and_optionally_archived_messages() {
    let inbox = open_phone_inbox(
        vec![
            phone_sms(1, "Acme", "Ask Acme again"),
            phone_sms(2, "Acme", "Ask Acme later"),
            phone_sms(3, "Acme", "Flash sale at Acme"),
            phone_sms(4, "Acme Store", "A chat"),
            phone_sms(
                5,
                "Neighbour",
                &format!("{} Did you call ACME?", "🫖".repeat(175)),
            ),
        ],
        String::new(),
    );
    inbox.set_mailbox("Acme".into(), Some(Mailbox::Archive));
    inbox.set_mailbox("Neighbour".into(), Some(Mailbox::Blocked));

    let search = |senders, messages| {
        inbox.search_messages(" AcMe ".into(), false, senders, messages, Vec::new(), true)
    };
    let ids = |rows: &[Row]| rows.iter().map(|row| row.match_id).collect::<Vec<_>>();
    let first = search(1, 1);
    assert_eq!(ids(&first.senders), [4]);
    assert_eq!(ids(&first.messages), [3]);
    assert!(first.more_senders && first.more_messages);
    let expanded = search(10, 1);
    assert_eq!(ids(&expanded.senders), [4, 3, 2]);
    assert_eq!(ids(&expanded.messages), [3]);
    assert!(!expanded.more_senders && expanded.more_messages);
    let all = search(3, 4);
    assert_eq!(ids(&all.messages), [3, 2, 1]);
    assert!(!all.more_senders && !all.more_messages);
    assert_eq!(all.senders[2].unread_count, 2);
    assert!(
        inbox
            .search_messages(" ".into(), false, 5, 25, Vec::new(), true)
            .messages
            .is_empty()
    );

    let locked = inbox.search_messages("ACME".into(), false, 10, 10, Vec::new(), false);
    assert_eq!(ids(&locked.senders), [4]);
    assert!(locked.messages.is_empty());
    assert!(!locked.more_messages && !locked.more_senders);
    let archived = inbox.open_conversation("Acme".into(), Some(3)).unwrap();
    assert_eq!(archived.messages[0].id, 3);
    let unread = inbox.search_messages("ACME".into(), true, 10, 10, Vec::new(), true);
    assert_eq!(ids(&unread.senders), [4, 2]);
    assert_eq!(ids(&unread.messages), [2, 1]);
    inbox.move_thread("Acme".into(), Some(Category::Personal));
    assert_eq!(ids(&search(10, 0).senders), [4, 3]);
    assert!(search(10, 0).more_messages);
}

#[test]
fn last_received_uses_the_newest_eligible_incoming_sms_and_applies_filing_and_corrections() {
    let inbox = open_phone_inbox(
        vec![
            phone_sms(1, "Friend", "Hi"),
            phone_sms(2, "AD-BANKID-T", "Your statement is ready"),
            phone_sms(3, "Ad", "Flash sale"),
            PhoneSms {
                outgoing: true,
                ..phone_sms(4, "Friend", "My reply")
            },
            phone_sms(5, "Blocked", "Hi again"),
            phone_sms(6, "Archive", "Payment received"),
        ],
        String::new(),
    );
    inbox.set_mailbox("Blocked".into(), Some(Mailbox::Blocked));
    inbox.set_mailbox("Archive".into(), Some(Mailbox::Archive));
    assert_eq!(inbox.last_received_folder(), Some(Category::Transactions));
    inbox.move_thread("Ad".into(), Some(Category::Personal));
    assert_eq!(inbox.last_received_folder(), Some(Category::Personal));
    inbox.move_thread("Ad".into(), None);
    inbox.move_thread("AD-BANKID-T".into(), Some(Category::Promotions));
    assert_eq!(inbox.last_received_folder(), Some(Category::Personal));
    inbox.set_mailbox("Friend".into(), Some(Mailbox::Archive));
    assert_eq!(inbox.last_received_folder(), None);
}

#[test]
fn contact_aliases_match_full_phone_numbers_only_in_the_sender_group() {
    let address = "+91 (99999) 12345";
    let inbox = open_phone_inbox(
        vec![
            phone_sms(1, address, "See you soon"),
            phone_sms(2, "9999912345", "Call later"),
            phone_sms(3, "AD-123456-S", "Status update"),
        ],
        String::new(),
    );
    let matches = inbox.search_messages(
        "Riya".into(),
        false,
        5,
        25,
        vec!["+91-99999-12345".into(), "AD-123456-S".into()],
        true,
    );
    assert_eq!(matches.senders.len(), 1);
    assert_eq!(matches.senders[0].address, address);
    assert!(matches.messages.is_empty());
    assert!(
        inbox
            .search_messages("Riya".into(), false, 5, 25, Vec::new(), true)
            .senders
            .is_empty()
    );
}

#[test]
fn folder_selection_applies_to_every_matching_sms_and_survives_refresh() {
    let messages = || {
        vec![
            phone_sms(1, "Bank", "Flash sale"),
            phone_sms(2, "Bank", "INR 240 debited"),
            phone_sms(3, "Shop", "25% off"),
            phone_sms(4, "Bank", "Exclusive offer"),
        ]
    };
    let inbox = open_phone_inbox(messages(), String::new());
    let promotions = Some(Category::Promotions);
    let addresses = || vec!["Bank".into(), "Shop".into()];
    inbox.set_rows_read(addresses(), promotions, true);
    assert!(
        inbox
            .rows(promotions, false, true, String::new())
            .is_empty()
    );
    let receipts = inbox.rows(Some(Category::Transactions), false, true, String::new());
    assert_eq!(receipts[0].match_id, 2);
    inbox.set_rows_read(addresses(), promotions, false);
    inbox.move_rows(addresses(), promotions, Some(Category::Personal));
    let restored = open_phone_inbox(messages(), inbox.phone_changes().unwrap());
    let personal = restored.rows(Some(Category::Personal), false, true, String::new());
    assert_eq!(personal.len(), 2);
    assert_eq!(personal[0].unread_count, 2);
    assert_eq!(
        restored
            .open_conversation("Bank".into(), Some(1))
            .unwrap()
            .messages
            .len(),
        2
    );
    assert_eq!(
        restored
            .search_messages("Bank".into(), true, 5, 5, vec![], true)
            .senders[0]
            .match_id,
        2
    );
    assert_eq!(restored.last_received_folder(), Some(Category::Personal));
    restored.mark_all_read();
    assert!(restored.rows(None, false, true, String::new()).is_empty());
}

#[test]
fn refresh_reclassifies_changed_incoming_text_and_its_replies_without_reusing_marks() {
    let old = open_phone_inbox(
        vec![
            phone_sms(1, "Bank", "Flash sale"),
            PhoneSms {
                outgoing: true,
                ..phone_sms(2, "Bank", "Thanks")
            },
        ],
        String::new(),
    );
    old.toggle_star(1);
    old.set_rows_read(vec!["Bank".into()], Some(Category::Promotions), false);
    old.move_rows(
        vec!["Bank".into()],
        Some(Category::Promotions),
        Some(Category::Personal),
    );
    let replacement = || {
        vec![
            PhoneSms {
                unread: false,
                ..phone_sms(1, "Bank", "INR 300 credited")
            },
            PhoneSms {
                outgoing: true,
                ..phone_sms(2, "Bank", "New reply")
            },
        ]
    };
    let reopened = open_phone_inbox(replacement(), old.phone_changes().unwrap());
    let refreshed = old.refresh_phone(replacement());
    for data in [reopened, refreshed] {
        assert!(!data.cleanup_protected(1, "Bank".into(), 1234));
        let rows = data.rows(Some(Category::Transactions), false, false, String::new());
        assert_eq!(rows[0].match_id, 2);
        assert_eq!(rows[0].unread_count, 0);
        assert_eq!(
            data.open_conversation("Bank".into(), Some(1))
                .unwrap()
                .messages
                .len(),
            2
        );
    }
    let incoming = old.refresh_phone(vec![phone_sms(2, "Bank", "Thanks")]);
    assert_eq!(
        incoming.rows(None, false, false, String::new())[0].category,
        Category::Personal
    );
}

#[test]
fn late_folder_edit_cannot_follow_a_recycled_provider_id() {
    let old = open_phone_inbox(vec![phone_sms(4, "Old", "Before")], String::new());
    let next = old.refresh_phone(vec![PhoneSms {
        unread: false,
        ..phone_sms(4, "New", "After")
    }]);
    old.move_rows(vec!["Old".into()], None, Some(Category::Promotions));
    old.set_rows_read(vec!["Old".into()], None, false);
    old.toggle_star(4);
    let rows = next.rows(None, false, false, String::new());
    assert_eq!(rows[0].category, Category::Personal);
    assert!(!rows[0].unread && !rows[0].starred);
    assert!(!next.cleanup_protected(4, "New".into(), 1234));
    next.toggle_star(4);
    assert!(next.cleanup_protected(4, "New".into(), 1234));
}

#[test]
fn cached_classification_preserves_provider_order_and_replays_current_folder_rules() {
    let messages = || {
        vec![
            PhoneSms {
                outgoing: true,
                ..phone_sms(4, "Bank", "OK")
            },
            phone_sms(3, "Bank", "INR 900 credited"),
            phone_sms(2, "Bank", "Flash sale"),
            phone_sms(1, "Family", "See you there"),
        ]
    };
    let first = open_phone_inbox(messages(), String::new());
    let labels = first.phone_classifications();
    assert_eq!(labels, [1, 2, 3, 1]);
    first.move_rows(
        vec!["Bank".into()],
        Some(Category::Promotions),
        Some(Category::Personal),
    );
    for index in [labels, vec![3], vec![4, 1, 3, 2]] {
        let next = open_indexed_phone_inbox(messages(), first.phone_changes().unwrap(), index);
        assert_eq!(
            next.rows(Some(Category::Personal), false, false, String::new())
                .len(),
            2
        );
        assert_eq!(
            next.open_conversation("Bank".into(), Some(4))
                .unwrap()
                .messages
                .len(),
            2
        );
        assert_eq!(next.last_received_folder(), Some(Category::Transactions));
    }
}

#[test]
fn phone_index_matches_folder_rows_after_moves_reads_stars_and_filing() {
    let texts = || {
        vec![
            phone_sms(4, "Bank", "Flash sale"),
            PhoneSms {
                outgoing: true,
                ..phone_sms(3, "Bank", "Yes")
            },
            phone_sms(2, "Bank", "INR 500 credited"),
            phone_sms(1, "Family", "Meet tomorrow"),
        ]
    };
    let inbox = open_phone_inbox(texts(), String::new());
    let by_id = |inbox: &Inbox| {
        inbox
            .phone_index()
            .into_iter()
            .map(|s| (s.id, (s.category, s.mailbox, s.unread, s.starred)))
            .collect::<HashMap<_, _>>()
    };
    let first = by_id(&inbox);
    assert_eq!(first.len(), 4);
    assert_eq!(first[&3], (Category::Transactions, None, false, false));
    let bank = inbox.rows(Some(Category::Transactions), false, false, "".into());
    assert_eq!(bank[0].match_id, 3);
    assert_eq!(bank[0].category, first[&3].0);
    assert_eq!(bank[0].unread_count, 1);

    // A background refresh shares live edits until Android swaps in its new snapshot.
    let refreshed = inbox.refresh_phone(texts());
    inbox.move_rows(
        vec!["Bank".into()],
        Some(Category::Promotions),
        Some(Category::Personal),
    );
    inbox.toggle_star(4);
    inbox.set_rows_read(vec!["Bank".into()], Some(Category::Personal), true);
    inbox.move_thread("Family".into(), Some(Category::Transactions));
    inbox.set_mailbox("Bank".into(), Some(Mailbox::Archive));
    inbox.set_mailbox("Family".into(), Some(Mailbox::Blocked));
    let state = by_id(&refreshed);
    assert_eq!(
        state[&4],
        (Category::Personal, Some(Mailbox::Archive), false, true)
    );
    assert_eq!(
        state[&3],
        (Category::Transactions, Some(Mailbox::Archive), false, false)
    );
    assert_eq!(
        state[&2],
        (Category::Transactions, Some(Mailbox::Archive), true, false)
    );
    assert_eq!(
        state[&1],
        (Category::Transactions, Some(Mailbox::Blocked), true, false)
    );

    for mailbox in [Mailbox::Archive, Mailbox::Blocked] {
        let rows = refreshed.mailbox_rows(mailbox, false, "".into());
        assert_eq!(rows.len(), 1);
        let row = &rows[0];
        let (category, filed, _, starred) = state[&row.match_id];
        assert_eq!(
            (row.category, Some(mailbox), row.starred),
            (category, filed, starred)
        );
        assert_eq!(
            row.unread_count as usize,
            state.values().filter(|s| s.1 == filed && s.2).count()
        );
    }
}

#[test]
fn promotion_blocks_keep_otps_and_service_texts_from_the_same_business() {
    let aliases: HashMap<_, _> = ["AX-SHOPID-P", "VM-SHOPID-P", "VM-SHOPID-S", "JD-SHOPID"]
        .map(|address| (address.to_owned(), "SHOPID".to_owned()))
        .into();
    let messages = || {
        [
            ("AX-SHOPID-P", "Sale"),
            ("VM-SHOPID-P", "Sale again"),
            ("VM-SHOPID-S", "Order shipped"),
            ("JD-SHOPID", "Get 30% off today"),
            ("AX-OTHERS-P", "Another sale"),
            ("AX-SHOPID-P", "OTP: 004281"),
        ]
        .into_iter()
        .zip(1..)
        .map(|((address, body), id)| PhoneSms {
            id,
            address: address.into(),
            body: body.into(),
            time: id,
            outgoing: false,
            unread: true,
        })
        .collect::<Vec<_>>()
    };
    let visible = |inbox: &Inbox| {
        let mut ids: Vec<_> = inbox
            .phone_index()
            .into_iter()
            .filter(|sms| sms.mailbox.is_none())
            .map(|sms| sms.id)
            .collect();
        ids.sort_unstable();
        ids
    };
    let inbox = open_grouped_phone_inbox(messages(), String::new(), vec![], aliases.clone());
    inbox.block_promotions("AX-SHOPID-P".into());
    // A text without a type is never hidden because of its wording.
    assert_eq!(visible(&inbox), [3, 4, 5, 6]);
    assert_eq!(inbox.promotion_blocklist(), ["SHOPID"]);
    assert!(inbox.blocklist().is_empty());
    let search = inbox.search_messages("sale".into(), false, 9, 9, vec![], true);
    assert_eq!(search.messages.len(), 1);

    // Row actions and the open conversation reach the visible OTP, not the hidden adverts.
    let promotions = Some(Category::Promotions);
    let row = &inbox.rows(promotions, false, true, String::new())[0];
    assert_eq!((row.address.as_str(), row.match_id), ("AX-SHOPID-P", 6));
    assert_eq!(inbox.mailbox_for_address("AX-SHOPID-P".into()), None);
    let thread = inbox
        .open_conversation("AX-SHOPID-P".into(), Some(6))
        .unwrap();
    assert!(thread.messages.iter().any(|sms| sms.id == 6));
    assert!(thread.messages.iter().all(|sms| sms.id > 2));
    let selected = inbox.phone_messages_for_selection(vec!["AX-SHOPID-P".into()], None, None, None);
    assert_eq!(
        selected.iter().map(|sms| sms.id).collect::<Vec<_>>(),
        [3, 4, 6]
    );

    inbox.set_mailbox("AX-SHOPID-P".into(), Some(Mailbox::Archive));
    assert_eq!(visible(&inbox), [5]);
    assert_eq!(inbox.promotion_blocklist(), ["SHOPID"]);
    inbox.set_mailbox("AX-SHOPID-P".into(), None);

    let saved = inbox.phone_changes().unwrap();
    let reopened = open_grouped_phone_inbox(messages(), saved, vec![], aliases);
    assert_eq!(visible(&reopened), [3, 4, 5, 6]);
    reopened.set_mailbox("VM-SHOPID-S".into(), Some(Mailbox::Blocked));
    assert_eq!(visible(&reopened), [5]);
    assert!(reopened.promotion_blocklist().is_empty());
    reopened.set_sender_blocked("SHOPID".into(), false);
    assert_eq!(visible(&reopened), [1, 2, 3, 4, 5, 6]);
}

#[test]
fn older_blocks_stay_complete() {
    let saved = r#"{"categories":{},"stars":[],"opened":[],
        "blocked":["AX-SHOPID-P"],"mailboxes":{"AX-OLDAPP-P":"Blocked"}}"#;
    let inbox = open_phone_inbox(
        vec![phone_sms(1, "AX-SHOPID-P", "OTP: 004281")],
        saved.into(),
    );
    assert_eq!(inbox.blocklist(), ["AX-OLDAPP-P", "AX-SHOPID-P"]);
    assert!(inbox.promotion_blocklist().is_empty());
    assert_eq!(inbox.phone_index()[0].mailbox, Some(Mailbox::Blocked));
}

#[test]
fn a_full_block_replaces_a_promotion_block_when_ids_are_grouped() {
    let saved = r#"{"categories":{},"stars":[],"opened":[],
        "blocked":["AX-SHOPID-S"],"blocked_promotions":["SHOPID"]}"#;
    let aliases = [("AX-SHOPID-S".to_owned(), "SHOPID".to_owned())].into();
    let inbox = open_grouped_phone_inbox(vec![], saved.into(), vec![], aliases);
    assert_eq!(inbox.blocklist(), ["SHOPID"]);
    assert!(inbox.promotion_blocklist().is_empty());
}
