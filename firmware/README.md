# Panko ring firmware

A replacement firmware for the Kmart Anko ring (Renesas DA14535). It ships inside the app
(`app/src/main/assets/firmware/`) and the app installs it over Bluetooth. Start with
[`handbook/firmware-guide.md`](../handbook/firmware-guide.md): layout, version history, how to build, flash and
recover, and the rules that keep rings alive.

- `docs/update-path.md`: how stock installs updates, and what a replacement must copy exactly.
- `docs/protocol.md`: the commands the new firmware answers.
- `core/`: portable C used by the firmware, tested on the computer (`make -C firmware test`):
  - `pk_beats`: beat detection on the raw pulse, integer only. On the 24 Nov recordings it finds 99–100 % of
    beats with a 2–4 ms median interval error.
  - `pk_hrq`: a heart-rate reading judged as a whole before it is logged: the seconds must agree, a value on the
    walking rhythm is turned down, and the hand's movement grades what is left (`tests/test_hrq.c`).
  - `pk_log`: the minute log in SPI flash, safe against power cuts, numbered for "everything after N" syncs.
  - `pk_flick` (1.214): flicks, wrist snaps and shakes for ring spells, the integer twin of the app's
    `FlickDetector.kt` (`tests/test_flick.c`, synthetic signals at 50 and 100 a second; docs/flick-1.214.md).
- `make -C firmware test` also compiles `image/src/pk_app.c` and `ring_motion.c` against stand-ins for the kit's
  headers (`image/tests/stubs_app`): a compile check, not a build. `make -C firmware size` estimates code and retained
  RAM for the Cortex-M0+ with clang.
- `image/`: the ring image (application, sensor drivers, update receiver, flash driver, trial boot, packer, emulator):
  see image/README.md.
- `tests/data/`: a tester's raw pulse recordings (firmware V124, 24 Nov 2026) with reference beat times.

The vendor kit (Renesas SDK6, 6.0.22) is not in the repository; the image build needs it locally
(handbook/firmware-guide.md, "Building an image").
