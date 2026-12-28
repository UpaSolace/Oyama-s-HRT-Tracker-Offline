#!/usr/bin/env bash
# Build a signed, fully offline APK from the v1.6.0 web app.
#
# Requirements (all preinstalled in this workspace):
#   - a completed web build in ../dist (npm ci && npm run build)
#   - Android SDK build-tools + platform android-34
#   - JDK 17
#   - native aarch64 aapt2 / zipalign (the SDK ones are x86_64)
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
ANDROID="$ROOT/android"
SDK="${ANDROID_SDK_ROOT:-/opt/android-sdk}"
BT="${ANDROID_BUILD_TOOLS:-$SDK/build-tools/35.0.0}"
PLATFORM="$SDK/platforms/android-34/android.jar"
CORE_LAMBDA_STUBS="$BT/core-lambda-stubs.jar"
JAVA_HOME="${JAVA_HOME:-/opt/jdk17}"
export JAVA_HOME
export PATH="$JAVA_HOME/bin:$PATH"

AAPT2="${AAPT2:-/usr/bin/aapt2}"
ZIPALIGN="${ZIPALIGN:-/usr/bin/zipalign}"
APKSIGNER="$BT/apksigner"
D8="$BT/d8"

BUILD="$ANDROID/build"
OUT="$ANDROID/out"
ASSETS="$ANDROID/assets"
KS="$ANDROID/keystore/offline-release.jks"
KS_ALIAS="${KS_ALIAS:-hrtoffline}"
KS_PASS_FILE="$ANDROID/keystore/password.txt"
APK_NAME="Oyama-HRT-Tracker-1.6.0-offline.2.apk"

for required in "$AAPT2" "$ZIPALIGN" "$APKSIGNER" "$D8" "$PLATFORM" "$CORE_LAMBDA_STUBS" "$JAVA_HOME/bin/javac"; do
    if [ ! -e "$required" ]; then
        echo "missing build requirement: $required" >&2
        exit 1
    fi
done
if [ ! -f "$ROOT/dist/index.html" ]; then
    echo "dist/index.html is missing; run 'npm ci && npm run build' in $ROOT first" >&2
    exit 1
fi
if [ "${REBUILD_WEB:-0}" = "1" ]; then
    echo "[0/6] build web assets (service worker disabled)"
    (cd "$ROOT" && HRT_OFFLINE_BUILD=1 npm run build)
fi

rm -rf "$BUILD" "$OUT" "$ASSETS/www"
mkdir -p "$BUILD/classes" "$BUILD/dex" "$OUT" "$ASSETS/www"

# Ship the built web app inside the APK. Drop the service worker: an APK
# already contains its assets and is updated by reinstalling, so a cached
# old shell would only add a confusing "refresh to update" screen.
cp -a "$ROOT/dist/." "$ASSETS/www/"
rm -f "$ASSETS/www/sw.js" "$ASSETS/www"/workbox-*.js
cp "$ANDROID/offline-bridge.js" "$ASSETS/www/offline-bridge.js"

echo "[1/6] compile resources"
"$AAPT2" compile --dir "$ANDROID/res" -o "$BUILD/res.zip"

echo "[2/6] link resources and assets"
"$AAPT2" link \
    -o "$BUILD/app-unsigned.apk" \
    -I "$PLATFORM" \
    --manifest "$ANDROID/AndroidManifest.xml" \
    -R "$BUILD/res.zip" \
    -A "$ASSETS" \
    --auto-add-overlay

echo "[3/6] compile Java"
"$JAVA_HOME/bin/javac" \
    -source 8 -target 8 -Xlint:-options \
    -encoding UTF-8 \
    -bootclasspath "$PLATFORM:$CORE_LAMBDA_STUBS" \
    -classpath "$PLATFORM" \
    -d "$BUILD/classes" \
    $(find "$ANDROID/src" -name '*.java')

echo "[4/6] dex"
"$D8" --lib "$PLATFORM" --min-api 26 --output "$BUILD/dex" \
    $(find "$BUILD/classes" -name '*.class')

echo "[5/6] package and align"
(cd "$BUILD/dex" && zip -q -X "$BUILD/app-unsigned.apk" classes.dex)
"$ZIPALIGN" -f 4 "$BUILD/app-unsigned.apk" "$BUILD/app-aligned.apk"

echo "[6/6] sign"
if [ ! -f "$KS" ]; then
    mkdir -p "$ANDROID/keystore"
    if [ ! -f "$KS_PASS_FILE" ]; then
        openssl rand -base64 24 | tr -d '\n' > "$KS_PASS_FILE"
        chmod 600 "$KS_PASS_FILE"
    fi
    KS_PASS="$(cat "$KS_PASS_FILE")"
    "$JAVA_HOME/bin/keytool" -genkeypair \
        -keystore "$KS" -storetype PKCS12 \
        -alias "$KS_ALIAS" -keyalg RSA -keysize 2048 -validity 10000 \
        -storepass "$KS_PASS" -keypass "$KS_PASS" \
        -dname "CN=Oyama HRT Tracker Offline, OU=Offline Build, O=Oyama HRT Tracker, C=CN"
fi
"$APKSIGNER" sign \
    --ks "$KS" --ks-key-alias "$KS_ALIAS" \
    --ks-pass "file:$KS_PASS_FILE" \
    --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true \
    --v4-signing-enabled false \
    --out "$OUT/$APK_NAME" "$BUILD/app-aligned.apk"

"$APKSIGNER" verify --verbose --print-certs "$OUT/$APK_NAME" > "$OUT/verify.txt"
{
    echo "APK: $APK_NAME"
    echo "SHA-256: $(sha256sum "$OUT/$APK_NAME" | awk '{print $1}')"
    echo "Signed with: $KS (alias $KS_ALIAS)"
    echo "Keep $KS and $KS_PASS_FILE to install future updates over this one."
} > "$OUT/BUILD-INFO.txt"

echo
cat "$OUT/BUILD-INFO.txt"
echo
echo "Built: $OUT/$APK_NAME"
