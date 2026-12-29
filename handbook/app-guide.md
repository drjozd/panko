# The app

Android 10 and up (`minSdk` 29, target 36), Kotlin, Jetpack Compose, no dependency-injection framework, no
network library, one SQLite file. Application id `io.usucap.panko`, code namespace `panko.app`.

## Two modules

**`core/`** is pure Kotlin on the JVM, with no Android imports. If a calculation can be wrong about someone's body,
or a packet can be decoded wrongly, it lives here and has a unit test. Roughly:

| Area | Files |
|---|---|
| Ring protocol | `Commands` (packets to send), `Decoder` (`RingEvent`s from packets, `RingClock`), `Bytes`, `HistoryPager`, `SyncPlanner`, `SessionScheduler` |
| Firmware files | `Suota` (`FirmwareImage.parse`, the send plan, `RingModel`, `FirmwareOffer`), `AppUpdate` (comparing release versions) |
| Sleep | `SleepScorer` (which night, when, score), `SleepStager` (light / deep / REM estimate), `SleepHabits`, `SleepTiming`, `SleepBank`, `PaybackPlan`, `LiveSleep`, `NightEdits` (the wearer's corrections), `NightWake`, `NightDip`, `WakeWindow` (smart alarm) |
| Heart and body | `HeartFilter` (which readings to show), `OffFinger` (worn or not), `Vitals`, `HrvStatus`, `Signals` (strain, calm and tension, zones), `BodyTemperature`, `ManualReading`, `Readiness`, `ReadinessTuning`, `ScoreExplain` |
| Workouts (experimental) | `Workout` (kinds, zones), `WorkoutHeart` (heart rate from the raw pulse and accelerometer streams, on the phone), `BeliefHeart` (a learned method on trial beside it, model in `core/src/main/resources`), `HeartRateMeasurement` (a watch or chest strap's standard heart-rate packets) |
| The day's ring | `DayShape` (how sleep, heart and steps shape Today's ring; the rules are written out in the file) |
| Rings | `RingNames` (the wearer's own name and colour per ring address), `LinkDrops` (a ring that keeps losing its link) |
| Activity | `Activity` (walks, runs, naps), `Power` (reading profiles, battery model and guard, move reminders), `ChargeTracker`, `EnergyCurve`, `Caffeine`, `ScreenTime`, `WindDown` |
| Insight text | `DailyAdvice`, `MorningBrief`, `Discoveries` (what tags change, Welch's t-test), `Trends`, `Stats` |
| Gestures | `PoseEngine` (six calibrated poses), `GestureTuner`, `RollDial`, `PresetRules`, `Proximity` |
| Without a ring | `RingSimulator` (answers like the real ring, including its habit of ignoring history requests), `SyntheticLife` (a believable made-up person), `RingCatalog` |

**`app/`** adds what needs Android:

| Package | What |
|---|---|
| `ring/` | `RingService` (foreground service, its own thread), `RingSession` (all ring logic, testable without Android), `RingTransport` with `BleTransport` and `SimTransport`, `RingScanner`, `RingFinder`, `SensorController` (accelerometer stream, gestures, overnight motion), `FirmwareUpdater` (its own GATT link for SUOTA), gesture actions (`Actions`, `HidRemote`, …), nudges. `ReferenceHeart` and `RingPosition` belong to Developer testing tools whose cards are not shown in release builds (see `DeveloperActions` in `PankoRoot`) |
| `data/` | `Db` (SQLite) and `SyntheticStore`, both `HealthStore`; `WornStore` (the same store with off-finger time left out); `Insights` and `ScreenEngine` (store → screen state); `Prefs`; `Backup` and `HealthExport`; `HealthConnectSync`; `UpdateCheck`; `FirmwareLibrary` |
| `ui/` | `PankoRoot` (navigation), `screens/`, `components/` (sections, charts, sheets; `DayRing` and `RingWater` draw Today's ring, `DropTabs` moves between tabs, `HowWeKnow` is the always-visible method note), `theme/`, `FirstRun` and the set-up wizard, `Sfx` (synthesised sounds) |
| `alarm/`, `widget/` | The smart wake alarm; the home-screen widget |

## The look

Pages are sections on the page, parted by a hairline and by distance, not boxes (`PankoCard` draws no card). Sleep is
indigo, heart pink, steps orange, everything else ink. Every number says how sure it is (`Kind`: measured, estimated,
our own score) and how it was worked out (`HowWeKnow`, never behind a tap). Nothing a wearer needs is hidden in a
sheet: a tab shows all of its day. Keep to that when adding a screen.

## How data moves

```
ring ⇄ BleTransport ⇄ RingSession ──► Db (raw packets, minutes, readings, daily totals, event log)
                         │
                         └─► LiveRing (StateFlow: connection, battery, live reading, sync progress)

Db ─► WornStore ─► Insights / ScreenEngine (off the main thread) ─► plain state objects ─► Compose screens
```

- **`RingSession`** is the heart of the app. It runs on one thread, takes a transport, a store, a clock and a small
  host interface, and is driven entirely by packets and timer ticks. That is why `RingSessionTest` can run a whole
  connect-and-sync against `RingSimulator` with no phone.
- **Two clocks, never mixed:** monotonic milliseconds for every timeout, wall time only for timestamps.
- **Screens never touch the database.** They get immutable state from `MainViewModel`. The same screen code renders
  real data, the demo, and the screenshot tests.
- **Nothing stored is ever rewritten by a filter.** `WornStore` and `HeartFilter` hide readings at read time, so a
  better rule later applies to old data, and removing a "not worn" mark brings readings back.
- **Every packet is kept raw** (`raw` table, trimmed with age) and unknown commands are kept as `Unknown`. When a
  meaning is worked out later, old data can be re-read.

## The database (`Db.kt`)

| Table | Holds |
|---|---|
| `raw` | Every packet in or out: time, direction, hex |
| `minute` | One value per (kind, minute): steps, sleep code, heart rate, movement, chip temperature and so on (`MinuteKind`) |
| `reading` | Spot readings and rest-window results |
| `daily` | The ring's daily totals (steps, metres, kcal) |
| `manual` | Readings the wearer typed in (thermometer, blood pressure, weight …) |
| `tag` | Tags on a day ("alcohol", "late meal"), for discoveries |
| `night_edit` | The wearer's corrections to a night |
| `not_worn` | Stretches the wearer marked as not worn |
| `log` | A plain-language event log (shown in Developer, included in exports) |

Times are UTC seconds; minute keys are the start of the minute. Schema changes go through `onUpgrade` with a version
bump; a restore of an older export must still open.

Export (Ring › Export) is a zip of CSV files plus the database itself; restore puts the database back.

## Common jobs

**Add a command to the ring.** Add the builder to `Commands`, the reply to `RingEvent` and `Decoder.decode` with a
test in `DecoderTest` (use bytes from a real packet where you have one), teach `RingSimulator` to answer it, then
handle the event in `RingSession`. Check `RingEvent.DeviceInfo.version` or the `b0` capability bits before sending
anything stock would not understand: stock ignores most unknown commands, but do not rely on it.

**Add a calculation.** Write it in `core/` as a pure function of plain data, with tests that include the awkward
cases (ring off, missing history, a day with a clock change). Surface it through `Insights`, which is covered by
`InsightsTest`, then draw it.

**Add or change a screen.** Compose in `ui/screens`, state from `Insights`. Add it to `ScreensTest` so it is
rendered in light and dark with synthetic data, then re-record references (see
[building-and-releasing.md](building-and-releasing.md#screenshot-tests)).

**Support another ring that speaks `56ff`.** `RingScanner` already lists anything advertising the service. If its
replies differ, branch in `Decoder` on what `0c` reports. Do not offer Panko firmware to it unless it is the same
board ([ring-hardware.md](ring-hardware.md#model-codes)).

**Ship new ring firmware.** Replace the `.bin` in `app/src/main/assets/firmware/` and write a same-named `.txt` with
one or two plain lines of what is new. `FirmwareOffer.pick` then offers it to rings running an older Panko build.
`FirmwareLibrary` also reads `Android/data/io.usucap.panko/files/firmware/` on the phone, which is handy for
testing: `adb push` a file there and the app finds it.

## Things that have bitten before

- **Only one app can hold the ring.** A second install (a fork, a debug build with another id) must have the other
  one force-stopped.
- **The ring ignores most history requests on stock** ([stock-protocol.md](stock-protocol.md#history-and-its-traps)).
  A sync that "found nothing" is usually the ring not answering, not an empty day. `SyncPlanner` and `SyncLedger`
  exist for this.
- **Ring time is local time.** Travel and daylight saving are handled in `RingClock` and `RingSession`; read those
  before touching anything that converts timestamps.
- **A still ring is not a sleeping person.** Sleep only counts on blocks with proof of wear. Tests cover the
  ring-in-its-case night that once showed as eight hours of deep sleep.
- **A freshly flashed ring has no clock** until the first `01`. Live readings before that carry time 0.
- **The gesture features need the accessibility service** switched on by the wearer. "Knocks stopped working" has
  been that, not firmware.
- **Battery percent from the ring is rough.** `BatteryModel` and `ChargeTracker` smooth it; from firmware 1.213 the
  `0b` reply also carries millivolts at bytes 3–4.
- **Health Connect is write-only** and uses stable record ids so a rewrite replaces rather than duplicates.
- **Background survival:** the service is a foreground service of type `connectedDevice` and asks to be exempt from
  battery optimisation. Phone makers' task killers are the usual cause of "it stopped syncing".

## Debuggable "usb" build

`gradle :app:assembleUsb` makes the release build with `debuggable` on (same id and key, so it installs over a
release signed with the same key). Only that build listens for:

```
adb shell am broadcast -a io.usucap.panko.DEBUG -p io.usucap.panko --es cmd status   # asks the ring for 0b, 0c, b0
adb shell am broadcast -a io.usucap.panko.DEBUG -p io.usucap.panko --es cmd flash    # installs the newest bundled firmware, no sheet
```

and it allows `adb shell run-as io.usucap.panko` to copy the database off a phone. A release build never listens.
