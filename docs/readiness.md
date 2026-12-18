# Release readiness and performance

TextMan has an ARM64 preview for Android 9 and later. The preview uses a debug signing key. For current features, build commands and reference research, see the [README](../README.md), [build guide](build.md) and [SMS Organizer comparison](parity.md#v2-navigation-and-message-actions).

## Repository structure

| Path | Responsibility |
| --- | --- |
| [`app/`](../app) | One Gradle module for the Compose screens, Android permissions, SMS provider, local database and backup flows. Its [`transport/`](../app/src/main/java/dev/bytebaker/folio/transport) package owns carrier delivery, sending, drafts and notifications. The preview and carrier test APKs share this code. |
| [`crates/organizer/`](../crates/organizer) | Rust rules for categorization, grouping, search, cleanup and XML import. The crate has its own tests and synthetic fixtures. |
| [`scripts/`](../scripts) and [`gradle/`](../gradle) | The native build generates Kotlin bindings and builds the host and phone libraries from the same Rust source. Gradle builds the APKs. The wrapper checksum, Android SDK and NDK versions, and Cargo lockfile are checked in. Generated files and local tools stay out of Git. |
| [`app/src/test/`](../app/src/test) and [`docs/`](.) | Robolectric tests exercise Android flows with disposable providers. The docs cover architecture, build setup, and device checks. Carrier and system UI checks are manual. |

Keep the single Android module and single Rust crate for the first release. The Android package is fairly flat, especially around the inbox, cleanup, and privacy settings. Move related code and tests into feature packages when those areas next change. A package move is optional for the first release.

TextMan uses `dev.bytebaker.textman` (and `dev.bytebaker.textman.transport` for carrier testing). Android installs it separately from the old `dev.bytebaker.folio` preview. Grant SMS access in the new app to read the existing phone inbox. Drafts and settings are stored in the old preview. Shared `.folio` backups remain readable. [Android application IDs](https://developer.android.com/build/configure-app-module#set-the-application-id)

## Release build audit

`:app:assembleRelease`, `:app:bundleRelease` and `:app:lintRelease` passed locally. The APK and bundle are unsigned. The release APK is ARM64 only. Its APK alignment and all three bundled shared libraries passed the 16 KB alignment checks. Runtime testing on a 16 KB device is pending. Release lint reported zero errors and 21 warnings, including two API-level warnings to review against Android 9. [Android 16 KB guidance](https://developer.android.com/guide/practices/page-sizes)

The repository includes [GitHub Actions checks and release candidate builds](build.md#git-hooks-and-ci). The terminal build was verified on Apple Silicon. A hosted Linux run and tests of an installed, production-signed build are still pending.

## First release checklist

Work through these in order. Pick the distribution channel before choosing the production signing key.

1. **Set up production packaging and upgrades.** The `release` build type has no production signing setup. The optimized preview applies R8 rules for the generated Rust bindings and JNA. Give the production build the same coverage and keep signing secrets outside the repo. Decide how existing debug-preview users migrate and publish the instructions. A different package ID creates a separate install. An update under the same package ID needs a compatible signing key. [Android app signing](https://developer.android.com/studio/publish/app-signing)
2. **Verify the permissions flow for the chosen channel.** The preview may ask for SMS access before it holds the default SMS role. For Google Play’s default-handler path, require the role before requesting restricted SMS access and stop using that access on role loss. Submit the permission declaration and document the SMS-only scope, offline access and backup sharing in the public listing and privacy policy. For direct APK distribution, verify that the regular installer on supported phones grants the access needed when users choose TextMan as default. [Google Play SMS policy](https://support.google.com/googleplay/android-developer/answer/16558241?hl=en) · [Permission declarations](https://support.google.com/googleplay/android-developer/answer/9214102?hl=en)
3. **Verify the first hosted build.** Confirm the pinned Rust toolchain, dependency audits, Android checks and ARM64 packaging pass on the Linux runner. Run the manual candidate build and verify its checksums against the downloaded files. Publish the source revision and third-party notices with the release. [Build checks](build.md#checks) · [Android 16 KB guidance](https://developer.android.com/guide/practices/page-sizes)
4. **Verify the signed build on phones.** Use the [carrier test checklist](build.md#carrier-test-build) on a disposable line, and cover Android 9 and a current Android version. Check the first install, same-key update, role change, both sending SIMs, receive after restart, real share and restore, Archive lock, OTP visibility on a locked phone, and notification actions. Repeat the large inbox and long conversation measurements on the same device with the same fixture.

| Check | Pass condition |
| --- | --- |
| Focused unit tests | Extend the existing role and inbox tests when the permission flow changes. Confirm the restricted SMS prompt follows role selection and data access stops when the role is lost. The backup and draft notification tests cover the name change and the existing backup format. Signing and device behavior are checked on artifacts and phones. |
| Regression and build | From a clean checkout, Rust and Android suites pass, lint reports zero errors, and the release APK or bundle carries the expected package, build version and signing identity. The packaged native libraries meet the 16 KB checks. Check APK labels with `aapt2 dump badging`. The preview says TextMan, and the carrier build says TextMan Transport. |
| Normal app use | Install through the chosen channel, open the inbox and grant access through system settings. Test SMS arrive once, send from the chosen SIM, and reflect notification actions in the inbox. An upgrade keeps settings and drafts. An older backup restores missing messages once. A cold launch shows a complete folder, and swiping and opening a long thread do not regress against the measured preview. |

## Historical measurements

These results describe the named builds, test data and devices. Earlier builds used the Folio name.

### Folder swipes and the local inbox, 17 December 2026

On the Moto G45, each run began on Personal after the inbox settled. We reset Android’s `dumpsys gfxinfo dev.bytebaker.folio` counters and alternated eight 350 ms swipes between Personal and Transactions, with 330 ms between gestures. The table uses the first aggregate section of each report. The old gesture painted only at release, so the runs have very different frame counts.

| Build and gesture | Slow frames / total | p95 | p99 |
| --- | ---: | ---: | ---: |
| Debug, switch on release | 8 / 33 | 89 ms | 93 ms |
| Debug, pager with one adjacent page | 44 / 538 | 32 ms | 129 ms |
| Debug, four lazy viewports | 64 / 576 | 23 ms | 69 ms |
| Same debug build, repeat | 25 / 630 | 19 ms | 57 ms |
| Optimized preview, four viewports with tab selection updates isolated | 1 / 704 | 8 ms | 10 ms |
| Same preview, repeat | 0 / 720 | 7 ms | 9 ms |

The optimized APK uses R8 and runs without the debugger. The last step also changed how the tab strip observes the pager. These runs measure the combined effect. A separate on-device check saw the selected tab change from Personal to Transactions and back with identical visible Personal senders on return. A Compose test holds a finger down, checks both page positions, releases and opens the destination conversation. Device results cover this phone and inbox only. [Compose performance guidance](https://developer.android.com/develop/ui/compose/performance)

After initial synchronization, four force-stop and launcher starts per build produced these medians. Initial display uses `am start -W`. Complete list uses the activity’s fully drawn event. That event can precede full validation against Android. Taps wait for validation. These times exclude initial installation and the first build of the index.

| Build | First frame | Complete folder visible |
| --- | ---: | ---: |
| Debug, full scan before display | 1,143 ms | 2,398 ms |
| Debug, version 8 mirror and first pager | 1,175 ms | 1,385 ms |
| Optimized preview with version 8 mirror | 308 ms | 345 ms |

The preview returned from Home in a median of 62 ms. The previous partial preview could show only a few senders, so its fully drawn value is a different endpoint. With a paused test provider, a first sync showed no subset while a restart returned all previously synchronized categories and counts. Tests also changed an older SMS under the same ID and checked that tapping its old preview could not mark the replacement read.

On an ARM64 Mac, a Robolectric API 34 test used 250 senders and mixed synthetic English messages with the host debug Rust library. It compared all 500 summary rows and alternated three warm-up pairs and nine measured pairs. At 10,000 texts the median provider read, new Rust inbox and folder queries took 98.0 ms. Reading the saved summaries took 6.5 ms. At 50,000 texts those medians were 487.6 ms and 10.0 ms. The SQLite timings include opening and closing the database. They exclude rendering, provider verification and background writes.

An earlier refresh probe with the same fixture compared the original reader and Rust rules against digest checks and reuse of unchanged classifications. At 50,000 texts the worker medians went from 421.6 to 114.3 ms for a duplicate notification, 416.3 to 204.0 ms for an arrival and 415.4 to 312.0 ms for an older edit. The older edit requires a second scan. These separate host runs exclude the subsequent SQLite update.

The backup test restored 10,000 synthetic messages from a 12,988,948-byte file. Other tests covered retries, duplicate timestamps, damaged input, role loss, read-only sharing and protected OTPs. No private texts were deleted, exported or restored on the Moto during this check. Actual carrier delivery, third-party share targets and a restore to a real default SMS provider still need a disposable test line.

### Early V2 preview verification, 17 December 2026

On the Moto G45, the earlier V2 build opened the local writer from the
bottom pencil. The reference button measured 98 × 98 px and the Folio
touch target matched its size and horizontal position, with a one-pixel
vertical difference. A synthetic 280-dpi layout test checks the corrected
140 px conversation-row pitch. Those builds shared the writer and message list.
The check covered opening the writer and checking its layout.

Three debug cold starts through the same explicit activity command produced
median time to initial display of 973 ms on `ba3600e` and 1,265 ms on a V2
integration build. Returning from Home via that command measured 106 ms and
177 ms respectively. One of the three V2 accessibility snapshots contained
no sender rows at the sampling point. The earlier build did not report
fully drawn, so these values measure only the initial frame.

The early V2 reader could publish a bounded recent page before completing the full
history. On a separate cold trace, ART class verification occupied 323 ms
during the first 815 ms main-thread traversal. The first provider read
began near the end of that interval. The phone locked during the trace.
Release-build measurements with matched ART compilation and a visible real
conversation are needed before claiming a faster launch.
[Android startup metrics](https://developer.android.com/topic/performance/issues/launch-time)


### Folder query baseline, 16 December 2026

The decision review used `b173688`, before the persistent inbox index and current native writer. It measured latency at the organizer and binding boundaries separately from the phone.

**Timing evidence.** A release-profile Rust probe on an ARM64 Mac used synthetic personal, receipt and sale texts, interleaved across senders. After warming the rules, it made 120 round-robin, unfiltered folder queries and seven same-data rebuilds per workload.

| SMS / senders | Folder lookup p95 | Full rebuild median |
| --- | ---: | ---: |
| 10,000 / 500 | 0.23 ms | 3.58 ms |
| 50,000 / 2,000 | 0.73 ms | 16.44 ms |
| 50,000 / 10,000 | 2.62 ms | 16.76 ms |

A second probe used the generated Kotlin bindings through JNA on the same Mac. At 50k SMS and 2,000 senders, it returned 2,000 rows in 0.91 ms at p95 and rebuilt the snapshot in 28.19 ms at median. Both probes exclude the phone provider, worker queue, Android runtime and screen rendering. The implementation measurements below cover Folio on the Moto. Microsoft’s own latency remains unmeasured. The Android APK already ships a release-built Rust library, including in the debug preview. [Native build](../scripts/build-native.sh)

### Folder cache and device results, 16 December 2026

That build kept three unfiltered folder summaries. A visited
folder keeps its scroll and visible layout until its data, source or filters
change. Rust still opens the full history when the user selects a match.
The Android worker prepares all three summaries for a provider refresh and
compares full rows. An unchanged row list can keep its current layout. A changed
list becomes visible with its new snapshot. No second persistent inbox is
needed.

The Moto G45 ran a profileable ARM64 build with the production activity,
Compose controls and Rust organizer. A separate package supplied synthetic
histories of 10,000 texts from 500 senders and 50,000 from 2,000 senders.
The test sent Android input to the three tabs in rotation. After three initial
visits, it recorded 30 switches per case from finger release to frame
submission. Refresh cases also issued a provider change notification around
each switch. They exercise a repeated notification on the same data. A
separate 50k test changed the body under the original ID, sender and
timestamp and observed the new text in the correct folder.

| History and condition | Previous correct rows p95 | Updated correct rows p95 |
| --- | ---: | ---: |
| 10k, warm | 123 ms | 58 ms |
| 10k, during refresh | 226 ms | 60 ms |
| 50k, warm | 125 ms | 48 ms |
| 50k, during refresh | 638 ms | 69 ms |

The adaptive display reported 90–120 Hz during testing. All four cases met
the 100 ms target for warm correct-row submission. First visits to an
unvisited folder took about 109–140 ms. Selected-tab feedback still exceeds
two display frames at p95. Matched display presentation timestamps were
available for 12–17 of the 30 events in each final run, with p95 values of
55–78 ms in those subsets. Under refresh the highest sampled process PSS
was 117 MiB at 10k and 191 MiB at 50k. This samples the process during a run
and can miss its absolute memory peak.

The dense two-line inbox at 390 × 844 dp shows eight complete sender rows,
up from seven. Compact shows twelve. On the Moto, a synthetic marker was
visible in the normal Recents thumbnail. After enabling **Hide in Recents**
and relaunching, the marker stayed visible inside Folio and disappeared from
the thumbnail. An Android 9 framework test checked the screenshot-blocking
fallback.

One authorized SMS was sent from **Folio → New message** through the
installed Microsoft composer. The blank handoff exposed a Microsoft
1306.0.1 quirk that created an empty recipient chip. The corrected handoff
opens the resolved blank composer with no URI. International replies encode
the plus sign. The live test checked a single exact recipient before sending.
Android recorded one sent and one incoming copy of the test body. Both
appeared in the Folio thread after returning. The carrier supplied no separate
delivery report.
