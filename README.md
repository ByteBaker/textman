<p align="center">
  <img src="docs/images/textman.svg" width="72" alt="">
</p>

<h1 align="center">TextMan</h1>

<p align="center">
  A privacy-first SMS app for Android. Free and open source.<br>
  TextMan automatically separates personal texts from transaction alerts and promotions.<br>
  No ads, no account, no internet permission.
</p>

<p align="center">
  <strong>Android 9+ · ARM64 · Preview</strong><br>
  <a href="docs/build.md#try-the-apk-on-a-phone">Install</a> ·
  <a href="docs/readiness.md">Release status</a> ·
  <a href="LICENSE">GPLv3+</a>
</p>

<p align="center">
  <img src="docs/store/inbox.jpg" width="31%" alt="Personal inbox">
  <img src="docs/store/sender-names.jpg" width="31%" alt="Business threads with familiar names and logos">
  <img src="docs/store/otp-copy.jpg" width="31%" alt="One-tap OTP copy and summaries for a payment, a train ticket refund and a delivery">
</p>

- **Categories** · Personal, Transactions, Promotions and Starred. Promotions stay silent.
- **Business threads** group related sender IDs under familiar names and logos.
- **Notifications** let you copy OTPs in one tap. See summaries for payments, bills, train tickets, deliveries and missed calls.
- **Search** handles typos and similar words. Numbers and codes stay exact.

## A clutter-free inbox

- **Business cleanup** · Pick several businesses and review their texts together. Messages from mobile numbers stay out of this list.
- **OTP expiry** · Clear codes yourself or let OTP-only texts expire after an hour, a day or up to 90 days.
- **Starred and archived messages** stay out of both cleanups.

<p align="center">
  <img src="docs/store/business-filter.jpg" width="31%" alt="Filter business texts by Amazon, Flipkart and Myntra">
  <img src="docs/store/business-review.jpg" width="31%" alt="Review matching texts with their original sender IDs before cleanup">
  <img src="docs/store/otp-cleanup.jpg" width="31%" alt="Review OTPs or set them to expire automatically">
</p>

## Privacy

- **Archive lock** · Protect conversations with a separate PIN or your phone’s screen lock.
- **Notification previews** · Hide the text for selected contacts or everyone. You still see who messaged you.
- **Recents** · Hide your inbox when switching apps.

<p align="center">
  <img src="docs/store/archive-lock.jpg" width="31%" alt="Set an Archive PIN or use the phone’s screen lock">
  <img src="docs/store/privacy.jpg" width="31%" alt="A notification from a selected contact shows the name and hides the text">
  <img src="docs/store/recents.jpg" width="31%" alt="Privacy settings with Hide in Recents enabled">
</p>

## User experience

- **Dark mode** · Choose light or dark, or follow your phone’s theme.
- **Live previews** · Try Classic or Modern and see how your accent color and text size look in a conversation.
- **Backup and restore** · Save SMS daily or weekly. Keep all backups or just the latest.

<p align="center">
  <img src="docs/store/dark-mode.jpg" width="31%" alt="Dark mode conversation">
  <img src="docs/store/theme.jpg" width="31%" alt="Theme settings with a live message preview, layout choices and an accent color slider">
  <img src="docs/store/backup.jpg" width="31%" alt="Local backups, XML restore and settings transfer">
</p>

## Setup

- Make TextMan your default SMS app for incoming alerts, cleanup and restore. Contacts access is optional.
- In **Settings → Backup & restore**, export messages and settings as separate XML files. Keep both files private. Uninstalling removes local backups.

---

[Build, test and sign](docs/build.md) · [Architecture](docs/design.md) · [Sender rules](docs/parity.md#sender-names-and-categories) · [Artwork credits](app/src/main/assets/licenses/sender-logos.md)
