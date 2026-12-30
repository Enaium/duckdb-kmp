#!/usr/bin/env python3
"""Merge several static archives into one.

Kotlin/Native passes the static libraries embedded in a klib to the linker in
filesystem order rather than the order declared by the cinterop definition.
ELF/COFF linkers resolve archives strictly left-to-right, so a DuckDB facade
archive, its extension archives, libduckdb_static.a and any bundled C++
runtime must behave as a single archive (a linker iterates an archive to a
fixed point internally).

This script parses the ar format directly (GNU/LLVM/BSD variants, including
long member names) and extracts each regular member to an object file, then
uses the target-compatible `ar` tool to create the merged archive with a
symbol table in the format that target's linker expects.
"""

import os
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

AR_MAGIC = b"!<arch>\n"
HEADER_SIZE = 60


def is_special_member(name: str) -> bool:
    return (
        name in ("/", "//", "/SYM64/")
        or name.startswith("__.SYMDEF")
        or name.startswith("__.GOSYMDEF")
        or name.startswith("<")
    )


def extract_members(archive: Path, directory: Path) -> list[Path]:
    data = archive.read_bytes()
    if not data.startswith(AR_MAGIC):
        raise SystemExit(f"{archive}: not an ar archive")

    members: list[Path] = []
    offset = len(AR_MAGIC)
    index = 0
    while offset + HEADER_SIZE <= len(data):
        header = data[offset : offset + HEADER_SIZE]
        if header[58:60] != b"`\n":
            raise SystemExit(f"{archive}: malformed ar header at offset {offset}")
        raw_name = header[0:16].decode("ascii", errors="replace").strip()
        size_field = header[48:58].decode("ascii", errors="replace").strip()
        if not size_field.isdigit():
            raise SystemExit(f"{archive}: malformed member size at offset {offset}")
        size = int(size_field)
        body_start = offset + HEADER_SIZE
        body_end = body_start + size
        if body_end > len(data):
            raise SystemExit(f"{archive}: truncated member at offset {offset}")
        body = data[body_start:body_end]
        offset = body_end + (size & 1)

        if raw_name.startswith("#1/"):
            # BSD ar stores long member names at the start of the payload.
            name_len = int(raw_name[3:])
            name = body[:name_len].rstrip(b"\0").decode("ascii", errors="replace")
            body = body[name_len:]
        elif raw_name.endswith("/") and raw_name not in ("/", "//"):
            name = raw_name[:-1]
        else:
            name = raw_name
        if is_special_member(name):
            continue
        target = directory / f"{archive.stem}_{index:06d}.o"
        target.write_bytes(body)
        members.append(target)
        index += 1

    return members


def main() -> None:
    if len(sys.argv) < 5 or sys.argv[1] != "--ar":
        raise SystemExit(
            "usage: merge_archives.py --ar <ar-tool> <output.a> <input.a>..."
        )
    ar_tool = sys.argv[2]
    output = Path(sys.argv[3]).resolve()
    inputs = [Path(arg).resolve() for arg in sys.argv[4:]]
    if not inputs:
        raise SystemExit("merge_archives.py: no input archives")

    output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="duckdb-merge-") as tmp:
        tmp_path = Path(tmp)
        members: list[Path] = []
        for idx, archive in enumerate(inputs):
            subdir = tmp_path / f"in{idx:03d}"
            subdir.mkdir()
            for member in extract_members(archive, subdir):
                renamed = tmp_path / f"{idx:03d}_{member.name}"
                member.rename(renamed)
                members.append(renamed)

        if not members:
            raise SystemExit("merge_archives.py: input archives contained no objects")

        staged_output = tmp_path / output.name
        # Paths are short relative names inside tmp_path, so a single invocation
        # stays well below ARG_MAX for DuckDB's object counts.
        command = [ar_tool, "rcs", staged_output.name] + [
            member.name for member in members
        ]
        subprocess.run(command, cwd=tmp_path, check=True)
        shutil.move(str(staged_output), str(output))


if __name__ == "__main__":
    main()
