# Microsoft SMS Organizer feature map

Research snapshot, 15 December 2026. Microsoft’s in-app notice gives **17 January 2027**
as the retirement date and asks people to back up important data. [Android Authority
reproduced the notice](https://www.androidauthority.com/microsoft-sms-organizer-app-shutdown-date-3743548/).
What still works after that date is unknown.

The first target is a sorted inbox that people can correct offline. The table
records what Microsoft described and what reviewers saw in particular versions.
The checks describe goals for this project. See the [project README](../README.md)
for what runs today.

For each feature, compare the same synthetic messages on both apps. Record
where the user starts, which taps are needed, what appears and what survives
reopening the app. Different algorithms are fine when those experiences match.
For example, Microsoft's documented OTP flow starts while the user is in
another app. They copy the code from the notification and paste it without
opening their inbox. TextMan also offers Copy from its OTP alert and from the
conversation. Its alert can delete the code message directly. [Microsoft's OTP walkthrough][smart]

## Evidence from the Android package

On 15 December 2026 we inspected the supplied APK for
`com.microsoft.android.smsorganizer`. Its manifest gives version **1306.0.1**
(build 1306), minimum Android API 26 and target API 36. The package supports
ARM64 and 32-bit ARM. The version matches the December update on
[Google Play][play].

| Check | SHA-256 |
| --- | --- |
| APK file, 23,472,810 bytes | `3bcf9e7b866ea0c650daa3d5d2fb553fd6ff3831c47fd863fa7905c40ebbae4d` |
| Signing certificate | `f1511b3207b4b6ddaadf9fa0fe84a39ca17442aacaf38e7512e9730f04922a81` |

Android's `apksigner verify --verbose --print-certs` verified the v2 signature
and one signer. Its certificate fingerprint matches the one published for
[Microsoft's earlier APK on APKMirror][signature]. The file came from the
user's Desktop. The original download channel is unknown.

| What we inspected | What it tells us |
| --- | --- |
| DEX bytecode for `ormlite.DataModel.Message`, `Conversation` and `ConversationActivity.A0` | A message has its own category. The conversation key includes the category. The activity can open a conversation using a group tag and category from its launch intent. TextMan can show receipts and sales from an alphanumeric sender separately by folder. For grouped phone numbers, the latest regular incoming SMS sets the ordinary folder and eligible OTPs can appear separately. Personal is the first tab. The exact Microsoft tap sequence and read behavior still need a device comparison. |
| String resources for moving SMS | The build has separate sender and SMS actions, and a choice about moving future texts. Test what happens to existing, selected and subsequent texts for each choice. |
| `assets/tee/en-in/` and `com.microsoft.smsplatform.SmsInfoExtractor` | Category lookup delegates to `IModelManager.getSmsCategory`, which routes the SMS batch and classifier to `TeeWrapper`. Entity extraction uses `IModelManager.extractSms`. The APK contains separate models for classification, promotions, verification codes, transactions, shipments and trains. Microsoft also described processing messages on the device. [Android Central's interview with Microsoft](https://www.androidcentral.com/microsoft-sms-organizer-perfect-messaging-app) |
| `otp_message_notification`, `otp_message_notification_v2` and `VerificationCodeSms` | The APK has a dedicated OTP layout and copy and delete controls. TextMan shows the sender and a large code with labeled Copy and Delete icons in the compact alert. The expanded alert shows the message body without the separate code line. The OTP channel supports heads-up alerts. |
| `transaction_message_notification`, `transaction_message_notification_v2` and `N2.B` | The APK builds separate views with the amount, location and account details, and can attach a balance action. TextMan uses local rules to summarize recognized transaction amounts and directions. It adds an explicit balance or masked account ending when available. Expanding the alert shows the SMS. |
| `new_bill_message_notification_v2`, `N2.m` and `BillSms` | SMS Organizer uses a separate bill card with the total due, payment deadline and provider or masked card. Its model distinguishes total due, minimum due and amount paid. TextMan shows the total and deadline in the compact title, and can show the masked ending and explicitly labeled minimum alongside the provider. The expanded alert shows the original SMS. |
| Manifest intent filters | `OnMessageReceive` handles SMS delivery, `AppMmsReceiver` handles MMS WAP push, and the manifest declares a send-to activity and respond-via-message services. Carrier and dual-SIM delivery still need device tests. |
| `smsBackupRestore.SMSBackupService` bytecode | The scheduled backup path checks for a connected cloud account. A working migration needs a synthetic Microsoft backup and a restore test to establish which data survives. |

The local reference is in `.tools/reference/sms-organizer-1306-0-1.apk`, which
Git ignores. To repeat the inspection, use `apkanalyzer manifest print`,
`aapt2 dump resources` and `zipinfo -1` on the APK. For the conversation
key, run this command with the Android command-line tools on your path.

```sh
apkanalyzer dex code \
  --class com.microsoft.android.smsorganizer.ormlite.DataModel.Conversation \
  --method 'buildConversationPrimaryKey(Ljava/lang/String;LK2/a;)Ljava/lang/String;' \
  .tools/reference/sms-organizer-1306-0-1.apk
```

## Inbox Cleanup and classification

One local inbox review processed 2,252 incoming texts, including 1,215 with a
registered sender header that lacked a category suffix. The review masked
numbers and codes, replaced personal sender addresses with local aliases and
reduced bodies to template words. Common gaps included older transfer wording,
rail and data-usage updates, ride and delivery codes, and offers without a
discount amount. The checked-in fixtures use synthetic bodies and sender IDs.

Delivery alert fixtures cover the India Post dispatch format, Flipkart and Ekart
phone relays, Delhivery item and courier fields, and Amazon’s separate handover
code. Compact alerts keep items and courier contacts when the text identifies
them. Order and tracking references remain in the expanded SMS. [Flipkart relay example](https://xianghang.me/files/ccs2022_bulk_sms.pdf#page=12) · [Delhivery template guide](https://www.delhivery.com/blog/prevent-where-is-my-order-wismo) · [Amazon Shipping code flow](https://developer-docs.shipping.amazon.com/apis/changelog/announcement-secure-delivery-with-amazon-shipping)

### Missed-call SMS

The [parser](../crates/organizer/src/missed_call.rs) uses the call time in the
text. [Jio](https://support.google.com/pixelphone/thread/304898661/calls-are-getting-missed-randomly-on-my-pixel-9?hl=en)
and [BSNL](https://www.reddit.com/r/bsnl/comments/1ukc3s2/) examples include
the number. A [Vodafone India example](https://www.business-standard.com/article/press-releases/store-locator-and-missed-call-information-service-from-vodafone-108071701071_1.html)
uses the caller’s SMS address and omits the year. TextMan uses the latest
occurrence of that month and day at receipt, including across New Year.

[Vi](https://www.myvi.in/blog/what-are-missed-call-alerts-and-how-to-activate-it)
describes caller and time details. [Airtel](https://www.airtel.in/blog/airtel-app/airtel-missed-call-alert-how-to-activate-on-your-phone/)
also shows calls inside its own app. TextMan can only summarize details in the SMS.
Tests for Airtel, Vi and MTNL headers use synthetic variations of shared formats.
Current carrier-specific wording still needs phone verification. Other examples cover
[Nepal Telecom](https://www.ntc.net.np/services/missed-call-alert-mca-service),
[Bhutan Telecom](https://www.thimphutech.com/2012/09/bhutantelecoms-new-mca-service-useful.html?m=0)
and [date-first alerts](https://forums.whirlpool.net.au/archive/9pl6yv19-8).
Incomplete or ambiguous notices keep their regular preview.

### Sender names and categories

TextMan uses the category suffix first. Older six-digit promotional headers, delivery authentication codes and offer wording have local rules. Unclassified texts with registered headers go to Transactions. Promotions and OTPs stay separate from personal messages sent by the same phone number. [TRAI header format](https://www.trai.gov.in/sites/default/files/2025-02/Regulation_12022025.pdf#page=33) · [BSNL header examples](https://www.ucc-bsnl.co.in/faq/)

Code extraction uses the sender or message wording to distinguish a Google code from
an order reference. The business cleanup uses a single sender filter across
categories. The picker uses exact aliases for common brands. Jio groups the listed telecom,
shopping and payments headers under one selectable name. SBI Card and SBI General
have their own labels. The newer carrier register links `HDFCLI` to HDFC Life.
Cleanup previews and Classic inbox rows keep the original sender IDs. [TRAI header list](https://www.trai.gov.in/node/7411) · [Jio's brand portfolio](https://myjiostatic.cdn.jio.com/cms/assets/iv3/Jio%20Platforms%20Limited%20-%20DRHP.pdf#page=183) · [Newer HDFC Life registration](https://www.vilpower.in/reports/vilpower/TRAI-HEADER-REPORT-13-Jun-2022.pdf#page=92) · [ICICI sender records](https://www.ofca.gov.hk/filemanager/ofca/en/content_1684/Registry_byID.pdf#page=6)

Modern shows a service name when a business has several services. Jio Payments
Bank and JioMart have separate titles and still share the Jio cleanup group.
The app looks up logos locally using the exact middle part of a carrier header.
The network prefix and category suffix can vary. Case variants need their own
entry because two spellings can belong to different companies. Bare numbers,
body text, and contact names cannot trigger a logo.

The same lookup serves the conversation list and the open thread. Paytm Payments
Bank, HDFC Life and SBI General Insurance use different icons from the other
services in their families. [Flipkart SuperCoins](https://offers.cleartrip.com/supercoins/)
has its own entry even when a reward comes through Cleartrip. Other examples
include [Sanchar Saathi](https://sancharsaathi.gov.in/) and
[Royal Sundaram rail insurance](https://www.royalsundaram.in/press-release/irctc-pr-article).
All icons ship with the app. Looking up a sender never contacts an image service.

The [catalog](../app/src/main/java/dev/bytebaker/folio/SenderNames.kt) uses the
[TRAI list](https://trai.gov.in/node/7411), [Vi register](https://www.vilpower.in/reports/vilpower/TRAI-HEADER-REPORT-13-Jun-2022.pdf),
and recurring business signatures for additional aliases. These are display
hints. They do not verify who sent a message. Unrecognized senders use a
photo, initials or a number sign. The [artwork credits](../app/src/main/assets/licenses/sender-logos.md)
ship in the APK.

## How the supplied APK reads history

The APK's `n3.a` helper creates `OrmLiteMessageDB.sqlite` version 8. The earlier TextMan mirror reproduced 58 named columns across five tables, their primary keys, required fields, seven named indexes and the unique sender/category pair. The current [TextMan schema](../app/src/main/java/dev/bytebaker/folio/OrganizerDatabase.kt) keeps the message and conversation tables and their useful keys. Its [schema tests](../app/src/test/java/dev/bytebaker/folio/OrganizerDatabaseTest.kt) check fresh creation, upgrade preservation and the inbox query plan.

| Reference tables | How TextMan uses them |
| --- | --- |
| `messageTable`, `conversationTable` | SMS bodies, addresses, dates, direction, read state and folder membership. The inbox joins each visible conversation to its latest text. |
| `smsEntitiesTable`, `groupMessageTable`, `transactionTable` | The v8 mirror retained these reference tables. The v9 upgrade removes them from TextMan’s private cache. |

TextMan adds `folioSnapshot` for sync checks and classification labels and `folioStar` for starred message IDs. It uses its own values for categories and its own private database. It does not import a Microsoft database. The table comparison establishes structure, without establishing file compatibility or equal speed.

The DEX annotations on `ormlite.DataModel.Message` define `messageTable` with indexes on conversation, category, sender and message type. `Conversation` uses `conversationTable`, indexed by sender and category, with a latest message reference, latest timestamp and unread count. In `Conversation.loadMoreMessages(ZJ)V`, the ORMLite SQLite query restricts rows to one conversation, selects message columns, sorts by descending timestamp and applies an offset and limit. These findings establish a paged history path. They do not measure how often Microsoft refreshed its tables.

TextMan still opens a complete filtered conversation in Rust after provider verification. Large individual threads remain a separate performance check.

The supplied build also has separate swipe modes. Its preference resources include **Change tabs on swipe** and row actions for read state, move and delete. TextMan uses tab swipes and keeps read and move actions in the selection menu.

## V2 navigation and message actions

The reference for this port is the signed 1306.0.1 APK identified above. Its
startup activity selects Classic, V2, or V2 with the two navigation bars
swapped. The reference configuration on the Moto uses V2, with three main
sections at the bottom. The app also contains an optional Offers section.

| Reference path | Behavior recovered from the APK |
| --- | --- |
| Messages | `activity_startup_v2` → `content_startup_v2` → `fragment_inbox_message_tab_v2`. The toolbar contains the section title, search and overflow. The section bar and the message folder strip are distinct controls. |
| Folders | The filter adapter built by `w0.N()` orders Personal, Transactions, Promotions and Starred. Archive, Blocked and All Messages live in the inbox menu. The Last received startup preference selects the most recent incoming Personal or Transactions message. |
| Starred | `w0.P` opens `F1`, which binds adapter `G1`. Its repository path selects message IDs and orders by timestamp. Two stars from the same sender remain separate list entries. |
| Search | The caller opens `SearchMessageActivity`. The receiving screen searches conversation names and message bodies separately. The original SQL starts with 5 conversation hits and 25 individual texts and includes archived and blocked messages. A message hit keeps its source ID. |
| New and reply | `activity_new_message_v2` places the recipient field above the contact list. It uses the same bottom writer layout as `activity_conversation_v2`. The SMS and SIM controls belong to the app. |
| Finance and Reminders | The Finance list shows masked accounts. When security is on, turning on Show balance or opening a statement requests device credentials. The package also defines reminder cards and a custom reminder editor. Recognition coverage, carrier behavior and remote services need separate tests. |

On the reference Moto at 720 × 1600 px and 1.75 px/dp, the toolbar occupied
y=91–189, the folder strip y=189–282 and the first row y=282–422. A 70 px
avatar began at x=28 and text began at x=112. The 98 px compose button
occupied (587,1249)–(685,1347). The Messages, Reminders and Finance bar
occupied y=1376–1495. These measurements describe this configuration.
Fonts, display scale, locale, system insets and the swap setting affect the
result.

The investigation used REA 7.1.0 with its headless JADX 0.8.0 provider, the supplied
APK and the Android SDK resource tools. The startup branch is reproducible
by inspecting `com.microsoft.android.smsorganizer.StartupActivity.onCreate`.
Inspect a named class before choosing an overloaded method. The APK and
decompiled Microsoft code stay outside the repository. [REA Android workflow at the inspected revision](https://github.com/morluto/rea/blob/6b6e3e4d991fc4f35dce8af112c19fca2ebc8ac5/.agents/skills/reverse-engineer-anything/references/android-applications.md)

## What needs to work

| Area | Evidence from SMS Organizer | Proposed check with synthetic data |
| --- | --- | --- |
| Inbox | Microsoft described [local sorting][offers] into Personal, Transactions and Promotions. [Starred and Unread][play] help find messages. | Open a chat, a debit alert and a sale offline. Each appears in the right category. Star one SMS and read it. It stays starred and leaves Unread. |
| Corrections | A [sender filter][filters] could apply to future texts. Users could also [archive and block][archive]. | Move a sender, restart and receive a new SMS from that sender. The choice sticks. A similar sender stays independent. Restoring an archived chat preserves its text. |
| Notifications and cleanup | [Category controls and retention][review] included quiet promotions and separate rules for old codes, promotions and blocked texts. | Mute Promotions. An offer arrives silently and a personal text still alerts. With cleanup enabled, only eligible messages older than the cutoff disappear. |
| Messaging | Microsoft advertised [voice input and notification replies][play] and [scheduled texts][smart]. | Search for an older phrase and reply to the right sender. Cancel a scheduled text and check that it stays unsent after its due time. |
| Groups and media | [Version 1.1.207 release notes][mms] covered search fixes, renaming group chats, multiple attachments, image zoom and MMS contact cards. | Rename a test group and reopen it. The same participants remain. Open an image and a contact card in one test MMS. |
| One-time codes | [Microsoft’s OTP feature][smart] offered copy from a notification and a separate deletion shortcut. | A test SMS has a code with a leading zero, an amount and a reference. Copy preserves only the code. A similar receipt without a code offers no action. |
| Money | Microsoft described a [passbook for bank and wallet texts][rail], with [account protection, deposits and withdrawals][smart]. | Open a test debit and refund from one account. Each entry links to the right SMS. A second scan adds nothing. Locked accounts hide the amounts. |
| Reminders | [Automatic and manual reminders][play] covered bills, appointments, travel, stays and events. Actions included forwarding bills, paying, checking in and booking rides. | Open a bill card and check the amount and due date against the SMS. Edit a personal reminder. Cancel it and confirm no alert fires. Leaving a payment link unopened has no effect. |
| Backup | Microsoft offered [Google Drive backup and restore][play] with [manual and recurring schedules][review]. | Restore a test backup on a fresh emulator, then restore again. Counts and bodies match the source without duplicates. A damaged file leaves existing data intact. |
| Preferences | [Themes, font size and sounds][play], [signatures, startup tab and swipes][review], plus [Hindi and Telugu][languages] were available in some builds. | Restart in dark mode with larger text. Labels remain readable, the chosen tab opens and each swipe has a visible alternative. Repeat in Hindi and Telugu. |

## Regional and service dependencies

- **Indian Railways.** Microsoft’s [train cards][rail] showed the booking reference
  (PNR), route, seats and reservation status. Test a waitlisted ticket followed by
  a confirmation. One card should show the latest status offline. Live status,
  GPS tracking, sharing, coach service requests and food booking need separate
  checks. The user must approve any outgoing text.
- **Offers.** The [Offers Hub][offers] mixed inbox coupons with Bing offers and
  could use app activity to trigger alerts. A local version can let people find
  and copy a coupon from their own messages. Keep external promotions and app
  tracking out of the ad-free product.
- **Historical services.** Microsoft offered [CBSE exam results in 2019][cbse].
  An [early review][filters] also described free web-based SMS in India.
  Confirm present availability and access terms before promising equivalents.

## Migration and remaining evidence

Android’s [Telephony provider](https://developer.android.com/reference/android/provider/Telephony)
stores SMS and MMS. TextMan reads received and sent SMS with the user’s permission.
Existing threads can therefore appear on the same phone without exporting a backup. Switching apps does not transfer private state by itself. Android
[removes app-specific files on uninstall](https://developer.android.com/training/data-storage/app-specific).
Preserve important reminders and settings separately before removing the old app.
Compatibility with Microsoft’s Drive backups, stars and sender rules is unverified.
Test migration with a disposable inbox and known counts before recommending a switch.

For comparison, [Clear SMS on F-Droid](https://f-droid.org/packages/app.clearsms/)
already describes open-source rules, finance summaries, reminders and MMS. Its
five categories differ from Microsoft’s three. Compare both with the same
messages, especially a bank sending receipts and offers from one address.
The listings alone cannot establish accuracy.

For each change, add a focused unit test using the relevant example and a near
miss. Rerun the full existing suite and build from the repository root. Both
must pass. Then repeat the row’s check through the app and record the build,
Android version, locale and outcome. Use test devices with synthetic messages.
Verify dual-SIM routing, carrier SMS and behavior after losing the default SMS
role before using the app as a daily messenger.

[play]: https://play.google.com/store/apps/details?hl=en_IN&id=com.microsoft.android.smsorganizer
[signature]: https://www.apkmirror.com/apk/microsoft-corporation/microsoft-sms-organizer-clean-blocker-reminders-backup/microsoft-sms-organizer-clean-blocker-reminders-backup-1-1-273-release/sms-organizer-1-1-273-android-apk-download/
[smart]: https://news.microsoft.com/en-in/features/sms-organizer-app-features-smart5/
[rail]: https://news.microsoft.com/en-in/sms-organizer-india-train-update/
[offers]: https://news.microsoft.com/en-in/features/sms-organizer-offers-feature-launch/
[cbse]: https://news.microsoft.com/en-in/cbse-class-10-class-12-results-2019-delivered-sms-organizer/
[review]: https://www.windowscentral.com/microsoft-sms-organizer-perfect-messaging-app
[filters]: https://www.labnol.org/software/best-sms-texting-android-app/30053
[archive]: https://www.thewindowsclub.com/sms-organizer-sms-application-powered-by-machine-learning
[mms]: https://www.apkmirror.com/apk/microsoft-corporation/microsoft-sms-organizer-clean-blocker-reminders-backup/microsoft-sms-organizer-clean-blocker-reminders-backup-1-1-207-release/
[languages]: https://www.androidauthority.com/microsoft-sms-organizer-update-851465/
