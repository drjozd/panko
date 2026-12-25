# Panko handbook

What the project has learned about the ring, written down so that a person or a coding agent who has never seen it
can carry the work on. [`AGENTS.md`](../AGENTS.md) is the short version with the rules; these pages are the detail.

| Page | What is in it |
|---|---|
| [ring-hardware.md](ring-hardware.md) | The chip, sensors, pin map, flash and RAM layout, boot chain, model codes, the ring family it belongs to |
| [stock-protocol.md](stock-protocol.md) | The Bluetooth protocol of the ring's original firmware (service `56ff`), packet by packet, with its quirks |
| [../firmware/docs/protocol.md](../firmware/docs/protocol.md) | What Panko's firmware adds: commands `b0`–`bc`, wear detection, rest windows, ring spells |
| [../firmware/docs/update-path.md](../firmware/docs/update-path.md) | How firmware is installed over Bluetooth (SUOTA), and what a replacement must copy exactly |
| [firmware-guide.md](firmware-guide.md) | How the firmware is organised, built, tested, flashed and recovered; version history; what each safeguard is for |
| [app-guide.md](app-guide.md) | How the Android app is organised, how data flows, how to add a command, a calculation or a screen |
| [building-and-releasing.md](building-and-releasing.md) | Toolchains, tests, CI, signing, releases, the update check, running a fork |
| [health-signals-and-limits.md](health-signals-and-limits.md) | What each number is built from, how good it is, what was tried and dropped, open work |

## Words used in this project

| Word | Meaning |
|---|---|
| Stock | The firmware the ring is sold with (version 1.14, reported as `114`), and its protocol |
| Factory image | A second, older vendor firmware (1.101) at flash 0x4000 that the bootloader starts when the main slot is invalid |
| Patched stock | Stock with small binary patches, versions 115–125, used before the rewrite. Not in this repository |
| Panko firmware | The rewrite in `firmware/`, versions 1.200 and up (reported as `200`, `221`, …) |
| Slot | Flash 0x10000–0x1BFFF, the one place a running image lives |
| SUOTA | Renesas' "software update over the air" Bluetooth service (`FEF5`), the only way firmware gets onto a ring |
| DID / model code | A 16-bit product code the firmware reports (`0c` reply) and the update header carries. 0058 on the first test ring |
| Trial boot | A new image must hear from a phone within a few starts or the ring falls back to the factory image |
| Rest window | Two minutes of pulse taken by the ring itself while the hand is still: HRV, breathing, then an oxygen check |
| Minute log | The ring's own record of each minute (steps, heart rate, movement, temperature, battery) in flash |
| Ring spells | Flicks, snaps and shakes detected on the ring and mapped to phone actions |
| Knock | A sharp tap or clench the ring reports instantly as `06 02` |
| Pose | One of six calibrated hand orientations used for gesture navigation |
| PPG | The optical pulse sensor (green for heart rate, red and infrared for oxygen) |
| Usb build | A debuggable release build of the app used in a testing loop over `adb` |

## Where facts come from

Everything here was recovered by capturing the vendor app's Bluetooth traffic, decompiling the vendor app, reading
the stock firmware's machine code, running the chip's ROM and the vendor bootloader in an emulator, and measuring on
real rings. Addresses like `0x07fc7140` are RAM addresses in stock version 1.14 (file offset = address − 0x07fc0000
+ 64). Where something is a guess or was measured once, the page says so. If the code and a page disagree, the code
is right: fix the page.
