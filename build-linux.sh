#!/bin/bash
# Builds the Android TV APK on a Linux machine (GitHub Codespaces). Run from the project's folder:
#   nohup bash build-linux.sh > build.log 2>&1 &      then:   tail -f build.log
# The project's own scripts were written for a Mac; this installs what they expect under ~/origin-build and patches
# only the Mac-specific lines (NDK folder name, JDK lookup). Torrent engine, DTS converter and seek previews are left
# out (optional; IPTV does not need them). Safe to run again: finished steps are skipped.
set -euo pipefail
ROOT="$(pwd)"; [ -f "$ROOT/tools/build.sh" ] || { echo "run this in the project's folder (the one with tools/ and src/)"; exit 1; }
export ORIGIN_BUILD="$HOME/origin-build"; T="$ORIGIN_BUILD/android"; SDK="$T/sdk"; NDKV=27.2.12479018
mkdir -p "$T" "$ORIGIN_BUILD/src" "$ORIGIN_BUILD/mac"
step() { echo; echo "=== $(date +%H:%M) $*"; }

step "1/7 system packages"
sudo apt-get update -qq
sudo apt-get install -y -qq openjdk-17-jdk-headless cmake ninja-build unzip curl xz-utils bzip2 python3 pkg-config perl >/dev/null

step "2/7 Android SDK + NDK $NDKV"
if [ ! -x "$SDK/cmdline-tools/latest/bin/sdkmanager" ]; then
  mkdir -p "$SDK/cmdline-tools"; curl -fsSL -o /tmp/cmdtools.zip https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip
  unzip -q -o /tmp/cmdtools.zip -d /tmp/cmdtools && rm -rf "$SDK/cmdline-tools/latest" && mv /tmp/cmdtools/cmdline-tools "$SDK/cmdline-tools/latest"
fi
export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64
yes | "$SDK/cmdline-tools/latest/bin/sdkmanager" --sdk_root="$SDK" --licenses >/dev/null 2>&1 || true
"$SDK/cmdline-tools/latest/bin/sdkmanager" --sdk_root="$SDK" "platform-tools" "platforms;android-36" "build-tools;35.0.0" "build-tools;34.0.0" "ndk;$NDKV" >/dev/null
[ -d "$SDK/ndk/$NDKV" ] || { echo "NDK did not install"; exit 1; }

step "3/7 Gradle 8.11.1"
if [ ! -x "$T/gradle-8.11.1/bin/gradle" ]; then curl -fsSL -o /tmp/gradle.zip https://services.gradle.org/distributions/gradle-8.11.1-bin.zip && unzip -q -o /tmp/gradle.zip -d "$T"; fi

step "4/7 sources: SDL2 2.30.12, mbedTLS 3.6.2, curl 8.11.1"
[ -d "$ORIGIN_BUILD/mac/SDL2-2.30.12" ] || { curl -fsSL -o /tmp/sdl.tgz https://github.com/libsdl-org/SDL/releases/download/release-2.30.12/SDL2-2.30.12.tar.gz && tar -xzf /tmp/sdl.tgz -C "$ORIGIN_BUILD/mac"; }
[ -f "$ORIGIN_BUILD/src/mbedtls-3.6.2.tar.bz2" ] || curl -fsSL -o "$ORIGIN_BUILD/src/mbedtls-3.6.2.tar.bz2" https://github.com/Mbed-TLS/mbedtls/releases/download/mbedtls-3.6.2/mbedtls-3.6.2.tar.bz2
[ -f "$ORIGIN_BUILD/src/curl-8.11.1.tar.xz" ] || curl -fsSL -o "$ORIGIN_BUILD/src/curl-8.11.1.tar.xz" https://curl.se/download/curl-8.11.1.tar.xz

step "5/7 patching the Mac-only lines of the scripts (a copy of nothing is committed: do not 'git add' tools/)"
sed -i 's#prebuilt/darwin-x86_64#prebuilt/linux-x86_64#g' tools/build.sh tools/androidtv/apk.sh tools/androidtv/build-prev.sh
python3 - <<'PY'
p='tools/androidtv/apk.sh'; s=open(p).read()
if 'java-17-openjdk-amd64' not in s:
    s=s.replace('for c in \\\n  "$(brew --prefix openjdk','for c in \\\n  "/usr/lib/jvm/java-17-openjdk-amd64" \\\n  "$(brew --prefix openjdk',1); open(p,'w').write(s)
PY
grep -q java-17-openjdk-amd64 tools/androidtv/apk.sh || { echo "could not patch the JDK lookup"; exit 1; }

step "6/7 native libraries and the app, 64-bit then 32-bit (the long part: 30-60 minutes)"
export NDK="$SDK/ndk/$NDKV"
for P in "arm64-v8a atv-arm64" "armeabi-v7a atv-armv7"; do set -- $P
  step "   deps for $1"; bash tools/androidtv/build-deps.sh "$1"
  step "   app for $2"; bash tools/build.sh "$2"
done

step "7/7 packing the APK"
SB_PREVIEW_LIB=0 bash tools/androidtv/apk.sh debug
echo; echo "=== DONE. The APK:"; find dist androidtv/app/build/outputs -name '*.apk' 2>/dev/null | xargs ls -la
