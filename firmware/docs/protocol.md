# Panko firmware protocol (phase 1, 25 Nov 2026)

Same GATT layout as stock so Panko finds the ring without changes: service `56ff`, write `33f3`, notify `33f4`,
plus the SUOTA service `FEF5` (see update-path.md). Notifications are 20 bytes, byte 0 = command, little-endian
fields, zero padded; commands may be shorter. The ring advertises as "Panko Ring".

## Stock commands kept (Panko already sends these)
| Cmd | Meaning | Reply |
|---|---|---|
| `01` | time sync, as Panko sends it: local seconds u32 @1, UTC offset in hours i8 @5 | `01` |
| `0b` | battery | `0b pct charging` |
| `0c` | device info | `0c version(u16, 200) MAC(6, @3)` |
| `3a` | keep-alive | none |
| `50 f` | sensor stream: bit 0 accelerometer (`50 00` frames: status @2 bit 1 = charging, X/Y/Z s16 @11/13/15, battery @18); bit 1 raw pulse comes in phase 2 | streams |
| `a0 r` | accelerometer rate: 0 = 1 Hz, 1 = 20 Hz, 2 = 50 Hz | none |

Any other stock command gets `EE <cmd>` ("not supported") so the app can tell a Panko firmware from stock
without guessing from the version number.

