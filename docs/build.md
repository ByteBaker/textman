# Build TextMan

Build on macOS or x86-64 Linux. The APK supports ARM64 phones running Android 9 or later.

## Build and install

- Install [Rust via rustup](https://rustup.rs/), [JDK 17](https://adoptium.net/temurin/releases/?version=17) and the [Android command-line tools](https://developer.android.com/studio#command-line-tools-only).
- Set `JAVA_HOME` and `ANDROID_HOME`. Run these commands from the project root.

```sh
"$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" --sdk_root="$ANDROID_HOME" \
  'platforms;android-36' 'build-tools;35.0.0' 'platform-tools' 'ndk;28.2.13676358'
./gradlew :app:assemblePreview
```

With USB debugging enabled, connect your phone and authorize it.

```sh
"$ANDROID_HOME/platform-tools/adb" install -r app/build/outputs/apk/preview/app-preview.apk
```

Updates need the same signing key. Local and CI builds can use different debug keys. [Export your data](../README.md#setup) before uninstalling.

## Checks

[Install prek](https://prek.j178.dev/) 0.5.5 or later. Run `prek install` once to enable commit hooks.

```sh
prek run --all-files
cargo clippy --locked --all-targets --all-features -- -D warnings
cargo test --locked
./gradlew :app:testDebugUnitTest :app:testPreviewUnitTest :app:testTransportUnitTest \
  :app:lintDebug :app:lintPreview :app:lintTransport
```

[CI](../.github/workflows/ci.yml) also runs a [dependency audit](../.github/workflows/dependency-audit.yml).

| Before release | Pass condition |
| --- | --- |
| Inbox | On Android 9 and a current device, swipe through all folders with Battery Saver on. Tabs follow the drag and lists keep their scroll positions. |
| Carrier | On a test phone, send from each SIM. Each recipient gets one copy. Verify multipart delivery reports and scheduled sends after restart. |
| Privacy and cleanup | Hidden previews conceal the message. Both Archive locks work. Cleanup excludes starred and archived texts. |
| Restore | Import both XML files on a second phone. Settings return. The number of SMS added matches the preview. A second restore shows **Already up to date**. |

Use fictional data for screenshots. For the 720 × 1600 Moto frame, capture at 360 × 720 dp at xhdpi and preserve the aspect ratio.

## Sign a release

- Set `TEXTMAN_KEYSTORE` to your keystore path. Back up the keystore and password privately.
- Reuse the key and increase `versionCode` for every update.

```sh
./gradlew :app:assembleRelease
signer="$ANDROID_HOME/build-tools/35.0.0/apksigner"
"$signer" sign --ks "$TEXTMAN_KEYSTORE" --ks-key-alias textman \
  --v4-signing-enabled false --out TextMan.apk app/build/outputs/apk/release/app-release-unsigned.apk
"$signer" verify --print-certs TextMan.apk
sh scripts/verify-apk.sh TextMan.apk
```

For an unsigned APK and app bundle, run **TextMan CI** on `main` with `release_candidate` enabled.
