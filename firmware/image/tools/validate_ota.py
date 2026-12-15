#!/usr/bin/env python3
"""Validate an Anko/JRing OTA image without modifying it."""

from __future__ import annotations

import argparse
import struct
import zlib
from pathlib import Path


HEADER = struct.Struct("<2sBBII16sIBII23s")
SRAM_START = 0x07FC0000
SRAM_END = 0x07FCF900
MAX_OTA_PAYLOAD = 0x14000


def xor8(data: bytes) -> int:
    value = 0
    for byte in data:
        value ^= byte
    return value


def validate(path: Path) -> None:
    image = path.read_bytes()
    if len(image) < HEADER.size + 8:
        raise ValueError("file is too short to contain an OTA image")
    signature, image_id, valid, all_size, crc, raw_version, timestamp, encrypted, code_size, custom, _ = HEADER.unpack_from(image)
    code = image[HEADER.size:HEADER.size + code_size]
    version = raw_version.split(b"\0", 1)[0].decode("ascii", "replace")
    stack, reset = struct.unpack_from("<II", code)

    checks = {
        "signature": signature == b"\x70\x51",
        "valid flag": valid == 0xFF,
        "file length": len(image) == HEADER.size + all_size,
        "OTA size limit": 0 < all_size <= MAX_OTA_PAYLOAD,
        "fits the 48 KB slot": HEADER.size + all_size <= 49152,
        "code length": len(code) == code_size and 8 <= code_size <= all_size,
        "CRC32": (zlib.crc32(code) & 0xFFFFFFFF) == crc,
        "XOR8": xor8(image) == 0,
        "unencrypted": encrypted == 0,
        "Anko custom info": custom == 0x00580001,
        "initial stack": SRAM_START <= stack < SRAM_END and stack % 4 == 0,
        "reset vector": SRAM_START <= (reset & ~1) < SRAM_END and (reset & 1) == 1,
    }
    failed = [name for name, passed in checks.items() if not passed]

    print(f"File:        {path}")
    print(f"Version:     {version}")
    print(f"Image id:    0x{image_id:02x}")
    print(f"Timestamp:   {timestamp}")
    print(f"Code:        {code_size} bytes")
    print(f"OTA payload: {all_size} bytes")
    print(f"CRC32:       {crc:08x}")
    print(f"Stack:       0x{stack:08x}")
    print(f"Reset:       0x{reset:08x}")
    for name, passed in checks.items():
        print(f"{'PASS' if passed else 'FAIL':4} {name}")
    if failed:
        raise SystemExit("Invalid OTA image: " + ", ".join(failed))


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("image", type=Path)
    args = parser.parse_args()
    validate(args.image)


if __name__ == "__main__":
    main()
