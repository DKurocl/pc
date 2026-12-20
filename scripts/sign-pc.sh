#!/usr/bin/env bash
set -euo pipefail
set +x

# PC itself by default; PC Relay passes its package and minSdk (it runs on the owner's Android 11 spare phone).
[[ ($# == 3 || $# == 5) && ! -e $2 && $3 =~ ^[1-9][0-9]*$ ]] || {
    echo 'Usage: sign-pc.sh unsigned.apk new-signed.apk versionCode [package minSdk]' >&2
    exit 2
}
package="${4:-ua.olex.pc}"
min_sdk="${5:-35}"
[[ $package == ua.olex.pc || $package == ua.olex.pc.relay ]] || { echo 'Unknown package.' >&2; exit 2; }
: "${ANDROID_HOME:?}"
: "${OWNER_KEYSTORE_PATH:?}"
: "${OWNER_KEYSTORE_PASSWORD:?}"
: "${OWNER_KEY_ALIAS:?}"
: "${OWNER_KEY_PASSWORD:?}"
: "${OWNER_CERT_SHA256:?}"

tools="$ANDROID_HOME/build-tools/37.0.0"
scratch="$(mktemp -d)"
trap 'rm -rf -- "$scratch"' EXIT

"$tools/zipalign" -f -P 16 4 "$1" "$scratch/aligned.apk"
"$tools/apksigner" sign --ks "$OWNER_KEYSTORE_PATH" --ks-key-alias "$OWNER_KEY_ALIAS" \
    --ks-pass env:OWNER_KEYSTORE_PASSWORD --key-pass env:OWNER_KEY_PASSWORD --v1-signing-enabled false \
    --out "$scratch/signed.apk" "$scratch/aligned.apk"
"$tools/zipalign" -c -P 16 4 "$scratch/signed.apk"
"$tools/apksigner" verify --verbose --print-certs "$scratch/signed.apk" > "$scratch/certificates"
signers="$(sed -nE 's/^.*[Ss]igner.*certificate SHA-256 digest: ([[:xdigit:]]{64})[[:space:]]*$/\1/p' \
    "$scratch/certificates" | tr '[:upper:]' '[:lower:]' | sort -u)"
[[ $signers == "$OWNER_CERT_SHA256" ]] || {
    echo 'Owner certificate mismatch.' >&2
    exit 2
}

"$tools/aapt2" dump badging "$scratch/signed.apk" > "$scratch/package"
grep -Fq "package: name='$package' versionCode='$3'" "$scratch/package"
grep -Fxq "minSdkVersion:'$min_sdk'" "$scratch/package"
grep -Fxq "targetSdkVersion:'37'" "$scratch/package"
cp "$scratch/signed.apk" "$2"
sha256sum "$2"
