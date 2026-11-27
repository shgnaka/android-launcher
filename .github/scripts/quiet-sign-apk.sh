#!/usr/bin/env bash
set -euo pipefail
: "${ANDROID_HOME:?ANDROID_HOME required}"
: "${QUIET_SIGNING_KEYSTORE_B64:?Missing Quiet keystore secret}"
: "${QUIET_SIGNING_STORE_PASSWORD:?Missing Quiet store password secret}"
export QUIET_SIGNING_KEY_PASSWORD="${QUIET_SIGNING_KEY_PASSWORD:-$QUIET_SIGNING_STORE_PASSWORD}"
expected=${QUIET_SIGNING_CERT_SHA256:-}
expected=${expected,,}
if [[ ! $expected =~ ^[0-9a-f]{64}$ ]]; then
  echo 'QUIET_SIGNING_CERT_SHA256 must be exactly 64 hex characters.' >&2
  exit 1
fi

tools="$ANDROID_HOME/build-tools/35.0.0"
input=target/launcher-package/aligned.apk
scratch=$(mktemp -d "${RUNNER_TEMP:-/tmp}/quiet-sign.XXXXXXXX")
trap 'rm -rf -- "$scratch"' EXIT
umask 077
printf '%s' "$QUIET_SIGNING_KEYSTORE_B64" | base64 --decode > "$scratch/quiet-keystore"
unset QUIET_SIGNING_KEYSTORE_B64

"$tools/apksigner" sign --ks "$scratch/quiet-keystore" \
  --ks-pass env:QUIET_SIGNING_STORE_PASSWORD --key-pass env:QUIET_SIGNING_KEY_PASSWORD \
  --out "$scratch/quiet-launcher-arm64.apk" "$input"
unset QUIET_SIGNING_STORE_PASSWORD QUIET_SIGNING_KEY_PASSWORD

certs=$("$tools/apksigner" verify --print-certs "$scratch/quiet-launcher-arm64.apk")
actual=$(awk '/^Signer #[0-9]+ certificate SHA-256 digest: / {print tolower($NF)}' <<< "$certs")
if [[ $actual != "$expected" ]]; then
  echo 'APK signer does not match the configured Quiet signing fingerprint.' >&2
  exit 1
fi
badging=$("$tools/aapt" dump badging "$scratch/quiet-launcher-arm64.apk")
grep -q "^package: name='dev\.quiet\.launcher' " <<< "$badging"
grep -q "^native-code: 'arm64-v8a'$" <<< "$badging"
version_code=$(sed -n "s/^package: .*versionCode='\([0-9][0-9]*\)'.*/\1/p" <<< "$badging")
if [[ ! $version_code =~ ^[0-9]+$ ]] || (( version_code <= 16778240 )); then
  echo 'APK versionCode must be newer than the original 0.4.0.' >&2
  exit 1
fi
unzip -tq "$scratch/quiet-launcher-arm64.apk"
"$tools/zipalign" -c -P 16 4 "$scratch/quiet-launcher-arm64.apk"
mkdir -p dist
cp "$scratch/quiet-launcher-arm64.apk" dist/
(cd dist && sha256sum quiet-launcher-arm64.apk > SHA256SUMS)
