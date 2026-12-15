"""Writes an update image made by the real packer (tools/build_image.py) around pseudo-random code, for test_suota."""
import random
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "tools"))
from build_image import pack  # noqa: E402

size = int(sys.argv[2]) if len(sys.argv) > 2 else 21000
rng = random.Random(size)
code = bytes(rng.randrange(256) for _ in range(size))
Path(sys.argv[1]).write_bytes(pack(code, "1.201", 1795500000))
