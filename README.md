# TextMan

TextMan is a free, ad-free Android SMS organizer. It reads the messages already on your phone and organizes them offline. The interface follows Microsoft SMS Organizer 1306.0.1. TextMan is an independent GPL-licensed implementation, with a Rust organizer and native Android screens.

<p>
  <img src="docs/images/inbox.png" width="260" alt="Messages with the Transactions folder selected and a compose button near the bottom">
  <img src="docs/images/thread.png" width="260" alt="A conversation in dark mode">
</p>

These images use test messages. The installed app starts with your SMS or an access prompt.

## Getting started

1. Install the ARM64 preview on Android 9 or later. [Command-line build and install](docs/build.md)
2. Open TextMan and choose **Allow SMS access**. **Allow contacts** shows saved names in conversations and alerts, adds contact photos, and lets you search by name. On an existing install, open **More options → Settings → Permissions → Contacts** to check or change access. If you prefer to read an existing XML backup, choose **Open SMS backup**.
3. In **Messages**, swipe left or right across the list to reach **Personal**, **Transactions**, **Promotions** and **Starred**. Open a sender to read the conversation. TextMan opens in **Personal**.
4. Tap the round pencil near the bottom right for **New message**, or type at the bottom of a conversation with a phone number. Both use TextMan’s writer. Check the recipient and SIM before pressing **Send**. If Android denies send access, the draft remains available.

If you installed the early preview with the package ID `dev.bytebaker.folio`, this build installs beside it. TextMan reads the same phone inbox once granted access. Set the new TextMan as your default SMS app under **Settings → Permissions** to receive SMS and delete them from the phone inbox. Drafts and settings stay in the old preview, and shared `.folio` backups still open in TextMan.

## How to see starred messages

Open a conversation, **long-press a text** and tap the **star in the top bar**. Return to **Messages**, then swipe the folder strip left to **Starred**, just after Promotions. It shows individual saved texts across folders. If you star two messages from one sender, both appear. Tap a result to jump to that SMS. Long-press it in the conversation and tap the filled star to remove it.

## Conversations by phone number

Each phone number has its own conversation. Different formats of the same number share the same history. With Contacts access, a saved label such as **Mobile**, **Work** or **Home** appears beside the name in the list and conversation header. **Reply** uses the number in the open conversation.

Tap a text to see its actions. **Share** opens Android’s share sheet. **Forward** opens an SMS draft with the text filled in. Long-press a text to select it and show a checkmark beside the bubble.

Tap an underlined link to open or copy it. Tap an underlined phone number to copy it or open the dialer.

## Select a category or use row gestures

Drag the message list sideways to see the next folder. Each tab keeps its own scroll position. You can also tap the folder name.

Tap a conversation’s avatar or long-press its row to start selecting. **More options → Select all** includes every conversation in the current folder and filter, even rows offscreen. **Mark as read**, **Mark as unread** and **Move to** apply to that folder’s messages. **Archive** and **Block** apply to the selected senders. In Starred, deletion and unstar act on individual messages.

Read markers and folder changes are local to TextMan.

In a conversation, **More options → Delete conversation** targets the messages in the open view. Select individual messages to use **Delete** from the menu or the toolbar. In Starred, the toolbar targets individual messages. In a folder, it targets the selected conversations in that category. Confirm the message count after choosing TextMan as the default SMS app if prompted. Locked texts stay on the phone.

## Blocklist and Archive

Select a conversation and choose **More options → Block**. **Settings → Blocklist** lets you add or unblock senders. Blocking filters messages and silences alerts in TextMan.

In **Settings → Privacy**, turn on **Lock Archive**, then confirm a TextMan PIN or use the phone’s screen lock. Archive and backup sharing require the chosen credential. The lock starts off and locks again when you leave Archive or background TextMan. TextMan also keeps equivalent formats of an archived number in Archive. The Android SMS store and exported backup files keep their usual access rules.

## Inbox Cleanup

Open **Settings → Inbox Cleanup → Clean up other texts**. Use **All senders** to filter by one or more businesses, then read the matching messages and select individual texts or **Select all**. Known aliases share a business name in the picker. The selected names stay above the list, and every message shows its original sender ID. Unlisted IDs can be filtered directly. This review excludes phone-number senders, sent messages, starred messages, Archive and Blocklist. Android-locked texts can be read in the review.

**Clean up OTPs** reviews individual messages of any age with a recognized code of at least four digits. It shows the SMS body and the original sender ID. Starred and archived texts stay out of both cleanup lists. Android-locked texts are read-only. Deletion requires TextMan to hold the default SMS role.

**Auto-delete OTP-only texts** offers 1, 7, 30 or 90 days and starts off. Android runs this cleanup in the background. It deletes older standalone code notices and keeps starred, archived and phone-locked texts.

## Back up, share and restore SMS

Open **More options → Settings → Backup & restore**.

