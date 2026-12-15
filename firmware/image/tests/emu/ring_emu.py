"""Whole-ring emulator (exit status 0 only if the image boots through the real bootloader and starts advertising): the chip's real ROM, the vendor bootloader, a model of the SPI flash, and an update image in
the slot at 0x10000, run from the bootloader's reset vector.

    python3 ring_emu.py --rom rom_07f00000.bin --flash flash_bootloader.bin --image Anko_Ring_V125_SUOTA.bin
                        [--symbols da14535_symbols.txt] [--app-elf panko_ring.elf] [--steps N] [--trace]

The image file is a SUOTA file (64-byte header + code); it is placed at 0x10000 exactly as the ring's install step
leaves it (byte 2 = 0xAA, byte 3 = 0x00), the rest of the 48 KB slot 0xFF.

What is modelled: the CPU (unicorn, Cortex-M), ROM, RAM, OTP (blank), the SPI controller and a NOR flash behind it
(read, fast read, status, JEDEC ID; any write or erase is reported). Every other peripheral register reads back
what was last written, except that a loop spinning on a register makes it flip (status bits the model doesn't set).
What is not modelled: the radio, timers, interrupts, sleep. So a run is meaningful up to the point where the
firmware waits for radio events: the question it answers is "does this image get from power-on to setting up
advertising, or does it crash or hang first".
"""
import argparse
import bisect
import collections
import struct
import subprocess
import sys

import i2c_model

from unicorn import Uc, UcError, UC_ARCH_ARM, UC_MODE_THUMB, UC_MODE_MCLASS, UC_HOOK_CODE, UC_HOOK_MEM_READ, \
    UC_HOOK_MEM_WRITE, UC_HOOK_MEM_UNMAPPED, UC_HOOK_INTR, UC_HOOK_BLOCK
from unicorn.arm_const import *

ROM, RAM, OTP = 0x07F00000, 0x07FC0000, 0x07F80000
SPI = 0x50001200
SPI_CTRL, SPI_CONFIG, SPI_STATUS, SPI_FIFO_STATUS, SPI_FIFO_READ, SPI_FIFO_WRITE, SPI_CS, SPI_FIFO_HIGH = \
    0x50001200, 0x50001204, 0x50001214, 0x50001218, 0x5000121C, 0x50001220, 0x50001224, 0x50001228


class Nor:
    """A SPI NOR flash: commands arrive byte by byte while chip select is low."""

    def __init__(self, content):
        self.mem = bytearray(content)
        self.cs = False
        self.cmd = None
        self.buf = []
        self.addr = 0
        self.events = []
        self.reads = collections.Counter()
        self.log = []
        self.start_addr = 0
        self.wel = False

    def select(self, on):
        if self.cs and not on and self.cmd is not None:
            self.finish()
            self.log.append((self.cmd, self.start_addr if self.cmd in (0x03, 0x0B) else None, len(self.buf)))
        self.cs = on
        self.cmd = None
        self.buf = []

    def finish(self):
        if self.cmd in (0x02, 0x20, 0x52, 0xD8, 0xC7, 0x60, 0x01, 0x31):
            a = (self.buf[0] << 16 | self.buf[1] << 8 | self.buf[2]) if len(self.buf) >= 3 else None
            self.events.append((self.cmd, a, len(self.buf) - 3))
            if self.cmd in (0x02, 0x20) and not self.wel:
                self.events.append(("ignored: write enable not set", a, 0))
                return
            self.wel = False
            if self.cmd == 0x02 and a is not None:           # page program: clears bits, wraps inside the page
                for i, v in enumerate(self.buf[3:]):
                    o = (a & ~0xFF) | ((a + i) & 0xFF)
                    self.mem[o] &= v
            elif self.cmd == 0x20 and a is not None:          # 4 KB sector erase
                s0 = a & ~0xFFF
                self.mem[s0:s0 + 0x1000] = b"\xff" * 0x1000

    def xfer(self, byte):
        self.bytes_moved = getattr(self, "bytes_moved", 0) + 1
        if not self.cs:
            return 0xFF
        if self.cmd is None:
            self.cmd = byte
            self.buf = []
            if byte == 0x06:
                self.wel = True
            elif byte == 0x04:
                self.wel = False
            return 0xFF
        self.buf.append(byte)
        n = len(self.buf)
        if self.cmd in (0x03, 0x0B):
            if n <= 3:
                self.addr = (self.addr << 8 | byte) & 0xFFFFFF
                if n == 3:
                    self.reads[self.addr & ~0xFFF] += 0
                    self.start_addr = self.addr
                return 0xFF
            if self.cmd == 0x0B and n == 4:
                return 0xFF
            v = self.mem[self.addr % len(self.mem)]
            self.reads[self.addr & ~0xFFF] += 1
            self.addr += 1
            return v
        if self.cmd == 0x05:
            return 0x02 if self.wel else 0x00
        if self.cmd == 0x9F:
            return (0x85, 0x60, 0x13)[n - 1] if n <= 3 else 0xFF
        if self.cmd in (0x02, 0x20) and n <= 3:
            self.addr = (self.addr << 8 | byte) & 0xFFFFFF
        return 0xFF


