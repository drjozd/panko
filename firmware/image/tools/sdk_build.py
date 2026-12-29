#!/usr/bin/env python3
"""Build the DA14535 Eclipse project without requiring Eclipse.

The SDK project stores its source manifest and compiler settings in .project and
.cproject.  This script reads those files, reproduces the DA14535 GCC build,
and optionally includes extra C sources placed under the application's src/
directory.
"""

from __future__ import annotations

import argparse
import html
import os
import re
import shutil
import subprocess
import sys
import urllib.parse
import xml.etree.ElementTree as ET
from pathlib import Path


def run(command: list[str], cwd: Path | None = None) -> None:
    inputs = [item for item in command if item.lower().endswith((".c", ".s", ".elf", ".bin"))]
    print("+", Path(command[0]).name, " ".join(Path(item).name for item in inputs[-2:]), flush=True)
    subprocess.run(command, cwd=cwd, check=True)


def resolve_uri(uri: str, eclipse_dir: Path) -> Path:
    value = urllib.parse.unquote(uri)
    match = re.match(r"\$?\{?(PARENT)-(\d+)-PROJECT_LOC\}?(.*)", value)
    if not match:
        raise ValueError(f"Unsupported Eclipse URI: {uri}")
    levels = int(match.group(2))
    suffix = match.group(3).lstrip("/\\")
    base = eclipse_dir
    for _ in range(levels):
        base = base.parent
    return (base / suffix).resolve()


