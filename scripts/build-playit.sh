#!/usr/bin/env bash
# Build the headless playit agent daemon (playitd) from source for aarch64 Android and drop it into jniLibs as
# libplayitd.so (exec'd from nativeLibraryDir like the launcher). Built from a PINNED upstream commit with --locked,
# never from a downloaded binary (F-Droid wants source builds; upstream asks to only use official sources/compiles).
# Needs: git, rustup/cargo (rustup target add aarch64-linux-android), Android NDK.
set -euo pipefail
repo="https://github.com/playit-cloud/playit-agent"
commit="bddcbed5e31e697f3b5793dedc05e934faaf6207"   # playit 2.0.2
root="$(cd "$(dirname "$0")/.." && pwd)"
sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/opt/android-sdk}}"
ndk="${REMC_NDK:-$(ls -d "$sdk"/ndk/* | sort -V | tail -1)}"
bin="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin"
src="$root/jre-work/playit-agent"
out="$root/app/src/main/jniLibs/arm64-v8a"

if [ ! -d "$src/.git" ]; then mkdir -p "$src" && git -C "$src" init -q && git -C "$src" remote add origin "$repo"; fi
git -C "$src" fetch -q --depth 1 origin "$commit"
git -C "$src" checkout -q --force FETCH_HEAD
rustup target add aarch64-linux-android >/dev/null

export CC_aarch64_linux_android="$bin/aarch64-linux-android29-clang"
export AR_aarch64_linux_android="$bin/llvm-ar"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$bin/aarch64-linux-android29-clang"
( cd "$src" && cargo build --release --locked --target aarch64-linux-android -p playitd --bin playitd )

mkdir -p "$out"
"$bin/llvm-strip" -o "$out/libplayitd.so" "$src/target/aarch64-linux-android/release/playitd"
echo "built libplayitd.so: $(stat -c %s "$out/libplayitd.so") bytes (playit-agent ${commit:0:7})"
