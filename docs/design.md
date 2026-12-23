# First design decision

## Keep organization in Rust and platform work in Android

Rust groups and classifies texts and answers queries over an in-memory inbox. Kotlin handles the Android
lifecycle, document picker and Compose controls. [UniFFI](https://mozilla.github.io/uniffi-rs/)
generates the typed interface during the Gradle build. Opening an XML file or
building a live phone snapshot passes the records to Rust. Queries fetch rows
or a conversation, and a provider change can replace the phone snapshot. The
organizer and its tests also run on a computer without a phone.

A Kotlin-only app would remove the NDK, cross-compilation and native bindings.
A Rust-only UI would still need Android integration for the file picker, SMS
role, notifications and accessibility. The current split keeps those Android
APIs in their usual environment. The cost is a second compiler toolchain,
native code in the APK and separate builds for each CPU architecture.
Only ARM64 ships in this preview. Follow Android’s [16 KiB checks](https://developer.android.com/guide/practices/page-sizes)
for both the packaged libraries and their alignment in the APK.

See the phone measurements in the [readiness report](readiness.md). Before increasing file limits,
measure peak memory, cold launch, opening a large thread and rapid typing on a
low-memory phone. Search scans for matches in Rust and returns a bounded page of
sender and message hits. A thread view still returns its full filtered history.
Message search ranks exact phrases above separate words and then single typos.
Typo matching applies to one English word of at least five letters. Numbers stay literal.

## Inbox and thread layout

The folder strip begins with Personal, then Transactions, Promotions and Starred.
The selected folder has a filled background and a spoken selection state. The
sender and preview share one leading edge, with the time and unread count on the right.

To find a starred SMS, long-press the text and tap the star, then open
**Starred** from the inbox. Tap the result to return to that message.

The Messages toolbar has search and overflow above a scrollable strip of
folder controls. A 40 dp sender avatar leads each row. The pencil sits at
the bottom right. Horizontal swipes move between folders.

Classic and Modern share inbox navigation, filters and conversation actions.
Modern uses tonal surfaces, a distinct unread treatment and names for recognized
business senders. Both layouts use a circular avatar for photos, optional
business marks, initials and selection. Modern centers it against the full
row, including a timestamp on its own line.

Setup runs on first install and resumes if interrupted. Finishing or skipping
it leaves the individual controls in Settings. Upgrades preserve the chosen
layout and default to Classic if no choice was made.

The folder pager follows horizontal drags and publishes the selected filter when it settles. Each page owns its scroll position. After the first viewport draws, the pager prepares the other three lazy lists over successive frames. This keeps a drag from repeatedly creating the next list. Inactive pages hide their content from accessibility.

## How a message reaches the screen

The phone inbox reads Android’s SMS provider on a background dispatcher. It
uses the provider’s 64-bit row ID for stars, date ordering when timestamps
match, and the message selected in search. Received and sent rows enter the
same Rust organizer as backups. The viewer subscribes while the activity is
started and queries again when it returns. It watches both the SMS URI and the
combined SMS/MMS notification URI. An unchanged provider scan keeps the current snapshot and folder results. TextMan compares a SHA-256 digest of all organizer inputs in date and ID order. A different leading ID triggers collection in the same pass. An older edit with the same leading ID requires another cursor walk. Rust reuses an incoming classification only when the address, ID, timestamp, direction and body agree. It recomputes outgoing categories in chronological order.

Phone conversations group equivalent formats of the same full number and retain every message’s original number, ID and timestamp. The latest regular incoming text sets the automatic folder for the ordinary conversation. Eligible incoming OTPs can appear separately in Transactions. Sender-wide moves, Archive, blocking and OTP cleanup use the same number grouping. TextMan resolves older rules saved under a formatted number when it opens the phone inbox. The blocklist can retain senders with no SMS history. The SQLite snapshot checks the grouping version and country before showing its saved rows. With Contacts permission, screens and notifications look up saved names. The visible inbox also shows the saved number label. [Android Contacts phone records](https://developer.android.com/reference/android/provider/ContactsContract.CommonDataKinds.Phone)

The phone inbox combines registered sender IDs for the same known service into one conversation per folder. For example, ICICI Bank receipts stay together in Transactions and its offers stay in Promotions. Related services such as SBI Card and State Bank of India have separate conversations. Each SMS keeps its original sender ID. Opening or deleting a folder's conversation affects only the messages in that folder. Starred still lists individual messages.

### Opening a complete inbox

Android remains the source of SMS. TextMan keeps a private [SQLite mirror](../app/src/main/java/dev/bytebaker/folio/InboxIndex.kt) of sent and received texts. It stores local read markers, stars and corrections in private preferences. A successful sync updates changed messages, summaries and star links, removes missing entries and writes snapshot metadata in one transaction. The summary key combines sender and category. The latest message supplies up to 160 Unicode characters for its preview. The [schema history](parity.md#how-the-supplied-apk-reads-history) describes the active tables and their reference.

Marking an alert read updates the exact Android SMS and records an acknowledgement by row identity. The next inbox refresh reconciles any matching local unread mark. A later explicit Mark as unread in the inbox takes precedence.

On cold start, the provider scan and SQLite lookup overlap. A matching raw cursor count, leading ID and organizer preferences permit display of the last complete folders, including their unread counts. A miss waits for the whole live inbox. This avoids building a short list from just the newest messages. A return to a running activity keeps its existing rows visible during the scan.

Counts and the leading ID alone cannot detect an edited or reassigned older SMS. Until the full digest matches, a previous preview may be visible. Conversation taps wait, and a mismatch drops the pending tap and rebuilds rows from Android. Selection and cleanup wait for verification. The cold launch starts in Personal. A tab selected during verification stays selected. Access denial hides the inbox and queues database removal when TextMan observes it. If Android stops the process on revocation, this can happen at the next launch. A confirmed provider delete or restore invalidates pending writes and clears the mirror before changing Android data. TextMan keeps the open list in place while it reads the updated provider and then applies the refreshed rows together. An open thread can stay visible if any of its messages still match. The manual backup remains separate.

[Android SMS provider](https://developer.android.com/reference/android/provider/Telephony.Sms)
and [AOSP provider notifications](https://android.googlesource.com/platform/packages/providers/TelephonyProvider/+/refs/heads/main/src/com/android/providers/telephony/SmsProvider.java)

Android can delay access to texts carrying an SMS Retriever hash for three
hours. A verification text of this kind can therefore appear later in TextMan
while another app is the default messenger. [Android SMS access rules](https://developer.android.com/reference/android/provider/Telephony.Sms)

1. The [file picker](https://developer.android.com/training/data-storage/shared/documents-files)
   grants access to one selected document. TextMan keeps no permanent URI grant.
   The Android reader limits bytes before crossing into Rust. The Rust reader
   also checks size, record count, XML structure and required SMS fields.
   An invalid file leaves the previous inbox in place.
2. A record’s position in the XML file is its ID for that session. Identical
   texts stay separate. Exact addresses define conversations, including case
   and punctuation. `Shop` and `SHOP` remain separate. This avoids guessing
   phone-number equivalence. Records from different SIMs with the same address
   are grouped in this preview.
3. Date in milliseconds sets order. File position breaks ties. Each incoming
   text has its own category. A debit that mentions a coupon stays in
   Transactions. A separate sale from the same sender can appear in Promotions.
   A reply follows the preceding incoming text. A reply before the first
   incoming text goes in Personal. Opening a sender shows the history in that folder.
4. A sender correction applies to the whole address. Folder selection can override it for just the existing texts in one category. A per-message fingerprint protects local marks against provider ID reuse.
   Starring an older credit selects only that message. Searching for the debit
   under **Starred** then finds nothing. **Unread** is a conversation filter.
   Opening a folder conversation marks its texts as read. Each global Starred result
   names one individual SMS and carries its own anchor.
5. Provider state uses stable record IDs. File previews are temporary. Closing a
   preview or losing the process discards its organizer state.

## Local backup and restore

TextMan streams received and sent SMS into a versioned private file. It verifies the size, record types, UTF-8 and SHA-256 checksum before replacing the last good copy with an atomic move. The checksum detects corruption. The file is unencrypted. Each share grants temporary read access to a distinct copy under a dedicated cache path. The next visit removes shared and staged files older than a day. [Android FileProvider](https://developer.android.com/reference/androidx/core/content/FileProvider) · [Android Sharesheet](https://developer.android.com/training/sharing/send)

Automatic backup starts off. Daily and Weekly use a persisted Android job.
Android chooses the run time. **Keep latest backup only** starts on and
applies to both scheduled and manual backups. Turning it off keeps earlier
copies in private storage until a future successful backup runs with it on.
Uninstalling TextMan removes local copies. Shared files stay where you saved them.

**Restore from file** accepts TextMan backups and SMS Backup & Restore XML.
TextMan converts validated XML to a temporary local backup, keeping incoming
and sent SMS, their dates and read and locked flags. **Open SMS backup (XML)**
opens a temporary view without writing to the phone.

Restore stages the selected file once and validates it before confirmation. It matches sender, body, direction and both provider timestamps, consuming matching read and lock flags first. This preserves repeated identical SMS without duplicating messages whose flags changed. Only a confirmed restore with the SMS role may insert inbox or sent rows. It checks the role between inserts and reports partial results for retry.

## Platform messaging

Each sender has separate message and OTP alerts. Hidden previews share one
slot per sender. Tapping an alert opens the corresponding text after TextMan
checks its identity. Delete posts an eight-second Undo action and keeps the
original SMS intact during that window. The worker checks the role, row,
contents and lock state again before asking Android to delete it.

Carrier delivery reports are off by default. When enabled, TextMan requests a
report per SMS part. A confirmed delivery for every part changes Sent to Delivered.

All app variants use Android's SMS APIs and a private
SQLite outbox for draft and callback state. Fossify uses the platform SMS
manager alongside its MMS library. QUIK couples its sending repository to
its own message database. Importing either full app would duplicate the
organizer and database responsibilities. [Fossify SMS adapter](https://github.com/FossifyOrg/Messages/blob/main/app/src/main/kotlin/org/fossify/messages/messaging/SmsManager.kt) · [QUIK message repository](https://github.com/quik-sms/quik/blob/master/data/src/main/java/com/moez/QKSMS/repository/MessageRepositoryImpl.kt)

TextMan handles SMS. The manifest keeps the WAP Push handler contract that Android
checks for the default SMS role. TextMan offers SMS permissions and role management
on one settings page. [Android Telephony](https://developer.android.com/reference/android/provider/Telephony#creating-an-sms-app)

The SMS role is optional. Test receipt and role changes on a spare device before daily use. For Play distribution, check the [SMS permissions policy](https://support.google.com/googleplay/android-developer/answer/10208820)
before publishing.

- **Focused tests** should distinguish a repeated provider ID from two texts
  with identical bodies, verify multipart assembly and preserve subscription
  identity. Reprocessing one row should leave one copy.
- **Regression checks** are the [build commands](build.md#checks). Keep every
  Rust and Android test green and verify APK signing and native alignment.
- **User check** on disposable devices should cover role denial, receipt,
  restart and role loss. A test message should appear once and survive restart.
  On role loss, default-app delivery stops. The inbox can still read provider
  updates when Android grants SMS access. Verify sending only between approved
  test numbers. Verify carrier SMS and dual-SIM routing before daily use.

The [feature map](parity.md#evidence-from-the-android-package) records findings
from the signed Microsoft 1306.0.1 APK. Use a synthetic receipt and sale from
the same sender to compare category membership and corrections on a device.
Record the locale and selected options alongside the results.
