#!/usr/bin/env bash
# Sanity checks on a finished APK: everything a server needs is inside, uncompressed names intact, signature valid.
#   scripts/check-apk.sh <apk> [expected versionName]
set -euo pipefail
apk="${1:?usage: $0 <apk> [version]}"
bt="$(ls -d "${ANDROID_HOME:-/opt/android-sdk}"/build-tools/* | sort -V | tail -1)"
list="$(unzip -Z1 "$apk")"
for f in lib/arm64-v8a/lib{remc_launcher,playitd,jvm,java,modules,net,nio,zip,c++_shared,android-shmem,android-spawn}.so \
         assets/jre-manifest.txt assets/probe/Probe.class assets/web/index.html; do
  grep -qxF "$f" <<<"$list" || { echo "MISSING in APK: $f" >&2; exit 1; }
done
# every file the manifest promises must be there
while IFS=$'\t' read -r kind _ lib; do
  [ "$kind" != F ] || grep -qxF "lib/arm64-v8a/$lib" <<<"$list" || { echo "MISSING in APK: $lib" >&2; exit 1; }
done < <(unzip -p "$apk" assets/jre-manifest.txt)
"$bt/apksigner" verify --print-certs "$apk" | head -3
badging="$("$bt/aapt2" dump badging "$apk")"
grep -E '^(package|sdkVersion|targetSdkVersion|native-code)' <<<"$badging"
[ -z "${2:-}" ] || grep -q "versionName='$2'" <<<"$badging" || { echo "versionName is not $2" >&2; exit 1; }
echo "OK: $(du -h "$apk" | cut -f1) $apk"
