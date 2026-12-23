# TextMan architecture

| Layer | Responsibility |
| --- | --- |
| [Android app](../app/src/main/java/dev/bytebaker/folio/) | Compose screens, permissions, contacts, SMS provider, notifications and files |
| [Rust organizer](../crates/organizer/src/) | Classification, grouping, search, summaries, cleanup and SMS XML parsing |
| [UniFFI build](../scripts/build-native.sh) | Generate Kotlin bindings and build matching host and ARM64 libraries |

[Build and test](build.md) · [Measurements](readiness.md#historical-measurements) · [Sender research](parity.md#sender-names-and-categories)

## How a message reaches the screen

1. Android stores incoming SMS in the [SMS provider](https://developer.android.com/reference/android/provider/Telephony.Sms). As the default app, TextMan handles delivery and inserts the message. With read permission it can also display SMS stored by another default app.
2. The inbox watches provider changes while visible and refreshes on return. A background scan checks IDs, dates, addresses, direction and content. Unchanged rows can reuse their classification.
3. Rust assigns categories and returns folder rows. Kotlin renders the visible page and prepares the adjacent lists. Each folder keeps its scroll position.
4. Search ranks exact phrases first, followed by separate words and close spellings. Typo matching applies to an English word of at least five letters. Numbers and codes match exactly.

Android can delay access to [SMS Retriever messages](https://developer.android.com/reference/android/provider/Telephony.Sms) for non-default apps. Two apps on the same phone may briefly show different histories.

### Sender identity

| Sender | Thread behavior |
| --- | --- |
| Phone number | Equivalent local and international formats share a thread. Two numbers saved under one name stay separate. Contact labels identify each line. |
| Business | Related IDs share a thread per service and category. TextMan keeps the original ID on every message. Both layouts show bundled logos where available. |
| OTP | An incoming code can appear in Transactions while the rest of a personal conversation stays in Personal. |
| Starred | Each result points to one SMS, including older messages in the same conversation. |

Manual moves can override the current category or apply to future texts from a sender. A message fingerprint protects local marks if Android reuses a row ID. Sender and block rules use the same number normalization as the inbox.

### Opening a complete inbox

Android holds the authoritative SMS records. The [private SQLite index](../app/src/main/java/dev/bytebaker/folio/InboxIndex.kt) stores messages, summaries and star links. A single transaction updates changed rows and removes missing ones. [Schema history](parity.md#how-the-supplied-apk-reads-history)

- **Startup** runs the index lookup and provider scan together. Matching row count, leading ID, grouping version, country and preferences allow the previous complete list to appear early.
- **Verification** compares a digest of organizer inputs in date and ID order. Older edits can briefly leave a stale preview. Thread opens and destructive actions wait for verification. A mismatch discards the pending open and rebuilds the rows.
- **Changes** invalidate stale writes. During deletion or restore the open list stays in place until fresh rows are ready. Revoking SMS access hides the inbox and queues index removal when the app observes the change.

## Platform messaging

- **Recipients** are editable pills. A draft stores the numbers together. Send validates every destination and combines duplicate numbers, including equivalent international forms.
- **Delivery** creates one independent SMS per number. The [SQLite outbox](../app/src/main/java/dev/bytebaker/folio/transport/SmsOutbox.kt) claims all attempts in a transaction before calling the modem. Each attempt has its own provider row and multipart callbacks. Scheduled sends use the same path.
- **Failures** keep per-number status. A missing acknowledgement never triggers an automatic resend. Optional delivery reports require confirmation for every part.
- **Notifications** show summaries when available. Expand for the original SMS. Delete offers eight seconds to undo. At expiry, TextMan rechecks the SMS role, content, row identity and lock state.
- **Codes** have a one-tap copy action in alerts. In conversations the underlined digits open the same actions as other numbers. Copied codes retain leading zeros and use Android’s sensitive clipboard flag.

TextMan supports SMS. It retains the [WAP Push handler](https://developer.android.com/reference/android/provider/Telephony#creating-an-sms-app) required for the default SMS role. Sending to several recipients creates separate conversations. Recipients cannot see each other’s numbers.

## Local backup and restore

Open **Settings → Backup & restore**. Both XML files are unencrypted. Uninstalling removes private snapshots.

| Action | Result |
| --- | --- |
| Back up now, Daily or Weekly | Stream received and sent SMS into a private SMS Backup & Restore XML file. Verify the records and checksum before replacing the last good copy. Android controls job timing. |
| Keep latest backup only | Remove earlier copies after a successful backup. Turn it off to retain history. |
| Share backup | Grant temporary read access to a separate XML copy through [FileProvider](https://developer.android.com/reference/androidx/core/content/FileProvider). Old staged and shared copies expire after a day and are cleaned up on a later visit. |
| Restore from file | Stage one XML document. Validate up to 128 MiB and 250,000 records in batches before asking for confirmation. Skip MMS, chat records and unsent SMS. |
| Open SMS backup (XML) | Browse up to 8 MiB and 10,000 records without changing the phone. File positions identify messages. Closing the viewer discards its local changes. |
| Export or import settings | Transfer layout, theme, text size, accent, Recents privacy, notification preferences, hidden numbers, delivery reports, backup policy and OTP expiry. Review before applying. |

Restore matches address, body, direction and both timestamps. It consumes matching read and lock flags first so repeated texts remain distinct. Each insert requires the SMS role. Retrying after an interruption adds only missing rows.

Older private snapshots are converted locally after validation. The app only exports XML. Settings exclude messages, contact labels, blocklist and folder rules, Android permissions and archive credentials. Set up Archive lock separately on a new phone.
