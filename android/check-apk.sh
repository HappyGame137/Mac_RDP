#!/usr/bin/env bash
set -euo pipefail
: "${ANDROID_HOME:?Set ANDROID_HOME to the Android SDK directory}"
root="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
apk="${1:-$root/dist/Android-Low-Latency-RDP-arm64-v8a-debug.apk}"
release="$root/release.properties"
tools_version="$(sed -n 's/^TOOLS_VERSION=//p' "$release")"
tools="$ANDROID_HOME/build-tools/${tools_version:?Missing TOOLS_VERSION in release.properties}"
version_name="$(sed -n 's/^VERSION_NAME=//p' "$release")"
version_code="$(sed -n 's/^VERSION_CODE=//p' "$release")"
min_api="$(sed -n 's/^MIN_API=//p' "$release")"
target_api="$(sed -n 's/^TARGET_API=//p' "$release")"
badging="$("$tools/aapt2" dump badging "$apk")"
for expected in "name='com.happygame137.androidrdp' versionCode='$version_code' versionName='$version_name'" \
    "minSdkVersion:'$min_api'" "targetSdkVersion:'$target_api'" "application-debuggable" "native-code: 'arm64-v8a'"; do
    [[ "$badging" == *"$expected"* ]] || { echo "Missing APK metadata: $expected" >&2; exit 1; }
done
printf '%s\n' "$badging" | sed -n '/^package:/p; /^minSdkVersion:/p; /^targetSdkVersion:/p; /^native-code:/p'
"$tools/apksigner" verify --min-sdk-version "$min_api" --verbose --print-certs "$apk"
"$tools/zipalign" -c -P 16 4 "$apk"

python3 - "$apk" <<'PY'
import pathlib
import re
import subprocess
import sys
import tempfile
import zipfile

required = {
    "libfreerdp-android.so", "libfreerdp3.so", "libfreerdp-client3.so", "libwinpr3.so",
    "libcrypto.so", "libssl.so", "libopenh264.so", "liburiparser.so",
}
system = {
    "libc.so", "libm.so", "libdl.so", "liblog.so", "libz.so", "libjnigraphics.so",
    "libandroid.so", "libaaudio.so", "libOpenSLES.so", "libEGL.so", "libGLESv2.so",
    "libmediandk.so", "libcamera2ndk.so",
}
with zipfile.ZipFile(sys.argv[1]) as apk, tempfile.TemporaryDirectory() as tmp:
    paths = [n for n in apk.namelist() if n.startswith("lib/") and n.endswith(".so")]
    assert all(n.startswith("lib/arm64-v8a/") for n in paths), paths
    libs = {pathlib.PurePosixPath(n).name for n in paths}
    assert required <= libs, sorted(required - libs)
    assert not any(n.startswith("libavcodec") for n in libs), libs
    for name in sorted(paths):
        path = apk.extract(name, tmp)
        headers = subprocess.check_output(["readelf", "-h", "-lW", "-d", path], text=True)
        assert re.search(r"Machine:\s+AArch64", headers), name
        needed = set(re.findall(r"\(NEEDED\).*?\[([^]]+)\]", headers))
        assert needed <= libs | system, (name, sorted(needed - libs - system))
        print(name)
PY
sha256sum "$apk"
