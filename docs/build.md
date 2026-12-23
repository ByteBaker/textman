# Build and test TextMan

Run commands from the project root on macOS or x86-64 Linux. The preview supports ARM64 phones with Android 9 or later.

[Tools](#tools) · [Checks](#checks) · [Install](#try-the-apk-on-a-phone) · [Carrier tests](#carrier-test-build) · [CI](#git-hooks-and-ci) · [Signing](#sign-a-local-apk)

## Tools

| Tool | Setup |
| --- | --- |
| [Rust](https://rustup.rs/) | Install rustup. The [toolchain file](../rust-toolchain.toml) pins Rust, Rustfmt, Clippy and the Android target. |
| [JDK 17](https://adoptium.net/temurin/releases/?version=17) | Set `JAVA_HOME`. Use the included Gradle wrapper. |
| [Android command-line tools](https://developer.android.com/studio#command-line-tools-only) | Set `ANDROID_HOME`. Put `bin` and `lib` inside `cmdline-tools/latest`. |

Install the SDK packages and review the license prompt.

```sh
"$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" --sdk_root="$ANDROID_HOME" \
  'platforms;android-36' 'build-tools;35.0.0' 'platform-tools' 'ndk;28.2.13676358'
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$PATH"
```

<details>
<summary>Use an existing macOS toolchain in .tools</summary>

```sh
export JAVA_HOME="$PWD/.tools/jdk/Contents/Home"
export ANDROID_HOME="$PWD/.tools/android-sdk"
export ANDROID_USER_HOME="$PWD/.tools/android-home"
export GRADLE_USER_HOME="$PWD/.tools/gradle"
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$PATH"
```

</details>

Allow several GiB for the NDK, compiler output and caches. The first build and test run download dependencies.

## Checks

```sh
cargo fmt --all -- --check
cargo clippy --locked --all-targets --all-features -- -D warnings
cargo test --locked
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
./gradlew :app:testPreviewUnitTest :app:lintPreview :app:assemblePreview
./gradlew :app:testTransportUnitTest :app:lintTransport :app:assembleTransport
```

All tests should pass and lint should report zero errors. APKs appear under `app/build/outputs/apk/`. Gradle [builds Rust and generates Kotlin bindings](../scripts/build-native.sh) before compilation.

| Changed area | Check | Pass condition |
| --- | --- | --- |
| XML | Rust backup tests and `SmsBackupTest` | Large files stream, repeated restores add no duplicates and damaged files leave valid copies intact. Settings need confirmation. |
| Sending | `SmsComposerTest` and `SmsOutboxTest` | Recipients survive rotation. A repeated send or alarm submits each number once. Mixed results remain separate. |
| Inbox | `InboxTest` and `ModernAppearanceTest` | Both layouts show logos. The menu preserves selection. Underlined OTPs copy leading zeros. |
| Alerts | `IncomingSmsTest` | Compact alerts show summaries. Expanded alerts show the original SMS. Private alerts conceal the body. |

The UI suites save synthetic captures to `app/build/reports/folio-screens/`. The [README gallery](store/) combines Moto G45 captures, Android test screens and Android notification views rendered with fictional messages. Check for private overlays before publishing.

For the 720 × 1600 Moto frame, capture the app at 360 × 720 dp at xhdpi. The system bars use the remaining 160 px. Scale captures by width and keep their aspect ratio so circles stay round.

Verify the preview signature, native libraries and 16 KB alignment.

```sh
apk=app/build/outputs/apk/preview/app-preview.apk
"$ANDROID_HOME/build-tools/35.0.0/apksigner" verify "$apk"
sh scripts/verify-apk.sh "$apk"
```

## Try the APK on a phone

Build the preview with `./gradlew :app:assemblePreview`. Enable USB debugging and authorize the computer. If several devices appear, set `ANDROID_SERIAL` to the intended phone. Its ABI list must include `arm64-v8a`.

```sh
adb devices -l
adb shell getprop ro.product.cpu.abilist
adb install -r app/build/outputs/apk/preview/app-preview.apk
adb shell am start -n dev.bytebaker.textman/dev.bytebaker.folio.MainActivity
```

Preview and debug share an app ID. A same-key install preserves app data. Use debug for breakpoints and preview for performance checks.

### Smoke test

Use synthetic messages on a test phone.

| Action | Expected result |
| --- | --- |
| Deny SMS access, then allow it | The access screen offers a retry. Once granted, the list matches Android. An empty inbox has no sample SMS. |
| Open **Settings → Backup & restore → Open SMS backup (XML)** with the [fixture](../crates/organizer/tests/fixtures/inbox.xml) | Star a text, close the file and reopen it. The temporary star disappears. Invalid files leave the previous inbox intact. |
| Swipe between Personal and Starred | Both pages follow the drag. Edge tabs become fully visible. Returning preserves scroll position. |
| Tap an avatar, then **More options → Select all** | The toolbar shows the folder count and Delete. Cancel keeps the selection. |
| Save two labeled numbers under one contact | Each number has its own thread. Revoking Contacts removes names and labels. |
| Open **New message** | Pick a name, tap the empty To area and add another number. Both pills remain visible. Tap × to remove one. Tap the other to edit it. |
| Change theme and accent | The preview updates during the drag. Restart preserves the selection. Known logos appear in both layouts. |
| Cold launch after syncing over 128 texts from one sender | Older senders and unread counts appear together. Editing an older row updates the preview after verification. Revoking SMS access hides the list. |

## Carrier test build

Use a spare ARM64 phone, a disposable inbox and approved test recipients. Carrier charges may apply. The debug-signed `dev.bytebaker.textman.transport` app installs alongside the preview. Both apps access the same Android SMS provider when permitted.

```sh
./gradlew :app:testTransportUnitTest :app:lintTransport :app:assembleTransport
adb install -r app/build/outputs/apk/transport/app-transport.apk
```

| Test | Pass condition |
| --- | --- |
| **Settings → Permissions** | Cancel preserves the default. Granting the SMS role enables incoming delivery. Losing the role stops default-app writes. |
| Send from each SIM | Each recipient gets one separate text from the selected SIM. Check multipart texts and mixed results. Unknown attempts survive restart without retrying. |
| Delivery reports | Off initially. When enabled, only a positive receipt for every part shows Delivered. |
| Schedule and restart | Reopen the app after a force-stop. The alarm returns. Cancel before the deadline and verify nothing sends. |
| Receive and restart | Each message appears once with its SIM and read state intact. Promotions stay silent. Denying notifications still allows receipt. |
| Notification actions | Mark as read updates Android. Undo within eight seconds preserves the SMS. Let the timer expire and only the selected message disappears. |
| OTPs | With pop-ups allowed, check sender, Copy and Delete. Expand for the full text. Tap the underlined code in the thread. Both copy paths preserve leading zeros. |
| Privacy | Hide previews for one contact. Their alerts conceal the body while others retain it. Check Nobody, hidden lock-screen content, Recents and both Archive locks. Canceling setup leaves Archive unlocked. |
| Sorting | Check Indian `-P` and `-S` headers, older promotional IDs and a missed-call notice. A personal chat stays separate from its OTPs. |
| **Inbox Cleanup** | Starred and archived texts stay excluded. Review multiple businesses, check original sender IDs and remove rows without losing scroll position. No mobile numbers appear in business cleanup. |
| OTP expiry | Cancel preserves the schedule. Save with **New OTPs only** and only eligible new codes expire. Android can delay the job. |
| SMS backup | Switch from Daily to Weekly and restart. Keep two copies, share XML and restore twice. Only missing texts return. Latest-only retention clears history after a successful save. |
| Settings transfer | Export, change a preference and import. Cancel keeps the change. Confirm restores the preference and schedules. An SMS file fails validation as settings. |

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
