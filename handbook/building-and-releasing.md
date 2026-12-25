# Building, testing and releasing

## What you need

| For | Tools |
|---|---|
| `core` tests | JDK 17 or newer, Gradle 8.14.x (no wrapper is checked in; CI uses 8.14.3) |
| The app | The above plus the Android SDK with platform 36 and matching build-tools. Android Gradle Plugin 8.11.1, Kotlin 2.1.21, Paparazzi 2.0.0-alpha02 (versions in the root `build.gradle.kts`) |
| Firmware host tests | A C compiler (`cc`), `make`, Python 3 |
| Firmware size estimate | `clang` and `llvm-size` (`make -C firmware size`) |
| A firmware image | The Renesas SDK6, `arm-none-eabi-gcc`, Python `unicorn`, ring memory dumps ([firmware-guide.md](firmware-guide.md#building-an-image)) |

Point Gradle at the SDK with `local.properties` (`sdk.dir=/path/to/sdk`) or `ANDROID_HOME`. On a machine with no
Android Studio, install the SDK with Google's command-line tools (`sdkmanager "platforms;android-36" "platform-tools"`; the build
downloads the build-tools it wants).

## Commands

```
gradle :core:test                    # about 40 test classes: decoding against real captures, the pager, a full sync
                                     # against RingSimulator, sleep, analytics, the firmware sender against a model receiver
make -C firmware test                # firmware core, update receiver, trial boot, compile check of the application
gradle :app:testDebugUnitTest        # app tests: RingSession, Insights, exports, database (Robolectric)
gradle :app:verifyPaparazziDebug     # screens against the reference images
gradle :app:recordPaparazziDebug     # re-record the reference images
gradle :app:assembleRelease          # app/build/outputs/apk/release/ (signed only if you supplied a key)
gradle :app:assembleUsb              # the debuggable testing build
gradle :app:lintDebug                # informs, never fails the build
```

CI runs: `make -C firmware test`, then
`gradle :core:test :app:verifyPaparazziDebug :app:assembleRelease :app:lintDebug`.

## Screenshot tests

`ScreensTest` renders every screen on the JVM with four weeks of synthetic data, light and dark, and compares with
`app/src/test/snapshots/images`. They are the design review: a reviewer can see a change without a phone.

- After a deliberate change, run `recordPaparazziDebug` and commit the changed images with the code.
- Recording rewrites **every** PNG, and most differ only in metadata. Commit only the images whose pixels changed
  (compare in RGB; an alpha-aware diff can miss changes) and restore the rest, or the pull request drowns in noise.
- Rendering differs slightly between machines. If your local recording disagrees with CI on images you did not
  touch, record on CI instead: a throwaway branch whose workflow runs `recordPaparazziDebug` and uploads the images
  as an artifact, then commit those.
- After changing a drawable, add `--rerun-tasks` or Paparazzi may serve a stale one.

## Known build traps

- **Maven Central rate limits.** A burst of downloads can be answered with HTTP 429. Wait and retry; it is not your
  change.
- **Robolectric's Android jar** is fetched through Gradle (see `robolectricAndroid` in `app/build.gradle.kts`) so
  it is cached like any dependency. Offline machines can pass `-Probolectric.deps=<folder>`.
- **A restricted or offline environment** (many agent sandboxes) can usually run `:core:test` and
  `make -C firmware test` and nothing else. That covers most logic changes; let CI do the Android build.
- **Health Connect's client library** needs `compileSdk` 36 or newer.
- **Do not add a committed signing key or a key fallback** to `app/build.gradle.kts`. Unsigned is the right outcome
  when no key is supplied.

## Continuous integration and releases

One workflow, `.github/workflows/build.yml`:

| Event | Result |
|---|---|
| Pull request | Tests, screenshots, build. No signing key is given to pull requests, so no APK is published |
| Push to `main` | The same, plus a **pre-release** named "test build", tag `v1.0.<run number>`. The app's update check and Obtainium ignore pre-releases |
| Actions › Build Panko › Run workflow, with notes | A **release** marked Latest. This is what users are told about |

Version numbers come from the workflow run number: `versionName` 1.0.N, `versionCode` 10,000 + N. A manual run
started right after a merge can get a lower number than the push build that is still queued; that is harmless but
looks odd, so let the push build finish first.

Release notes are plain language, a line or two per change, written for wearers. If the release carries new ring
firmware, say what the ring will do differently.

**Signing.** One permanent key signs every release, which is what lets a new build install over the old one and keep
its data. It lives only in the repository's Actions secrets (`PANKO_KEYSTORE_B64`, `PANKO_STORE_PASSWORD`,
`PANKO_KEY_PASSWORD`; alias `panko`). A local build reads `panko.keystore`, `panko.storePassword` and
`panko.keyPassword` from `~/.gradle/gradle.properties`. Nobody but the maintainer has the key; a build signed with
any other key cannot install over an official one (Android refuses, and the only way across is uninstall and
restore from an export).

**The update check.** `UpdateCheck.kt` asks `api.github.com/repos/drjozd/panko/releases/latest` once a day, compares
with `core/.../AppUpdate.kt`, and posts one notification per new version. It downloads nothing by itself. It is the
app's only network use.

**The website.** `docs/` is served by GitHub Pages: the landing page, the privacy notice and the user agreement. If
a change alters what the app collects, sends or stores, update the privacy notice in the same pull request.

## Running your own fork

The licence allows it; the names do not come with it. To publish your own builds:

1. Change `applicationId` in `app/build.gradle.kts` (and the hardcoded package in `FirmwareLibrary`'s folder note,
   the debug broadcast action in `RingService`, and any `io.usucap.panko` strings a search finds), so your app can
   sit beside the original instead of fighting it for the ring.
2. Use your own app name and icon. "Panko", the Panko logo and "UsuCap.io" are not licensed (NOTICE).
3. Make your own signing key (`keytool -genkeypair -alias panko …` or your alias, then change `keyAlias`), keep it
   out of the repository, and add the three secrets to your fork. Back the key up: lose it and your users can never
   update again.
4. Point `UpdateCheck.LATEST_API` and `RELEASES_PAGE` at your repository, or remove the check.
5. Replace the contact address, the privacy notice and the user agreement with your own.
6. Keep `LICENSE` and `NOTICE`, and say what you changed.

Firmware is easier: it carries no identity. A fork's firmware installs on any ring the original's does, and the
other way round. If you change the protocol, use a new `b0` capability bit so apps can tell.

## Trying a change on a real ring

1. Build and install your APK (your own id, or over a build with the same key).
2. Force-stop every other app that knows the ring, including the vendor's.
3. For firmware: `adb push Panko_Ring_1_2xx_SUOTA.bin /sdcard/Android/data/<your app id>/files/firmware/` and open
   the app. It offers the file if the version is newer than the ring's. Get the ring owner's yes first.
4. Ring › Developer shows every packet. `b0` says which build is running, `b2` whether the sensors answer.

Note for anyone distributing APKs: Google is phasing in "developer verification" for apps installed outside Play on
certified Android devices (first countries in late 2026, more in 2027). Installs over `adb` are exempt. Check
Google's current rules; a fork that hands out APKs will need its own registration.
