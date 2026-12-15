# How the stock firmware updates itself (recovered from V114, 25 Nov 2026)

This is the part of the ring a replacement firmware must get exactly right. The bootloader in flash below
0x10000 is never written by any update. Each running firmware installs the next one itself. A firmware
that gets this wrong can still run, but it can never be replaced again without opening the ring.

All addresses are V114 code addresses (file offset = address − 0x07fc0000 + 64).

## Flash layout (SPI NOR, at least 512 KB)
| Range | Use |
|---|---|
| 0x00000–0x0FFFF | Bootloader and whatever else the factory put there. Never touched. |
| 0x10000–0x1BFFF | **Running image** (48 KB): 64-byte header + code. The bootloader loads it. |
| 0x21fec + dow × 0x1000 | Stock per-weekday history pages (stock only). |
| 0x65000–0x70FFF | **Staging area** for an incoming update (header + code). |

## Receiving an update (SUOTA service FEF5, SDK message flow, vendor handlers)
- **Memory-device write** (handler 0x07fc7ee4): value `0x13xxxxxx` = SPI flash, starts the transfer; `0xFE000000` = end:
  status 2 (done) if the running XOR of all bytes is 0, else 4 (CRC error); `0xFD000000` = reboot: sets a "reboot
  pending" flag (state + 0x24) and disconnects (`app_easy_gap_disconnect`); `0xFF000000` = abort.
- **Patch length** (handler 0x07fc7eb8): block size, accepted if 1 ≤ len < 0x201 (else status 7 or 5).
- **Patch data** (handler 0x07fc7d00): bytes are gathered in a 512-byte buffer (0x07fccac4) until a block is complete;
  every byte is XORed into the running check (state + 0x20).
- **First block** (image index 0) must hold a 64-byte header that passes:
  - bytes 0–1 = `70 51` ("pQ");
  - u16 at 0x25 = 1 and u16 at 0x27 = 0x58 (the Anko custom info), or both 0;
  - byte 0x0D = `.` (the version string at offset 12 looks like "1.xxx");
  - code size (u32 at 4) ≠ 0.
  Then: staging base = **0x65000**; erase `0x65000 … +code size + 0x40` (4 KB sectors); write the header with
  byte 2 = 0xFF (not yet valid) and byte 3 = 0x00, other header fields as received; write the rest of the block
  at 0x65040. Sets "new image received" (state + 0x28 = 1).
- **Later blocks** are written at 0x65000 + image index, clipped to code size + 0x40.

## Installing (disconnect handler 0x07fc81ac)
When the link drops with "reboot pending" set:
1. If "new image received": erase **0x10000, length 0xC000** (12 × 4 KB); copy **48 × 1 KB** from 0x65000 to 0x10000
   (read into RAM, page-program out); write **0xAA at 0x10002** (the valid flag).
2. Save state (0x07fc2b74) and `platform_reset(0x11111111)`.

The copy is always exactly 48 KB, so **header + code must not exceed 49,152 bytes**. Stock V114 is 47,684.
There is no fallback: a power loss between the erase and the valid flag leaves no bootable image.

## Flash driver (0x07fc1aa0: buffer, address, length, mode 0 read / 1 write / 2 erase)
Built on the ROM SPI routines (`spi_cs_high` 0x07f203f5, `spi_set_bitmode` 0x07f20361, `spi_access` 0x07f20411),
SPI block at 0x50001200. Every call first reloads the watchdog (0x50003100 = 200).
- Wake: `AB` (release from deep power-down).
- Busy wait: `05` read status until bit 0 clears (timeout 0x1E847F polls).
- Write enable: `06`, then status bit 1 (WEL) must be set.
- Read: `03` + 24-bit address, any length (clipped at 8 MB).
- Write: `02` + address, split at 256-byte page boundaries, busy wait after each page.
- Erase: `20` + address per 4 KB sector (address rounded down to 4 KB, length rounded up), busy wait each.
- End of every call: `B9` (deep power-down).

Standard JEDEC NOR commands. The chip's ID was never read by the stock firmware.

## What a replacement must do
1. Keep the FEF5 service and accept exactly the header rules above (so stock and patched images install).
2. Stage at 0x65000, install by the same erase/copy/flag sequence, at the same moment (after the reboot command
   and disconnect), then reset.
3. Use the same flash commands, with the watchdog reloaded and the chip put back to sleep.
4. Stay under 49,152 bytes including the header.
5. Never write anything below 0x10000, and nothing in 0x10000–0x1BFFF except during the install.

## Panko's own sender (Dec 2026)
Panko sends firmware itself: Ring › Update firmware, pick a `..._SUOTA.bin` on the phone. No vendor app needed.
- `core/.../Suota.kt`: `FirmwareImage.parse` refuses a file before anything is sent unless it passes the same checks as
  `validate_ota.py` (header, length, 48 KB slot, CRC32, XOR8, product code 1/0x58, start vectors). `Suota.plan` is the
  vendor app's sequence: `0x13000000` → status 0x10, pin map, block size 240, 20-byte writes per block → 0x02 each,
  `0xFE000000` → 0x02, `0xFD000000`. The file goes out with one appended XOR byte, as the vendor app does.
- `app/.../FirmwareUpdater.kt` does it on a Bluetooth link of its own while `RingSession.hold(true)` keeps Panko away.
  After the restart Panko connects again and checks the version the ring reports.
- Tested against a model of this receiver in `SuotaTest` (real 1.211 file, every block size from 64 to 512, refused
  blocks, dropped links, a lost reboot-write callback). The first block must be at least 64 bytes (the header).

### "Ring update found" (Dec 2026)
Panko offers firmware on its own: when the connected ring reports an older Panko version than a file it can see, a
sheet slides up over the dimmed app with Install now / Install later (later = ask again in 24 h).
- Files it sees: `app/src/main/assets/firmware/*.bin` (ship the newest build with each Panko release; replace the old
  one) and the phone folder `/sdcard/Android/data/io.usucap.panko/files/firmware/` (e.g. `adb push`).
- A `.txt` with the same name holds one or two plain lines of what's new, shown on the sheet.
- Only Panko builds (1.2xx) newer than the ring, for product 0058 (`FirmwareOffer.pick`). Stock files are never
  offered; they still go on by hand from Ring › Update firmware.

## Flashing without touching the phone (testing loop)

A debuggable "usb" build of Panko listens for `adb shell am broadcast -a io.usucap.panko.DEBUG -p io.usucap.panko --es cmd flash`
(the night helper's `debug flash`). It installs the newest Panko firmware the app carries that is newer than the ring's,
with no sheet or confirmation, and logs each step to Panko's event log. `debug status` asks the ring for 0b, 0c and b0
(from 1.213 the 0b and b0 replies carry the battery voltage in mV, little-endian, at bytes 3-4 and 10-11).
