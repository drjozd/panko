# Panko ring firmware (in progress)

A replacement firmware for the Kmart Anko ring (Dialog DA14535). Not flashed on any ring yet. The ring keeps
running patched stock V124 until a phase-1 image has been tested on a spare ring.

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
- `image/`: the phase-1 ring image (kit application, update receiver, flash driver, packer). Not flashed yet:
  see image/README.md.
- `tests/data/`: a tester's raw pulse recordings (firmware V124, 24 Nov 2026) with reference beat times.

The vendor kit (SDK 6.0.22) is not in the repository; the image build needs it locally.
