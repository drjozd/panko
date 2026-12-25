# The ring image

This page grew with the image and keeps its history (the brick, the boot test, the trial boot, the first builds).
For the current state, the version history and how to build, see
[`handbook/firmware-guide.md`](../../handbook/firmware-guide.md).

**25 Nov 2026: the first build of this image killed the spare ring.** Root cause, found by running the ring's own
bootloader and the chip's ROM (both copied off the test ring with V125) in `tests/emu/ring_emu.py`:

- The vendor bootloader at flash 0x0000 loads the image to RAM 0x07fc0000, then writes its hand-over data (the
  ring's Bluetooth address from flash 0x3042, and more) into RAM 0x07fc0110-0x07fc012f before starting it. Stock
  V114 keeps that area free: its code starts at 0x07fc0130.
- The kit's linker script puts `Reset_Handler` at 0x07fc0114. The bootloader overwrote its first instructions, so
  the chip jumped into the default exception handler (an endless loop) on every start: no advertising, no update.
- Fixed in `tools/sdk_build.py` (the code now starts at 0x07fc0130). The image also takes the ring's Bluetooth
  address from that hand-over area, as stock does.
- In the emulator the old build dies in `Reset_Handler`; the fixed build and stock V125 both run through the
  bootloader, the kit start-up and the Bluetooth stack to `lld_adv_start` (advertising), calling the same ROM code.

Other things the bootloader does (from the emulator): it reads image headers at 0x3000 (its own config, bootloader
6.0.4.326), **0x4000 (a factory image, V1.101)**, 0x10000 (the slot), 0x65000 and 0x71000; if the slot's CRC is
wrong it starts the factory image at 0x4000 instead. So a corrupt slot falls back to factory firmware; an image that
passes the CRC but hangs (like the first build) does not.

`tools/build_image.py` now refuses to produce an image unless it passes that boot test (it needs the dumps in
`image/dumps/`, which stay out of git like the vendor kit).

What the boot test does and doesn't prove (independent review, 25 Nov): it runs the real bootloader and ROM from
power-on to the start of advertising and then into the first sleep, and fails on any fault, a jump into the default
handler, bootloader writes outside its hand-over area, or image code placed in that area. It does not deliver
interrupts or radio events, so waking from sleep, connections, sensors and updates are not covered; and OTP is
modelled as blank. An image that hangs later would still look like the first brick.

**Before flashing a spare:** its bootloader may differ (the first spare had product code 0x0061). Flash V125 with
that ring's product code first, dump its flash 0x0000-0xFFFF with `DUMP ROM (V125).cmd`, and compare with
`dumps/flash_bootloader.bin`; only flash this image if the bootloader matches (or rerun the boot test with its own).

## Trial boot (added 25 Nov, before the first flash on the main test ring)
An image that passes the bootloader's CRC but hangs or can't be reached would otherwise start forever. `src/pk_trial.c`
makes every new image prove itself:
- Flash sector 0x64000 holds a trial record for the image in the slot (keyed on the slot's CRC). Every power-on
  before confirmation spends one attempt; the record is checked at the end of `periph_init`, once per power-on.
- The first command a phone sends (Panko sends several as soon as it connects) confirms the image for good; an OS
  reconnect alone doesn't, since a command proves the write path the escape hatch and updates need. With no command
  within 5 minutes of a start, connected or not, the firmware restarts itself (another attempt). A crash or hang
  restarts it through the watchdog (another attempt).
- After 4 unconfirmed starts, the 5th erases the trial record, clears the slot's 0xAA valid flag at 0x10002 (read
  back before restarting; if it didn't take, the image keeps running) and restarts. The bootloader then starts the
  factory image (V1.101 at 0x4000), whose own SUOTA receiver (checked in its code: same header check and install
  sequence as stock) takes V125/V124, or this build again, back into the slot.
- Escape hatch: `b9 46 41 43` ('FAC') does the same at once (`RESCUE back to factory firmware.cmd` on the PC).
- Tested: `tests/test_trial.c` (host, NOR model) and the emulator with a pre-spent trial record
  (`ring_emu.py --overlay 64000=<sector> --max-boots 2`): the image clears the flag, restarts, and the bootloader
  starts V1.101, which reaches advertising.
- Not covered: a hang before `periph_init` finishes on the first instant of start-up (the boot test covers that
  path), or a hang the watchdog can't see.

## What it does (1.206, 26 Nov)
- Advertises as "Panko Ring" with the stock service layout (56ff / 33f3 / 33f4) and the update service (FEF5).
- Speaks the stock protocol the Panko app uses: 01 time, 02 profile, 03 live step totals (pushed), 06 02 knocks (while
  07 01 is on), 0b battery (asked and pushed; on the charger the level creeps up as stock's does), 0c device info
  (version 206, CID 0001, DID 0058), 10 step history with 11 sleep blocks (+ the 23:45 block), 14/15 live heart rate
  (14 every 1.5 s, 27 when done; re-posting 14 keeps it running 25 s more), 16 heart-rate history (f0 / a0 / ff),
  19 automatic heart rate (a 20-40 s reading every N minutes, not on the charger), 20 stock's feature bitmap, 23 SpO2
  answered 28 at once (not measured), 3a echoed, 50 accelerometer stream (bit 0) and raw pulse frames (bit 1, A1
  packets as V124), a0 stream rate, a0 10 chip temperature, a0 31/30 the light flash. Plus Panko's b0/b1/b2/b4 and the
  b9 'FAC' escape hatch.
- Optical sensor (src/pk_ppg.c): a port of stock's driver (reset, default set, heart-rate mode, the LED and offset
  calibration, the level watch, stock's stop), checked against stock in the emulator: the sensor's whole register
  state is identical on four finger models, and for the charging light, the full light and light-off.
  Project doc: optical-sensor-driver.md.
- Heart rate (core/pk_hr.c): the median of the last beat intervals from core/pk_beats, reported only when the signal
  repeats at that interval (autocorrelation >= 0.45) and the intervals are regular. Sensor noise gives no value.
- Charger lights as stock: one while charging, another once full; nothing measured on the charger.
- Steps: core/pk_steps.c, a rhythm-gated counter on the 50 Hz accelerometer. Sleep codes: core/pk_sleep.c (not yet
  fitted to real nights).
- Minute log (0x51000-0x63FFF, about 6.7 days): steps, heart rate, a movement count, battery, charging; history
  replies are built from it (core/pk_hist.c). Time comes from the BLE core's 625 us counter.
- Not yet: SpO2, the wear check.
- Takes updates exactly like stock (docs/update-path.md), with extra safeguards: it installs only after the end
  command succeeded and the CRC32 in the header matches the staged code read back from flash; it refuses an image
  larger than the 48 KB slot; it refuses to start an install below 3.6 V unless charging; after copying it checks
  the copy's CRC32 and retries (up to three times) before marking it valid.

## What differs from the October build (custom-firmware/), which must never be flashed
- P0_0 is both the flash's data line and the chip's hardware-reset input. Stock switches the reset function off
  first thing at boot; the October build never did, so its first flash command would most likely have reset the
  chip, on every boot. (Found by the brick review on 25 Nov.)
- Update path: stock's single slot and staging area, not the kit's two banks and product header at 0x38000.
- P0_7 (the charger's status line) is an input only; the October build drove it as an LED.
- No pairing, so the kit's bond list never writes flash at 0x1E000.
- Production build: a fault resets through the watchdog instead of halting.
- Its own flash driver (a port of stock's) refuses to write outside the log and staging areas.

## Build
    python3 tools/build_image.py --sdk-root <custom-firmware>/Firmware_src [--stamp N]
needs the vendor kit (custom-firmware/Firmware_src on the PC) and arm-none-eabi-gcc. Output:
`out/Panko_Ring_1_200_SUOTA.bin` (about 21 KB of the 48 KB slot), checked by tools/validate_ota.py.

## Tested on the computer
`make -C firmware test` runs the update receiver and flash driver against a model of the SPI flash chip, fed the way
the kit's SUOTA task feeds them. It installs an image from our own packer, stock V114 and patched V124 (local
files, not in the repository), and refuses a corrupted byte, a missing end command, a short transfer, a CRC32
mismatch the XOR can't see, headers stock would refuse, an image too big for the slot, and an abandoned second
transfer. It survives a copy that fails once. Nothing below 0x10000 is ever written, and the flash status register
never is.

## First test on a spare ring
1. Flash the spare with patched stock V124 first and confirm it updates normally (proves the phone side).
2. Send this image. Expect: status 2 (done) after the end command, reboot, "Panko Ring" in a scan within 10 s.
3. Connect, send `b2`: expect accelerometer 0x11, optical 0x27, a JEDEC ID, and `b0` with a plausible battery mV.
4. **The deciding test:** send V124 back to it. If the ring comes back as V124, every later phase is recoverable.
5. Watch for: LEDs left on (the image doesn't touch the optical sensor, so whatever state stock left it in
   remains until the next power cycle), warm ring, battery falling faster than stock over a few hours.

## Open questions
- Stock also installs the kit's "skip slave latency" ROM patch (PATCH_ADDR0 = lld_evt_schedule_next). The kit
  header switches that patch off for the DA14535, so stock's build must have edited the kit. It lets the ring answer
  at the next connection event instead of waiting out the latency; it isn't needed for safety. Left out for now.
- Bluetooth address: the kit takes it from the chip's OTP like stock does; if OTP is blank it falls back to the
  kit default 48:23:35:F4:00:10. `0c` reports it; Panko may need to forget and re-find the ring.
- The app wakes every 500 ms (100 ms while streaming) to empty the accelerometer FIFO; battery life will likely be
  worse than stock until phase 4 moves that onto the accelerometer's own interrupt.
