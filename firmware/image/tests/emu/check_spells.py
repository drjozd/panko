#!/usr/bin/env python3
"""
Ring spells (firmware 1.214) in ring_emu.py: arming switches the accelerometer to 100 a second and disarming back to
50, knocks from the model (ACCEL_JOLT) go through the flick detector as knocks and never as moves, the 10-minute
idle disarm, the a0 32 green light, and CTRL_REG1 0x57 on both accelerometer variants (2 and 3). Needs the
dumps and the ELF, which only exist on the PC (first run there 12 Dec 2026, on 1.214: ok). With --static it only
checks the sources (the 0x57 / 0x47 rate codes on both variants, the FIFO margin at 100 a second); make test runs that.

  check_spells.py <rom> <bootloader flash dump> <ROM symbols> <Panko SUOTA> <Panko ELF>
  check_spells.py --static

Like check_rest.py it drives the image through --after scripts: commands are written into hist_pkt (a 20-byte
retained buffer, idle here) and passed to spell_command (kept out of line for this). Exit status 0 when every
expectation holds.
"""
import os, re, subprocess, sys, tempfile

here = os.path.dirname(os.path.abspath(__file__))
src = os.path.join(here, "..", "..", "src")
bad = 0


def expect(what, ok, detail):
    global bad
    bad += not ok
    print(f"  {'ok  ' if ok else 'FAIL'} {what}: {detail}")


# ---- static checks (no emulator; `make -C firmware test` runs these with --static) ----
# CTRL_REG1 (0x20) on the two chips ring_accel_init tells apart (WHO_AM_I 0x11; register 0x70 = 0x28: variant 3,
# else variant 2). Both use the LIS3DH-style layout: ODR in bits 7-4, LPen bit 3, Z/Y/X enable bits 2-0, and the
# same ODR codes for these two rates (SC7A20 and SC7A20H datasheets, CTRL_REG1 ODR table).
CTRL_REG1_ODR_HZ = {2: {0x4: 50, 0x5: 100}, 3: {0x4: 50, 0x5: 100}}
motion = open(os.path.join(src, "ring_motion.c")).read()
app = open(os.path.join(src, "pk_app.c")).read()
m = re.search(r"accel_write\(0x20, fast \? (0x[0-9a-f]{2}) : (0x[0-9a-f]{2})\)", motion)
fast, slow = (int(m.group(1), 16), int(m.group(2), 16)) if m else (0, 0)
init = re.search(r"config_table\[\] = \{([^}]*)\}", motion)
pairs = [int(v, 16) for v in re.findall(r"0x[0-9a-f]{2}", init.group(1))] if init else []
init_reg1 = next((pairs[i + 1] for i in range(0, len(pairs) - 1, 2) if pairs[i] == 0x20), None)
for v in (2, 3):
    expect(f"variant {v}: CTRL_REG1 0x{fast:02x} is 100 Hz, 0x{slow:02x} 50 Hz",
           CTRL_REG1_ODR_HZ[v].get(fast >> 4) == 100 and CTRL_REG1_ODR_HZ[v].get(slow >> 4) == 50,
           f"ODR codes {fast >> 4:#x} / {slow >> 4:#x}")
expect("the fast rate changes only the ODR bits (normal power, X/Y/Z on, as init wrote)",
       fast & 0x0F == slow & 0x0F == 0x07 and init_reg1 == slow, f"0x{fast:02x} / 0x{slow:02x}, init 0x{(init_reg1 or 0):02x}")
# FIFO margin: 32 readings at 100 a second hold 320 ms; the tick while armed must come well inside that.
tick = re.search(r"#define TICK_KNOCK (\d+)", app)
tick_ms = int(tick.group(1)) * 10 if tick else 10_000
fifo_ms = 32 * 1000 // 100
expect("FIFO margin at 100 a second", fifo_ms - tick_ms >= 100 and "period > TICK_KNOCK) period = TICK_KNOCK" in app,
       f"FIFO {fifo_ms} ms, tick at most {tick_ms} ms: {fifo_ms - tick_ms} ms to spare")
if sys.argv[1:2] == ["--static"]:
    print("spells (static): " + ("ok" if not bad else f"{bad} FAILED"))
    sys.exit(1 if bad else 0)

# ---- in the emulator ----
rom, flash, syms, img, elf = sys.argv[1:6]
nm = subprocess.run(["arm-none-eabi-nm", elf], capture_output=True, text=True, check=True).stdout
A = {m.group(2): int(m.group(1), 16) for m in re.finditer(r"^([0-9a-f]{8}) \w (\w+)$", nm, re.M)}
FAR = "ffffff7f"


def a(name):
    return f"0x{A[name]:08x}"


