#!/usr/bin/env python3
"""Patch Mach-O LC_BUILD_VERSION.sdk so iOS treats the app as built with the iOS 26+ SDK.

xtool links with `-platform_version ios <minos> <minos>` (SDK field == minos, e.g. 17.0),
which makes iOS 26+ run the app in pre-Liquid-Glass compatibility appearance even though
it was compiled against the iOS 27 SwiftUI SDK. This script keeps `minos` untouched and
only bumps the `sdk` field (e.g. 0x001B0100 = 27.1.0), so Liquid Glass system controls
(floating tab bar, glass materials) are enabled on iOS 26+, while older systems still
install and run the app normally.

Usage:
    python3 patch_sdk.py <macho> [<macho> ...]        # patch in place, idempotent
    python3 patch_sdk.py --check <macho>              # print build version info only
"""
import struct
import sys

MH_MAGIC_64 = 0xFEEDFACF
LC_BUILD_VERSION = 0x32
TARGET_SDK = (27 << 16) | (1 << 8)  # 27.1.0


def decode(v: int) -> str:
    return f"{v >> 16}.{(v >> 8) & 0xFF}.{v & 0xFF}"


def patch_file(path: str, check_only: bool = False) -> bool:
    with open(path, "rb") as f:
        data = bytearray(f.read())
    if len(data) < 32:
        print(f"{path}: not a Mach-O file (too short)")
        return False
    magic = struct.unpack_from("<I", data, 0)[0]
    if magic != MH_MAGIC_64:
        print(f"{path}: unsupported Mach-O magic 0x{magic:08X} (expected 64-bit little-endian)")
        return False
    ncmds = struct.unpack_from("<I", data, 16)[0]
    off = 32
    changed = False
    for _ in range(ncmds):
        if off + 8 > len(data):
            break
        cmd, cmdsize = struct.unpack_from("<II", data, off)
        if cmdsize < 8:
            break
        if cmd == LC_BUILD_VERSION and cmdsize >= 24:
            platform, minos, sdk, ntools = struct.unpack_from("<IIII", data, off + 8)
            print(f"{path}: platform={platform} minos={decode(minos)} sdk={decode(sdk)}")
            if not check_only and sdk < TARGET_SDK:
                struct.pack_into("<I", data, off + 16, TARGET_SDK)
                changed = True
                print(f"  -> patched sdk {decode(sdk)} => {decode(TARGET_SDK)} (minos unchanged: {decode(minos)})")
        off += cmdsize
    if changed:
        with open(path, "wb") as f:
            f.write(data)
        return True
    return False


def main() -> int:
    args = sys.argv[1:]
    check_only = False
    if "--check" in args:
        check_only = True
        args.remove("--check")
    if not args:
        print(__doc__)
        return 2
    ok = True
    for path in args:
        try:
            patch_file(path, check_only=check_only)
        except Exception as exc:  # noqa: BLE001
            print(f"{path}: ERROR {exc}")
            ok = False
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
