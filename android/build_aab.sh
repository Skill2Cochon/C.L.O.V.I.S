#!/usr/bin/env bash
# 2.0 : construit un Android App Bundle (.aab) signé pour Google Play Console sans Gradle.
# Prérequis : avoir lancé `bash android/build.sh` juste avant (les sorties dans android/build/ sont réutilisées)
# et disposer de bundletool.jar (`CLOVIS_BUNDLETOOL_JAR` ou `android/libs/bundletool.jar`).
set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"
BUILD="$ROOT/build"
SDK="$(cd "${ANDROID_SDK:-${ANDROID_HOME:-$ROOT/../tools/android-sdk}}" && pwd)"
BT="$SDK/build-tools/35.0.0"
ANDROID_JAR="$SDK/platforms/android-35/android.jar"
JBIN="${CLOVIS_JDK_BIN:-/c/Program Files/Eclipse Adoptium/jdk-17.0.15.6-hotspot/bin}"
[ -x "$JBIN/java" ] || JBIN="/c/Program Files/Android/Android Studio/jbr/bin"
BUNDLETOOL="${CLOVIS_BUNDLETOOL_JAR:-$ROOT/libs/bundletool.jar}"
KS_DIR="${CLOVIS_KEYSTORE_DIR:-$HOME/.clovis-signature}"
KS="$KS_DIR/clovis.jks"
[ -f "$KS" ] || KS="$KS_DIR/clovis-release.jks"
PASS_FILE="$KS_DIR/pass.txt"
ALIAS="clovis"

win() { cygpath -w "$1"; }

[ -f "$BUILD/res.zip" ] && [ -f "$BUILD/dex/classes.dex" ] || { echo "Lance d'abord bash android/build.sh" >&2; exit 1; }
[ -f "$BUNDLETOOL" ] || { echo "bundletool.jar absent : télécharge bundletool-all.jar et passe CLOVIS_BUNDLETOOL_JAR=<chemin>" >&2; exit 1; }
[ -f "$KS" ] && [ -f "$PASS_FILE" ] || { echo "Keystore ou pass.txt absent dans $KS_DIR" >&2; exit 1; }

VERSION_NAME="$(tr -d '\r\n' < "$ROOT/../clovis/VERSION")"
VERSION_MAJOR="${VERSION_NAME%%.*}"; VERSION_MINOR="${VERSION_NAME#*.}"
VERSION_CODE=$(( (VERSION_MAJOR - 1) * 1000 + VERSION_MINOR ))

MANIFEST_IN="$ROOT/AndroidManifest.xml"
[ -f "$BUILD/AndroidManifest.xml" ] && MANIFEST_IN="$BUILD/AndroidManifest.xml"

AAB_DIR="$BUILD/aab"
rm -rf "$AAB_DIR"
mkdir -p "$AAB_DIR/base/dex" "$AAB_DIR/base/manifest" "$AAB_DIR/base/lib" "$AAB_DIR/base/assets"

echo "==> aapt2 link --proto-format (Clovis $VERSION_NAME / $VERSION_CODE)"
"$BT/aapt2.exe" link --proto-format -o "$(win "$AAB_DIR/proto.apk")" -I "$(win "$ANDROID_JAR")" \
  --manifest "$(win "$MANIFEST_IN")" --min-sdk-version 30 --target-sdk-version 35 \
  --version-code "$VERSION_CODE" --version-name "$VERSION_NAME" "$(win "$BUILD/res.zip")"

( cd "$AAB_DIR/base" && "$JBIN/jar" xf "$(win "$AAB_DIR/proto.apk")" )
mv "$AAB_DIR/base/AndroidManifest.xml" "$AAB_DIR/base/manifest/AndroidManifest.xml"
cp "$BUILD/dex/classes.dex" "$AAB_DIR/base/dex/classes.dex"
cp -r "$BUILD/apkroot/lib/"* "$AAB_DIR/base/lib/"
cp -r "$BUILD/apkroot/assets/"* "$AAB_DIR/base/assets/"
cp -r "$BUILD/apkstored/assets/"* "$AAB_DIR/base/assets/"

echo "==> module base.zip"
( cd "$AAB_DIR/base" && "$JBIN/jar" cMf "$(win "$AAB_DIR/base.zip")" . )

OUT_AAB="$ROOT/../apk/clovis-$VERSION_NAME.aab"
mkdir -p "$(dirname "$OUT_AAB")"
rm -f "$OUT_AAB"

echo "==> bundletool build-bundle"
cat > "$AAB_DIR/BundleConfig.json" <<'JSON'
{
  "compression": {
    "uncompressedGlob": ["assets/py/runtime.zip", "assets/stt/**"]
  }
}
JSON
"$JBIN/java" -jar "$(win "$BUNDLETOOL")" build-bundle \
  --config="$(win "$AAB_DIR/BundleConfig.json")" \
  --modules="$(win "$AAB_DIR/base.zip")" --output="$(win "$OUT_AAB")"

echo "==> jarsigner (signature de l'AAB)"
"$JBIN/jarsigner" -sigalg SHA256withRSA -digestalg SHA-256 \
  -keystore "$(win "$KS")" -storepass:file "$(win "$PASS_FILE")" -keypass:file "$(win "$PASS_FILE")" \
  "$(win "$OUT_AAB")" "$ALIAS"

ls -lh "$OUT_AAB"
sha256sum "$OUT_AAB"
