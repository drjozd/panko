# The ring

## What it is

The Kmart Australia "Anko" smart ring (sold for about A$29, nine product numbers across three sizes and three
colours, listed in `core/.../RingCatalog.kt`). It is a member of a family of screenless rings sold by several
Shenzhen suppliers as SR03 / SR05 / SR06 and driven by the JRing app (`com.jaga.ibraceletplus.jyring`). The app,
protocol and firmware base come from Shenzhen KeepRapid; the Bluetooth SDK inside the app
(`com.sxr.sdk.ble.keepfit`) is shared with that vendor's watches and bands, so it knows many commands the ring
ignores. Related open work on sibling rings: atc1441's SR08 firmware, LibRing, PulseLoop, and Saksham Bhutani's
"Hacking a $7 AliExpress smart ring" (a different protocol, the same kind of hardware).

A ring from another seller that exposes Bluetooth service `56ff` will very likely work with the app. Whether Panko's
firmware runs on it depends on it having the same board; see "Model codes" below.

## Parts

| Part | What | How we know |
|---|---|---|
| Processor | Renesas (Dialog) DA14535: Cortex-M0+, Bluetooth Low Energy, 64 KB RAM, 160 KB ROM holding the Bluetooth stack, one-time-programmable memory left blank | SUOTA service, ROM symbols match the DA14535 SDK |
| Flash | SPI NOR, 512 KB, JEDEC ID `85 60 13`, standard commands (03 read, 02 program, 20 sector erase, B9 deep power-down, AB wake) | Read by `b2` on Panko firmware |
| Accelerometer | Silan SC7A20 (LIS3DH-compatible), I2C address 0x18, who-am-I 0x11. Stock runs it at 50 Hz, ±8 g. Supports 1–400 Hz, tap, 6D and free-fall interrupts | Register reads |
| Optical sensor | I2C address 0x44, ID 0x27. Green LED for heart rate, red and infrared for oxygen, four 24-bit phases per conversion, a FIFO at registers 0x40/0x41. Very likely a TianYiHeXin part (HX3602 / HX3605 family); the exact part number is not confirmed | Decoded from stock's driver; supplier listings |
| Battery | About 16 mAh lithium, charged through two pads in a clip-on dock by a charger chip | Kmart manual |
| Motor, buttons, screen, skin thermometer | None. The only temperature is the processor's own | |

The ring has a clear band on its inner side. Daylight gets through it to the optical sensor, which matters for any
logic that reads light levels (see the wear-detection history in
[health-signals-and-limits.md](health-signals-and-limits.md)).

## Pin map (DA14535, recovered from stock's pad set-up at 0x07fc7140)

| Pin | Set-up | Use |
|---|---|---|
| P0_0 | output, SPI_DO | Flash data out. **Also the chip's hardware-reset input at power-on:** firmware must switch the reset function off first thing, or the first flash command resets the chip |
| P0_1 | output high, SPI_CSN0 | Flash chip select |
| P0_3 | input, SPI_DI | Flash data in |
| P0_4 | output, SPI_CLK | Flash clock |
| P0_6 | ADC input | Battery voltage: single-ended channel 2 with the 2× attenuator |
| P0_7 | input, no internal pull | Charger status from the charger chip: **low = charging**, high (external pull-up) = not charging. Input only; never drive it |
| P0_8 | GPIO | I2C clock (bit-banged) |
| P0_9 | GPIO | I2C data (bit-banged). Getting 8 and 9 the wrong way round reads every sensor as 0x00 |
| P0_11 | input, no pull | Probably a sensor interrupt; not traced, not used |

The charge pads reach the processor only through the charger chip's status line, so firmware cannot measure or drive
them. The sleep clock is the chip's internal RCX oscillator; there is no 32 kHz crystal.

## Memory

RAM is 0x07fc0000–0x07fcffff. The bootloader copies the image from flash to RAM 0x07fc0000 and runs it there.
Retained RAM (kept through sleep) is a fixed budget set by `CFG_RET_DATA_SIZE`; Panko uses 2,800 bytes and has
about 30 to spare.

