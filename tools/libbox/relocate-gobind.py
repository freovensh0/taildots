#!/usr/bin/env python3
"""Relocate gobind's shared Java package for libbox from go.* to lb.*.

taildots-core.aar is also built with gomobile and ships its own go.Seq and
go.Universe classes and JNI symbols. Both AARs are linked into the same app, so
libbox's generated bindings use a two-letter package to stay distinct while
keeping every JNI symbol the same length for the native symbol fixup.
"""

import pathlib
import sys


OLD_PACKAGE = "go"
NEW_PACKAGE = "lb"


def relocate(outdir: pathlib.Path) -> None:
    java_root = outdir / "java"
    old_dir = java_root / OLD_PACKAGE
    new_dir = java_root / NEW_PACKAGE
    if not old_dir.is_dir():
        raise SystemExit(f"gobind output is missing {old_dir}")
    if new_dir.exists():
        raise SystemExit(f"gobind output already has {new_dir}")
    old_dir.rename(new_dir)

    for java_file in sorted(java_root.rglob("*.java")):
        text = java_file.read_text()
        text = text.replace(f"import {OLD_PACKAGE}.", f"import {NEW_PACKAGE}.")
        if new_dir in java_file.parents:
            text = text.replace(f"package {OLD_PACKAGE};", f"package {NEW_PACKAGE};", 1)
            text = text.replace(f"// Java class {OLD_PACKAGE}.", f"// Java class {NEW_PACKAGE}.")
        java_file.write_text(text)

    src_root = outdir / "src"
    replacements = {
        f"Java_{OLD_PACKAGE}_Seq_": f"Java_{NEW_PACKAGE}_Seq_",
        f"Java_{OLD_PACKAGE}_Universe_": f"Java_{NEW_PACKAGE}_Universe_",
        f"{OLD_PACKAGE}/Seq": f"{NEW_PACKAGE}/Seq",
        f"{OLD_PACKAGE}/Universe": f"{NEW_PACKAGE}/Universe",
        f"{OLD_PACKAGE}/error": f"{NEW_PACKAGE}/error",
    }
    for source_file in sorted(src_root.rglob("*")):
        if source_file.suffix not in {".c", ".h"}:
            continue
        text = source_file.read_text()
        for old, new in replacements.items():
            text = text.replace(old, new)
        source_file.write_text(text)


def main() -> None:
    if len(sys.argv) != 2:
        raise SystemExit(f"usage: {sys.argv[0]} <gobind-outdir>")
    relocate(pathlib.Path(sys.argv[1]))


if __name__ == "__main__":
    main()
