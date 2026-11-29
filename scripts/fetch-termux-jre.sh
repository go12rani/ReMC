#!/usr/bin/env bash
# Assemble an aarch64 bionic JDK (default 25; JDK=21 to override) from Termux packages and pack it into the APK inputs.
# Needs: curl, ar, tar, xz, python3. Output goes through scripts/pack-jre.sh.
# Termux packages are GPL-compatible builds of OpenJDK (GPLv2+CE); keep this script as the provenance record.
set -euo pipefail
jdk="${JDK:-25}"   # Minecraft 26.1+ / current Paper require Java 25
root="$(cd "$(dirname "$0")/.." && pwd)"
repo="https://packages.termux.dev/apt/termux-main"
work="$root/jre-work/termux"
rm -rf "$work"; mkdir -p "$work/dl" "$work/jre"
curl -fsS "$repo/dists/stable/main/binary-aarch64/Packages" -o "$work/Packages"

fetch() { # <package> -> extracts into $work/pkg-<package>
  local p="$1" file sha
  file="$(awk -v p="$p" '$0=="Package: "p{f=1} f&&/^Filename:/{print $2; exit}' "$work/Packages")"
  sha="$(awk -v p="$p" '$0=="Package: "p{f=1} f&&/^SHA256:/{print $2; exit}' "$work/Packages")"
  [ -n "$file" ] || { echo "package $p not found" >&2; exit 1; }
  echo "fetch $p ($file)"
  curl -fsS "$repo/${file//:/%3a}" -o "$work/dl/$p.deb"
  echo "$sha  $work/dl/$p.deb" | sha256sum -c --quiet
  mkdir -p "$work/pkg-$p"; (cd "$work/pkg-$p" && ar x "$work/dl/$p.deb" && tar xf data.tar.*)
}
for p in "openjdk-$jdk" libandroid-shmem libandroid-spawn ca-certificates-java; do fetch "$p"; done

pfx="data/data/com.termux/files/usr"
cp -a "$work/pkg-openjdk-$jdk/$pfx/lib/jvm/java-$jdk-openjdk/." "$work/jre/"
cp "$work/pkg-libandroid-shmem/$pfx/lib/libandroid-shmem.so" "$work/jre/lib/"
cp "$work/pkg-libandroid-spawn/$pfx/lib/libandroid-spawn.so" "$work/jre/lib/"
# cacerts is a dangling Termux symlink -> replace with the real file
rm -f "$work/jre/lib/security/cacerts"
cp "$work/pkg-ca-certificates-java/$pfx/etc/tls/certs/java/cacerts" "$work/jre/lib/security/cacerts"
# Several libs (libjli, libzip, ...) need libz.so.1, which can't be shipped under that name (installer only extracts
# lib*.so) — and Android's public system libz.so is the same zlib ABI. Rewrite that DT_NEEDED string in place
# (same length, NUL padded) in every ELF of the JRE.
python3 -I - "$work/jre" <<'PY'
import os, sys
for d, _, fs in os.walk(sys.argv[1]):
    for f in fs:
        p = os.path.join(d, f)
        if os.path.islink(p): continue
        b = open(p, 'rb').read()
        if b[:4] == b'\x7fELF' and b'libz.so.1\0' in b:
            open(p, 'wb').write(b.replace(b'libz.so.1\0', b'libz.so\0\0\0'))
            print('patched libz.so.1 ->', os.path.relpath(p, sys.argv[1]))
PY
"$root/scripts/pack-jre.sh" "$work/jre"
