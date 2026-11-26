#!/usr/bin/env bash
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
: "${JAVA_HOME:?Set JAVA_HOME to JDK 21.0.13+9}"
: "${ANDROID_HOME:?Set ANDROID_HOME to the Android SDK directory}"
export PATH="$JAVA_HOME/bin:$PATH"
java_version="$("$JAVA_HOME/bin/java" -XshowSettings:properties -version 2>&1)"
if [[ "$java_version" != *"java.runtime.version = 21.0.13+9"* ]]; then
    echo "This build is pinned to JDK 21.0.13+9." >&2
    exit 1
fi

mkdir -p "$root/.build" "$root/dist"
work="$(mktemp -d "$root/.build/build.XXXXXX")"
apk_temp=
cleanup() {
    [[ -z "$apk_temp" ]] || rm -f -- "$apk_temp"
    if [[ "${ANDROID_KEEP_BUILD:-0}" != 1 ]]; then
        rm -rf -- "$work"
    fi
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
echo "Clean build directory: $work"
upstream="$work/FreeRDP"
git clone --quiet --depth 1 --branch 3.33.0 https://github.com/FreeRDP/FreeRDP.git "$upstream"
[[ "$(git -C "$upstream" rev-parse HEAD)" == 5a10d7b6b79a2fbc62e8eba77085cd356dc303a6 ]]
git -C "$upstream" apply "$root/patches/desktop.patch"

studio="$upstream/client/Android/Studio"
cp -R "$root/src/main/." "$studio/aFreeRDP/src/main/"
python3 "$root/updates/build_resources.py" "$root/.local/update-channel.json" "$studio/aFreeRDP/src/main/res"
cp -R "$root/src/androidTest" "$studio/aFreeRDP/src/"
cp "$root/release.properties" "$studio/release.properties"
cp "$upstream/LICENSE" "$studio/aFreeRDP/src/main/assets/licenses/FreeRDP-Apache-2.0.txt"

export CMAKE_BUILD_PARALLEL_LEVEL="${CMAKE_BUILD_PARALLEL_LEVEL:-8}"
cd "$studio"
./gradlew --console=plain --max-workers=8 "-Dorg.gradle.java.home=$JAVA_HOME" clean :aFreeRDP:assembleDebug "$@"
apk="$root/dist/Android-Low-Latency-RDP-arm64-v8a-debug.apk"
built_apk="aFreeRDP/build/outputs/apk/debug/aFreeRDP-debug.apk"
"$root/check-apk.sh" "$built_apk"
apk_temp="$(mktemp "$root/dist/.rdp-apk.XXXXXX")"
cp "$built_apk" "$apk_temp"
mv -f -- "$apk_temp" "$apk"
apk_temp=
echo "Verified APK: $apk"
