# The firmware

Panko's firmware is a full replacement for the ring's own. It speaks the stock protocol the app already used, adds
its own commands, and installs through the same over-the-air path as a vendor update. This page is the map; the
detail is in [`firmware/image/README.md`](../firmware/image/README.md) (the image, the boot test, the trial boot),
[`firmware/docs/update-path.md`](../firmware/docs/update-path.md) (how installs work) and
[`firmware/docs/protocol.md`](../firmware/docs/protocol.md) (every command).

## Layout

| Path | What | Builds with |
|---|---|---|
| `firmware/core/` | Portable C99, integer only, no SDK: `pk_beats` (beat detection), `pk_hr` (heart rate from beats, with the "is this blood" level check), `pk_hrq` (a reading judged as a whole), `pk_hrv` (RMSSD, breathing, irregular beats), `pk_spo2`, `pk_steps`, `pk_sleep`, `pk_log` and `pk_block.h` (the two flash logs), `pk_hist` (stock-format history replies and the wear rule), `pk_flick` (ring spells) | Any C compiler |
| `firmware/tests/` | Host tests for the core, with recorded sensor data in `tests/data` | `make -C firmware test` |
| `firmware/image/src/` | The DA14535 application: `pk_app.c` (everything the ring does, the command handler), `pk_ppg.c` (optical sensor driver, a port of stock's), `ring_motion.c` (accelerometer), `pk_board.c` (pins, battery, charger), `pk_flash.c` (SPI flash, refuses to write outside the logs and staging), `pk_suota.c` (update receiver), `pk_trial.c` (trial boot), `custom_profile/` (the `56ff` service), `config/` (Renesas SDK configuration headers) | Renesas SDK6 + `arm-none-eabi-gcc` |
| `firmware/image/tests/` | Host tests of the update receiver, flash driver and trial boot against a model of the flash chip; stand-in headers so `pk_app.c` compiles without the SDK | `make -C firmware test` |
| `firmware/image/tests/emu/` | The whole-ring emulator (`ring_emu.py`, on Unicorn): real ROM, real bootloader, a flash model, an I2C model of both sensors. Plus `compare_ppg.sh` (sensor registers against stock's), `check_rest.py`, `check_spells.py` | Python 3 + `unicorn`, and memory dumps from a ring |
| `firmware/image/tools/` | `build_image.py` (build, pack, validate, boot-test), `sdk_build.py` (builds the SDK's Eclipse project without Eclipse and places the code at 0x07fc0130), `validate_ota.py` (checks a `.bin` the way the ring will) | |

## What it does that stock does not

Wear detection (heartbeat proof, still-and-cold, the wear rule per quarter hour), rest windows (HRV, breathing rate,
irregular beats, overnight oxygen), a minute log read by sequence number, readings graded for movement, a 20/50 Hz
accelerometer stream and raw pulse frames, chip temperature, battery in millivolts with a
better curve, the trial boot and the `FAC` escape hatch, and stricter checks on incoming updates than stock makes.

## Version history

`0c` reports the version as a number: stock 114, patched stock 115–125, Panko 200 and up.

| Version | What changed |
|---|---|
| 1.200 | "Hello ring": boots, advertises, takes updates, answers `b0`/`b2`. The first build of it killed a ring (hand-over area); the fixed build and the trial boot followed the same day |
| 1.201–1.204 | Optical sensor attempts that replayed the wrong recording (the charger light, not a reading). Never use |
| 1.205 | Heart rate works: a register-exact port of stock's sensor driver |
| 1.206–1.207 | Stock protocol filled in (history, automatic readings, knocks), steps, a sleep rule fitted on a real night |
| 1.208 | Blood oxygen (stock's formula without its cosmetic clamps) |
| 1.209 | Rest windows, rest-block log, the per-block wear rule |
| 1.210 | Readings judged as a whole; walking-rhythm values dropped; movement grade in `16 a0` |
| 1.211 | Chip-temperature wear check (under 30 °C = off), `b7` |
| 1.212 | Battery read no longer skipped while a heart-rate reading runs |
| 1.213 | New battery curve with a learned full-charge voltage; millivolts in `0b` and `b0` |
| 1.214 | Ring spells (`ba`, `06 03`, `bb`), accelerometer at 100 Hz while armed. Removed again in 1.223 |
| 1.215–1.216 | Light-based wear check (infrared and green probes), live reading waits for the finger |
| 1.217 | Bright light no longer counts as "no finger" (daylight through the ring's clear band did that all day outdoors) |
| 1.218 | Never flashed |
| 1.219 | The light check no longer stops or refuses any reading; it only keeps a tally (`bc 05`). Nothing counted on the charger |
| 1.220 | Temperature wear check only on a ring that has lain still for 10 minutes |
| 1.221 | Heartbeat proof: no heart rate unless the pulse signal is big enough to be blood (level ≥ 350) |
| 1.222 | Flat and still = off: a ring lying flat (its hole upright) at the end of two still minutes counts as off until it moves. Timed readings stop; readings the wearer starts still run |
| 1.223 | Ring spells removed (they did not work well enough), which frees about 10 KB of the image and about 10 KB of RAM for later work. `ba` and `bb` are no longer answered |
| 1.224 | A timed reading whose value sits on the walking rhythm is kept and flagged as moving instead of dropped; the phone shows it marked "while moving" and leaves it out of its figures |
| 1.225 | No measurement of any kind on a ring that has lain flat and unmoved for 10 seconds, or on the charger; a running reading is ended without a value. Readings start again the moment it is picked up |

The lesson in rows 1.215–1.222 is in [health-signals-and-limits.md](health-signals-and-limits.md#telling-worn-from-not-worn).

## Building an image

You need three things that are not in this repository, and why:

1. **The Renesas SDK6 for the DA1453x** (the project was built against 6.0.22). It is a free download from
   Renesas after registering, under Renesas' licence. `--sdk-root` points at the folder that holds `sdk/` and
   `projects/`.
2. **`arm-none-eabi-gcc`.** On Debian or Ubuntu: `apt install gcc-arm-none-eabi`. The release images were built on
   one machine with one compiler version; a different version gives a different size (gcc 13 and 14 produced an
   image about 700 bytes larger than the original toolchain did for the same source), so check the size against the
   49,152-byte limit, and do not expect byte-identical output.
3. **Two memory dumps from a ring, for the boot test:** the chip's ROM (`rom_07f00000.bin`, 160 KB from
   0x07F00000) and the first 64 KB of flash (`flash_bootloader.bin`, the vendor bootloader and factory image).
   These are Renesas' and the vendor's code, so they cannot be published here. They were read from a test ring with
   a patched stock build that added a memory-read command (`0e addr` answered by `e0 addr + 16 bytes`, flash through
   stock's own read routine, read-only). Panko firmware has no such command today. Adding a read-only one is a good
   first contribution, because it would let anyone with a ring on Panko firmware make their own dumps. Put them in
   `firmware/image/dumps/`, which git ignores. Never commit them.

Then:

```
pip install unicorn
python3 firmware/image/tools/build_image.py --sdk-root <sdk folder> --version 1.2xx [--stamp N] [--dumps <folder>]
```

The script copies `firmware/image` and `firmware/core` into the SDK tree, builds, packs the 64-byte header (magic
`70 51`, code size, CRC32 of the code, version string, custom info `0x00580001`, a final XOR byte so the whole file
XORs to 0), validates it, and runs it through the emulator: real bootloader, real ROM, to the start of advertising
and into the first sleep. If that fails, or the dumps are missing, it leaves a `.untested` file and stops. Without
the SDK you can still change and test everything in `firmware/core` and compile-check `pk_app.c`
(`make -C firmware test`).

Before a build is offered to anyone, run as well: `make -C firmware test`, `compare_ppg.sh` (the sensor's register
state must equal stock's in every scenario: 22 of 22), `check_rest.py`, the trial-boot fallback
in the emulator (`ring_emu.py --overlay 64000=<spent record> --max-boots 2`), and read the retained-RAM figure from
the ELF.

What the emulator cannot tell you: anything that needs interrupts, the radio, timers or real sensors. Waking from
sleep, connections, updates and sensor behaviour are only proven on a ring.

## Getting it onto a ring

- **From the app** (the normal way): the app carries the newest `.bin`, offers it once with a sheet, and sends it
  with its own SUOTA sender (`core/.../Suota.kt`, `app/.../FirmwareUpdater.kt`). Ring › Update firmware also takes a
  file picked on the phone.
- **Any SUOTA sender works**, including Renesas' own SUOTA phone app: the ring's receiver follows the SDK's message
  flow. Memory device SPI flash (`0x13000000`), block size 240.
- **First flash from stock:** stock's receiver checks only the header (magic, the DID, a version string that looks
  like `1.xxx`, a non-zero size) and a one-byte XOR. That is why the file must carry the ring's own DID, and why the
  app restamps it for rings that are not 0058.
- After the ring restarts, connect and send a command within five minutes (the app does this by itself). That
  confirms the image. Then check `b2`: accelerometer 0x11, optical 0x27.

Keep the phone beside the ring during an install; it takes under a minute. The ring refuses to install below 3.6 V unless it is charging.

## Getting back

| Situation | What happens / what to do |
|---|---|
| New image never hears from a phone | After 4 unconfirmed starts it clears its own valid flag and the bootloader starts the factory image (1.101), which takes any valid update again |
| You want stock behaviour back | Send `b9 46 41 43` (`FAC`): the ring falls back to the factory image at once. From there, install the stock update file. That file is the vendor's and is not in this repository; the vendor app downloads it when it offers an update |
| Slot fails its CRC (interrupted copy) | Bootloader starts the factory image. Panko's install also verifies the copy and retries up to three times before marking it valid |
| Image passes CRC but hangs before it can count a trial start | Nothing recovers this without opening the ring. This is what the emulator boot test exists to prevent |
| Power lost during the erase-and-copy | The slot is left invalid, so the bootloader starts the factory image. Panko also refuses to start an install on a low battery |

## Constraints to design within

- **Size:** 49,152 bytes for header + code. 1.225 is 37,200 (1.222, the last with spells, was 46,800).
- **Retained RAM:** 2,800 bytes. It was within about 30 bytes of full up to 1.222; taking the spells out in 1.223 freed
  room, but read the figure from the ELF before adding state. Heavy signal processing belongs on the phone, fed by
  the raw streams.
- **Battery:** about 16 mAh. The optical sensor is the big cost; the accelerometer FIFO is polled on a timer
  (500 ms, 100 ms while streaming), which is the next thing worth moving to the accelerometer's interrupt.
- **No floating point** in `firmware/core`; keep it integer and deterministic so host tests equal the ring.
- **Protocol rules:** never answer a packet that was not parsed fully, clip every length and index, stop streams on
  disconnect, and keep `fd` (reboot after update) and the update path exactly as stock.
- **Nothing is measured on the charger**, and readings a wearer starts are never refused.

## Stock internals worth knowing (version 1.14)

Useful when porting more of stock's behaviour. Addresses are RAM addresses.

| What | Where |
|---|---|
| Pad set-up | 0x07fc7140 |
| Battery routine | 0x07fc0b44 (charger pin read at 0x07fc0ba6) |
| Bit-banged I2C | 0x07fc4fbc–0x07fc5050 (data P0_9, clock P0_8) |
| Flash driver (buffer, address, length, mode) | 0x07fc1aa0 |
| SUOTA handlers | 0x07fc7ee4 (memory device), 0x07fc7eb8 (length), 0x07fc7d00 (data), 0x07fc81ac (install on disconnect) |
| Optical sensor: start, request picker, mode switch | 0x07fc4768, 0x07fc1644, 0x07fc50c0 |
| Optical sensor state / calibration / results | 0x07fcdd94, 0x07fcde10 + 0x4c, 0x07fcde80 |
| Sensor register tables | default 0x07fcb870, heart-rate mode 0x07fcb7f6, calibration 0x07fcb5fc, measuring 0x07fcb85e, stop 0x07fcb5e6 |
| Oxygen calibration and loop | 0x07fc4cea, 0x07fc53d0–0x07fc563c, 0x07fc578c–0x07fc59a6 |
| Stock's "worn?" routine (always yes in normal use) | 0x07fc4e48 |

How stock runs a heart-rate reading (and so how `pk_ppg.c` does): reset the sensor, load the default table and the
heart-rate table; calibrate at 100 samples a second (probe at LED 64 with on-time 5; pick a dark offset; LED current
from the response, capped at 25; step the green offset until the level is in 150,000–350,000); then measure at 25
frames a second through the FIFO, where channel 1 is the green pulse; if the level leaves 100,000–400,000 three
passes running, search the offset again. Stock's tables carry pauses that an I2C trace does not show; leaving them
out breaks the sensor. Oxygen uses the same start with red (LED register 0x27) and infrared (0x29) phases and makes
both channels' levels equal, so the figure is simply red's pulse over infrared's.
