# Build and test from a terminal

Use the repository root for all commands. The current Android build targets
`arm64-v8a` phones running Android 9 or later. The build script supports macOS
and x86-64 Linux. Development has been tested on Apple Silicon.

## Tools

- Install [Rust with rustup](https://rustup.rs/) on stable. The first build
  used Rust 1.100.0. Add the Android standard library with
  `rustup target add aarch64-linux-android`.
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

The UI tests also render the inbox and conversation in
`app/build/reports/folio-screens/`. The light captures use a 390 dp phone.
The dark captures use a 320 dp phone with 150% text. On a narrow display,
the folder strip should scroll and conversation controls should remain reachable.
Long-press a test message to expose its star action.

Gradle runs [build-native.sh](../scripts/build-native.sh) before Android
compilation. It builds the host Rust library, generates matching Kotlin
bindings under `app/build` and links the phone library using the NDK.
The native build tracks the effective Rust compiler and Cargo versions.
Use `./gradlew clean` after changing native toolchains or package names.
Keep generated bindings and signing keys out of Git.

Check the packaged preview from the same build. The host directory is
`darwin-x86_64` on macOS or `linux-x86_64` on Linux.

```sh
apk=app/build/outputs/apk/preview/app-preview.apk
tools="$ANDROID_HOME/build-tools/35.0.0"
ndk_host=darwin-x86_64
llvm="$ANDROID_HOME/ndk/28.2.13676358/toolchains/llvm/prebuilt/$ndk_host/bin"
native_check=$(mktemp -d)
"$tools/apksigner" verify "$apk"
"$tools/zipalign" -c -P 16 4 "$apk"
unzip -q "$apk" 'lib/arm64-v8a/*.so' -d "$native_check"
for lib in "$native_check"/lib/arm64-v8a/*.so; do
  "$llvm/llvm-objdump" -p "$lib" | awk '/LOAD/ { print }'
done
```

Both APK checks should succeed. Each ELF `LOAD` segment should show alignment
of `2**14` or greater. The host tests exercise the shared code and each
variant's resources. The phone check below exercises the packaged APK.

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
   Check that one local SMS appears per attempt. An absent delivery report
   must never show as delivered. An unknown attempt must survive process
   restart and require a deliberate new send. On Android 14, schedule a future
   test SMS, force-stop TextMan and reopen it. Its alarm should be restored for
   the selected time. Cancel the test schedule before the due time.
3. Receive a text after restarting TextMan. Check unread state and subscription
   in the shared SMS provider. Enable notifications under **Settings → Permissions**.
   A promotional SMS must be stored silently.
   Save the test sender as a contact and grant TextMan Contacts access. A regular
   alert should show the saved name and preview. **Mark as read** should update
   the SMS provider. **Delete** should ask for confirmation. On an unlocked
   phone, an OTP alert should show the sender, code, **Copy** and **Delete**.
   Expand it to see the body. Copy should preserve the leading zeros and Delete
   should remove only that OTP without a prompt. The OTP alert stays hidden
   on the lock screen. Denying notification permission must still allow incoming
   SMS to be stored.
4. In **More options → Settings → Inbox Cleanup → Clean up OTPs**, add synthetic
   OTPs of different ages, a message that mentions OTP without giving a code, a
   starred OTP, and an archived OTP. The review should show only the eligible
   code messages as SMS rows. Scroll down, select a code, cancel once, then confirm.
   The deleted row should disappear while the neighboring rows stay in place.
   Verify the starred and archived messages still exist in a second SMS app.
   In a disposable inbox, enable a cutoff and verify that automatic cleanup only
   deletes eligible standalone codes at that age.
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


All three development variants include the writer and optional default SMS role. When another app holds the role,
Android records the sent text. A default SMS app must record its own sent
messages. The writer checks its role and the selected SIM at dispatch.
[Android SmsManager](https://developer.android.com/reference/android/telephony/SmsManager#sendTextMessage(java.lang.String,java.lang.String,java.lang.String,android.app.PendingIntent,android.app.PendingIntent))
