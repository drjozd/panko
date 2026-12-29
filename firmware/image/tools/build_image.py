"""Build the Panko ring firmware image.

    python3 build_image.py --sdk-root <custom-firmware>/Firmware_src [--version 1.200] [--out out/]

The vendor kit is not in the repository. This copies firmware/image (Eclipse project files and src) and firmware/core
into the kit's tree as projects/target_apps/ble_examples/panko_ring, builds it with sdk_build.py, then packs the
raw image in the stock update header (pQ, Anko custom info 0x00580001, CRC32 of the code, XOR of the whole file 0)
and checks it with validate_ota.py, including the 48 KB limit of the ring's update path.
"""
from __future__ import annotations

import argparse
import shutil
import struct
import subprocess
import sys
import time
import zlib
from pathlib import Path

HERE = Path(__file__).resolve().parent
IMAGE = HERE.parent
CORE = IMAGE.parent / "core"
SLOT = 49152            # header + code: the stock install copies exactly 48 x 1 KB
BLOCK = 240             # stock images end on a 240-byte boundary
# uart.c: nothing uses the serial port (no CFG_PRINTF); left in, its interrupt handlers and state are kept by the
# vector table. Without it the kit's default handlers take those vectors.
EXCLUDE = ["app_suotar.c", "app_bond_db.c", "user_proxr.c", "uart.c"]


def pack(code: bytes, version: str, stamp: int) -> bytes:
    v = version.encode("ascii")
    if not (1 <= len(v) <= 15) or len(v) < 2 or v[1:2] != b".":
        raise SystemExit("version must look like 1.200 (stock checks the '.')")
    pad = (BLOCK - (64 + len(code) + 1) % BLOCK) % BLOCK      # + 1: the XOR byte at the end
    all_size = len(code) + pad + 1
    header = b"".join((
        b"\x70\x51", b"\xaa", b"\xff",
        struct.pack("<I", all_size),
        struct.pack("<I", zlib.crc32(code) & 0xFFFFFFFF),
        v + b"\0" + b"\xff" * (15 - len(v)),
        struct.pack("<I", stamp),
        b"\x00",
        struct.pack("<I", len(code)),
        struct.pack("<I", 0x00580001),
        b"\xff" * 23,
    ))
    assert len(header) == 64
    body = header + code + b"\xff" * pad
    x = 0
    for b in body:
        x ^= b
    image = body + bytes([x])
    if len(image) > SLOT:
        raise SystemExit(f"image is {len(image)} bytes; the ring's update path takes at most {SLOT}")
    return image


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--sdk-root", type=Path, required=True, help="the folder holding sdk/ and projects/")
    ap.add_argument("--toolchain", type=Path, default=Path("/usr/bin"))
    ap.add_argument("--version", default="1.200")
    ap.add_argument("--out", type=Path, default=IMAGE / "out")
    ap.add_argument("--stamp", type=int, default=None, help="header timestamp (default: now); fix it for a reproducible build")
    ap.add_argument("--dumps", type=Path, default=IMAGE / "dumps",
                    help="folder with rom_07f00000.bin and flash_bootloader.bin copied off a ring (V125's dump); "
                         "the image is then run through the real bootloader and ROM before it is written")
    ap.add_argument("--skip-emulator", action="store_true", help="write the image even without the boot test (never flash it)")
    a = ap.parse_args()

    project = a.sdk_root / "projects/target_apps/ble_examples/panko_ring"
    if project.exists():
        shutil.rmtree(project)
    shutil.copytree(IMAGE / "Eclipse", project / "Eclipse")
    shutil.copytree(IMAGE / "src", project / "src")
    (project / "src/core").mkdir()
    for f in CORE.glob("*.[ch]"):
        shutil.copy(f, project / "src/core" / f.name)

    build = a.out / "build"
    cmd = [sys.executable, str(HERE / "sdk_build.py"), str(project), str(a.toolchain), "--out", str(build)]
    for name in EXCLUDE:
        cmd += ["--exclude", name]
    subprocess.run(cmd, check=True)

    code = (build / "panko_ring.bin").read_bytes()
    image = pack(code, a.version, int(time.time()) if a.stamp is None else a.stamp)
    out = a.out / f"Panko_Ring_{a.version.replace('.', '_')}_SUOTA.bin"
    candidate = a.out / (out.name + ".untested")
    candidate.write_bytes(image)
    subprocess.run([sys.executable, str(HERE / "validate_ota.py"), str(candidate)], check=True)

    # The boot test: the image in the slot at 0x10000, started by the ring's own bootloader on the chip's real ROM
    # (tests/emu/ring_emu.py). It must get as far as starting to advertise. On 25 Nov 2026 an image that skipped this
    # killed the spare ring: the bootloader writes its hand-over data over 0x07fc0110-0x07fc012f.
    rom, boot = a.dumps / "rom_07f00000.bin", a.dumps / "flash_bootloader.bin"
    if rom.exists() and boot.exists():
        emu = [sys.executable, str(IMAGE / "tests/emu/ring_emu.py"), "--rom", str(rom), "--flash", str(boot),
               "--image", str(candidate), "--app-elf", str(build / "panko_ring.elf"), "--seconds", "600",
               "--symbols", str(a.sdk_root / "sdk/common_project_files/misc/da14535_symbols.txt")]
        result = subprocess.run(emu, capture_output=True, text=True)
        print("\n".join(l for l in result.stdout.splitlines() if l.startswith(("software reset", "  RAM vs", "STOPPED", "VERDICT"))))
        if result.returncode != 0:
            raise SystemExit(f"boot test failed: the image does not reach advertising. Left as {candidate.name}; do not flash.")
    elif not a.skip_emulator:
        raise SystemExit(f"no ROM and bootloader dumps in {a.dumps}: can't run the boot test. "
                         f"Left as {candidate.name}; do not flash.")
    candidate.replace(out)
    print(f"{out}: {len(image)} bytes of {SLOT}")


if __name__ == "__main__":
    main()