## New commands (B0–BF)
| Cmd | Meaning | Reply |
|---|---|---|
| `b0` | hello | `b0 'P' 'K' proto(1) build(u16) caps(u32 @6) battery_mv(u16 @10)`; caps bit 0 minute log, 1 beats, 2 pulse stream, 3 SpO2 raw, 4 probe |
| `b1 seq(u32) n(u8)` | read up to n minute records from sequence seq | per record `b1 seq(u32) state minute(u32 @6) steps hr motion temp battery flags` (state 0 ok, 1 lost to a power cut, 2 gone); then `b1 ffffffff resume(u32 @5) next(u32 @9) first(u32 @13)` |
| `b2` | hardware probe | `b2 accel_id optical_id jedec(3) flash_status accel_ok log_ok` |
| `b3` (1.208) | the blood-oxygen reading, running or last (debug) | `b3 running sensor_state red_led ir_led red_offset ir_offset recals windows counted why(6 @10) x_x64(u16 @16) value bpm` |
| `b4` | log summary | `b4 first(u32) next(u32) last_minute(u32) log_ok` |
| `b5` / `b5 01 bits` (1.209) | rest windows: state / set what runs (bit 0 windows, 1 oxygen check after a steady one, 2 they replace the timed readings while still) | `b5 cfg still_min hr_mode ox(bit 0 running, bit 1 a window's check) blocks_ok first(u32 @6) next(u32 @10) last_window_minute(u32 @14) fails(@18)` |
| `b6 seq(u32)` (1.209) | rest block seq, or the oldest kept after it | `b6 state seq(u32 @2) minute(u32 @6, UTC) rmssd bpm breaths_x4 odd_pct ox flags next(u32 @16)`; state 1 a block, 0 none from seq on, 2 lost to a power cut; flags bit 0 steady pulse, 1 ox real, 2 cut short; ox is the figure x (70 reads 79 %, 99 and up 99 %) |
| `b7` / `b7 01` (1.211) | wear state; `01` reads the chip temperature now | `b7 off_finger still_min cal(u16 @3) raw(u16 @5) checks_off(u16 @7) probe_green(u32 @9) probe_dark(u32 @13) led offset charging`; chip °C = 25 + (raw − cal) / 147.2; off_finger = under 30 °C (no timed readings, no rest windows until the ring moves); probe_* = the last heart-rate reading's calibration probe (LED 64, on-time 5) |
| `bc` / `bc 02` / `bc 01 on green_min(u32) dark_max(u32) ir_min(u32)` (1.215) | light wear check: state / thresholds / turn it on (1) or off (0) and set the thresholds (0 = built-in: green 25000, dark 320000 (268000 up to 1.216), infrared 22000; back to these on restart) | state: `bc 00 on off_finger hold_reason current_reason readings_ended(u16 @6) ir_back(u32 @8) green_back(u32 @12) dark(u32 @16)` (the last heart-rate reading's probe); thresholds (`bc 01`/`bc 02`): `bc 01 on green_min(u32 @3) dark_max(u32 @7) ir_min(u32 @11)`; unasked: `bc 03 reason` a live reading on hold (no finger, light off), `bc 04` the finger is back and it carries on |

## Light wear check (1.215)
**Heartbeat proof (1.221).** A heart rate is only given while the pulse signal is big enough to be blood: the beat
detector's measure of a beat's size (`level`) must be 350 or more (`PK_HR_MIN_LEVEL`, core/pk_hr.h). Measured 15 Dec:
off the finger the signal swings 73-272 counts (desk, fabric, box, torch), on a warm finger 921-1088. This applies to
every reading: timed, rest windows, and those asked for with `14` (which then report no value). It does not decide
whether the ring is worn and does not stop the light; it keeps made-up numbers out. Not yet measured: a cold finger.

**Flat and still = off (1.222).** The hole of the ring runs along the accelerometer's x axis. A ring laid on a table
has x within 12 degrees of straight up or down; on a finger that pose is close to impossible to hold. Two still minutes
in a row that end flat and the ring counts as off (`b7` byte 1), whatever the chip's temperature, until it moves. No
timed reading starts while it lies so; a reading the wearer asks for (`14`) still does. This comes on top of still and
cold, which goes on catching a ring that lies on its side.

**Still and cold = off (1.220).** The chip-temperature wear check of 1.211 (under 30 °C = off the finger) is now
only made once the ring has lain still (no steps, movement count up to 5) for 10 minutes, then every 5 minutes while
it stays still. A moving ring is worn whatever its temperature: a hand out walking often reads under 30 °C. Asleep a
worn ring lies still for hours but stays warm, so both conditions are needed. After the ring comes off, timed readings
go on for 10 minutes or until the chip has cooled, whichever is later.

**The light check and the ring's own readings (1.219).** Up to 1.217 one failed probe ended any reading, and on a
worn ring that was 326 readings in 18 hours (24 Dec). Now:
- A reading the wearer asks for (`14`) is never refused, stopped or put on hold by the light check (the wearer
  decides when to measure). It ends 25 s after the last `14`, pulse or not, so the light cannot stay on. `27 01/04`
  and the `bc 03`/`bc 04` hold of 1.216 are no longer sent. Blood oxygen keeps stock's own infrared test (`28 03`).
- The ring's own timed readings and rest windows always run, whatever the probes say. Whether the ring is worn is
  left to the chip's temperature (`b7`, under 30 °C = off, as since 1.211) and to the phone, where the wearer can
  mark a stretch as not worn.
- `bc 05` answers `bc 05 00 last_verdict pulse(u16 @4) pulse_but_probe_said_off(u16 @6) no_pulse(u16 @8)
  no_pulse_ir(u16 @10) no_pulse_green(u16 @12)`: the ring's own readings since start-up by how they ended. The
  second count is the probes' false alarms.
- On the charger no steps are counted (no heart rate, rest windows or oxygen are measured there, as before).
(1.218, never flashed, ran those readings with no probes at all.)

Before a heart-rate reading's long green pulses start, the ring checks for a finger:
1. **Infrared probe** (about 0.5 s, invisible): blood oxygen's mode with only the infrared LED at its probe current
   (16, on-time 5). The least infrared coming back (`ir − dark`) over four results must reach `ir_min`
   (reason 4). Skin and blood send infrared back far better than air, cloth or a desk.
2. **Green probe**: stock's calibration probe (LED 64, on-time 5), read four times. The least `green − dark` must reach
   `green_min` (reason 1). One result can be thrown far off by a flickering room light (a desk read 28k once, 5.8k
   twice); a finger stays put.
3. **Bright light** (1.217): when the most `dark` (LEDs off) seen is above `dark_max`, neither probe gives a verdict
   and the reading starts as stock's would. Whether the ring is worn is then left to the chip's temperature and to
   movement (`b7`). Up to 1.216 this ended the reading as "room light, no finger" (reason 2), and daylight through
   the ring's clear band did that to a worn ring all day outdoors.

While measuring it keeps checking:
- Up to 1.216 every pass (100 ms) compared the dark result with `dark_max` and three in a row above it ended the
  reading (reason 2). 1.217 doesn't.
- The level watch (three results outside 100000..400000, which taking the ring off sets off) runs the whole check
  again from the infrared probe instead of only searching the offset. A ring pulled off mid-reading goes dark within
  about a second.

Measured on the test ring, 15 Dec (green probe, 3 runs each): finger 29.6–30.6k with dark 259.9k; desk 5.8k (28k
once); closed drawer 13.7k; clothing below 0; phone torch 5.3k with dark 270.2–270.8k. On 1.215 (15 Dec, same ring,
four-result probes): finger infrared 43–48k, green 47–54k, dark about 263k; desk infrared 1228 (stopped in 0.92 s);
phone torch infrared 1444, dark 265k (0.92 s); closed box infrared 12088, green 17387 (1.61 s, green caught it);
pulled off mid-reading: dark in about 1.1 s. Hence green 25000, infrared 22000.

**A live reading waits for the finger** (`14`): with no finger its sensor goes off at once and the ring sends
`bc 03 <reason>` (on hold). While the reading is still wanted (the app re-posts `14`; it ends 25 s after the last)
the ring runs the infrared probe, invisible, once a second. A finger again: `bc 04`, the green light back, the
reading starts afresh. Still none when it runs out: `27 <reason>`.

Otherwise (a timed reading, a rest window, blood oxygen) no finger ends it: the sensor stops at once (light off), a live reading that runs out ends with `27 <reason>`, blood oxygen with `28 03`
(stock's own infrared test), a rest window ends unsteady, and the ring counts as off until it moves (no timed
readings, no rest windows; the minute is logged as tried without a pulse, so the wear rule turns its block off).
`27 00` / `28 00` is a normal end; stock and older Panko send a bare `27` / `28`. `bc 01 00 …` turns the check off:
stock's start and level watch exactly.

`b1` and `b4` work on sequence numbers, so Panko syncs "everything after N" with no weekdays and no ring clock
arithmetic. Record layout: core/pk_log.h. Beat detection: core/pk_beats.h (tested in tests/test_beats.c against
the 24 Nov recordings).

## Heart-rate readings and their grade (1.210)
A timed (`19`) or live (`14`) reading is judged as a whole before it reaches the minute log (core/pk_hrq.h):
- The seconds of the reading must agree on a value (8 seconds or more within 12 beats a minute, two thirds of the
  seconds that showed a value). Otherwise the minute gets no heart rate.
- With steps counted during the reading, a value within 8 % of 0.5, 1, 1.5 or 2 times the step rate gets no heart
  rate: that is where an arm's swing lands.
- What is left is graded by the hand's movement during the reading. A reading on a moving hand sets flag bit 3
  (`PK_LOG_MOVING`) in the minute's record.
- `16 a0` packets carry the grade in the two bytes stock leaves zero: byte 6 bit 1 = read on a moving hand, byte 7 =
  the minute's movement count (0-255, the minute log's own). An app that ignores them sees stock's format.
