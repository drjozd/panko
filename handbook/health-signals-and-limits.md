# What the numbers are worth

Panko is not a medical device and the ring is a A$29 gadget. This page records, honestly, what each number is built
from, how it was checked, what was tried and dropped, and what is still open. Read it before "improving" a signal:
several obvious ideas have already been tried on real wrists and taken out again.

All measurements quoted are from the project's test rings, worn by a handful of volunteers. They are sensor counts
and pass rates, small samples, usually one or two rings. Treat thresholds as provisional.

## Signal by signal

| Signal | Built from | How good | Code |
|---|---|---|---|
| Steps | 50 Hz accelerometer, rhythm-gated counter on the ring | Matches stock on recorded walks; not checked against a reference pedometer | `pk_steps`, `Activity` |
| Heart rate at rest | Green pulse, beat detection, median of recent intervals, shown only if the signal repeats at that interval and is big enough to be blood | Agrees with stock within a few beats; not checked against a chest strap | `pk_beats`, `pk_hr`, `pk_hrq` |
| Heart rate while moving | The same, with values on the arm-swing rhythm dropped and the rest graded "moving" | Sparse and unreliable during walks and runs. See below | `pk_hrq`, `HeartFilter` |
| HRV (RMSSD), breathing rate, irregular beats | Two-minute rest windows on a still hand | On lying-still recordings RMSSD came within 2 ms of an offline calculation. Breathing was fitted on three recordings of one person | `pk_hrv`, `Vitals`, `HrvStatus` |
| Blood oxygen | Red and infrared pulse ratio, stock's own formula and table | **Poor in absolute terms:** the same finger in the same position read 81 % and 93–95 % six minutes apart, and the vendor's own library did no better on the same frames. Use the night's trend and dips, not the level | `pk_spo2`, `NightDip` |
| Temperature | The processor's own sensor | It is the chip, not the skin: a few degrees off and slow. Shown as a change from your usual, never as body temperature. A model from typed-in thermometer readings (`BodyTemperature`, `TempCalibration`) maps it to an estimate | `ChipTemperature` |
| Sleep / awake | Movement per minute, smoothed over nine minutes, on blocks proven worn | Fitted on a few nights. Good at "in bed and still", blind to lying awake still | `pk_sleep`, `SleepScorer` |
| Light / deep / REM | Time of night plus heart rate, logistic model, nine-minute smoothing, fixed nightly shares | Checked against 38 nights of a wrist tracker's stages: about 6 minutes in 10 agree (kappa about 0.3). Nightly REM and deep totals are a typical share of time asleep, not a measurement | `SleepStager` |
| Readiness, sleep and activity scores | Panko's own formulas over the above, against your own recent weeks | Not validated against anything. They are summaries, with a "why" sheet | `Readiness`, `ScoreExplain` |
| Calm and tension, strain signs, body clock | Heart rate while still against your own percentiles; last night against your own baseline; sleep midpoints | Estimates by design; each needs a minimum of nights before it shows | `Signals`, `SleepHabits` |
| Battery | Voltage through a curve with a learned full-charge point | Rough by nature on a 16 mAh cell | `pk_board`, `Power` |

