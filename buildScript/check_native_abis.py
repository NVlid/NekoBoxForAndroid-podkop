"""Verify that the Android packages contain the Go library for every supported ABI."""

import sys
from pathlib import Path
from zipfile import ZipFile


ABIS = {"arm64-v8a", "armeabi-v7a", "x86", "x86_64"}


def native_abis(path, directory):
    with ZipFile(path) as archive:
        return {
            entry.filename.split("/")[1]
            for entry in archive.infolist()
            if entry.filename.startswith(directory + "/")
            and entry.filename.count("/") == 2
            and entry.filename.endswith("/libgojni.so")
            and entry.file_size > 0
        }


def main(paths):
    if not paths:
        raise SystemExit("Pass one AAR or all four APKs to check")
    seen = set()
    for path in paths:
        if Path(path).suffix == ".aar":
            actual = native_abis(path, "jni")
            if actual != ABIS:
                raise SystemExit(f"{path}: expected {sorted(ABIS)}, found {sorted(actual)}")
        else:
            actual = native_abis(path, "lib")
            if len(actual) != 1 or not actual <= ABIS or not actual.isdisjoint(seen):
                raise SystemExit(f"{path}: expected one supported ABI not already checked, found {sorted(actual)}")
            seen.update(actual)
        print(f"{path}: verified libgojni.so for {', '.join(sorted(actual))}")
    if any(Path(path).suffix != ".aar" for path in paths) and seen != ABIS:
        raise SystemExit(f"APK set is missing libgojni.so for {', '.join(sorted(ABIS - seen))}")


if __name__ == "__main__":
    main(sys.argv[1:])
