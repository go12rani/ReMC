#!/usr/bin/env bash
# Build the native launcher (an executable disguised as libremc_launcher.so) + libc++_shared.so with the NDK.
# AGP only packages shared libs from CMake, so a plain executable is produced here and dropped into jniLibs.
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/opt/android-sdk}}"
ndk="$(ls -d "$sdk"/ndk/* | sort -V | tail -1)"
tc="$ndk/toolchains/llvm/prebuilt/linux-x86_64"
out="$root/app/src/main/jniLibs/arm64-v8a"
mkdir -p "$out"
"$tc/bin/aarch64-linux-android29-clang" -O2 -fPIE -pie -Wl,--export-dynamic -Wl,-z,max-page-size=16384 \
  "$root/app/src/main/native/remc_launcher.c" -ldl -o "$out/libremc_launcher.so"
"$tc/bin/llvm-strip" "$out/libremc_launcher.so"
cp "$tc/sysroot/usr/lib/aarch64-linux-android/libc++_shared.so" "$out/"
echo "built: $(ls -la "$out/libremc_launcher.so" | awk '{print $5}') bytes (NDK $(basename "$ndk"))"