- Rest windows are not graded: they only run on a still hand.
- A reading on a moving hand that found no value no longer counts as "tried" for the wear rule.

## Rules
- Never answer a packet the firmware didn't parse fully; never act on a length or index without clipping it.
- Streams stop on disconnect.
- `FD` (SUOTA reboot) and the update path behave exactly as stock.

## Ring spells (1.214, docs/flick-1.214.md)
All dormant until `ba 01 01`. `b0` caps bit 0x20 says a build has them.

| Cmd | Meaning | Reply |
|---|---|---|
| `ba` | spell state | `ba flags hz a_min_mg(u16 @3) j_min_mg(u16 @5) dom_x10 events(u16 @8) rejects(u16 @10) knocks_claimed(u16 @12) fifo_overruns(u16 @14) walk_drops(u16 @16) seq burst_id`; flags bit 0 armed, 1 reading 100 a second, 2 recorder on, 3 knock reports on (07 01), 4 a burst being sent. Counts from the detector since it was last armed. |
| `ba 01 on` | arm (1) / disarm (0) the flick detector. Armed, connected and off the charger the accelerometer reads 100 a second; steps, the minute's movement and the `50` stream get the mean of each two readings (50 a second, as before), the knock detector the reading of each two whose magnitude moved further. On the charger it stays armed but pauses at 50 a second (100 again once lifted). Disarmed (recorder off too) on disconnect and 10 minutes after the last `ba` command (re-send while listening). If the accelerometer won't switch to 100 a second the ring disarms and sends an unasked `ba` state (armed 0); the app arms again after a pause. Never stored in flash. | `ba` state |
| `ba 02 a_min(u16 mg) j_min(u16 mg/10 ms) snap(u16 mg) min_lobe_ms max_lobe_ms dom_x10 cool_10ms quiet_ms snap_pct shake_lobes settle_10ms [snap_win_10ms shake_win_10ms quiet_10mg freeze_10mg]` | thresholds (16 bytes at least; the rest optional). Each is clipped to a sane range (core/pk_flick.c `pk_flick_clip`). Defaults = the app's `FlickDetector.Config()`: `ba 02 b004 f401 dc05 1e 96 10 19 3c 3c 03 0a 19 3c 1e 1e`. Resets the detector. | `ba` state |
| `ba 03 m` | recorder: 0 off, 1 on (only while armed), 2 one burst now | `ba` state |
| `a0 32 [t]` | the green light (the charger's "full" light) for t x 10 ms, default 150 ms, 1 s at most; same rules as `a0 31` (not over a reading someone asked for; ends a rest window). `a0 30` ends it. | none |

Ring to phone:
- `06 03 prim dir strength pose dur seq`: a move, only while armed and 07 01 is on, and not while steps are being
  counted. prim 1 flick, 2 snap, 3 shake; dir and pose 0..5 = +x -x +y -y +z -z (pose: gravity 150 ms before);
  strength = the first lobe's peak in 1/16 g; dur = its length in 4 ms units; seq counts moves sent. Old apps log
  unknown `06` codes and do nothing.
- Knocks while armed: held 120 ms; a knock that was the jolt of a move (a lobe longer than 20 ms within 300 ms
  before it, or a move decided meanwhile) is dropped, otherwise `06 02` goes out as before.
- `bb id ff hz n prim dir strength pose dur lobes 16`: a recorder burst begins (prim as above, 4 a knock's jolt,
  5 a group the detector turned down, 0 asked for), then `bb id first count x y z ...` with up to 5 readings of int8
  x, y, z in 1/16 g (n readings in all, oldest first, at hz). The readings live in the heart-rate reading's memory:
  a reading (or the oxygen check) that starts ends the burst.