def run(lines, jolt=0, id70=0):
    with tempfile.NamedTemporaryFile("w", suffix=".after", delete=False) as f:
        f.write("\n".join(lines) + "\n")
    env = dict(os.environ, ACCEL_JOLT=str(jolt), ACCEL_ID70=str(id70))
    out = subprocess.run([sys.executable, os.path.join(here, "ring_emu.py"), "--rom", rom, "--flash", flash, "--symbols", syms,
                          "--image", img, "--app-elf", elf, "--i2c-log", "--after", f.name],
                         capture_output=True, text=True, env=env).stdout
    os.unlink(f.name)
    dumps = [bytes.fromhex(m.group(1).replace(" ", "")) for m in re.finditer(r"^\s+0x07fc[0-9a-f]{4}: ((?:[0-9a-f]{2} ?)+)$", out, re.M)]
    rates = re.findall(r"^\s+\w+ 0x18 20 (47|57)\b", out, re.M)       # CTRL_REG1 writes: 47 = 50 Hz, 57 = 100 Hz
    return dumps, rates


def ba(hexbytes):    # a ba command through spell_command
    n = len(hexbytes) // 2
    return [f"mem {a('hist_pkt')} {hexbytes}", f"call {a('spell_command')} {a('hist_pkt')} {n}"]


def start():         # a phone has spoken, it is connected and wants knocks (07 01)
    return [f"mem {a('got_command')} 01", f"mem {a('connected')} 01", f"mem {a('gesture_on')} 01"]


def ticks(n):
    return [f"call {a('tick')}" for _ in range(n)]


def state():         # spell_on, accel_fast, flick events / rejects, prim_seq, knocks_claimed, spell_overruns
    ev = A["flick"] + 130          # offsetof(pk_flick_t, events) on the Cortex-M0+ (events u16, then rejects u16)
    return [f"dump {a('spell_on')} 1", f"dump {a('accel_fast')} 1", f"dump 0x{ev:08x} 4", f"dump {a('prim_seq')} 1",
            f"dump {a('knocks_claimed')} 2", f"dump {a('spell_overruns')} 2"]



# 1. armed: 100 a second; knocks from the model are knocks (events counted as the detector's knock), no move sent
d, r = run(start() + ba("ba0101") + ticks(60) + state(), jolt=0x1800)
expect("armed: CTRL_REG1 0x57, accel_fast 1", r[-1:] == ["57"] and d[1] == b"\1", f"writes {r}, state {[x.hex() for x in d]}")
expect("knocks are not moves (prim_seq 0)", d[3] == b"\0", f"prim_seq {d[3].hex()}, flick events/rejects {d[2].hex()}")
# 2. disarmed by ba 01 00: back to 50
d, r = run(start() + ba("ba0101") + ticks(10) + ba("ba0100") + ticks(3) + state())
expect("disarmed: CTRL_REG1 0x47 again, accel_fast 0", r[-1:] == ["47"] and d[1] == b"\0", f"writes {r}")
# 3. forgotten: 10 minutes after the last ba command it disarms itself
d, r = run(start() + ba("ba0101") + ticks(3) + [f"mem {a('spell_cmd_ms')} 00000000", f"mem {a('uptime_ms')} c0270900"]
           + ticks(3) + state())
expect("idle disarm after 10 min", d[0] == b"\0" and d[1] == b"\0", f"spell_on {d[0].hex()}, accel_fast {d[1].hex()}")
# 4. never armed: the rate is never touched (dormant)
d, r = run(start() + ticks(30) + state(), jolt=0x1800)
expect("not armed: no rate change", r == [] or r == ["47"], f"writes {r}")
# 5. the green light (a0 32 sets flash to the full-charge light, 2)
d, r = run(start() + [f"mem {a('flash_until_ms')} {FAR}", f"mem {a('flash')} 02", f"call {a('tick')}", f"dump {a('light_on')} 1"])
expect("a0 32: the green light on", d[-1:] == [b"\2"], f"light_on {d[-1].hex() if d else '?'}")
# 6. both accelerometer variants: told apart as ring_accel_init does, and arming writes CTRL_REG1 0x57 on each
for v, id70 in ((2, 0x00), (3, 0x28)):
    d, r = run(start() + ba("ba0101") + ticks(10) + [f"dump {a('accel_variant')} 1"] + state(), jolt=0x1800, id70=id70)
    expect(f"variant {v}: CTRL_REG1 0x57 when armed, accel_fast 1", d[0] == bytes([v]) and r[-1:] == ["57"] and d[2] == b"\1",
           f"accel_variant {d[0].hex() if d else '?'}, writes {r}, accel_fast {d[2].hex() if len(d) > 2 else '?'}")
print("spells: " + ("ok" if not bad else f"{bad} FAILED"))
sys.exit(1 if bad else 0)
