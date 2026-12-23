<p align="center">
  <img src="docs/images/textman.svg" width="72" alt="">
</p>

<h1 align="center">TextMan</h1>

<p align="center">
  Free, open-source SMS for Android. All sorting happens on your phone.<br>
  No ads, no account, no internet permission.
</p>

<p align="center">
  <strong>Android 9+ · ARM64 · Preview</strong><br>
  <a href="docs/build.md#try-the-apk-on-a-phone">Install</a> ·
  <a href="docs/readiness.md">Release status</a> ·
  <a href="LICENSE">GPLv3+</a>
</p>

<p align="center">
  <img src="docs/store/inbox.jpg" width="23%" alt="Personal inbox in the Modern layout">
  <img src="docs/store/otp-cleanup.jpg" width="23%" alt="Review OTP messages before deletion">
  <img src="docs/store/otp-expiry.jpg" width="23%" alt="OTP expiry picker with six hours selected">
  <img src="docs/store/privacy.jpg" width="23%" alt="Notification previews, Archive lock and Recents privacy">
</p>

## Inbox

- **Personal** opens first. Swipe to Transactions, Promotions or Starred. Promotions stay silent.
- **Business threads** group related sender IDs by name and folder, with logos where available.
- **Alerts** show copyable OTPs, payments, bills, train tickets, deliveries and missed calls. Expand for the full SMS. Deleting from an alert gives you eight seconds to undo.
- **Search** handles typos and reordered words. Numbers and codes stay exact.
- **Compose** a draft, schedule a text, choose a SIM or turn on delivery reports.

## Cleanup and privacy

- **Inbox Cleanup** skips starred and archived texts. Review OTPs or filter by business.
- **Set OTP expiry** for standalone codes from 1 hour to 90 days. **New OTPs only** keeps existing texts.
- **Hide notification previews** for selected people or everyone. Hide TextMan in Recents.
- **Lock Archive** with a PIN or your phone’s screen lock.
- **Back up** manually, daily or weekly. Keep one copy or all. Restore from `.folio` or SMS Backup & Restore XML.

<details>
<summary>More screenshots · Business senders, dark mode, setup and backups</summary>

<p align="center">
  <img src="docs/store/sender-names.jpg" width="23%" alt="Transactions grouped by business">
  <img src="docs/store/dark-mode.jpg" width="23%" alt="Conversation in dark mode">
  <img src="docs/store/setup.jpg" width="23%" alt="Live appearance preview during setup">
  <img src="docs/store/backup.jpg" width="23%" alt="Last backup, schedule and retention settings">
</p>

</details>

## Setup

1. Preview Classic and Modern layouts, light and dark modes, accent color and text size.
2. Allow SMS access. Make TextMan your default for alerts, cleanup and restore.
3. Open **Settings** for Inbox Cleanup, Privacy, permissions and your blocklist.

Uninstalling removes local backups. Use **Share backup** to save an unencrypted `.folio` copy elsewhere first.

---

[Build, test and sign](docs/build.md) · [Kotlin and Rust architecture](docs/design.md) · [Sender rules](docs/parity.md#sender-names-and-categories) · [Artwork credits](app/src/main/assets/licenses/sender-logos.md)
