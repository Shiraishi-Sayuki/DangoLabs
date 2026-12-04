#!/usr/bin/env python3
"""Normalize APK ZIP timestamps and entry order for reproducibility checks."""
from pathlib import Path
import argparse
import stat
import zipfile

FIXED_TIME = (1980, 1, 1, 0, 0, 0)


def normalize(source: Path, destination: Path) -> None:
    with zipfile.ZipFile(source) as original, zipfile.ZipFile(destination, "w") as output:
        for info in sorted(original.infolist(), key=lambda item: item.filename):
            data = original.read(info.filename)
            normalized = zipfile.ZipInfo(info.filename, FIXED_TIME)
            normalized.compress_type = info.compress_type
            normalized.external_attr = info.external_attr
            normalized.create_system = info.create_system
            normalized.comment = info.comment
            normalized.extra = info.extra
            output.writestr(normalized, data)


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("source", type=Path)
    parser.add_argument("destination", type=Path)
    args = parser.parse_args()
    normalize(args.source, args.destination)


if __name__ == "__main__":
    main()
