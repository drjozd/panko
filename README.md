# Panko

A replacement for the JRing app for the Anko (Kmart) smart ring and its 56ff-protocol siblings.
Your ring, your data: no account, no cloud, everything in one SQLite file on the phone.

## Install

You need an Android phone (Android 10 or newer) and a Kmart Anko smart ring. Panko isn't on Google Play: you install it
from this page, and it then tells you about updates by itself.

1. **Free the ring.** If JRing is on your phone, uninstall it (or force-stop it). The ring talks to one app at a time.
2. **Download Panko.** On your phone, open [the latest release](https://github.com/drjozd/panko/releases/latest) and
   tap the file ending in `.apk` under Assets.
3. **Allow the install.** Android asks whether your browser may install apps: tap Settings, switch on "Allow from this
   source", then go back. If Play Protect says it doesn't know the app, tap More details › Install anyway. (It says that
   about every app that isn't from the Play Store.)
4. **Set it up.** Open Panko. A short welcome walks you through permissions, finding your ring and a few details about
   you (age, height, weight) for the calorie and fitness maths. No account, nothing to sign up for.
5. **Keep the ring close for the first sync.** It pulls in what the ring has stored and can take a few minutes. After
   that Panko syncs by itself in the background.

**Ring firmware.** Panko works with the ring's own firmware, and it carries better firmware of its own (rest-time HRV,
breathing and oxygen, wear detection, ring gestures). When your ring can take it, Panko offers it once ("Ring update
found"): keep the phone next to the ring for about a minute while it installs. Rings report a model code; Panko's
firmware has run on codes 0058 and 0056. On another code, Panko warns you first and only goes ahead if you say so
(Ring › Update firmware); please email hello@usucap.io with your code and how it went.

**Updates.** Once a day Panko asks GitHub whether a newer release is out (Settings › Updates; switch it off there) and
tells you with one notification. Tap it, download the APK and install it over the old one: your data stays. To have
updates installed for you, add this repository to [Obtainium](https://github.com/ImranR98/Obtainium). Only releases
marked Latest count; the builds in between are pre-releases for testing.

Every release is signed with the same key (kept in the repository's secrets, never in the code), which is why a new
build installs over the old one and keeps your data.

**No ring at hand?** Settings › Demo with a simulated ring runs the whole app on a made-up person's week, kept apart
from your own data.

**Something wrong?** Email hello@usucap.io or open an issue here, with the firmware number from the Ring
screen. Settings › Your data › Save and clear puts Panko's logs in a zip you can attach.

## What it does

| Area | What you get | How |
|---|---|---|
| Today | Ready, Sleep and Activity scores, one plain-language insight, steps by hour, last night, heart, tonight's bedtime window, tags | `Insights.todayState` |
| Sleep | Hypnogram (awake / REM / light / deep; the stages are a rough estimate, see `SleepStager`), score with contributors, heart while asleep, 7-night trend, sleep debt, regularity, bedtime window, what your tags show | `SleepScorer`, `SleepStager`, `SleepHabits`, `Discoveries` |
| Heart | Day chart with your usual resting band, spot heart rate and SpO2, 30-night resting trend, reading profiles with battery outlook and a battery guard | `HeartRateProfile`, `BatteryModel`, `BatteryGuard` |
| Activity | Steps, walk and run detection from cadence, naps, activity score, move reminders from the live step total, and an experimental workout mode that follows your heart rate through movement | `ActivityAnalysis`, `Naps`, `InactivityTracker`, `WorkoutHeart` |
| Gestures | Six calibrated poses, palm-up to start, clench to click, media/navigation actions, tuning | `PoseEngine` |
| Ring | Connection, battery, profile and goals, night window, overnight motion, export/restore, developer console | `RingService` |

Honest limits, shown in the app where they matter: the ring has no skin-temperature sensor (only its chip's), and HRV,
breathing and overnight oxygen come only from the Panko firmware's rest windows. Light, deep and REM are an estimate from
time of night and heart rate, checked against 38 nights of Fitbit stages: about 6 minutes in 10 agree, and each night's REM
and deep totals follow a typical share rather than being measured (`SleepStager` has the numbers). A night only counts
when heart-rate readings prove the ring was worn.

## Layout

```
core/  pure Kotlin, no Android; everything that can be wrong about your body lives here and is unit-tested
  Commands, Decoder, Bytes, HistoryPager   the ring protocol (handbook/stock-protocol.md has the packet map)
  SleepScorer, SleepHabits                 nights: period, stages, score; debt, regularity, bedtime window
  Readiness, Activity, Discoveries, Stats  Ready score, walks/runs/naps, tag effects (Welch t), percentiles
  Power                                    heart-rate profiles, battery drain model and guard, move reminders
  PoseEngine                               gestures
  RingSimulator, SyntheticLife             a fake ring with the real one's quirks, and a believable person
app/
  data/   Db (SQLite) and SyntheticStore implement HealthStore; Insights turns a store into screen state; Prefs; Backup
  ring/   RingService (foreground service, owns the ring, publishes LiveRing as a StateFlow),
          RingTransport (BleTransport / SimTransport), RingScanner, Actions (gesture actions, accessibility)
  ui/     Compose: theme (palette, type), components (cards, charts, dialogs), screens, PankoRoot (navigation)
```

Data flow: the ring → `RingService` → `Db` → `Insights` (off the main thread, in `MainViewModel`) → plain state → screens.
Screens never touch the database, so the same code renders real data, demo data and test fixtures.

## Working on Panko

[`AGENTS.md`](AGENTS.md) is the starting point for contributors and for coding agents: the rules that keep rings
alive, and a map of the [`handbook/`](handbook/README.md) (ring hardware, both protocols, the app, the firmware, building
and releasing, what each number is worth, open work).

## Testing

- `gradle :core:test`: protocol decoding against real captures, the pager, sleep scoring (including the ring-in-its-case
  and missing-history nights that once produced fake sleep), analytics, and a full sync against `RingSimulator`.
- `gradle :app:recordPaparazziDebug`: every screen rendered on the JVM with four weeks of synthetic data, light and dark,
  plus `InsightsTest` for the screen state. CI publishes the screenshots so the design can be reviewed without a phone.

## Build

GitHub Actions builds, tests and screenshots every push (`.github/workflows/build.yml`). A push to `main` publishes a
signed APK as a pre-release; a real release is made from Actions › Build Panko › Run workflow, with release notes, and
becomes Latest. Locally: JDK 17+, the Android SDK, `gradle :core:test :app:assembleRelease`.

## Licence

Panko (app and firmware) is open source under the [Apache License 2.0](LICENSE), made by UsuCap.io. You may use,
change and share it, including in your own projects, under that licence's terms. Some parts keep their own licences:
the Renesas SDK files in `firmware/image/src/config` (Renesas' licence, use with Renesas chips only, shown at the top
of each file), the Renesas SDK code inside the built firmware image, and the Outfit font (SIL OFL). [NOTICE](NOTICE)
lists them. The names Panko and UsuCap.io and the Panko logo are not licensed: a fork should use its own.

Panko is provided as-is and is not a medical device. The app's [user agreement](https://drjozd.github.io/panko/agreement.html)
and [privacy notice](https://drjozd.github.io/panko/privacy.html) are in `docs/`. Contact: hello@usucap.io

Panko is a free passion project: no ads, no purchases, and not a cent made from it. It is not made, endorsed or supported by Anko, Kmart Australia, Wesfarmers, the ring's maker or the JRing app. Anko and Kmart are trademarks of their owners and are named only to say which ring Panko works with.
