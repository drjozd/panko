"""Run a ring image from reset in a Cortex-M0 emulator, without the chip's ROM.

    python3 boot_emu.py panko_ring.elf [--rom-symbols da14535_symbols.txt] [--steps N]

The DA14535 ROM (BLE stack, drivers) isn't available, so every call into ROM (0x07f00000-0x07f3ffff) is logged by
name and returns 0. Peripheral registers read as 0 unless modelled below. The run stops at the first problem:
  - a fault (bad memory access, undefined instruction),
  - an unaligned load or store (the Cortex-M0 faults on those; the emulator wouldn't),
  - a write into the image's own code,
  - the stack growing past its area,
  - a loop that spins on the same few instructions (usually waiting on a register bit the model doesn't set).
This catches crashes in our code and in the kit code linked into the image, before anything touches a ring. It
does not run the ROM's code, so faults inside ROM functions stay invisible.
"""
import argparse
import collections
import struct
import subprocess
import sys

from unicorn import Uc, UcError, UC_ARCH_ARM, UC_MODE_THUMB, UC_MODE_MCLASS, UC_HOOK_CODE, UC_HOOK_MEM_READ, \
    UC_HOOK_MEM_WRITE, UC_HOOK_MEM_UNMAPPED, UC_HOOK_INTR
from unicorn.arm_const import *

ROM, ROM_SIZE = 0x07F00000, 0x40000
RAM, RAM_SIZE = 0x07FC0000, 0x10000
PERIPH = [(0x40000000, 0x100000), (0x50000000, 0x100000), (0xE0000000, 0x100000)]
SCRATCH, SCRATCH_SIZE = 0x30000000, 0x100000   # stand-in for the ROM's heap
OTP, OTP_SIZE = 0x07F80000, 0x10000   # one-time-programmable memory (trims, BD address); reads as blank (0)


def symbols(elf):
    out = subprocess.run(["arm-none-eabi-nm", "-n", elf], capture_output=True, text=True, check=True).stdout
    syms = {}
    for line in out.splitlines():
        p = line.split()
        if len(p) == 3:
            syms[p[2]] = int(p[0], 16)
    return syms


