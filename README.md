# TextMan

A free, ad-free Android SMS organizer inspired by Microsoft SMS Organizer. TextMan sorts messages on your phone using a Rust organizer and native Android screens.

## The inbox

| Personal | Transactions |
| --- | --- |
| <img src="docs/images/personal-inbox.png" width="240" alt="Main inbox with the Personal tab selected and three conversations"> | <img src="docs/images/inbox.png" width="240" alt="Transactions tab with grouped service and bank texts"> |


## OTP cleanup and expiry

| Review OTP messages | Set automatic expiry |
| --- | --- |
| <img src="docs/images/otp-cleanup.png" width="240" alt="OTP cleanup shows two verification texts from different senders"> | <img src="docs/images/otp-expiry.png" width="240" alt="Inbox Cleanup shows Auto-delete OTP-only texts set to After 7 days"> |

- **Settings → Inbox Cleanup → Clean up OTPs** brings together verification texts of any age for review.
- **Auto-delete OTP-only texts** starts off. Choose **1, 7, 30 or 90 days** to let Android run cleanup in the background for older messages that only contain a code notice.
- Cleanup keeps starred, archived and Android-locked messages. TextMan needs the default SMS role to delete from the phone inbox.

## Privacy controls

| Control in Settings → Privacy | What it does |
| --- | --- |
| **Notification previews** | Show message text for **Everyone**, **Except selected people**, or **Nobody**. Pick a contact or enter a number to hide its previews. Alerts with hidden previews still show the sender on an unlocked phone. |
| **SMS notifications** | Turn TextMan’s alerts off entirely. Promotional and blocked SMS arrive silently. |
| **Lock Archive** | Protect Archive and backup sharing with a TextMan PIN or the phone’s screen lock. Archive locks again when you leave it or switch away from TextMan. |
| **Hide in Recents** | Hide the app’s preview in Android’s recent apps screen. |

- OTP alerts can pop up with the sender and code. Expand the alert to read the full message. When Android hides sensitive previews, the lock screen shows **New message**.
- Bank and card alerts summarize recognized transfers, payments and bills. When stated, a bill preview shows the total, payment deadline and minimum due. Expand the alert for the original text. Your notification preview settings apply to these alerts too.
- Railway alerts summarize recognized bookings, chart updates, and cancellations. The compact view can show the route, journey time, seats, or refund. When Android hides sensitive previews, the lock screen shows the ticket status alone.
- Delivery alerts show **Out for delivery** with the store or courier, the item when named, and a **Call courier** action when the text gives a driver’s number. Delivery codes use the same copy action as other OTPs. Expand for the original message. With sensitive previews hidden, the lock screen shows only the delivery status.
- TextMan works offline and keeps the inbox index, drafts and settings in private app storage. [Privacy settings screenshot](docs/images/privacy.png) · [Storage details](docs/design.md#how-a-message-reaches-the-screen)

## Get started

1. Install the APK on an ARM64 phone running Android 9 or later. [Build and install from a terminal](docs/build.md#try-the-apk-on-a-phone)
2. Choose **Allow SMS access** to open your inbox. In **Settings → Permissions**, set TextMan as your default SMS app to receive alerts and use Inbox Cleanup.
3. Allow **Contacts** to show saved names, photos and number labels. **SIM details** and **Notifications** are also in Permissions.

Moving from the debug preview to a production-signed build requires a fresh install. Share any backup you want to keep first. Your phone inbox is shared by both builds. Drafts and local settings are stored in the old preview.

## More features

| Feature | Where to find it |
| --- | --- |
| **Offline inbox organization** | Keep personal conversations apart from transactions and promotions. [How sorting works](docs/parity.md#inbox-cleanup-and-classification) |
| **Business sender cleanup** | In **Settings → Inbox Cleanup → Clean up other texts**, review messages by business. Related sender IDs appear under one name in the filter. |
| **Scheduled SMS with dual SIM** | Schedule an SMS and choose its SIM by name. |
| **Theme** | Switch between System, Light and Dark. Drag the accent spectrum or change the message text size. |

## Back up and restore

In **Settings → Backup & restore**:

- **Back up now** keeps one private copy of sent and received SMS. **Last backup** shows its time and message count.
- **Share backup** exports an unencrypted `.folio` file through Android’s share sheet.
- **Restore from file** previews the backup, then adds missing SMS to the phone as the default SMS app. **Open SMS backup (XML)** opens an XML file for browsing. [Backup and restore details](docs/design.md#local-backup-and-restore)

## More screenshots

| Settings | Backup & restore |
| --- | --- |
| <img src="docs/images/settings.png" width="240" alt="Settings menu with permissions, privacy, backup, blocklist, inbox cleanup and theme"> | <img src="docs/images/backup.png" width="240" alt="Backup and restore screen showing when the last backup was saved and its message count"> |

<details>
<summary>Archive, dark conversations, business cleanup and theme</summary>

| Archive | Dark conversation |
| --- | --- |
| <img src="docs/images/archive.png" width="240" alt="Archive showing an archived Garden Club conversation"> | <img src="docs/images/thread.png" width="240" alt="Dark conversation with distinct sent and received messages"> |

| Business cleanup | Theme |
| --- | --- |
| <img src="docs/images/cleanup.png" width="240" alt="Business messages in Inbox Cleanup filtered by Jio"> | <img src="docs/images/theme.png" width="240" alt="Dark mode, the accent color spectrum and text size controls"> |

</details>

## Development

[Build, sign and test](docs/build.md) · [Inbox and architecture](docs/design.md#inbox-and-thread-layout) · [Feature scope](docs/parity.md#what-needs-to-work) · [Release readiness](docs/readiness.md) · [GPL-3.0-or-later](LICENSE)