Not possible on this hardware: blood pressure (stock's protocol has fields for it; the ring cannot measure it), skin
temperature, ECG, stress from skin conductance.

### Why sleep stages are only an estimate

With heart rate once a minute, a model reached about 68 % agreement with a wrist tracker; with the ring's night-time
density (a rest window roughly every ten minutes) heart rate adds almost nothing over time of night alone (61 %).
An older rule, "deep sleep is where heart rate is lowest", was backwards: heart rate falls through the night while
deep sleep comes early. Better staging needs denser night-time heart rate or beat intervals, and labelled nights
that include HRV.

## Telling worn from not worn

This took more iterations than anything else, and the order they failed in is worth knowing.

1. **Stock has no check.** Off the finger it invents heart rates of 100–170 bpm about once in thirty readings.
2. **Wear rule per quarter hour (1.209):** worn if enough of the block's readings found a pulse. Helps, but a false
   pulse marks its own block as worn.
3. **Chip temperature under 30 °C = off (1.211).** Worn, the chip reads 31–39 °C; on a table, 20–29 °C. Works
   indoors and at night. **Fails outdoors:** a worn hand out walking in cool air often reads under 30 °C, and the
   ring went blind for hours.
4. **Light probes (1.215–1.216):** a short infrared and a green probe before each reading; too little coming back,
   or too much ambient light, meant "no finger". Passed every bench test (desk, drawer, cloth, torch, pulled off
   mid-reading: light out within about a second). **Failed in daily wear:** daylight through the ring's clear band
   tripped the ambient rule all day outdoors, and after that rule was removed (1.217) the remaining probes still
   stopped hundreds of readings a day on a worn ring. Bench tests on a still hand did not predict behaviour on a
   moving one.
5. **Probes made advisory (1.219):** they run and keep a tally (`bc 05`) but never stop a reading. A reading the
   wearer starts is never refused.
6. **Still and cold (1.220):** the temperature check only counts after ten still minutes. A moving ring is worn
   whatever its temperature; a sleeping hand is still but warm. Stillness alone is not enough either: a worn ring
   lay perfectly still for an hour or more dozens of times, up to ten hours.
7. **Heartbeat proof (1.221):** no heart rate is reported unless the beat detector's signal level is at least 350.
   Off the finger the level stayed under about 310 in every test (desk, cloth, box, torch); on a warm finger it was
   around 1,000. This does not decide whether the ring is worn; it keeps invented numbers out. **Not yet measured
   on a cold finger:** if readings thin out in the cold, this threshold is the first suspect.
8. **On the phone:** `OffFinger` and `WornStore` hide cold-and-no-steps stretches at read time, and the wearer can
   mark any stretch "wasn't wearing the ring" (and undo it).

9. **Flat and still (1.222):** a ring lying flat (its hole upright, within about 12 degrees) at the end of two still
   minutes counts as off until it moves. A worn ring is almost never in that position, asleep included. It is one
   sure sign of "off", not the only way a ring can be off.
10. **Flat means no light (1.225):** ten seconds flat and unmoved and nothing optical starts or keeps running, the
    wearer's own readings included, and nothing is measured on the charger. The two-minute rule above still decides
    the minute log's "off".

Lessons: test on a moving hand outdoors before believing a wear rule; prefer rules that withhold a doubtful number
over rules that switch the sensor off; keep every threshold adjustable over Bluetooth (`bc 01`) so it can be tuned
without a reflash; and never let a check veto something the wearer asked for.

## Heart rate during exercise

Timed readings fire while walking, and a swinging arm produces a clean, repeating optical signal at 0.5, 1, 1.5 or
2 times the step rate. Before 1.210 many walking minutes carried a false value (up to the 170s). Since then the
firmware drops values within 8 % of those multiples and grades the rest as "moving", and the app shows a moving
reading only when neighbours within five minutes agree with it. The cost: a long walk can show few or no readings,
because at about 110 steps a minute the blocked bands cover 51–59, 101–119 and 152–178 bpm.

The firmware has no room for real motion cancelling (retained RAM is full). The realistic route is a workout mode on
the phone: stream raw pulse frames and the accelerometer, and track the pulse there with the movement known. A first
version exists and is marked experimental (`WorkoutHeart`, with the learned `BeliefHeart` on trial beside it; start
one on Activity). It has been scored on public datasets, not yet against a chest strap on this ring through a whole
workout, so treat its numbers as unproven.

## Things decided, so they are not re-argued by accident

- The app is free, has no account and no cloud. The one network call is the update check.
- Blood oxygen stays as it is; no more work on its absolute accuracy with this sensor.
- Alarms, reminders and automations run on the phone, not the ring (the ring has no motor).
- Firmware ships inside the app; the app does not download firmware.
- Releases are on GitHub only, not on an app store.
- Readings the wearer starts are never blocked by a wear check, and nothing is measured on the charger.

## Open work, roughly by value

- **Workout heart rate on the phone**: proving the experimental version against a chest strap on a real moving hand.
- **A memory-read command in Panko firmware** (read-only, like the patched stock build had), so contributors can
  make the dumps the boot test needs from their own ring.
- **Cold-finger data** for the heartbeat-proof threshold, and outdoor data for every wear rule.
- **Accelerometer interrupt instead of polling**, for battery life. Connection-parameter tuning for the same reason;
  neither can be tested in the emulator.
- **Identify the optical sensor** (compare the register map with the HX3602 / HX3605 datasheets) to replace
  replayed stock tables with documented settings.
- **Sensor-ID check in the trial boot:** refuse to confirm a new image if the sensors do not answer 0x11 / 0x27, so
  a ring with a different board falls back by itself.
- **More model codes tested** and added to `RingModel.TESTED`; reports welcome at hello@usucap.io.
- **Denser night heart rate** (or logging beat intervals) for better sleep staging; a sleep rule fitted on more than
  a few nights.
- **A reference comparison** of resting heart rate and HRV against a chest strap.
- **iOS.** `core/` is plain Kotlin with no Android in it and the protocol is documented here; nobody has started.
- **Other `56ff` rings** (SR-series with screens use other chips): the app may work, the firmware will not.
