#!/usr/bin/env bash
# Get the APK signing key for a release (CI only; needs gh with contents:write).
#   scripts/release-key.sh <out.p12>
#   scripts/release-key.sh --throwaway <out.p12>    a key nobody keeps, for rehearsing the build
#
# Android installs an update only if it is signed with the SAME key; with a new key per build people would have to
# uninstall first and lose their worlds. The key is kept as an asset of a DRAFT release ("signing-key"): drafts are
# visible only to people who can push to this repository, never to the public or to workflows of forks. The first
# release creates it. NEVER publish or delete that draft, and keep a backup copy of the file.
set -euo pipefail
newkey() {
  keytool -genkeypair -keystore "$1" -storetype PKCS12 -storepass remc-release -alias remc -keyalg RSA -keysize 4096 \
    -validity 20000 -dname "CN=ReMC" 2>/dev/null
}
if [ "${1:-}" = --throwaway ]; then newkey "$2"; exit; fi
out="${1:?usage: $0 <out.p12>}"
name="signing-key"; asset="remc-release.p12"
drafts="$(gh api "repos/$GH_REPO/releases?per_page=100")"
id="$(jq -r --arg n "$name" '[.[] | select(.name==$n)][0].id // empty' <<<"$drafts")"
if [ -n "$id" ]; then
  [ "$(jq -r --argjson i "$id" '.[] | select(.id==$i) | .draft' <<<"$drafts")" = true ] || { echo "the signing-key release is public: the key is compromised" >&2; exit 1; }
  aid="$(jq -r --argjson i "$id" --arg a "$asset" '.[] | select(.id==$i) | .assets[] | select(.name==$a) | .id' <<<"$drafts")"
  [ -n "$aid" ] || { echo "signing-key draft has no $asset" >&2; exit 1; }
  gh api -H 'Accept: application/octet-stream' "repos/$GH_REPO/releases/assets/$aid" > "$out"
elif [ "$(jq '[.[] | select(.draft|not) | .assets[] | select(.name|endswith(".apk"))] | length' <<<"$drafts")" != 0 ]; then
  # a published APK exists but its key is gone: a new key would break updates for everyone, so don't do it silently
  echo "signing-key draft is missing although an APK was already published; restore it from the backup" >&2; exit 1
else
  newkey "$out"
  gh release create signing-key "$out" --draft --title "$name" \
    --notes "APK 서명 키 보관용 초안입니다. 공개(Publish)하거나 지우지 마세요. 지우면 기존 사용자가 앱을 업데이트할 수 없습니다. 파일을 따로 백업해 두세요."
fi
keytool -list -keystore "$out" -storepass remc-release 2>/dev/null | grep -i fingerprint
