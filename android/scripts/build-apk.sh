#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."

mode="${1:-debug}"
if [[ "$mode" != debug && "$mode" != release ]]; then
  echo "Usage: $0 [debug|release]" >&2
  exit 2
fi

sdk="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
if [[ -z "$sdk" ]]; then
  echo "Set ANDROID_SDK_ROOT to an SDK with platform 35 and build tools 35.0.0." >&2
  exit 1
fi
tools="$sdk/build-tools/35.0.0"
platform="$sdk/platforms/android-35/android.jar"
if [[ -n "${JAVA_HOME:-}" ]]; then
  export PATH="$JAVA_HOME/bin:$PATH"
fi
if [[ ! -f "$platform" || ! -x "$tools/aapt2" ]]; then
  echo "Install Android platform 35 and build tools 35.0.0." >&2
  exit 1
fi

out="$PWD/build"
mkdir -p "$out"
staging="$(mktemp -d "$out/staging.XXXXXXXX")"
trap 'rm -rf "$staging"' EXIT
mkdir -p "$staging"/{generated,classes,dex}

"$tools/aapt2" compile --dir app/src/main/res -o "$staging/resources.zip"
"$tools/aapt2" link --manifest app/src/main/AndroidManifest.xml -I "$platform" \
  --java "$staging/generated" -o "$staging/resources.apk" "$staging/resources.zip"
find app/src/main/java "$staging/generated" -name '*.java' > "$staging/sources"
javac --release 8 -encoding UTF-8 -Xlint:-options -classpath "$platform" \
  -d "$staging/classes" @"$staging/sources"
jar cf "$staging/classes.jar" -C "$staging/classes" .
"$tools/d8" --lib "$platform" --min-api 28 --output "$staging/dex" "$staging/classes.jar"
(cd "$staging/dex" && zip -q "$staging/resources.apk" classes.dex)
"$tools/zipalign" -f 4 "$staging/resources.apk" "$staging/aligned.apk"

if [[ "$mode" == release ]]; then
  signing_dir="${MEIDI_RELEASE_SIGNING_DIR:-$HOME/.config/miaosha-signing}"
  "$tools/apksigner" sign --ks "$signing_dir/release.p12" --ks-type PKCS12 \
    --ks-key-alias miaosha-release --ks-pass "file:$signing_dir/password" \
    --out "$staging/signed.apk" "$staging/aligned.apk"
  certificate=$("$tools/apksigner" verify --print-certs "$staging/signed.apk" |
    awk '/^Signer #1 certificate SHA-256 digest:/ {print $NF}')
  if [[ "$certificate" != 5125fc9b7bb7ab8911e719f82504b45bea3cce5d32bdbc519dd379fa7c9a19bd ]]; then
    echo "Unexpected release signing certificate." >&2
    exit 1
  fi
  mv "$staging/signed.apk" "$out/meidi-nanyang-release.apk"
  printf '%s\n' "$out/meidi-nanyang-release.apk"
  exit 0
fi

keys="${MEIDI_DEBUG_KEYSTORE:-$out/debug.keystore}"
if [[ ! -f "$keys" ]]; then
  keytool -genkeypair -keystore "$keys" -storepass android -keypass android \
    -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 -dname 'CN=Meidi Nanyang Test'
fi
"$tools/apksigner" sign --ks "$keys" --ks-key-alias androiddebugkey --ks-pass pass:android \
  --key-pass pass:android --out "$staging/signed.apk" "$staging/aligned.apk"
"$tools/apksigner" verify "$staging/signed.apk"
mv "$staging/signed.apk" "$out/meidi-nanyang-android.apk"
printf '%s\n' "$out/meidi-nanyang-android.apk"