- **Back up now** saves one private copy of sent and received SMS. **Last backup** shows the time and message count. A successful backup replaces the previous one. Uninstalling TextMan removes the local copy.
- **Share backup** opens the Android share sheet after confirmation. Choose a messaging app, Drive or another file destination. The `.folio` file is unencrypted. Anyone with it can read the messages, numbers and codes.
- **Restore last backup** or **Restore from file** shows the date and count before writing. Choose TextMan as the default SMS app if prompted, then confirm **Restore**. TextMan adds missing texts, preserves existing ones and reports how many remain. An interrupted restore can be retried.
- Backups cover SMS content, direction, provider dates, read and lock flags. MMS, drafts, contacts and local organizer settings stay outside the file. Limits are 250,000 messages, 128 MiB total and 1 MiB per text field. **Open SMS backup (XML)** remains a separate preview.

## Features

| Area | What works |
| --- | --- |
| Categories | Indian commercial sender headers ending in `-P` go to Promotions. `-S`, `-T` and `-G` go to Transactions for service, transaction and government notices. Local English rules classify untagged texts, including common bank, rail and data-usage updates. A number’s newest regular incoming text determines its conversation folder. Promotions and OTPs can appear in their own folders. A manual sender move takes priority. [TRAI sender rules](https://www.trai.gov.in/sites/default/files/2025-02/Regulation_12022025.pdf#page=13) |
| Inbox Cleanup | Filter incoming texts by business sender, preview the results, then select messages to delete. OTP review and optional expiry are on the same settings page. |
| Mailboxes and search | Search conversations and individual SMS. **More options** includes Unread only, Mark All As Read, Archive and All Messages. Manage blocked senders in Settings. Opening a matching text keeps its place in the thread. |
| Writing SMS | Compose, reply, keep a draft, select a SIM by name and check sent or delivery status. Scheduled SMS waits for the selected time and SIM. TextMan restores scheduled alarms when it opens and after a reboot. Android can delay the alarm. Delays over one hour require review before sending. Delivery receipts depend on the carrier. |
| OTPs | Private alerts show the sender, code, and labeled Copy and Delete icons. Expand the alert to read the text. Review and delete OTPs in Settings. |
| Appearance and privacy | System, Light and Dark modes and message text size. Drag the color spectrum under **Settings → Theme → Accent** to preview the accent. Release to save it. TextMan adjusts the applied tone for contrast in each theme. |
| XML backups | Open an uncompressed UTF-8 SMS Backup & Restore file, up to 8 MiB and 10,000 records. Opening a file leaves the phone database intact. File stars and folder moves last for that session. [Supported XML format](https://www.synctech.com.au/sms-backup-restore/fields-in-xml-backup-files/) |

TextMan can run alongside your default messenger or hold the default SMS role. On supported installations Android grants separate permissions for reading and sending SMS. The app does not request internet access.

## What stays on the phone

TextMan keeps a private SQLite copy of SMS text, sender IDs and conversation summaries. On a return visit it can show the last complete folders while it checks Android for changes. An older edit may appear briefly in a preview. Opening a conversation, selecting messages and cleaning up codes wait for verification. The first sync after installation or an index rebuild takes longer.

TextMan removes that database when it next detects that SMS read access is denied. A backup you chose to create is separate and can still contain deleted messages. Organizer choices, drafts and send attempts also stay in private app storage. Android cloud backup and device transfer are disabled for these files.

## Permissions and notification privacy

Use **Settings → Permissions** to manage the default SMS role and access to SMS, Contacts, SIM details and notifications. TextMan handles SMS. Regular SMS alerts show the sender, preview, **Mark as read** and **Delete**. Android can show a generic version on the lock screen. OTP alerts stay hidden while locked. On an unlocked phone, **Copy** copies the code, **Delete** removes the text immediately and expansion reveals the body. Alerts use a saved name when Contacts access is granted. TextMan stays silent for promotional and blocked SMS. **Settings → Privacy** separates **SMS notifications**, which controls whether TextMan posts alerts, from **Notification previews**, which controls whether alerts show message text. Choose **Everyone**, **Except selected people** or **Nobody**. Add exceptions by choosing a contact’s number or entering a phone number. A redacted alert shows the sender and **Open inbox to see**. **Hide in Recents** is also under Privacy. **TextMan Transport** provides the same handlers under a separate application ID for testing. [Carrier test setup](docs/build.md#carrier-test-build)

## What is still missing

- **UI coverage.** The current target is the original V2 layout in English. Classic mode, some settings pages, sender artwork and all contextual actions still need work.
- **Messaging.** Saved quick-reply templates, signatures, and inline notification replies.
- **Organization.** Moving a single SMS or only future messages, scheduled mailbox cleanup, broader language recognition and full Hindi and Telugu interfaces.
- **Migration and release.** Microsoft Drive migration, RCS, release signing and broader carrier, dual-SIM and device testing.

## Development

Run `cargo test --locked` for the organizer. The Android build generates Kotlin bindings from Rust. The Android tests use disposable SMS providers and XML fixtures. Keep personal messages, phone numbers, backups and third-party APKs out of Git.

[Build and test](docs/build.md) · [Design](docs/design.md) · [Reference APK and feature map](docs/parity.md) · [Release readiness and measurements](docs/readiness.md)

## License

TextMan is licensed under [GPL-3.0-or-later](LICENSE). The Gradle wrapper and third-party dependencies retain their respective licenses.