def load_symbols(path, elf=None):
    syms = {}
    if path:
        for line in open(path):
            p = line.split()
            if len(p) >= 3 and p[0].startswith("0x"):
                syms.setdefault(int(p[0], 16) & ~1, p[2])
    if elf:
        out = subprocess.run(["arm-none-eabi-nm", elf], capture_output=True, text=True).stdout
        for line in out.splitlines():
            p = line.split()
            if len(p) == 3 and p[1] in "tTwW":
                syms.setdefault(int(p[0], 16) & ~1, "app:" + p[2])
    return syms


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--rom", required=True)
    ap.add_argument("--flash", required=True, help="dump of flash 0x0000-0xFFFF (bootloader)")
    ap.add_argument("--image", required=True, help="SUOTA file to place in the slot at 0x10000")
    ap.add_argument("--symbols")
    ap.add_argument("--app-elf")
    ap.add_argument("--steps", type=int, default=0, help="instruction limit (0 = none)")
    ap.add_argument("--seconds", type=int, default=600, help="wall-clock limit")
    ap.add_argument("--trace", action="store_true")
    ap.add_argument("--overlay", action="append", default=[], metavar="ADDR=FILE",
                    help="put FILE's bytes into the flash model at ADDR (hex) before starting")
    ap.add_argument("--max-boots", type=int, default=1, help="follow this many restarts through the ROM booter")
    ap.add_argument("--keep-flag", action="store_true", help="place the image as given (don't set the 0xAA valid flag)")
    ap.add_argument("--dump-ram", help="write RAM (64 KB from 0x07fc0000) to this file when the run stops")
    ap.add_argument("--i2c-log", action="store_true", help="print every I2C transaction (sensor bus on P0_9/P0_8)")
    ap.add_argument("--after", help="after the run stops, run this script of function calls: lines 'call ADDR [r0 r1 r2 r3]', "
                                    "'repeat N call ADDR ...', 'mem ADDR HEX', 'mark TEXT'")
    a = ap.parse_args()
    bus = i2c_model.Bus([i2c_model.Accel(), i2c_model.Optical()])
    p0 = i2c_model.P0(bus)

    syms = load_symbols(a.symbols, a.app_elf)
    if "lld_adv_start" not in syms.values():
        raise SystemExit("need the ROM symbol list (--symbols da14535_symbols.txt) to tell when advertising starts")
    keys = sorted(syms)

    def name(x):
        i = bisect.bisect_right(keys, x) - 1
        if i >= 0 and x - keys[i] < 0x400:
            return f"{syms[keys[i]]}+{x - keys[i]:#x}" if x != keys[i] else syms[keys[i]]
        return hex(x)

    flash = bytearray(b"\xff" * 0x80000)
    boot = open(a.flash, "rb").read()
    flash[:len(boot)] = boot
    img = bytearray(open(a.image, "rb").read())
    if not getattr(a, "keep_flag", False):
        img[2], img[3] = 0xAA, 0x00
    flash[0x10000:0x10000 + min(len(img), 0xC000)] = img[:0xC000]
    for ov in a.overlay:
        addr_s, path = ov.split("=", 1)
        data = open(path, "rb").read()
        flash[int(addr_s, 16):int(addr_s, 16) + len(data)] = data
    nor = Nor(flash)

    uc = Uc(UC_ARCH_ARM, UC_MODE_THUMB | UC_MODE_MCLASS)
    rom = open(a.rom, "rb").read()
    uc.mem_map(ROM, 0x40000)
    uc.mem_write(ROM, rom)
    uc.mem_map(OTP, 0x10000)
    uc.mem_write(OTP, b"\xff" * 0x10000)  # blank OTP reads all ones (a real chip's factory script there isn't known)
    OTPC = 0x07F40000                      # the OTP controller's registers
    uc.mem_map(OTPC, 0x10000)
    uc.mem_map(RAM, 0x10000)
    for base, size in ((0x40000000, 0x100000), (0x50000000, 0x100000), (0xE0000000, 0x100000)):
        uc.mem_map(base, size)
    uc.mem_write(SPI_STATUS, struct.pack("<H", 1))

    # The ROM booter copies the bootloader (flash 8 .. 8 + length from the 'pP' header) to RAM and starts it.
    n = boot[6] << 8 | boot[7]
    uc.mem_write(RAM, boot[8:8 + n])
    sp, reset = struct.unpack_from("<II", boot, 8)

    rx = collections.deque()
    state = {"wordlen": 8, "phase": "bootloader", "app_reset": None}
    app_sp, app_reset = struct.unpack_from("<II", img, 64)
    state["app_reset"] = app_reset & ~1
    problems = []
    seen = collections.Counter()
    order = []
    recent = collections.deque(maxlen=40)
    win = {"n": 0, "pcs": set(), "stuck": 0}
    boots = [1]
    debug_after_restart = [0]
    ticks = [0]
    history = collections.deque(maxlen=60)
    hit_default = []
    first_app = []
    default_handler = [None]
    forced = {}
    last_periph = [None]

    def stop(msg):
        problems.append(msg)
        uc.emu_stop()

    def on_spi_write(uc_, access, addr, size, value, _):
        if addr == SPI_CONFIG:
            state["wordlen"] = ((value & 0x7C) >> 2) + 1
        elif addr == SPI_CS:
            nor.select((value & 7) != 0)
        elif addr == SPI_CTRL and value & 0x20:
            rx.clear()
        elif addr == SPI_FIFO_WRITE:
            wl = state["wordlen"]
            high = int.from_bytes(uc_.mem_read(SPI_FIFO_HIGH, 2), "little")
            word = (high << 16 | (value & 0xFFFF)) if wl > 16 else value & ((1 << wl) - 1)
            nbytes = max(1, (wl + 7) // 8)
            out = 0
            for k in range(nbytes - 1, -1, -1):          # MSB first
                out = out << 8 | nor.xfer((word >> (8 * k)) & 0xFF)
            rx.append(out)

    def on_spi_read(uc_, access, addr, size, value, _):
        if addr == SPI_FIFO_READ:
            w = rx.popleft() if rx else 0
            uc_.mem_write(SPI_FIFO_READ, struct.pack("<H", w & 0xFFFF))
            uc_.mem_write(SPI_FIFO_HIGH, struct.pack("<H", (w >> 16) & 0xFFFF))
        elif addr == SPI_FIFO_STATUS:
            level = min(len(rx), 0x3F)
            uc_.mem_write(SPI_FIFO_STATUS, struct.pack("<H", level | (0x1000 if not rx else 0)))
        elif addr == SPI_STATUS:
            uc_.mem_write(SPI_STATUS, struct.pack("<H", 1 | (2 if rx else 0)))

    def on_sysctrl(uc_, access, addr, size, value, _):
        if addr == 0x50000012 and value & 0x8000:
            state["reset"] = value & 3
            state["clear_sw_reset"] = True   # the bit clears itself on the chip; done after this write lands
            stop_quiet()

    def stop_quiet():
        uc.emu_stop()

    def on_p0_write(uc_, access, addr, size, value, _):
        p0.on_write(addr, value, size)

    def on_p0_read(uc_, access, addr, size, value, _):
        if addr == i2c_model.P0_DATA:
            uc_.mem_write(addr, p0.read_data().to_bytes(2, "little"))

    chip_adc = int(__import__("os").environ["CHIP_ADC"], 0) if __import__("os").environ.get("CHIP_ADC") else None

    def on_periph_read(uc_, access, addr, size, value, _):
        if SPI <= addr < SPI + 0x40 or i2c_model.P0_DATA <= addr < i2c_model.P0_DATA + 0x20:
            return
        # BLE core timer: 0x400000fc = "sample the base time" (clears itself), 0x4000001c = base time in 625 us
        # slots. Time runs at one slot per 50 basic blocks executed, which is enough for wait loops to finish.
        if addr == 0x400000FC:
            uc_.mem_write(addr, bytes(4))
            return
        if addr == 0x4000001C:
            uc_.mem_write(addr, ((ticks[0] // 50) & 0x7FFFFFF).to_bytes(4, "little"))
            return
        # CHIP_ADC: what the ADC's result register reads (1.211 reads the chip's temperature before every window and
        # timed reading; unset, it reads whatever the code left there, as before)
        if addr == 0x50001510 and chip_adc is not None:
            uc_.mem_write(addr, chip_adc.to_bytes(4, "little")[:size])
            return
        last_periph[0] = addr
        if addr in forced:
            uc_.mem_write(addr, forced[addr].to_bytes(4, "little")[:size])
            if forced[addr] == 0:
                del forced[addr]        # zero only once: the next read sees what the code wrote

    delay_fns = {int(x, 16) & ~1 for x in __import__("os").environ.get("DELAY_FNS", "").split(",") if x}

    call_trace = []
    tracing = [False]

    def on_code(uc_, pc, size, _):
        if tracing[0] and len(call_trace) < 4000:
            call_trace.append(pc)
        if pc in delay_fns:
            bus.log.append(("delay", pc, [uc_.reg_read(UC_ARM_REG_R0)]))
        if pc == default_handler[0] and not hit_default:
            hit_default.append(list(history))
            print("entered the default exception handler; xPSR", hex(uc_.reg_read(UC_ARM_REG_XPSR)),
                  "IPSR", uc_.reg_read(UC_ARM_REG_XPSR) & 0x3F)
        history.append(pc)
        if boots[0] > 1 and debug_after_restart[0] < 40 and __import__("os").environ.get("EMU_DEBUG"):
            debug_after_restart[0] += 1
            print("   blk", name(pc), "sp", hex(uc_.reg_read(UC_ARM_REG_SP)), "r0", hex(uc_.reg_read(UC_ARM_REG_R0)))
        if state["phase"] == "app" and len(first_app) < 80:
            first_app.append(pc)
        recent.append(pc)
        ticks[0] += 1
        if a.trace and ROM <= pc < ROM + 0x40000 and pc in syms:
            print("  ", syms[pc])
        if pc in syms:
            seen[syms[pc]] += 1
            if seen[syms[pc]] == 1:
                order.append(syms[pc])
        # Spin detection by windows: a window of 20,000 basic blocks that touches fewer than 40 distinct addresses is
        # a wait loop. Then the last peripheral register read is forced (all ones, then zeros); 12 such windows in a
        # row stop the run.
        win["n"] += 1
        win["pcs"].add(pc)
        if win["n"] >= 20000:
            moved = getattr(nor, "bytes_moved", 0)
            if len(win["pcs"]) < 40 and moved == win.get("moved"):
                win["stuck"] += 1
                reg = last_periph[0]
                if win["stuck"] >= 12:
                    stop(f"stuck at {pc:#x} ({name(pc)})")
                elif reg is not None:
                    forced[reg] = 0 if forced.get(reg) == 0xFFFFFFFF else 0xFFFFFFFF
                    if a.trace:
                        print(f"  spin at {name(pc)} on {reg:#x}: forcing {forced[reg]:#x}")
            else:
                win["stuck"] = 0
            win["n"] = 0
            win["pcs"] = set()
            win["moved"] = moved

    def on_unmapped(uc_, access, addr, size, value, _):
        stop(f"access to unmapped {addr:#x} at {name(uc_.reg_read(UC_ARM_REG_PC))}")
        return False

    def on_intr(uc_, intno, _):
        pc = uc_.reg_read(UC_ARM_REG_PC)
        if intno == 2:      # SVC etc.
            return
        stop(f"exception {intno} at {pc:#x} ({name(pc)})")

    uc.hook_add(UC_HOOK_MEM_WRITE, on_spi_write, begin=SPI, end=SPI + 0x3F)
    uc.hook_add(UC_HOOK_MEM_READ, on_spi_read, begin=SPI, end=SPI + 0x3F)
    for base, size in ((0x40000000, 0x100000), (0x50000000, 0x100000), (0x07F40000, 0x10000)):
        uc.hook_add(UC_HOOK_MEM_READ, on_periph_read, begin=base, end=base + size - 1)
    uc.hook_add(UC_HOOK_MEM_WRITE, on_p0_write, begin=i2c_model.P0_DATA, end=i2c_model.P0_DATA + 0x1F)
    uc.hook_add(UC_HOOK_MEM_READ, on_p0_read, begin=i2c_model.P0_DATA, end=i2c_model.P0_DATA + 1)
    uc.hook_add(UC_HOOK_BLOCK, on_code)
    uc.hook_add(UC_HOOK_MEM_WRITE, on_sysctrl, begin=0x50000012, end=0x50000013)   # once per basic block: fast enough for hundreds of millions of instructions
    uc.hook_add(UC_HOOK_MEM_UNMAPPED, on_unmapped)
    rom_writes = []

    def on_rom_write(uc_, access, addr, size, value, _):
        if len(rom_writes) < 5:
            rom_writes.append((addr, uc_.reg_read(UC_ARM_REG_PC)))
    uc.hook_add(UC_HOOK_MEM_WRITE, on_rom_write, begin=ROM, end=ROM + 0x3FFFF)
    uc.hook_add(UC_HOOK_INTR, on_intr)

    # what a stock image leaves at the top of RAM for itself across a reboot; the bootloader copies some of it into
    # the hand-over area. A pattern makes any such copy visible.
    uc.mem_write(0x07FCFFF0, bytes(range(0xA0, 0xB0)))
    uc.reg_write(UC_ARM_REG_SP, sp)
    print(f"bootloader: {n} bytes, sp {sp:#x}, reset {reset:#x}; image reset {app_reset:#x}")
    pc = reset | 1
    resets = 0
    while True:
        state["reset"] = None
        try:
            uc.emu_start(pc, 0, timeout=a.seconds * 1_000_000, count=a.steps)
        except UcError as e:
            p = uc.reg_read(UC_ARM_REG_PC)
            problems.append(f"emulator error {e} at {p:#x} ({name(p)})")
        if state.get("clear_sw_reset"):
            v = int.from_bytes(uc.mem_read(0x50000012, 2), "little") & 0x7FFF
            uc.mem_write(0x50000012, v.to_bytes(2, "little"))
            state["clear_sw_reset"] = False
        if state["reset"] is None or problems:
            break
        resets += 1
        remap = state["reset"]
        if remap == 2 and state["phase"] == "bootloader":
            # software reset with RAM mapped at 0: the chip restarts from the vector table the bootloader loaded
            sp_, pc_ = struct.unpack("<II", bytes(uc.mem_read(RAM, 8)))
            print(f"software reset into RAM (the loaded image): sp {sp_:#x}, reset {pc_:#x}")
            loaded = bytes(uc.mem_read(RAM, 0xC000))
            code_len = struct.unpack_from("<I", img, 0x21)[0]
            want = bytes(img[64:64 + code_len])
            diff = [i for i in range(code_len) if loaded[i] != want[i]]
            print(f"  RAM vs image code ({code_len} bytes): {len(diff)} bytes differ"
                  + (f", first at {RAM + diff[0]:#x}, last at {RAM + diff[-1]:#x}" if diff else ""))
            outside = [i for i in diff if not (0x110 <= i < 0x130)]
            if len(diff) > code_len // 2:
                print("  the bootloader loaded a different image (not the slot): no hand-over check")
                outside = []
            if outside:
                problems.append(f"the bootloader changed {len(outside)} bytes of the image outside its hand-over area")
            if a.app_elf:
                # with the ELF, also check that no code or data the image uses sits in the hand-over area
                out_ = subprocess.run(["arm-none-eabi-nm", "-S", a.app_elf], capture_output=True, text=True).stdout
                for line in out_.splitlines():
                    p_ = line.split()
                    if len(p_) == 4 and p_[2] in "tTdDbBrR":
                        lo, sz = int(p_[0], 16), int(p_[1], 16)
                        if lo < 0x07FC0130 and lo + sz > 0x07FC0110:
                            problems.append(f"{p_[3]} ({lo:#x}, {sz} bytes) lies in the bootloader's hand-over area")
            if a.dump_ram:
                open(a.dump_ram + ".atreset", "wb").write(loaded)
            state["phase"] = "app"
            # the image's catch-all handler (the vector most entries point to), so we can tell when it is entered
            vec = struct.unpack("<48I", bytes(uc.mem_read(RAM, 192)))
            default_handler[0] = collections.Counter(v & ~1 for v in vec[2:]).most_common(1)[0][0]
            uc.reg_write(UC_ARM_REG_SP, sp_)
            uc.ctl_flush_tb()          # RAM now holds the image, not the bootloader
            pc = pc_
            win.update(n=0, pcs=set(), stuck=0)
            if problems:
                break
            continue
        if remap == 0 and state["phase"] == "app" and boots[0] < a.max_boots:
            # the image restarted the chip on purpose: start again from the ROM booter (bootloader into RAM)
            boots[0] += 1
            print(f"restart #{boots[0]} through the ROM booter (flash state kept)")
            uc.mem_write(RAM, bytes(0x10000))
            uc.mem_write(RAM, boot[8:8 + n])
            # ROM and OTP can't change on the chip (the emulator maps them writable): restore them
            uc.mem_write(ROM, rom)
            uc.mem_write(OTP, b"\xff" * 0x10000)
            # a software reset returns the peripherals to their reset state
            for base_, size_ in ((0x40000000, 0x100000), (0x50000000, 0x100000), (0x07F40000, 0x10000)):
                uc.mem_write(base_, bytes(size_))
            uc.mem_write(SPI_STATUS, struct.pack("<H", 1))
            forced.clear()
            rx.clear()
            nor.select(False)
            uc.ctl_flush_tb()          # drop code translated from the image that used to be in RAM
            uc.mem_write(0x07FCFFF0, bytes(range(0xA0, 0xB0)))
            # back to thread mode on the main stack, as after a real reset
            uc.reg_write(UC_ARM_REG_CONTROL, 0)
            uc.reg_write(UC_ARM_REG_XPSR, 1 << 24)
            uc.reg_write(UC_ARM_REG_MSP, sp)
            uc.reg_write(UC_ARM_REG_SP, sp)
            print(f"  sp {uc.reg_read(UC_ARM_REG_SP):#x} msp {uc.reg_read(UC_ARM_REG_MSP):#x} psp {uc.reg_read(UC_ARM_REG_PSP):#x} ipsr {uc.reg_read(UC_ARM_REG_IPSR)}")
            state["phase"] = "bootloader"
            seen.clear()
            pc = reset | 1
            win.update(n=0, pcs=set(), stuck=0)
            continue
        problems.append(f"software reset with remap {remap} in phase {state['phase']} (back to the ROM booter: "
                        f"{'the bootloader did not start the image' if state['phase'] == 'bootloader' else 'the image restarted the chip'})")
        break
    def show_i2c(label):
        if a.i2c_log and bus.log:
            print(f"I2C during {label}:")
            for kind, addr, data in bus.log:
                if kind == "delay":
                    print(f"   delay {addr:#x}({data[0]})")
                    continue
                print(f"   {kind} {addr:#04x} " + " ".join(f"{x:02x}" for x in data))
        bus.log.clear()

    show_i2c("start-up")
    if a.after:
        RET = 0x30000000
        uc.mem_map(RET, 0x1000)
        uc.mem_write(RET, b"\x00\xbf" * 0x800)        # nop
        for line in open(a.after):
            w = line.split()
            if not w or w[0].startswith("#"):
                continue
            if w[0] == "mark":
                print("--", " ".join(w[1:]))
                continue
            if w[0] == "trace":
                tracing[0] = w[1] == "on"
                if not tracing[0]:
                    print("   blocks:", " ".join(f"{x:x}" for x in call_trace[:400]))
                    call_trace.clear()
                continue
            if w[0] == "regs":         # the optical model's register state, to a file
                open(w[1], "w").write("\n".join(f"{i:02x} {v:02x}" for i, v in enumerate(bus.dev[0x44].regs)) + "\n")
                continue
            if w[0] == "dump":
                print(f"   {w[1]}: " + bytes(uc.mem_read(int(w[1], 16), int(w[2], 0))).hex(" "))
                continue
            if w[0] == "mem":
                uc.mem_write(int(w[1], 16), bytes.fromhex(w[2]))
                continue
            times = 1
            if w[0] == "repeat":
                times, w = int(w[1]), w[2:]
            if w[0] != "call":
                raise SystemExit(f"--after: can't read {line!r}")
            fn = int(w[1], 16)
            args = [int(x, 0) for x in w[2:6]]
            for _ in range(times):
                for i, v in enumerate(args):
                    uc.reg_write(UC_ARM_REG_R0 + i, v)
                sp_now = uc.reg_read(UC_ARM_REG_SP)
                uc.reg_write(UC_ARM_REG_SP, (sp_now - 0x200) & ~7)
                uc.reg_write(UC_ARM_REG_LR, RET | 1)
                problems.clear()
                try:
                    uc.emu_start(fn | 1, RET, timeout=30_000_000, count=2_000_000)
                except UcError as e:
                    print(f"  call {fn:#x}: emulator error {e} at {uc.reg_read(UC_ARM_REG_PC):#x}")
                if uc.reg_read(UC_ARM_REG_PC) != RET:
                    print(f"  call {fn:#x} did not return (pc {uc.reg_read(UC_ARM_REG_PC):#x}, {problems[:1]})")
                uc.reg_write(UC_ARM_REG_SP, sp_now)
            if not bus.log:
                print(f"   call {fn:#x}" + (f" x{times}" if times > 1 else "") + f" -> r0={uc.reg_read(UC_ARM_REG_R0):#x}")
            show_i2c(f"call {fn:#x}" + (f" x{times}" if times > 1 else "") + f" -> r0={uc.reg_read(UC_ARM_REG_R0):#x}")
        problems.clear()
    if a.dump_ram:
        open(a.dump_ram, "wb").write(bytes(uc.mem_read(RAM, 0x10000)))
    print("registers:", " ".join(f"r{i}={uc.reg_read(getattr(__import__('unicorn.arm_const', fromlist=['x']), f'UC_ARM_REG_R{i}')):#x}" for i in range(8)),
          f"sp={uc.reg_read(UC_ARM_REG_SP):#x} lr={uc.reg_read(UC_ARM_REG_LR):#x}")
    print("phase reached:", state["phase"])
    print("flash reads by 4 KB page:", ", ".join(f"{k:#x}" for k in sorted(nor.reads)) or "none")
    print("flash writes/erases:", [(hex(c), hex(x) if x is not None else None, l) for c, x, l in nor.events] or "none")
    if a.dump_ram:
        open(a.dump_ram + ".flash", "wb").write(bytes(nor.mem))
    print("flash transactions (cmd, start, bytes):", [(hex(c), hex(x) if x is not None else None, l) for c, x, l in nor.log[:60]])
    if rom_writes:
        print("writes into ROM (ignored by the chip, kept by the emulator until a restart):",
              ", ".join(f"{x:#x} from {name(p_)}" for x, p_ in rom_writes))
    print("forced registers:", ", ".join(f"{k:#x}" for k in forced) or "none")
    print("named functions reached (first-call order):", ", ".join(order))
    if first_app:
        print("first app blocks:", " ".join(name(x) for x in first_app))
    if state["phase"] == "app" and not hit_default:
        print("app blocks so far:", " ".join(name(x) for x in list(history)[-40:]))
    if hit_default:
        print("blocks before the default handler:", " ".join(name(x) for x in hit_default[0][-30:]))
    if problems:
        print("STOPPED:", problems[0])
    print("last:", " ".join(name(x) for x in list(recent)[-15:]))
    advertising = seen.get("lld_adv_start", 0) > 0
    fatal = [p for p in problems if not p.startswith("stuck at")] + (["entered the default exception handler"] if hit_default else [])
    ok = advertising and state["phase"] == "app" and not fatal
    print("VERDICT:", "boots and starts advertising" if ok else "DOES NOT reach advertising cleanly: do not flash",
          "" if ok else f"({'; '.join(fatal) or 'no advertising'})")
    sys.exit(0 if ok else 1)


if __name__ == "__main__":
    main()
