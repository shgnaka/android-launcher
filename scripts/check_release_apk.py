#!/usr/bin/env python3
"""Check a signed Quiet candidate and the exact ZIP intended for distribution."""
import argparse
import hashlib
from pathlib import Path
import re
import shutil
import struct
import subprocess
import tempfile
from zipfile import ZIP_DEFLATED, ZipFile


def run(*args, cwd=None):
    return subprocess.run(args, cwd=cwd, check=True, stdout=subprocess.PIPE, text=True).stdout


def apk_digest(path):
    with path.open("rb") as source:
        return hashlib.file_digest(source, "sha256").digest()


def check_zip(path, expected_digest):
    with ZipFile(path) as archive:
        if archive.namelist() != ["quiet-launcher.apk"]:
            raise ValueError("the distribution ZIP must contain exactly quiet-launcher.apk")
        with archive.open("quiet-launcher.apk") as entry:
            if hashlib.file_digest(entry, "sha256").digest() != expected_digest:
                raise ValueError("ZIP APK differs from the verified release candidate")


def create_zip(candidate, path, digest):
    with tempfile.TemporaryDirectory(dir=path.parent) as temp:
        staged = Path(temp) / path.name
        with ZipFile(staged, "w", ZIP_DEFLATED) as archive:
            with candidate.open("rb") as source, archive.open("quiet-launcher.apk", "w") as entry:
                shutil.copyfileobj(source, entry)
        check_zip(staged, digest)
        staged.replace(path)


def inspect_manifest(aapt, candidate):
    badging = run(aapt, "dump", "badging", candidate)
    lines = set(badging.splitlines())
    for line in ("minSdkVersion:'28'", "targetSdkVersion:'35'", "native-code: 'arm64-v8a'"):
        if line not in lines:
            raise ValueError(f"release APK is missing {line}")
    if "application-debuggable" in lines:
        raise ValueError("release APK is debuggable")

    permissions = run(aapt, "dump", "permissions", candidate)
    declared = set(re.findall(r"^uses-permission[^:]*: name='([^']+)'", permissions, re.M))
    allowed = {
        "android.permission.INTERNET",
        "android.permission.PACKAGE_USAGE_STATS",
        "dev.quiet.launcher.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION",
    }
    if declared - allowed:
        raise ValueError(f"unexpected release permissions: {sorted(declared - allowed)}")

    manifest = run(aapt, "dump", "xmltree", candidate, "--file", "AndroidManifest.xml")
    if not re.search(r"android:allowBackup[^=]*=(?:false|\(type 0x12\)0x0)\s*$", manifest, re.M):
        raise ValueError("release APK must disable automatic backup")
    for action in (
        "android.intent.category.HOME",
        "android.intent.category.DEFAULT",
        "android.intent.category.LAUNCHER",
        "android.appwidget.action.APPWIDGET_UPDATE",
    ):
        if f'"{action}"' not in manifest:
            raise ValueError(f"release APK is missing manifest entry {action}")


def check_native_libraries(candidate):
    with ZipFile(candidate) as apk:
        libraries = [name for name in apk.namelist() if name.startswith("lib/") and name.endswith(".so")]
        if "lib/arm64-v8a/libquiet_core_ffi.so" not in libraries:
            raise ValueError("release APK is missing the Rust core")
        for name in libraries:
            data = apk.read(name)
            if not name.startswith("lib/arm64-v8a/") or data[:6] != b"\x7fELF\x02\x01":
                raise ValueError(f"unexpected native library {name}")
            elf = struct.unpack_from("<16sHHIQQQIHHHHHH", data)
            if elf[2] != 183:
                raise ValueError(f"{name} is not AArch64")
            program_headers = (
                struct.unpack_from("<IIQQQQQQ", data, elf[5] + i * elf[9])
                for i in range(elf[10])
            )
            alignments = [header[-1] for header in program_headers if header[0] == 1]
            if not alignments or min(alignments) < 16_384:
                raise ValueError(f"{name} lacks 16 KiB ELF load alignment")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("build_tools", type=Path)
    parser.add_argument("previous_apk", type=Path)
    parser.add_argument("candidate_apk", type=Path)
    parser.add_argument("distribution_zip", type=Path)
    parser.add_argument("--create-zip", action="store_true")
    args = parser.parse_args()
    tools = args.build_tools.resolve()
    previous = args.previous_apk.resolve()
    candidate = args.candidate_apk.resolve()
    archive = args.distribution_zip.resolve()
    if archive in (candidate, previous):
        parser.error("distribution ZIP must be separate from both APKs")

    digest = apk_digest(candidate)
    repo = Path(__file__).resolve().parents[1]
    result = run("cargo", "run", "--quiet", "--locked", "--no-default-features",
                 "--example", "check_update_apk", "--", tools, previous, candidate, cwd=repo)
    inspect_manifest(tools / "aapt2", candidate)
    check_native_libraries(candidate)
    run(tools / "zipalign", "-c", "-P", "16", "4", candidate)
    if apk_digest(candidate) != digest:
        raise ValueError("candidate APK changed during verification")
    if args.create_zip:
        create_zip(candidate, archive, digest)
    check_zip(archive, digest)
    print(result.strip())
    print(f"PASS release manifest, APK alignment and exact distribution ZIP; SHA-256 {digest.hex()}")


if __name__ == "__main__":
    try:
        main()
    except (ValueError, OSError, struct.error, subprocess.CalledProcessError) as error:
        raise SystemExit(str(error))
