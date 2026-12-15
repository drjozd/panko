#!/usr/bin/env python3
"""
Stock's blood-oxygen routine as the reference for core/pk_spo2.c.

Runs stock V125's own code (the routine at 0x07fc9938 that its driver feeds one frame at a time, set up as its driver
sets it up at 0x07fc50fc) on made-up red/infrared signals and writes each signal with stock's answer to
firmware/tests/data/spo2/*.txt, where tests/test_spo2.c reads them.

Needs the ROM dump and a RAM image of stock after start-up (ring_emu.py --dump-ram), neither of which is in the
repository:
    ring_emu.py --rom rom.bin --flash bootloader.bin --symbols da14535_symbols.txt --image Anko_Ring_V125_SUOTA.bin \\
                --dump-ram stock_ram.bin
    spo2_oracle.py rom.bin stock_ram.bin ../../tests/data/lying_5min.txt ../../tests/data/spo2
"""
import math, random, struct, sys

ROM, RAM, SCR, RET = 0x07F00000, 0x07FC0000, 0x20000000, 0x30000000
STATE = 0x07FCCAC4          # the routine's working memory; +0x380: its ratio term (+12) and constant (+16)


class Stock:
    def __init__(self, rom, ram):
        from unicorn import Uc, UC_ARCH_ARM, UC_MODE_THUMB, UC_MODE_MCLASS
        uc = self.uc = Uc(UC_ARCH_ARM, UC_MODE_THUMB | UC_MODE_MCLASS)
        uc.mem_map(ROM, 0x40000); uc.mem_write(ROM, open(rom, 'rb').read())
        uc.mem_map(RAM, 0x10000); uc.mem_write(RAM, open(ram, 'rb').read())
        for base in (0x40000000, 0x50000000, 0xE0000000):
            uc.mem_map(base, 0x100000)
        uc.mem_map(SCR, 0x10000); uc.mem_map(RET, 0x1000); uc.mem_write(RET, b'\x00\xbf' * 0x800)
        # as stock's driver does when a reading starts (0x07fc50fc-0x07fc5144)
        self.call(0x07fcaaac, 30, 40, 50, 0x21340, 50000, 150)
        self.call(0x07fcaa7c, 32, 5000, 5000, 1500, 150, 500, 200, 200, 1, 37, 3)
        self.call(0x07fca7fc)

    def call(self, fn, *args):
        from unicorn.arm_const import UC_ARM_REG_R0, UC_ARM_REG_SP, UC_ARM_REG_LR, UC_ARM_REG_PC
        uc = self.uc
        stack = args[4:]
        sp = SCR + 0xF000 - 4 * len(stack) - (4 if len(stack) % 2 else 0)
        for i, v in enumerate(stack):
            uc.mem_write(sp + 4 * i, struct.pack('<I', v & 0xFFFFFFFF))
        for i, v in enumerate(args[:4]):
            uc.reg_write(UC_ARM_REG_R0 + i, v & 0xFFFFFFFF)
        uc.reg_write(UC_ARM_REG_SP, sp); uc.reg_write(UC_ARM_REG_LR, RET | 1)
        uc.emu_start(fn | 1, RET, count=50_000_000)
        assert uc.reg_read(UC_ARM_REG_PC) == RET
        return uc.reg_read(UC_ARM_REG_R0)

    def feed(self, red, ir, o_red, o_ir):
        """One frame: the FIFO's words. Stock's driver passes each less 260000 (0x07fc5808), with the two offsets."""
        uc = self.uc
        uc.mem_write(SCR, struct.pack('<i', red - 260000)); uc.mem_write(SCR + 0x400, struct.pack('<i', ir - 260000))
        uc.mem_write(SCR + 0x800, b'\0' * 8)        # the accelerometer's samples: at rest
        self.call(0x07fcaa1c, SCR, SCR + 0x400, o_red, o_ir, 1, SCR + 0x800, SCR + 0x800, SCR + 0x800)

    def result(self):
        self.call(0x07fca7a8, SCR + 0xC00)
        b = bytes(self.uc.mem_read(SCR + 0xC00, 16))
        t = struct.unpack('<6i', bytes(self.uc.mem_read(STATE + 0x380, 24)))
        return dict(status=b[0], percent=b[8], bpm=b[9], ratio_term=t[3], constant=t[4])


