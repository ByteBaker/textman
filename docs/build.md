# Build and test from a terminal

Use the repository root for all commands. The current Android build targets
`arm64-v8a` phones running Android 9 or later. The build script supports macOS
and x86-64 Linux. Development has been tested on Apple Silicon.

## Tools

- Install [Rust with rustup](https://rustup.rs/). The repository pins the
  compiler, Rustfmt, Clippy and Android ARM64 target in
  [rust-toolchain.toml](../rust-toolchain.toml).
- Use a [JDK 17](https://adoptium.net/temurin/releases/?version=17) and set
  `JAVA_HOME` to its home. The included Gradle 8.13 wrapper downloads its own
  checksum-pinned distribution. No system Gradle is needed.
- Install the [Android command-line tools](https://developer.android.com/studio#command-line-tools-only)
  under `$ANDROID_HOME/cmdline-tools/latest`. The `bin` and `lib` folders should
  be immediately inside `latest`. Set `ANDROID_HOME` to the SDK directory.
  Install just the platform, build tools, ADB and the native compiler.
  Review the license prompt during setup.

```sh
"$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" --sdk_root="$ANDROID_HOME" \
  'platforms;android-36' 'build-tools;35.0.0' 'platform-tools' 'ndk;28.2.13676358'
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$PATH"
```

If this checkout already contains the private macOS tool directories in
`.tools`, use them instead of downloading a second copy. These are local files
and are excluded from Git.

```sh
export JAVA_HOME="$PWD/.tools/jdk/Contents/Home"
export ANDROID_HOME="$PWD/.tools/android-sdk"
export ANDROID_USER_HOME="$PWD/.tools/android-home"
export GRADLE_USER_HOME="$PWD/.tools/gradle"
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$PATH"
```

The NDK is the largest part of this setup, about 2.8 GiB on the test Mac.
Allow several more GiB for compiler output and dependency caches. The first
build and Robolectric run need internet access. The app operates offline.

## Git hooks and CI

Install [prek](https://prek.j178.dev/) 0.5.5 or later, then run these commands
from the checkout:

```sh
prek install
prek run --all-files
```

The hook checks Rust formatting and catches accidental large files, private
keys, merge markers, case conflicts, broken links, and invalid YAML or TOML.
It runs before commits and does not build the app.

[TextMan CI](../.github/workflows/ci.yml) runs the same hooks, ShellCheck,
actionlint, Rust tests, Android tests and lint, and a verified debug-signed
preview build on pull requests and pushes to `main`. Download the preview
from the run's artifacts. The runner's debug signature may differ from a
locally built preview.

The [dependency audit](../.github/workflows/dependency-audit.yml) checks
`Cargo.lock` with RustSec and the Android preview and release runtime
dependencies with OSV-Scanner. It also runs weekly and on demand. Known
vulnerabilities fail the check. RustSec maintenance warnings remain visible.
When updating Android dependencies, refresh the lockfile and commit it with
the dependency change. [Gradle dependency locking](https://docs.gradle.org/current/userguide/dependency_locking.html) · [OSV-Scanner lockfiles](https://google.github.io/osv-scanner/supported-languages-and-lockfiles/)

```sh
cargo audit
osv-scanner scan source --lockfile app/gradle.lockfile
./gradlew :app:assemblePreview :app:assembleRelease --write-locks
```

To prepare release artifacts in GitHub Actions, run **TextMan CI** from
`main` with **release_candidate** enabled. Once checks pass, the run uploads an
unsigned APK and bundle, the source commit, and SHA-256 checksums. Production
signing and publishing are separate steps.

## Sign a local APK

Set `TEXTMAN_KEYSTORE` to your release keystore's path. Keep the keystore and
its password in private storage and make a secure backup. Use the same release
key and raise `versionCode` for each update. [Android app signing](https://developer.android.com/studio/publish/app-signing)

```sh
./gradlew :app:assembleRelease
unsigned=app/build/outputs/apk/release/app-release-unsigned.apk
signer="$ANDROID_HOME/build-tools/35.0.0/apksigner"
sh scripts/verify-apk.sh "$unsigned"
"$signer" sign --ks "$TEXTMAN_KEYSTORE" --ks-key-alias textman \
  --v4-signing-enabled false --out TextMan.apk "$unsigned"
"$signer" verify --print-certs TextMan.apk
sh scripts/verify-apk.sh TextMan.apk
```

`apksigner` prompts for the keystore password. Share the verified APK. A phone
with a debug-signed TextMan preview needs a fresh install of the signed build.

## Checks

```sh
cargo fmt --all -- --check
cargo clippy --locked --all-targets --all-features -- -D warnings
cargo test --locked
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
./gradlew :app:testPreviewUnitTest :app:lintPreview :app:assemblePreview
./gradlew :app:testTransportUnitTest :app:lintTransport :app:assembleTransport
```

Formatting and Clippy should pass. The Rust suite checks grouping, ambiguous
texts, corrections, duplicate records and malformed input. The Android tests
use Robolectric, the host Rust library, synthetic providers and file picker
results. Each suite should pass, lint should report zero errors and the build
should produce the three APKs under `app/build/outputs/apk/`.

The UI tests render app-window captures in `app/build/reports/folio-screens/`
with synthetic messages. A separate dark-mode check uses a 320 dp phone with
150% text. The folder strip should scroll and conversation actions should
remain reachable. In landscape the setup preview scrolls with its controls.

The eight [store graphics](store/) use full-screen captures from a Moto G45
on Android 15. A separate local test build loaded fictional messages from
memory and requested no SMS or contacts permissions. Capture the whole screen
with Android's status and navigation bars visible, check for private overlays,
then place the screen inside a 1080 × 1920 JPEG. The test data stays out of the
shipped app.

Gradle runs [build-native.sh](../scripts/build-native.sh) before Android
compilation. It builds the host Rust library, generates matching Kotlin
bindings under `app/build` and links the phone library using the NDK.
The native build tracks the effective Rust compiler and Cargo versions.
Use `./gradlew clean` after changing native toolchains or package names.
Keep generated bindings and signing keys out of Git.

Check the signature and alignment of the packaged preview from the same build.

```sh
apk=app/build/outputs/apk/preview/app-preview.apk
"$ANDROID_HOME/build-tools/35.0.0/apksigner" verify "$apk"
sh scripts/verify-apk.sh "$apk"
```

Both APK checks should succeed. The verifier requires the ARM64 organizer and
JNA libraries, checks the APK layout, and checks 16 KB alignment in each native
library. The phone check below exercises the packaged APK.

## Try the APK on a phone

Enable USB debugging and authorize the computer on the phone. Check that
`adb devices -l` reports the intended device as `device`. For several devices,
set `ANDROID_SERIAL` to the chosen serial. Use the optimized **preview** build for
normal phone testing. It runs without the debugger, uses R8 and shares the debug
key and package name with the debug build. Installing one replaces the other
and keeps the app data when built with the same key. Use the debug APK for
breakpoints. Neither is signed for distribution.

```sh
adb shell getprop ro.product.cpu.abilist
adb install -r app/build/outputs/apk/preview/app-preview.apk
adb shell am start -n dev.bytebaker.textman/dev.bytebaker.folio.MainActivity
```

The ABI list must include `arm64-v8a`. Installation should report `Success`.
In the launcher, TextMan should show a centered green tile with two text lines
on a cream background. [Android adaptive icons](https://developer.android.com/develop/ui/compose/system/icon_design_adaptive)
Grant **Allow SMS access** to see real threads. On an empty device, the selected
folder should be empty. With permission denied, the access screen offers a retry
and a file picker. Reopening TextMan after a provider change should show the change
even when the SMS ID and timestamp stay the same. Android restricts SMS access
by installer and distribution channel. [Android SMS permissions](https://developer.android.com/reference/android/Manifest.permission#READ_SMS)

Tap the bottom pencil. The foreground activity should belong to TextMan, and backing
out should preserve a draft. To check the category rules, use test senders with
registered-looking Indian headers and neutral bodies. Confirm a `-P` message in
Promotions, a `-S` message in Transactions, and a numeric sender in Personal.

In **Settings → Theme**, drag the accent spectrum. The thumb and theme should
update as you drag. Release and reopen TextMan. The thumb should return to the
saved color in both Light and Dark.

For a file test, copy the [test-only XML fixture](../crates/organizer/tests/fixtures/inbox.xml)
to a spare device under an unused name. Open it from **Settings → Backup & restore**.
Star a text, close the backup and reopen it. The star should be gone.
A malformed file should leave the previous inbox available.

With disposable SMS, scroll down in Personal and drag halfway to Transactions. Both pages should move with the finger. Release, then swipe back. The same Personal row should be in view. Tap a sender’s avatar and choose **More options → Select all**. The toolbar should show the full selection count and the trash icon, which opens a confirmation. Grant Contacts access and open two numbers saved under one name with different labels. Each row and header should show its own label and SMS history. Type a draft and check that the send icon is visible. Revoke Contacts access and check that the names and labels disappear while the threads stay separate.

For a cold launch check, include enough recent texts from one sender to push an older sender past the first 128 SMS. Let the first sync complete, force-stop TextMan and reopen it from the launcher. Both senders and their full unread counts should appear together. Change an older text in the disposable provider and relaunch. Verify the updated preview wins and no earlier tap marks the replacement read. Revoke SMS access and reopen TextMan. The access prompt should replace the list.

In **Settings → Backup & restore**, back up two synthetic texts. The time and count should survive reopening TextMan. Share to a file destination. On a test phone with one of those texts, restore the file and confirm only one text is added. Repeat and check that both are reported as already present. A file that fails validation should leave the inbox intact. Interrupt a confirmed restore after its first insert, then retry. The inserted text should remain and the retry should add only missing texts.

## Carrier test build

Use a spare ARM64 phone with test SIMs for the carrier tests. The package
`dev.bytebaker.textman.transport` installs alongside the ordinary preview and
has a separate app data directory. It is debug-signed. Test the shared code
and carrier build from the same checkout.

```sh
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
./gradlew :app:testTransportUnitTest :app:lintTransport :app:assembleTransport
adb install -r app/build/outputs/apk/transport/app-transport.apk
```

1. In **TextMan Transport → More options → Settings → Permissions**, open the Android
   default SMS picker. Cancel first. Another app must keep the role. Open it
   again and grant the role on the spare phone. Return to the phone inbox and
   grant SMS read access if prompted.
2. Use **New message**, check the recipient and select the test SIM. Close and
   reopen the draft before sending. At the receiving phone, check the exact
   text and originating number. Repeat with a second SIM and multipart text.
   Check that one local SMS appears per attempt. Confirm **Settings → Sending →
   Delivery reports** starts off. Enable it and repeat. An absent delivery report
   must never show as delivered. An unknown attempt must survive process
   restart and require a deliberate new send. On Android 14, schedule a future
   test SMS, force-stop TextMan and reopen it. Its alarm should be restored for
   the selected time. Cancel the test schedule before the due time.
3. Receive a text after restarting TextMan. Check unread state and subscription
   in the shared SMS provider. Enable notifications under **Settings → Permissions**.
   A promotional SMS must be stored silently.
   Save the test sender as a contact and grant TextMan Contacts access. A regular
   alert should show the saved name and preview. **Mark as read** should update
   the SMS provider. Tap **Delete** then **Undo** within eight seconds. The SMS
   should remain. Repeat without Undo and verify only that row disappears.
   Tap a second sender’s alert and verify it opens the matching text. With the phone
   unlocked and another app open, receive a test OTP. The **OTP alerts**
   notification category should pop up with the sender, code, **Copy** and
   **Delete** when Android allows pop-ups. In the expanded shade, check that the
   full message appears without the separate code line. Copy should preserve
   leading zeros. Verify that Delete offers the same Undo window for OTPs.
   A missed-call SMS with a recognized format should show the saved name or
   caller number and the call time. Expanding it should reveal the original SMS.
   Enable lock-screen notifications and hide sensitive previews in Android
   settings. With the phone locked, a test OTP should show **New message**.
   Unlock the phone to see the code and actions. Denying notification permission
   must still allow incoming SMS to be stored.
4. In **More options → Settings → Inbox Cleanup → Clean up OTPs**, add synthetic
   OTPs of different ages, a message that mentions OTP without giving a code, a
   starred OTP, and an archived OTP. The review should show only the eligible
   code messages as SMS rows. Scroll down, select a code and tap **Delete**.
   The dialog should show the selected count. Cancel should keep the selection.
   Tap **Delete** again and confirm.
   The deleted row should disappear while the neighboring rows stay in place.
   Verify the starred and archived messages still exist in a second SMS app.
   In a disposable inbox, open **Auto-delete OTP-only texts**. Select a duration,
   turn on **New OTPs only** and cancel. The previous schedule should remain.
   Repeat and tap **Save**. Only eligible standalone codes received after enabling
   the setting should expire. Android can delay the scheduled job.
5. In a disposable inbox, add a JioMart text and a Jio Payments Bank text with
   different carrier prefixes and letter case, a text from another business, and
   a text from a phone number. Open **Settings → Inbox Cleanup → Clean up other
   texts**. Select Jio and the other business. Both names should stay above the
   list. The previews should show their original IDs. Apply Jio alone. Select
   the two Jio texts, cancel once, then confirm and verify only those two texts
   were deleted.
6. Open **Settings → Privacy → Notification previews** and choose **Except selected people**.
   Pick a contact through Android or enter a number. The list should contain only
   added numbers. A business sender ID must be rejected. The test contact’s next
   text and OTP should show the sender and **Open inbox to see**. A second sender
   should retain their preview. **Nobody** should redact the second sender too.
   Turn off **SMS notifications** and verify a new text is stored silently.
7. Turn on **Lock Archive** and enter a PIN. Cancel at confirmation and check
   that Archive stays unlocked. Repeat and re-enter the PIN. Archive should
   require that PIN on the next visit. In a second run, choose **Use screen lock**.
   The switch should turn on only after Android confirms the credential.
8. Force-stop and reopen TextMan after leaving a different folder selected. Personal
   should open. Drag from Promotions toward Starred and from Transactions toward
   Personal. The strip should move before release, with each edge pill fully
   visible once the page settles.
9. Add an old six-digit business header without a suffix, a well-formed
   untagged business notice and a delivery authentication code. Verify those SMS
   appear in Promotions or Transactions. A separate personal message and
   promotion from the same phone number should stay in their own folders.
10. On a disposable inbox, open **Settings → Backup & restore**. Automatic
    backup should start off. Choose Daily and then Weekly and verify that the
    selected schedule survives restart. Turn off **Keep latest backup only**
    and back up twice with different SMS counts. Both copies should be available.
    Restore the older one twice. Only missing SMS should be added on the first
    restore, and the second should add none. Turn latest-only back on. After
    a successful backup, only the newest local copy should remain.


All three development variants include the writer and optional default SMS role. When another app holds the role,
Android records the sent text. A default SMS app must record its own sent
messages. The writer checks its role and the selected SIM at dispatch.
[Android SmsManager](https://developer.android.com/reference/android/telephony/SmsManager#sendTextMessage(java.lang.String,java.lang.String,java.lang.String,android.app.PendingIntent,android.app.PendingIntent))