def option_values(configuration: ET.Element, suffix: str) -> list[str]:
    values: list[str] = []
    for option in configuration.findall(".//option"):
        if option.get("superClass", "").endswith(suffix):
            values.extend(v.get("value", "") for v in option.findall("listOptionValue"))
    return values


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("project", type=Path, help="prox_reporter project directory")
    parser.add_argument("toolchain", type=Path, help="directory containing arm-none-eabi tools")
    parser.add_argument("--out", type=Path)
    parser.add_argument("--exclude", action="append", default=[], help="kit source file name to leave out")
    args = parser.parse_args()
    excluded_names = {name.lower() for name in args.exclude}

    project = args.project.resolve()
    eclipse_dir = project / "Eclipse"
    out = (args.out or eclipse_dir / "DA14535-cli").resolve()
    out.mkdir(parents=True, exist_ok=True)
    obj_dir = out / "obj"
    obj_dir.mkdir(parents=True, exist_ok=True)

    gcc = args.toolchain / ("arm-none-eabi-gcc.exe" if os.name == "nt" else "arm-none-eabi-gcc")
    objcopy = args.toolchain / ("arm-none-eabi-objcopy.exe" if os.name == "nt" else "arm-none-eabi-objcopy")
    size = args.toolchain / ("arm-none-eabi-size.exe" if os.name == "nt" else "arm-none-eabi-size")
    if not gcc.exists():
        raise SystemExit(f"toolchain not found: {gcc}")

    project_xml = ET.parse(eclipse_dir / ".project")
    cproject_xml = ET.parse(eclipse_dir / ".cproject")
    configuration = None
    for node in cproject_xml.findall(".//configuration"):
        if node.get("name") == "DA14535" and node.find(".//toolChain") is not None:
            configuration = node
            break
    if configuration is None:
        raise SystemExit("DA14535 configuration was not found")

    exclusions: dict[str, set[str]] = {}
    source_groups: set[str] = set()
    for entry in configuration.findall(".//sourceEntries/entry"):
        group = entry.get("name", "")
        source_groups.add(group)
        exclusions[group] = set(filter(None, entry.get("excluding", "").split("|")))

    sources: list[Path] = []
    linked_names: set[str] = set()
    for link in project_xml.findall(".//linkedResources/link"):
        if link.findtext("type") != "1":
            continue
        name = link.findtext("name", "")
        group, _, leaf = name.partition("/")
        if group not in source_groups or leaf in exclusions.get(group, set()):
            continue
        path = resolve_uri(link.findtext("locationURI", ""), eclipse_dir)
        if path.name.lower() in excluded_names:
            continue
        if path.suffix.lower() in {".c", ".s"}:
            sources.append(path)
            linked_names.add(str(path).lower())

    # Custom application files do not need to be registered as Eclipse links.
    for path in (project / "src").rglob("*"):
        if path.name.lower() in excluded_names:
            continue
        if path.suffix.lower() in {".c", ".s"} and str(path.resolve()).lower() not in linked_names:
            sources.append(path.resolve())

    sdk = project.parents[3] / "sdk"
    extra_sdk_sources = [
        sdk / "app_modules/src/app_custs/app_customs.c",
        sdk / "app_modules/src/app_custs/app_customs_common.c",
        sdk / "app_modules/src/app_custs/app_customs_task.c",
        sdk / "ble_stack/profiles/custom/custs/src/custs1.c",
        sdk / "ble_stack/profiles/custom/custs/src/custs1_task.c",
    ]
    if (project / "src/custom_profile/user_custs1_def.c").exists():
        sources.extend(extra_sdk_sources)

    include_dirs: list[Path] = []
    for raw in option_values(configuration, ".c.compiler.include.paths"):
        value = html.unescape(raw).strip('"')
        value = value.replace("${ProjDirPath}", str(eclipse_dir))
        path = Path(value)
        if not path.is_absolute():
            path = eclipse_dir / path
        path = path.resolve()
        if not path.exists():
            parts_lower = [part.lower() for part in path.parts]
            for anchor in ("sdk", "third_party"):
                if anchor in parts_lower:
                    index = parts_lower.index(anchor)
                    candidate = project.parents[3].joinpath(*path.parts[index:])
                    if candidate.exists():
                        path = candidate.resolve()
                    break
        include_dirs.append(path)
    for extra in [project / "src", project / "src/core", project / "src/custom_profile", sdk / "app_modules/src/app_custs", sdk / "ble_stack/profiles/custom/custs/api"]:
        if extra.exists() and extra.resolve() not in include_dirs:
            include_dirs.append(extra.resolve())

    defines = option_values(configuration, ".c.compiler.defs")
    forced = [
        project / "src/config/da1458x_config_basic.h",
        project / "src/config/da1458x_config_advanced.h",
        project / "src/config/user_config.h",
    ]

    common = [
        str(gcc), "-mcpu=cortex-m0plus", "-mthumb", "-Os", "-g3", "-Wall",
        "-fsigned-char", "-ffunction-sections", "-fdata-sections", "-flto",
        "-Wno-int-conversion", "-Wno-unused-variable",
    ]
    common += [f"-D{item}" for item in defines]
    common += [flag for directory in include_dirs for flag in ("-I", str(directory))]
    forced_args = [flag for header in forced for flag in ("-include", str(header))]

    # Produce the linker script exactly as the Eclipse pre-build step does.
    ld_template = sdk / "common_project_files/ldscripts/ldscript_DA14535.lds.S"
    ld_script = out / "ldscript_DA14535.lds"
    run([
        str(gcc), "-mcpu=cortex-m0plus", "-mthumb", "-D__DA14535__",
        "-I", str(project / "src/config"),
        "-I", str(sdk / "common_project_files"),
        "-E", "-P", "-x", "c", str(ld_template), "-o", str(ld_script),
    ])
    # The ring's vendor bootloader writes its hand-over data (the Bluetooth address and more, from flash 0x3042) into
    # RAM 0x07fc0110-0x07fc012f after loading an image, which is why stock V114's code starts at 0x07fc0130. The kit
    # puts Reset_Handler at 0x07fc0114, where the bootloader overwrites it: that is what killed the spare ring on
    # 25 Nov 2026 (found by running the real bootloader and ROM in tests/emu/ring_emu.py). Grow the area before the
    # code from 0x50 to 0x70 bytes so the code starts at 0x07fc0130, as stock's does.
    lds = ld_script.read_text()
    if lds.count("0xC0 + 0x50") != 2 or lds.count(". = 0x50;") != 1 or "LENGTH = 0x50\n" not in lds:
        raise SystemExit("linker script layout changed: can't reserve the bootloader's hand-over area")
    lds = lds.replace("0xC0 + 0x50", "0xC0 + 0x70").replace(". = 0x50;", ". = 0x70;").replace(
        "LR_IROM2 (rwx) : ORIGIN = 0x07fc0000 + 0xC0, LENGTH = 0x50\n", "LR_IROM2 (rwx) : ORIGIN = 0x07fc0000 + 0xC0, LENGTH = 0x70\n")
    # The kit's script places the Bluetooth heaps by object file name (`*jump_table.o(heap_...)`). This build's objects
    # are not called that (and LTO renames them anyway), so the four heaps fell through as ordinary loaded sections:
    # 4,176 blank bytes inside the update image, while the room the script reserves for three of them in the retained
    # area (RET_HEAP) stayed empty. Match them by section name so they land where the kit means them to, outside the
    # image, and add them to the start-up zero table so they still begin as zeros, as they did when loaded.
    for name in ("heap_mem_area_not_ret", "heap_env_area", "heap_db_area", "heap_msg_area"):
        if lds.count(f"*jump_table.o({name})") != 1:
            raise SystemExit("linker script layout changed: can't place the Bluetooth heaps")
        lds = lds.replace(f"*jump_table.o({name})", f"*({name})")
    zero = "        LONG (__ret_data_end__ - __ret_data_start__)\n"
    if lds.count(zero) != 1:
        raise SystemExit("linker script layout changed: can't add the heaps to the zero table")
    lds = lds.replace(zero, zero
                      + "        LONG (__heap_mem_area_not_ret_start__)\n"
                      + "        LONG (__heap_mem_area_not_ret_end__ - __heap_mem_area_not_ret_start__)\n"
                      + "        LONG (__db_heap_start__)\n"
                      + "        LONG (__db_heap_end__ - __db_heap_start__)\n")
    ld_script.write_text(lds)

    objects: list[Path] = []
    seen_names: dict[str, int] = {}
    for source in sources:
        key = re.sub(r"[^A-Za-z0-9_.-]", "_", source.name)
        count = seen_names.get(key, 0)
        seen_names[key] = count + 1
        if count:
            key = f"{source.stem}_{count}{source.suffix}"
        obj = obj_dir / f"{key}.o"
        command = common.copy()
        if source.suffix.lower() == ".c":
            command += forced_args + ["-std=gnu99"]
        else:
            command += ["-x", "assembler-with-cpp"]
        command += ["-MMD", "-MP", "-c", str(source), "-o", str(obj)]
        run(command)
        objects.append(obj)

    elf = out / "panko_ring.elf"
    binary = out / "panko_ring.bin"
    map_file = out / "panko_ring.map"
    library_dirs = [
        sdk / "common_project_files/misc",
        sdk / "platform/system_library/output/Keil_5",
    ]
    link = [
        str(gcc), "-mcpu=cortex-m0plus", "-mthumb", "-Os", "-flto",
        "--specs=nano.specs", "--specs=nosys.specs",
        "-nostartfiles",        # src/pk_start.c is _start: the C library's start-up and exit code stay out
        f"-T{ld_script}", "-Wl,--gc-sections", "-Wl,--no-wchar-size-warning",
        f"-Wl,-Map={map_file}",
    ]
    link += [f"-L{path}" for path in library_dirs]
    link += [str(obj) for obj in objects]
    link += ["-Wl,-l:da14535.lib", "-o", str(elf)]
    run(link)
    run([str(objcopy), "-O", "binary", str(elf), str(binary)])
    run([str(size), str(elf)])
    print(f"Built {binary}")


if __name__ == "__main__":
    main()