def pulse_shape(path):
    """A recorded pulse (the green channel, lying still), its slow level taken out, scaled to about +-1."""
    v = [int(l.split()[-1]) for l in open(path) if l.strip() and not l.startswith('#')]
    w = 49
    out = [v[k] - sum(v[k - w // 2:k + w // 2 + 1]) / w for k in range(w // 2, len(v) - w // 2)]
    m = sorted(abs(x) for x in out)[int(len(out) * 0.95)]
    return [x / m for x in out]


def signal(ratio, shape, n=1125, ac_ir=1500.0, w_red=250000, w_ir=250000, bpm=72, noise=0.0, start=0, seed=1, drift=0.0, sign=1):
    rnd = random.Random(seed); red = []; ir = []
    for k in range(n):
        p = sign * (shape[start + k] if shape else math.sin(2 * math.pi * bpm / 60.0 * k / 25.0))
        dr = drift * math.sin(2 * math.pi * 0.05 * k / 25.0)
        ir.append(int(round(w_ir + ac_ir * p + dr + rnd.gauss(0, noise))))
        red.append(int(round(w_red + ac_ir * ratio * p + dr + rnd.gauss(0, noise))))
    return red, ir


CASES = [   # name, pulse ratio, offsets (red, infrared), the rest
    ("sine_r060",        0.60, 19, 19, dict()),
    ("sine_r080",        0.80, 19, 19, dict()),
    ("real_r090",        0.90, 19, 19, dict(real=True)),
    ("real_r100_noise",        1.00, 19, 19, dict(real=True, sign=-1, noise=30)),
    ("real_r110",        1.10, 19, 19, dict(real=True, start=2500, noise=10)),
    ("levels_r095",      0.95, 32, 32, dict(ac_ir=9000, w_red=176459, w_ir=307945, bpm=48, drift=8000, sign=-1)),
    ("levels_r105",      1.05, 33, 35, dict(ac_ir=9000, w_red=292527, w_ir=318895, bpm=110, drift=2000, sign=-1)),
    ("small_r072",       0.72, 23, 19, dict(ac_ir=800, w_red=215323, w_ir=167338, bpm=75, drift=2000)),
    ("offsets_r085",     0.85, 9, 8, dict(real=True, start=4000, ac_ir=4000, w_red=275463, w_ir=164740, noise=10, drift=2000)),
    ("real_r130",        1.30, 19, 19, dict(real=True)),
]

if __name__ == '__main__':
    rom, ram, pulse, outdir = sys.argv[1:5]
    shape = pulse_shape(pulse)
    for name, ratio, o_red, o_ir, kw in CASES:
        kw = dict(kw); real = kw.pop('real', False)
        red, ir = signal(ratio, shape if real else None, **kw)
        s = Stock(rom, ram); seen = []
        for k in range(len(red)):
            s.feed(red[k], ir[k], o_red, o_ir)
            if k % 25 == 24:
                r = s.result()
                if r['status'] >= 3:
                    seen.append(r['percent'])
        r = s.result()
        level_red = kw.get('w_red', 250000) - 260000 + 130000 * o_red
        level_ir = kw.get('w_ir', 250000) - 260000 + 130000 * o_ir
        made_x = round(136000 - 50000 * ratio * level_ir / level_red)
        # stock's own x is comparable while its constant stands at 136000 (it lowers it for results above 99)
        stock_x = r['constant'] - r['ratio_term'] if r['constant'] == 136000 and r['status'] >= 3 else 0
        with open(f"{outdir}/{name}.txt", "w") as f:
            f.write(f"# {name}: pulse ratio {ratio}, {'a recorded pulse' if real else 'a sine'}, {kw}\n")
            f.write(f"# stock V125's routine on this signal: last answer {r['percent']} % (seen {min(seen)}..{max(seen)}), {r['bpm']} bpm\n")
            f.write(f"offsets {o_red} {o_ir}\nmade_x {made_x}\nstock_x {stock_x}\nstock_percent {r['percent']}\nstock_bpm {r['bpm']}\n")
            for a, b in zip(red, ir):
                f.write(f"{a} {b}\n")
        print(f"{name}: made x {made_x / 1024:.1f}, stock x {stock_x / 1024:.1f}, stock {r['percent']} % ({min(seen)}..{max(seen)}), {r['bpm']} bpm")
