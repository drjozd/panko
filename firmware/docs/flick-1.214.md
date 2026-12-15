# Firmware 1.214: ring spells (flicks on the ring)

Phase C of the ring spells plan (`knowledge/claude/ring-spells-plan.md`). Built on 1.213 (branch `ring-spells`,
12 Dec 2026). **Image built on the PC, 12 Dec 2026, not yet flashed:** `Panko_Ring_1_214_SUOTA.bin` in
`app/src/main/assets/firmware`, 44,400 bytes, stamp 1797063368, SHA-256
5d0b73cb2a72f37ec9d625eb092b0ccd6bf8c1e0e2de659db63275d16a9ac0fe. Steps 1-4 below passed: host tests, boot test,
retained data 2,724 of 2,800 B (RET_DATA in the ELF), trial boot back to V1.101, check_rest.py, check_spells.py and
compare_ppg.sh (22 of 22 sensor states as stock, with CHIP_ADC=45690 for a warm chip). Nothing has run on the ring.

## What changed
- **`core/pk_flick.c/.h`** (new): flicks, wrist snaps and shakes, the integer twin of the app's
  `core/FlickDetector.kt` (same steps, same default thresholds, gravity and the hand's own acceleration in 1/65536 g).
  Host tests: `tests/test_flick.c`. One rule was added on both sides: a lobe of 20 ms or less (a knock's jolt and its
  ringing) never counts towards a snap or a shake and never "claims" a knock; at 50 Hz that is the old one-reading rule,
  at 100 Hz a ringing knock would otherwise read as a snap.
- **`ring_motion.c`**: `ring_accel_set_rate()` (CTRL_REG1 0x57 = 100 Hz, 0x47 = 50 Hz, FIFO restarted so it never mixes
  rates) and `ring_accel_overrun()`.
- **`pk_app.c`**:
  - `ba` commands (arm, thresholds, recorder, state), `06 03` moves, `bb` recorder bursts, `a0 32` green flash,
    `b0` caps bit 0x20, FW_VERSION 214, FW_BUILD 14.
  - Armed, connected and off the charger: the accelerometer reads 100 a second. Every reading goes to pk_flick; the
    mean of each two goes where 50 a second went before (steps, the minute's movement count, the `50` stream), so
    steps and sleep see what they always saw (`test_flick.c` checks steps and movement: 214/214, 166/166, 335/335
    steps, movement within 1 %). The knock jump and lockout take, of each two readings, the one whose magnitude moved
    further from the last (see "Knocks while armed").
  - Back to 50 a second when disarmed (`ba 01 00`), on disconnect, and 10 minutes after the last `ba` command; the
    idle disarm and a failed switch to 100 a second turn the recorder off too. **On the charger it is paused, not
    disarmed:** the rate goes back to 50 but `spell_on` is kept, and it reads 100 again once lifted (if the phone is
    still connected and has re-armed within the 10 minutes).
  - If writing the 100 Hz rate fails, the ring disarms itself and sends a `ba` state (armed 0) unasked; the app
    (1.214's `SensorController.onSpellState`) arms again after 30 s, then 60 s, 120 s, up to 4 minutes between tries.
  - Knocks while armed are held 120 ms: a knock that was the jolt of a move is dropped (counted in `ba`), others go
    out as `06 02`. A move or held knock the link had no room for is retried on the next tick.
  - Moves are not sent while the step counter is in a walking rhythm (counted as walk_drops).
  - The recorder's 80 readings (int8, 1/16 g) share the heart-rate reading's memory (`meas`); a reading or oxygen
    check that starts ends a burst. Zero extra retained RAM.
- **Unchanged:** boot, `periph_init`, trial boot, SUOTA, flash layout, the bootloader hand-over area, the linker
  script, `CFG_RET_DATA_SIZE` (2800), the battery code (`pk_battery_percent(mv, top_mv)`, `batt_top_mv` /
  `docked_ms` / `lifted_ms` / `top_pending` in `light_tick` and `read_battery`), `0b` mV at bytes 3-4, `b0` mV at
  10-11, `a0 30/31`.
- **App** (same branch): `Decoder` (`RingEvent.Primitive`, `SpellState`, `MotionBurstStart`, `MotionBurst`), `Commands`
  (`spellArm`, `flickThresholds`, `motionRecorder`, `greenFlash`, `spellState`, `RING_SPELLS_FROM = 214`). On firmware
  214+ `SensorController` arms the ring while spells listen (fitted thresholds first, `ba 01 01` re-sent every 4
  minutes, `ba 01 00` when they stop), `SpellCaster` takes the ring's `06 03` moves instead of running its own
  detector, does not hold knocks a second time, and the stream stays at the usual rate (poses only). Older firmware:
  as before (app-side detector on the 50 Hz stream). On 1.214 the app's detector still reads the stream, only to hold
  tilts back while the hand moves; new fits are sent (`ba 02`) at once while armed; a `ba` reply saying not armed
  makes it arm again after a pause.

## Knocks while armed
- **Delay.** A knock while armed is held 120 ms (`KNOCK_HOLD_MS`) to see whether a move claims it, and the tick that
  reads the FIFO comes every 200 ms at most (`TICK_KNOCK`). So a knock reaches the phone up to ~320 ms after it
  happened while armed (200 ms + 120 ms, plus the link), against up to ~200 ms unarmed. The app does not hold the
  ring's knocks again on 1.214 (it did on older firmware: 250 ms there), so end to end it is about what users had
  with spells on before.
- **Sensitivity.** `test_flick.c` (`test_knock_rate_armed`) runs pk_app.c's knock detector (jump 251 in raw >> 2,
  lockout 13 readings) over the ringing synthetic knocks (3 shapes x 3 axes x 2 signs x 6, at 0.1-1.0 of full
  strength, 648 in all), read at 50 natively (every other reading, both phases) and at 100 halved:

  | | found (648) | at 0.3 strength (108) |
  |---|---|---|
  | native 50 a second | 311 | 60 |
  | 100, mean of each two (as first written) | 264 (85 %) | 39 (65 %) |
  | 100, the reading of each two that moved further (now) | 430 | 85 |

  The mean lost about a third of the softer knocks (a jolt averaged with its ring-back), so the knock path now takes
  the reading of each pair whose magnitude moved further from the last one (`mag4_of`, locals only, no retained
  RAM). That finds at least as many as native 50 a second (more of the soft ones: it sees the jolt's peak), with the
  same counts on 1 minute of walking and running (0/0, 0/0, 166 vs 162, 156 vs 156; the running bounce passes the
  jump in both) and none at rest or in slow tilts. The test requires armed >= 90 % of native and no double counts.
  Real knocks at 100 Hz still need checking on the ring (test checklist).

## Accelerometer rate and FIFO
- `ring_accel_init` tells two chips apart (WHO_AM_I 0x11; register 0x70 = 0x28: variant 3, else 2). Both have the
  LIS3DH-style CTRL_REG1: ODR in bits 7-4 (4 = 50 Hz, 5 = 100 Hz), LPen bit 3, Z/Y/X enables bits 2-0. 0x57 changes
  only the ODR code from init's 0x47 (normal power, all axes on) on both. `check_spells.py --static` (run by
  `make test`) checks the codes for variants 2 and 3 from the source; the emulator run (step 4) arms with each
  variant's register 0x70 (`ACCEL_ID70`) and checks `accel_variant` and the 0x57 write. The ODR table comes from the
  datasheets; the emulator does not model the chip's rates, so the ring itself is the real check (`ba` hz, overruns).
- FIFO margin: 32 readings hold 640 ms at 50 a second and 320 ms at 100. While at 100 the tick is capped at 200 ms
  (`TICK_KNOCK`), leaving 120 ms (12 readings) for a late tick (BLE events, a long heart-rate step). An overrun is
  counted in `ba` (`fifo_overruns`) and the FIFO is read whole rather than dropped.

## Protocol
In `docs/protocol.md`, section "Ring spells (1.214)". In short: `ba 01 on`, `ba 02 <thresholds>`, `ba 03 0|1|2`, `ba`
(state); `06 03 prim dir strength pose dur seq`; `bb id ff ...` then `bb id first count xyz...`; `a0 32 [t]`.

## Memory and size (estimates, to be checked in the PC build's map)
Measured here with `make -C firmware size` (clang -Os for the Cortex-M0+, no LTO, the kit's headers stubbed):

| | 1.209 | 1.213 | 1.214 |
|---|---|---|---|
| pk_app.c retained (`retention_mem_area0`) | 1144 B | 1292 B | **1480 B** (+188: pk_flick_t 136 B, the rest ~52 B) |
| total retained (1.209's map: 2388 B) | 2388 | ~2536 | **~2724 of 2800** (about 76 B to spare) |
| code (clang, all application + core files) | 19,067 | 20,605 | 25,617 (+5.0 KB: pk_flick 2.5 KB, pk_app +2.4 KB) |
| image (gcc -Os -flto, PC) | 39,840 | 40,800 | **~43,900 estimated** of 49,152 |

The gcc estimate scales the clang growth by what 1.209 → 1.213 showed (gcc +960 B for clang +1538 B). Stack: the
tick gains about 100 B at its deepest (spell_sample, pk_flick_feed); the stack is 1792 B.

## PC build, flash and test
On the PC (vendor kit at `custom-firmware/Firmware_src`, arm-none-eabi-gcc, dumps in `firmware/image/dumps/`):
1. `git fetch && git checkout ring-spells && git pull`, then `make -C firmware test`: every suite says ok
   (flick included), and the app sources compile (`appcheck`).
2. Build with the boot test:
   `python3 firmware/image/tools/build_image.py --sdk-root <custom-firmware>/Firmware_src --version 1.214 --stamp <unix time>`
   It refuses to write the image unless `ring_emu.py` boots it through the real bootloader and ROM to advertising
   (`VERDICT` line). Output: `firmware/image/out/Panko_Ring_1_214_SUOTA.bin`; note its size and SHA-256.
3. Check memory in `firmware/image/out/build/panko_ring.map` and the `arm-none-eabi-size` line the build prints:
   - `retention_mem_area0` (the retained data) must fit `CFG_RET_DATA_SIZE` 2800. If the link fails or it is within
     ~32 B, shrink the detector first (`PK_FLICK_GROUP` 6 → 4 saves 16 B); do **not** raise
     `CFG_RET_DATA_SIZE` without a fresh boot test and a review.
   - The image must be well under 49,152 B (expected ~44 KB).
4. Emulator checks (same dumps, `--symbols <kit>/sdk/common_project_files/misc/da14535_symbols.txt`):
   - Trial boot: `ring_emu.py ... --image out/Panko_Ring_1_214_SUOTA.bin --overlay 64000=<spent trial sector> --max-boots 2`
     must clear the flag and boot V1.101 to advertising, as in `image/README.md` ("Trial boot").
   - Rest windows unchanged: `tests/emu/check_rest.py <rom> <flash> <syms> <image> out/build/panko_ring.elf <pulse> <noise>`.
   - Spells (new, first run): `tests/emu/check_spells.py <rom> <flash> <syms> <image> out/build/panko_ring.elf`:
     arming writes CTRL_REG1 0x57, disarming and the 10-minute idle go back to 0x47, model knocks (ACCEL_JOLT) send no
     move, never armed touches nothing, a0 32 lights the green light, and 0x57 on accelerometer variants 2 and 3. Fix the script if a symbol was inlined away.
   - Optical driver unchanged: `tests/emu/compare_ppg.sh`.
5. Flash: put the image (and a `.txt` of what's new) into `app/src/main/assets/firmware` in place of 1.213, build the
   usb APK, install, then Ring › Update firmware (or the helper's `debug flash`). Keep Panko open: its first command
   confirms the trial boot. Way back: `b9 'FAC'` (`RESCUE back to factory firmware.cmd`), then V125 or 1.213.
6. `CHECK Panko firmware.cmd` / `debug status`: `0c` version 214, `b0` build 14 with caps bit 0x20, `0b` with mV.

## Test checklist
- [ ] After flashing: version 214, knocks work with spells off (Gestures as before), steps count on a short walk.
- [ ] Spells off for the first hours: the ring must behave exactly as 1.213 (it is not armed). Raw console `ba`
      should answer flags 0 (or 8 with knocks on), 50 a second.
- [ ] Spells on (Gestures › Spells, a spell switched on): the event log shows "Ring spells: armed true, 100/s".
- [ ] **Record flicks:** 20 flicks in each direction you use, 10 snaps, 10 shakes, at a relaxed pace. Each should log
      "Ring move …" with the right direction; note misses and wrong directions (goal ≥ 90 %).
- [ ] **Negatives:** 20 knocks at rest (they must still run their knock action, no "Ring move"), 5 minutes of typing,
      2 minutes of walking (no moves; `ba` walk_drops may count), clapping, opening a door.
- [ ] Turn spells off: log shows the ring disarmed; `ba` reports 50 a second.
- [ ] Green flash: raw console `a0 32` (and `a0 32 64` for a full second): the green light shows briefly.
- [ ] **Battery over a day:** note % and mV (`debug status`) in the morning and evening, one day with spells off
      and one with spells on for about 2 hours of use; compare with 1.213's drain. Armed is estimated at +25–35 µA
      (about +10 % while armed, under 1 %/day for 2 h); disarmed should be identical to 1.213.
- [ ] Sleep and heart rate the next morning look as usual (the 50-a-second path is unchanged).
- [ ] If anything looks wrong: spells off in Panko (disarms at once), or `ba 01 00` from the raw console.

## Tested here
- `make -C firmware test`: all suites ok, including `test_flick` (flicks on each axis and sign at 50 and 100 Hz, snap,
  shake, knock, 108 ringing knocks at 100 Hz with no move, walking/brisk/slow/running and 5 minutes of fidgeting with
  no move, slow tilts, thresholds and clipping, dominance, cooldown, palm-up pose, knock claims and their aging, steps
  and movement at 50 vs 100-halved, knock rate at 50 vs 100 halved) and the new compile check of pk_app.c /
  ring_motion.c against stubs; `check_spells.py --static` (CTRL_REG1 codes on variants 2 and 3, FIFO margin).
- `gradle :core:test`: FlickDetector (with the 20 ms rule and a 100 Hz ringing-knock test), the 06 03 / ba / bb
  decoders and the new commands. App wiring compiled and tested by CI (`SpellsControllerTest`, firmware 1.214 case).
- Not tested: anything on the ring (sensor bandwidth at 100 Hz, real flick and knock
  shapes at 100 Hz, battery).

## Open risks
- Retained RAM is the tightest margin (~76 B, estimated with clang). The PC link is the real check.
- The SC7A20 at 100 Hz has twice the bandwidth; knocks while armed use the pair's reading that moved further, which
  finds soft knocks a little more readily than 50 a second (synthetic test above). Watch knock reliability and
  false knocks with spells on.
- The default thresholds were fitted on synthetic signals only; real 100 Hz recordings (recorder bursts, `bb`) are
  needed before flick defaults ship (the plan's ≥ 90 % gate). The app does not store `bb` bursts yet.
- A light (a0 31/32) ends a rest window, as before.
