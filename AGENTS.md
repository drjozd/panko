# Working on Panko (for coding agents and the people driving them)

Panko is an Android app and a replacement firmware for the Kmart Anko smart ring (a "JRing"-family ring on a Renesas
DA14535). This file is the starting point for an agent picking the project up cold. The long-form knowledge is in
[`handbook/`](handbook/README.md); the user-facing overview is [`README.md`](README.md).

## Read this first

| You want to | Read |
|---|---|
| Understand the ring: chip, sensors, pins, flash, model codes | [handbook/ring-hardware.md](handbook/ring-hardware.md) |
| Talk to a ring on its original firmware | [handbook/stock-protocol.md](handbook/stock-protocol.md) |
| Talk to a ring on Panko firmware (`b0`–`bc` commands) | [firmware/docs/protocol.md](firmware/docs/protocol.md) |
| Change the app | [handbook/app-guide.md](handbook/app-guide.md) |
| Change, build or flash the firmware | [handbook/firmware-guide.md](handbook/firmware-guide.md), then [firmware/image/README.md](firmware/image/README.md) and [firmware/docs/update-path.md](firmware/docs/update-path.md) |
| Build, test, sign, release, or run your own fork | [handbook/building-and-releasing.md](handbook/building-and-releasing.md) |
| Know what the numbers are worth, and what has been tried | [handbook/health-signals-and-limits.md](handbook/health-signals-and-limits.md) |

## The project in one paragraph

`core/` is pure Kotlin with no Android in it: the ring protocol, every health calculation, a ring simulator and a
synthetic person. `app/` is the Android app (Compose, one SQLite file, a foreground service that owns the Bluetooth
link). `firmware/` is the ring firmware: portable C in `firmware/core` that is tested on a computer, and the DA14535
image in `firmware/image` that needs the Renesas SDK to build. The built firmware ships inside the app
(`app/src/main/assets/firmware/`) and the app flashes it over Bluetooth. Everything runs without a ring: the app has a
simulated ring, and the firmware has host tests and a whole-ring emulator.

## Commands that work without a ring or a phone

```
gradle :core:test                     # protocol, sync, sleep, analytics, firmware-file checks (JDK 17+, no Android SDK)
make -C firmware test                 # firmware core, update receiver, trial boot (any C compiler + python3)
gradle :app:verifyPaparazziDebug      # every screen against its reference image (needs the Android SDK)
gradle :app:assembleRelease           # the APK (unsigned unless you supply a key)
```

There is no Gradle wrapper in the repository: install Gradle 8.14.x (CI uses 8.14.3). Details and known build traps:
[handbook/building-and-releasing.md](handbook/building-and-releasing.md).

## Rules that keep rings alive

A ring has no reset button, no debug port you can reach without destroying it, and one firmware slot. A bad flash is
a dead ring. One was killed this way in November 2026; the safeguards below exist because of it.

1. **Never flash an image that did not pass the boot test.** `firmware/image/tools/build_image.py` refuses to produce
   one, unless you pass `--skip-emulator`, and such an image must never go on a ring.
2. **Never write flash below 0x10000** (the bootloader and the factory image), and never write the image slot
   0x10000–0x1BFFF outside the install step. The flash driver enforces this; do not loosen it.
3. **Do not change the update path casually.** `pk_suota.c`, `pk_flash.c`, `pk_trial.c`, the linker placement in
   `sdk_build.py` (code must start at RAM 0x07fc0130) and the 64-byte header are what make every later build
   recoverable. Any change there needs the host tests, the emulator boot test and the trial-boot fallback test.
4. **Keep the trial boot and the `b9 46 41 43` escape hatch.** They are the way back to factory firmware.
5. **Header + code must stay at or under 49,152 bytes**, and the retained RAM under `CFG_RET_DATA_SIZE` (2,800 bytes).
   1.225 is 37,200 bytes; up to 1.222 both were nearly full, so measure before adding.
6. **Never send stock command `0e`** (device mode, includes a factory reset) or `53`, `54`. `Commands.isDangerous`
   lists them and the in-app console refuses them.
7. **Ask the ring's owner before every flash.** It is their ring; say what the build changes and whether it has run
   on a ring before.
8. **A ring that reports a model code Panko has not been tested on gets a warning, not a silent flash**
   (`RingModel.TESTED` in `core/.../Suota.kt`). Add a code only after a ring with that code has run the firmware.

## Rules for the repository

- **No personal data.** No real names, ring Bluetooth addresses, phone or computer paths, email addresses other than
  the project contact, or anybody's health readings in code, tests, fixtures, screenshots, commit messages or docs.
  Fixtures use made-up people (`SyntheticLife`) and addresses like `02:00:00:00:00:01`. Recordings in
  `firmware/tests/data` are raw sensor counts with no identity attached; keep new ones that way.
- **No third-party material.** The Renesas SDK, the chip's ROM, the vendor bootloader, the stock firmware and the
  vendor app are not in the repository and must not be added. The docs say how to obtain or produce them. The Renesas
  configuration headers in `firmware/image/src/config` are the one exception and keep Renesas' licence
  ([NOTICE](NOTICE)).
- **Licence:** Apache 2.0. The names Panko and UsuCap.io and the Panko logo are not licensed. A fork that publishes
  builds must use its own name, icon, application id and signing key
  ([handbook/building-and-releasing.md](handbook/building-and-releasing.md#running-your-own-fork)).
- **Not a medical device.** Do not add wording that diagnoses, and keep the honest-limits text when you touch a screen
  that shows an estimate.
- **The app talks to the internet for one thing only:** a daily GET of the GitHub "latest release" for this repository
  (`UpdateCheck.kt`). The privacy notice in `docs/privacy.html` says so. If you add any other network use, that notice
  and the user agreement must change in the same pull request.
- `docs/` is the public website (GitHub Pages: user agreement, privacy notice). Developer documentation goes in
  `handbook/` or `firmware/docs/`, not there.

## How changes are expected to look

- Logic that can be wrong about someone's body goes in `core/` with a unit test. Screens never touch the database;
  they render plain state built by `Insights`.
- A changed screen needs its Paparazzi reference images re-recorded (`gradle :app:recordPaparazziDebug`), and only the
  images whose pixels changed committed. CI fails on a mismatch.
- A firmware behaviour change needs: a host test in `firmware/tests`, a version bump (`FW_VERSION` in `pk_app.c`),
  an entry in `firmware/docs/protocol.md`, the built `.bin` plus a same-named `.txt` of plain-language notes in
  `app/src/main/assets/firmware/` (replace the old `.bin`), and the app side if a packet changed.
- Wire formats are additive. Old apps must keep working against new firmware and the other way round: new fields go
  in bytes that were zero, new commands in the `b0`–`bf` range, new capabilities behind a `b0` caps bit.
- Plain language in everything a wearer reads. No jargon in the UI or in firmware update notes.
- Every push to `main` publishes a pre-release test build. Only a manual run of the workflow makes a release that
  users are told about. Do not trigger a release, merge, or flash on someone's behalf without their say-so.

## State of things (30 December 2026)

- Ring firmware on `main`: 1.225 (ring spells were removed in 1.223). The latest app release is on the
  [releases page](https://github.com/drjozd/panko/releases/latest).
- Firmware has run on rings reporting model codes 0058 and 0056. Other codes are flashed only after a warning.
- Known gaps and ideas worth picking up are listed at the end of
  [handbook/health-signals-and-limits.md](handbook/health-signals-and-limits.md).

Contact: hello@usucap.io, or open an issue.
