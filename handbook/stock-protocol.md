# The stock protocol (service `56ff`)

What the ring's original firmware (1.14) says and understands. Panko firmware keeps this protocol for everything the
app already used and adds its own commands on top ([../firmware/docs/protocol.md](../firmware/docs/protocol.md)).
The code that speaks it: `core/.../Commands.kt` (phone to ring), `core/.../Decoder.kt` (ring to phone),
`core/.../HistoryPager.kt` and `SyncPlanner.kt` (history), `core/.../RingSimulator.kt` (a fake ring with the real
one's quirks, used by the tests and the demo mode).

Sources: a Bluetooth capture of JRing 2.0.2, a decompile of that app, live tests, and stock's machine code.

## Bluetooth layout

| Service | Characteristics | Use |
|---|---|---|
| `56ff` | `33f3` write, `33f4` notify | Everything on this page |
| `FEF5` | Renesas SUOTA set | Firmware update ([update-path.md](../firmware/docs/update-path.md)) |
| `1812` (HID) | Mouse report and a touch/digitizer report | Stock's "short video" swipe control. Stock only |

- Packets are 20 bytes. Byte 0 is the command. Fields are little-endian. Unused bytes are zero. Commands may be sent
  shorter.
- No encryption, no bonding, no pairing. **Do not pair the ring in the phone's or computer's Bluetooth settings;**
  connect from the app or tool only.
- The ring takes one connection at a time. The vendor app must be uninstalled or force-stopped first.
- The ring drops an idle link after about 20 seconds: send `3a` as a keep-alive.
- After a disconnect it advertises slowly; a scan can take 10–20 seconds to find it.

## Time

The ring's clock runs on **local wall-clock seconds**, not UTC. `01` sends `utc + offset` as a u32 at byte 1 and the
offset in whole hours at byte 5. Every timestamp read back is local, and the phone must subtract. `RingClock` in
`Decoder.kt` does this through the phone's time zone so that records from before a daylight-saving change still land
on the right instant. A ring that has just restarted has no clock until the first `01`.

(Panko firmware's own logs, read with `b1` and `b6`, are in true UTC.)

## Phone to ring

| Cmd | Meaning | Layout and notes |
|---|---|---|
| `01` | Time sync | local seconds u32 @1, offset hours i8 @5. Echoed as `01` |
| `02` | User profile | @1 age (low 7 bits) with bit 7 = male, @2 height cm, @3 weight kg, @4 units 0 = metric. Used for stock's distance and calories |
| `04 n` | Vibrate / find, n seconds | In the protocol; this ring has no motor |
| `07 01` / `07 00` | Gesture ("selfie") mode | While on, a clench or sharp tap arrives at once as `06 02` |
| `08` | Sedentary reminder set-up | Sent all-zero by the vendor app |
| `0b` | Battery request | Reply `0b`: percent @1, charging @2 |
| `0c` | Device info request | Reply `0c`: version u16 @1 (114 = 1.14), Bluetooth address @3–8, CID u16 @9, DID u16 @11 |
| `0d`, `1c` | Alarm slots, alarm label | Not used by Panko (alarms run on the phone) |
| **`0e`** | **Device mode with a password: includes factory reset and power-off** | **Never send.** Refused by the app's console |
| `10 d` | Step and sleep history for day offset d (0 = today, up to 6) | Replies `10` and `11`, see below |
| `14 b4` | Start a live heart-rate reading | `14` notifications, then `27` |
| `15` | Stop it | |
| `16 d` | Stored heart-rate readings for day offset d | Replies `16 f0`, `16 a0` …, `16 ff` |
| `19` | Automatic heart-rate schedule | @1 start hour, @2 start minute, @3 end hour, @4 end minute, @5 on, @6 interval in minutes, @7 always 1. The vendor app sends 00:00–23:59 every 30 minutes |
| `1a` | Daily step goal | u32 @1 |
| `1b` | Device settings | Only the vendor app's exact packet is reproduced; byte 11 switches the HID swipe control |
| `1d` | Hour format | |
| `1f` | Device code | |
| `20` | Feature bitmap request | Reply `20` + 12 bytes. This ring: `62 e0 07 28 09 0a fe bb 00 00 00` |
| `21` | Locale | |
| `23 02` / `23 00` | Start / stop a blood-oxygen reading | `24` results, then `28`. (`23 01` would be blood pressure, which the ring cannot measure) |
| `25` | Multi-sport data | Not used |
| `31` | Unknown; the vendor app sends two at every connect | Reproduced byte for byte in `Commands.jringHandshake` |
| `3a` | Keep-alive | No reply on stock |
| `48` | App id string | Part of the vendor handshake |
| `4b` | Bind handshake replies | `4b 01 00 01` app start, `4b 04 00 01` success. Treated as dangerous in the console |
| `50 01` / `50 00` | Factory test mode: stream sensor frames | See "Sensor stream" |
| `52` | App state | @5 = 1 foreground, 2 background |
| `53`, `54` | Binding / Wi-Fi state on other products | Never send |
| `78` | Assorted switches on other products | The ring echoes them and does nothing |

`Commands.jringHandshake()` replays the extra packets the vendor app sends at every connect (`48`, `1d`, `08`,
`31`, `31`), so the ring sees the session start it expects.

## Ring to phone

| Cmd | Meaning | Layout |
|---|---|---|
| `01` | Time sync done | ring seconds u32 @1 |
| `03`, `13` | Today's running totals (`13` = a summary) | time u32 @1, steps u32 @5, metres u32 @9, kcal u32 @13. `03` is pushed as steps change |
| `06 n` | Something done on the ring | 1 find phone, **2 clench / shutter**, 4 end call, 8 answer, 16 play/pause, 32 next, 64 previous, 65/66 camera open/close, 67 sync time, 68/69 volume. Only 2 has been seen from this ring |
| `0b` | Battery | percent @1, charging @2 (1 = on the charger). Also pushed unasked |
| `0c` | Device info | as above. Panko prints it as `CCCCDDDDVnnn`, for example `00010058V114` |
| `10` | Step block | start time u32 @1, then 15 bytes: steps in each minute of the quarter hour |
| `11` | Sleep block | start time u32 @1, then 15 bytes: a sleep code per minute. 0 awake, 1–79 light, 80 and up deep. Stock uses 40 and 99 |
| `14` | Live heart rate | time u32 @1, bpm @5. bpm 0 = nothing yet |
| `16 f0` | Heart-rate history header | count u16 @6 |
| `16 a0` | Heart-rate history | time u32 @2, six values @8–13 and six @14–19. On this ring one packet is one scheduled reading and all twelve values are equal (`HeartRateMinutes.minuteAverages`). Bytes 6 and 7 are zero on stock |
| `16 ff` | Heart-rate history end | |
| `20` | Feature bitmap | 12 bytes, bits LSB first |
| `24` | Spot result | heart rate @1, systolic @2, diastolic @3, oxygen @4, fatigue @5, stress @6. 0 = not measured. Only heart rate and oxygen are real on this ring |
| `27` | Heart-rate reading ended | |
| `28` | Oxygen reading ended | |
| `4b` | Bind handshake from the ring | action @1, state @2 |
| `50 00` | Sensor frame | see below |
| `f6` | Firmware build | u16 @4 |

`Decoder` keeps anything it does not know as `RingEvent.Unknown`, and the app stores every packet raw in its `raw`
table, so nothing the ring says is lost while a meaning is still unknown.

## History, and its traps

The ring answers one history request at a time. A request that arrives while a reply is still streaming truncates
the one in flight. `HistoryPager` therefore walks one day at a time: `10 d`, wait for silence, `16 d`, wait for
`16 ff`, next day.

- **Stock ignores most `10 d` requests.** Over two days of testing it answered about one in six, at the same rate
  whatever else was going on, and a repeat had the same odds as a first try. When it does answer, the first block
  arrives within a second. The pager asks again after 2.5 seconds of silence, several times, before moving on.
  `16 d` is answered every time but streams slowly with pauses.
- Stock sends nothing for a quarter hour without steps, plus an all-zero block for 23:45 every day. "No block" means
  "no steps", but only for a day whose history was answered at all.
- Stock keeps seven days, as per-weekday pages. Day offsets are relative to the ring's local date.
- Stock's sleep codes come from movement alone. The app does not trust them as sleep by themselves: a night only
  counts when heart-rate readings prove the ring was worn (a ring lying in its case is perfectly still).

## Sensor stream (`50`)

`50 01` makes stock send a `50 00` frame about once a second:

| Bytes | Field |
|---|---|
| 2 | Status: bit 1 = on the charger (from pin P0_7) |
| 3–4 | An optical test value on early stock; zero on later builds |
| 11–12, 13–14, 15–16 | Accelerometer X, Y, Z, signed 16-bit, about 1024 per g |
| 18 | Battery percent |
| 19 | Low byte of today's steps |

Stock's rate is fixed near 1 Hz, enough for slow hand orientation but not for flicks. Gesture mode (`07 01`) works
alongside it, so stock already gives "tilt to choose, clench to click". Patched stock and Panko firmware add `a0 r`
to set the rate (0 = 1 Hz, 1 = 20 Hz, 2 = 50 Hz), and bit 1 of the `50` flag for raw pulse frames (`a1` packets:
frames left @1, then two frames of two signed 32-bit channels at @4 and @12).

## What stock does wrong, which Panko works around or replaces

- **No wear detection.** Its "is it on a finger" routine always answers yes in normal use. Off the finger it still
  takes readings, and about one in thirty finds a "pulse" in noise (typically 100–170 bpm). The app filters these
  on stock; Panko firmware stops them at the source.
- **Heart rate while walking** often locks onto the arm's swing at 0.5, 1, 1.5 or 2 times the step rate.
- **Blood oxygen is cosmetic at the top and bottom:** stock shows 99 as a random 97–99 and anything under 93 as 92.
- **Battery percent** comes from a simple voltage curve (3.45 V = 0, 3.87 V = 50, 4.10 V = 100). After a full charge
  the cell sits above 4.10 V for half a day, so stock reads 100 % for hours and then falls fast.
- **Live stream is 1 Hz**, and nothing raw is available from the pulse sensor.
- **No HRV, breathing rate or overnight oxygen.** These need the raw pulse and exist only on Panko firmware.

## Tools for exploring a ring

- The app: Ring › Developer has a raw console (type hex, see every packet, dangerous commands refused) and
  Your data › Save and clear exports the packet log as a zip.
- Any Bluetooth LE tool works: connect, subscribe to `33f4`, write to `33f3`. A dozen lines of Python with `bleak`,
  or a Web Bluetooth page in Chrome, is enough to send `0c` and read the reply.
- An Android "Bluetooth HCI snoop log" taken while the vendor app syncs is how the command table was first built.