def sections(elf):
    out = subprocess.run(["arm-none-eabi-objdump", "-h", elf], capture_output=True, text=True, check=True).stdout
    secs = []
    for line in out.splitlines():
        p = line.split()
        if len(p) >= 7 and p[0].isdigit():
            secs.append((p[1], int(p[3], 16), int(p[2], 16)))
    return secs


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("elf")
    ap.add_argument("--bin", help="raw image (default: <elf>.bin next to it)")
    ap.add_argument("--rom-symbols", default=None)
    ap.add_argument("--steps", type=int, default=20_000_000)
    ap.add_argument("--trace-rom", action="store_true")
    a = ap.parse_args()

    syms = symbols(a.elf)
    by_addr = {}
    for n, v in syms.items():
        by_addr.setdefault(v & ~1, n)
    if a.rom_symbols:
        for line in open(a.rom_symbols):
            p = line.split()
            if len(p) >= 3 and p[0].startswith("0x"):
                by_addr.setdefault(int(p[0], 16) & ~1, p[2])
    sorted_addrs = sorted(by_addr)

    def name(addr):
        import bisect
        i = bisect.bisect_right(sorted_addrs, addr) - 1
        if i < 0:
            return hex(addr)
        b = sorted_addrs[i]
        return f"{by_addr[b]}+{addr - b:#x}" if addr != b else by_addr[b]

    binpath = a.bin or a.elf[:-4] + ".bin"
    image = open(binpath, "rb").read()
    text_end = syms.get("__exidx_end", RAM + len(image))
    stack_top = struct.unpack("<I", image[0:4])[0]
    stack_low = next((addr for n, addr, size in sections(a.elf) if n == ".stack_dummy"), None)

    uc = Uc(UC_ARCH_ARM, UC_MODE_THUMB | UC_MODE_MCLASS)
    uc.mem_map(ROM, ROM_SIZE)
    uc.mem_write(ROM, b"\x70\x47" * (ROM_SIZE // 2))          # bx lr everywhere
    uc.mem_map(RAM, RAM_SIZE)
    uc.mem_map(OTP, OTP_SIZE)
    uc.mem_map(SCRATCH, SCRATCH_SIZE)
    uc.mem_write(RAM, image)
    for base, size in PERIPH:
        uc.mem_map(base, size)

    problems = []
    scratch = [SCRATCH]
    last_periph_read = [None]
    forced = {}                       # peripheral register -> value it reads as, after a spin on it
    resume = [None]
    rom_calls = collections.Counter()
    order = []
    recent = collections.deque(maxlen=64)
    loop_hits = collections.Counter()

    def stop(msg):
        problems.append(msg)
        uc.emu_stop()

    def on_code(uc_, addr, size, _):
        if ROM <= addr < ROM + ROM_SIZE:
            n = name(addr)
            rom_calls[n] += 1
            if rom_calls[n] == 1:
                order.append(n)
            if a.trace_rom:
                print("ROM", n, "from", name(uc_.reg_read(UC_ARM_REG_LR) & ~1))
            base = n.split("+")[0]
            if base in ("ke_msg_alloc", "ke_malloc", "ke_malloc_user"):
                # hand out zeroed scratch memory (a message's parameters are what the caller fills in)
                size = uc_.reg_read(UC_ARM_REG_R3 if base == "ke_msg_alloc" else UC_ARM_REG_R0)
                ptr = scratch[0]
                scratch[0] = (ptr + max(size, 4) + 7) & ~7
                uc_.reg_write(UC_ARM_REG_R0, ptr)
            else:
                uc_.reg_write(UC_ARM_REG_R0, 0)
            return
        if not (RAM <= addr < text_end):
            stop(f"executing outside the image's code at {addr:#x} ({name(addr)})")
            return
        recent.append(addr)
        loop_hits[addr] += 1
        if loop_hits[addr] % 5_000 == 0 and last_periph_read[0] is not None:
            # a wait on a status bit the model doesn't set or clear: flip what that register reads as, carry on
            reg = last_periph_read[0]
            cur = forced.get(reg, int.from_bytes(uc_.mem_read(reg, 4), "little"))
            if forced.get(reg + 0x100000000) is None:
                forced[reg] = 0 if cur else 0xFFFFFFFF
                forced[reg + 0x100000000] = 1            # flipped once already
                print(f"  spin at {name(addr)} on register {reg:#x}: now reads as {forced[reg]:#x}")
        if loop_hits[addr] >= 200_000:
            stop(f"spinning at {addr:#x} ({name(addr)}): {loop_hits[addr]} passes")
        sp = uc_.reg_read(UC_ARM_REG_SP)
        if stack_low and sp < stack_low:
            stop(f"stack overflow: sp {sp:#x} below {stack_low:#x} at {name(addr)}")

    def on_mem(uc_, access, addr, size, value, _):
        pc = uc_.reg_read(UC_ARM_REG_PC)
        if size in (2, 4) and addr % size:
            stop(f"unaligned {size}-byte {'write' if access == 17 else 'read'} at {addr:#x} from {name(pc)}")
        if access == 17 and RAM <= addr < text_end and not (0x07FC00C0 <= addr < 0x07FC0110):
            stop(f"write into code at {addr:#x} ({name(addr)}) from {name(pc)}")

    def on_periph_read(uc_, access, addr, size, value, _):
        last_periph_read[0] = addr
        v = forced.get(addr)
        if v is not None:
            uc_.mem_write(addr, (v & ((1 << (8 * size)) - 1)).to_bytes(size, "little"))

    def on_unmapped(uc_, access, addr, size, value, _):
        stop(f"access to unmapped {addr:#x} from {name(uc_.reg_read(UC_ARM_REG_PC))}")
        return False

    def on_intr(uc_, intno, _):
        pc = uc_.reg_read(UC_ARM_REG_PC)
        stop(f"exception {intno} at {pc:#x} ({name(pc)})")

    uc.hook_add(UC_HOOK_CODE, on_code)
    uc.hook_add(UC_HOOK_MEM_READ | UC_HOOK_MEM_WRITE, on_mem, begin=RAM, end=RAM + RAM_SIZE - 1)
    uc.hook_add(UC_HOOK_MEM_UNMAPPED, on_unmapped)
    for base, size in PERIPH:
        uc.hook_add(UC_HOOK_MEM_READ, on_periph_read, begin=base, end=base + size - 1)
    uc.hook_add(UC_HOOK_INTR, on_intr)

    reset = struct.unpack("<I", image[4:8])[0]
    uc.reg_write(UC_ARM_REG_SP, stack_top)
    print(f"reset {reset:#x} ({name(reset)}), stack {stack_top:#x}, code ends {text_end:#x}, stack floor {stack_low and hex(stack_low)}")
    try:
        uc.emu_start(reset | 1, 0, count=a.steps)
    except UcError as e:
        pc = uc.reg_read(UC_ARM_REG_PC)
        problems.append(f"emulator error {e} at {pc:#x} ({name(pc)})")
    print("ROM calls, in first-call order:")
    for n in order:
        print(f"  {rom_calls[n]:7d}  {n}")
    hot = loop_hits.most_common(5)
    print("registers forced after a spin:", ", ".join(f"{r:#x}={v:#x}" for r, v in forced.items() if r < 1 << 32) or "none")
    print("hottest instructions:", ", ".join(f"{name(x)} x{c}" for x, c in hot))
    if problems:
        print("PROBLEM:", problems[0])
        print("last instructions:", " ".join(name(x) for x in list(recent)[-12:]))
        sys.exit(1)
    print("no problem found in", a.steps, "instructions")


if __name__ == "__main__":
    main()