Flash:

| Range | Use | Who writes it |
|---|---|---|
| 0x00000–0x0FFFF | Vendor bootloader (version 6.0.4.326) at 0x0000, its configuration header at 0x3000 (the ring's Bluetooth address is at 0x3042), a factory image (vendor firmware 1.101) at 0x4000 | Factory only. **Never written by anything, ever** |
| 0x10000–0x1BFFF | The slot: 64-byte header + code, 48 KB. Byte 2 of the header = 0xAA marks it valid | The install step only |
| 0x21000–0x50FFF | Stock's own history pages (per weekday) | Stock |
| 0x51000–0x60FFF | Panko minute log (16 sectors, about 5.6 days) | Panko firmware |
| 0x61000–0x63FFF | Panko rest-block log (about 1,500 records) | Panko firmware |
| 0x64000 | Trial-boot record | Panko firmware |
| 0x65000–0x70FFF | Staging area for an incoming update | Whatever firmware is running |

## How the ring starts

1. The chip's ROM starts the vendor bootloader from flash 0x0000.
2. The bootloader reads image headers at 0x3000, 0x4000, 0x10000, 0x65000 and 0x71000. If the slot at 0x10000 has
   the valid flag and its CRC matches, it copies the slot to RAM 0x07fc0000. Otherwise it starts the factory image
   at 0x4000.
3. Before jumping in, the bootloader writes hand-over data into **RAM 0x07fc0110–0x07fc012f** (the ring's Bluetooth
   address at +0x112, and state the previous firmware left for itself). An image whose code occupies that range is
   overwritten and hangs on every start. Stock's code begins at 0x07fc0130, and so must any other image
   (`firmware/image/tools/sdk_build.py` arranges this). This is exactly how the first rewrite build killed a ring.
4. A slot that fails its CRC falls back to the factory image. A slot that passes its CRC but hangs does not. The
   trial boot in Panko firmware covers hangs after start-up; nothing covers a hang in the first instants except the
   emulator boot test before flashing.

The factory image at 0x4000 has its own SUOTA receiver with the same header check and install sequence as stock, so
a ring that has fallen back to it can take stock or Panko firmware again.

## Model codes

Every image header and every `0c` device-info reply carries a customer code and a device code (CID `0001`, DID
`00xx`). Stock refuses an update file whose header carries a different DID (SUOTA error 0x12), unless both fields
are zero.

- Seen on Kmart Anko rings: 0056, 0058, 0061, 0062. The code follows the production batch, not size or colour.
- The code is set by the running firmware, not by hardware. Panko firmware always reports 0058, so a ring that runs
  it reports 0058 from then on.
- Every Anko ring examined so far has the same stock firmware (1.14), the same Bluetooth layout and, as far as
  tested, the same board. Panko firmware has run with everything working on rings that originally reported 0058 and
  0056.
- To flash a ring that reports another code, the app makes a copy of the file with that code in the header
  (`FirmwareImage.restampedFor`) and asks the owner first. After a ring of a new code has run the firmware properly
  (sensors answer with 0x11 and 0x27 on `b2`, steps and heart rate arrive, gestures work), add the code to
  `RingModel.TESTED`.
- Panko firmware is hardcoded for this board. The trial boot catches an image that cannot be reached; it does not
  catch a ring whose sensors differ. Before flashing an unknown ring, the safest check is that it runs the same
  stock version and shows the same services.

A ring on stock advertises as `Anko` followed by its eight-digit Kmart product number, which is how the pairing list
can say "Large, black". On Panko firmware every ring advertises as `Panko Ring`.

## What the hardware could still do

Not used yet, known to be there: the accelerometer's 100–400 Hz rates and its tap, free-fall and wake interrupts
(Panko polls a FIFO on a timer instead, which costs battery); Bluetooth data-length extension; the optical sensor's
unused fourth phase. Not possible without opening the ring: skin temperature, ECG, skin conductance, a gyroscope.
