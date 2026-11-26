#!/usr/bin/env python3
"""Verify and stage a signed RDP APK and its update metadata."""
import argparse
import fcntl
import hashlib
import json
import os
import re
import shutil
import subprocess
import tempfile
from pathlib import Path


def signers(apk: Path, tools: Path, min_api: str) -> set[str]:
    output = subprocess.check_output(
        [tools / "apksigner", "verify", "--min-sdk-version", min_api, "--print-certs", apk],
        text=True,
    )
    digests = set(re.findall(r"certificate SHA-256 digest: ([0-9a-f]{64})", output))
    if not digests:
        raise ValueError("Cannot identify APK signer")
    return digests


def apk_version(apk: Path, tools: Path) -> tuple[int, str]:
    badging = subprocess.check_output([tools / "aapt2", "dump", "badging", apk], text=True)
    package = re.search(
        r"^package: name='com\.happygame137\.androidrdp' versionCode='([1-9][0-9]*)'"
        r" versionName='([0-9]+\.[0-9]+\.[0-9]+)'",
        badging,
        re.MULTILINE,
    )
    if package is None or "native-code: 'arm64-v8a'" not in badging.splitlines():
        raise ValueError("Expected the ARM64 Android Low Latency RDP APK")
    return int(package[1]), package[2]


def metadata_for(apk: Path, previous: Path, notes: str, tools: Path, min_api: str) -> dict:
    code, name = apk_version(apk, tools)
    previous_code, _ = apk_version(previous, tools)
    if code <= previous_code:
        raise ValueError("The new versionCode must be higher than the installed version")
    if signers(apk, tools, min_api) != signers(previous, tools, min_api):
        raise ValueError("APK signer does not match the installed version")
    with apk.open("rb") as stream:
        digest = hashlib.file_digest(stream, "sha256").hexdigest()
    return {
        "versionCode": code,
        "versionName": name,
        "notes": notes,
        "sizeBytes": apk.stat().st_size,
        "sha256": digest,
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apk", type=Path, required=True)
    parser.add_argument("--previous-apk", type=Path, required=True)
    parser.add_argument("--notes-file", type=Path, required=True)
    parser.add_argument("--directory", type=Path, required=True)
    options = parser.parse_args()
    properties = Path(__file__).resolve().parents[1] / "release.properties"
    release = dict(line.split("=", 1) for line in properties.read_text().splitlines() if "=" in line)
    tools = Path(os.environ["ANDROID_HOME"]) / "build-tools" / release["TOOLS_VERSION"]
    notes = options.notes_file.read_text(encoding="utf-8").strip()
    if not notes or len(notes.encode("utf-8")) > 8192:
        parser.error("Release notes must contain 1–8192 UTF-8 bytes")
    if not 0 < options.apk.stat().st_size <= 200 * 1024 * 1024:
        parser.error("APK must be between 1 byte and 200 MiB")

    directory = options.directory
    directory.mkdir(mode=0o700, parents=True, exist_ok=True)
    version = directory / "version.json"
    with (directory / ".prepare.lock").open("a") as lock, tempfile.TemporaryDirectory(dir=directory) as temporary:
        fcntl.flock(lock, fcntl.LOCK_EX)
        temporary = Path(temporary)
        apk = temporary / "app.apk"
        shutil.copyfile(options.apk, apk)
        metadata = metadata_for(apk, options.previous_apk, notes, tools, release["MIN_API"])
        code = metadata["versionCode"]
        if version.exists() and code <= json.loads(version.read_text(encoding="utf-8"))["versionCode"]:
            parser.error("The new versionCode must be higher than the current channel version")

        manifest = temporary / "version.json"
        manifest.write_text(json.dumps(metadata, ensure_ascii=False) + "\n", encoding="utf-8")
        apk.replace(directory / f"rdp-{code}.apk")
        manifest.replace(version)
    print(json.dumps(metadata, ensure_ascii=False))


if __name__ == "__main__":
    main()
