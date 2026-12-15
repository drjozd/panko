#!/usr/bin/env python3
"""
Rest windows end to end in ring_emu.py (firmware 1.209+): a two-minute window on a recorded pulse, its oxygen check,
the record in the rest-block log; a window on noise; the A0 31 flash arriving in a window and in a check.

  check_rest.py <rom> <bootloader flash dump> <ROM symbols> <Panko SUOTA> <Panko ELF> <pulse file> <noise file>

The emulated clock runs fast, so deadlines are pushed out before every tick and pulled in to end a window; the image
is marked as confirmed by a phone (an unconfirmed one restarts after five minutes, before the tick reaches the light).
Exit status 0 when every expectation holds.
"""
import os, re, subprocess, sys, tempfile

rom, flash, syms, img, elf, pulse, noise = sys.argv[1:8]
here = os.path.dirname(os.path.abspath(__file__))
nm = subprocess.run(["arm-none-eabi-nm", elf], capture_output=True, text=True, check=True).stdout
A = {m.group(2): int(m.group(1), 16) for m in re.finditer(r"^([0-9a-f]{8}) \w (\w+)$", nm, re.M)}
FAR = "ffffff7f"


def a(name):
    return f"0x{A[name]:08x}"


WARM = 44218 + 1472     # the chip's ADC at 35 °C (25 °C word 44218, 147.2 a degree): on a finger
COLD = 44218 + 442      # 28 °C: lying on a table (1.211 measures nothing then)


def run(lines, pulse_file, chip=WARM):
    with tempfile.NamedTemporaryFile("w", suffix=".after", delete=False) as f:
        f.write("\n".join(lines) + "\n")
    env = dict(os.environ, PULSE_FILE=pulse_file, CHIP_ADC=str(chip))
    out = subprocess.run([sys.executable, os.path.join(here, "ring_emu.py"), "--rom", rom, "--flash", flash, "--symbols", syms,
                          "--image", img, "--app-elf", elf, "--after", f.name], capture_output=True, text=True, env=env).stdout
    os.unlink(f.name)
    return [bytes.fromhex(m.group(1).replace(" ", "")) for m in re.finditer(r"^\s+0x07fc[0-9a-f]{4}: ((?:[0-9a-f]{2} ?)+)$", out, re.M)]


def start():        # the clock set, half an hour still, a phone has spoken, a window started
    return [f"mem {a('got_command')} 01", f"mem {a('utc_at_boot')} 00e1f66a", f"mem {a('still_min')} 1e", f"call {a('rest_start')}"]


def ticks(n, deadline):
    return [x for _ in range(n) for x in (f"mem {a(deadline)} {FAR}", f"call {a('tick')}")]


def state():        # hr_mode, ox_on, rest_ox, light_on, the window's record, the block log's next sequence number
    return [f"dump {a('hr_mode')} 1", f"dump {a('ox_on')} 1", f"dump {a('rest_ox')} 1", f"dump {a('light_on')} 1",
            f"dump {a('rest_blk')} 6", f"dump 0x{A['blocks_'] + 12:08x} 4"]


def flash_on():
    return [f"mem {a('flash_until_ms')} {FAR}", f"mem {a('flash')} 01", f"call {a('tick')}"]


def end_window():
    return [f"mem {a('hr_until_ms')} 00000000", f"call {a('tick')}"]


bad = 0


def expect(what, got, want):
    global bad
    ok = all(w is None or g == w for g, w in zip(got, want)) and len(got) == len(want)
    bad += not ok
    print(f"  {'ok  ' if ok else 'FAIL'} {what}: " + "  ".join(g.hex() for g in got))


WINDOW = 700        # ticks: about 1380 frames, a minute of the recording (the emulated sensor fills slowly)
# 1. a steady pulse: the record, then the oxygen check, then one block in the log
d = run(start() + ticks(WINDOW, "hr_until_ms") + end_window() + state() + ticks(400, "ox_until_ms") + state(), pulse)
expect("window on a recorded pulse (rmssd bpm breaths_x4 odd ox flags)", d[:6], [b"\0", b"\1", b"\1", b"\0", None, b"\0\0\0\0"])
blk = d[4]
print(f"       rmssd {blk[0]} ms, {blk[1]} bpm, {blk[2] / 4:.1f} breaths a minute, {blk[3]} % irregular")
bad += not (blk[5] == 1 and 20 <= blk[0] <= 120 and 45 <= blk[1] <= 75 and 40 <= blk[2] <= 80)
# (hr_mode is not looked at here: with the window started by hand the scheduler is free to start the next one)
expect("after its oxygen check", d[6:], [None, b"\0", b"\0", b"\0", None, b"\1\0\0\0"])
bad += not (d[10][:4] == blk[:4] and d[10][5] == 3 and d[10][4] >= 70)
print(f"       oxygen figure {d[10][4]}, flags {d[10][5]:02x}")
# 2. noise: no steady pulse, no oxygen check, the record still written, the sensor off
d = run(start() + ticks(WINDOW, "hr_until_ms") + end_window() + state(), noise)
expect("window on noise", d, [b"\0", b"\0", b"\0", b"\0", b"\0\0\0\0\0\0", b"\1\0\0\0"])
# 3. the flash in a window: the window ends as cut short, the light is on
d = run(start() + ticks(60, "hr_until_ms") + flash_on() + state(), pulse)
expect("flash in a window", d, [b"\0", b"\0", b"\0", b"\1", b"\0\0\0\0\0\4", b"\1\0\0\0"])
# 4. the flash in a window's oxygen check: the check ends, the window's values are kept
d = run(start() + ticks(WINDOW, "hr_until_ms") + end_window() + ticks(40, "ox_until_ms") + flash_on() + state(), pulse)
expect("flash in an oxygen check", d, [b"\0", b"\0", b"\0", b"\1", None, b"\1\0\0\0"])
bad += not (d[4][:4] == blk[:4] and d[4][5] == 1)
# 5. (1.211) the chip cold: the window doesn't start, no record, the ring counts as off until it moves
d = run(start() + ticks(20, "hr_until_ms") + state() + [f"dump {a('off_finger')} 1"], pulse, chip=COLD)
expect("window with the chip cold (+ off_finger)", d, [b"\0", b"\0", b"\0", b"\0", b"\0\0\0\0\0\0", b"\0\0\0\0", b"\1"])
# 6. ... and warm: the same start runs a window and the ring counts as worn
d = run(start() + ticks(20, "hr_until_ms") + [f"dump {a('hr_mode')} 1", f"dump {a('off_finger')} 1"], pulse)
expect("window with the chip warm (hr_mode 3, off_finger 0)", d, [b"\3", b"\0"])
print("rest windows: " + ("ok" if not bad else f"{bad} FAILED"))
sys.exit(1 if bad else 0)
