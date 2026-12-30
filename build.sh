#!/usr/bin/env bash
# Offline build. Keep /root/.luma-sign/ private and backed up for updates.
set -euo pipefail
cd -- "$(dirname -- "$0")"
SDK=${ANDROID_SDK_ROOT:-/workspace/android-sdk}
ANDROID="$SDK/platforms/android-35/android.jar"
# Debian's older aapt2 cannot read API 35 resource tables.
AAPT=${AAPT2:-"$SDK/build-tools/36.0.0/aapt2"}
TOOLS="$SDK/build-tools/35.0.0/lib"
SIGN=${LUMA_SIGN_DIR:-/root/.luma-sign}
ROOT="$PWD"
SRC="$ROOT/app/src/main"
if [[ -n ${ORT_AAR:-} ]]; then
    AARS=("$(realpath -- "$ORT_AAR")")
else
    AARS=(/root/.gradle/caches/modules-2/files-2.1/com.microsoft.onnxruntime/onnxruntime-android/1.30.0/*/*.aar)
fi
[[ ${#AARS[@]} == 1 && -f ${AARS[0]} ]] || { echo 'Expected one cached ONNX Runtime Android 1.30.0 AAR' >&2; exit 1; }
[[ $# == 0 || ( $# == 1 && $1 == --unsigned ) ]] || exit 2
ZIPALIGN=${ZIPALIGN:-/usr/bin/zipalign}
printf '%s  %s\n' e7fb945e402205f6db858d65bb78d2bdb0812317b383976c9e3bceb4862c73f1 "${AARS[0]}" | sha256sum -c -
export TZ=UTC LC_ALL=C.UTF-8
mkdir -p build
TMP=$(mktemp -d "$PWD/build/.luma.XXXXXXXX")
trap 'rm -rf -- "$TMP"' EXIT
cd "$TMP"
mkdir classes gen dex
python3 - "$SRC/AndroidManifest.xml" <<'PY'
import sys, xml.etree.ElementTree as ET
m = ET.parse(sys.argv[1]).getroot()
if m.get('package') != 'studio.luma.photo' or m.find('application').get('{http://schemas.android.com/apk/res/android}extractNativeLibs') != 'true':
    sys.exit('Set package="studio.luma.photo" and application android:extractNativeLibs="true" in AndroidManifest.xml')
PY
unzip -q "${AARS[0]}" classes.jar jni/arm64-v8a/libonnxruntime{,4j_jni}.so
mv jni lib
mkdir assets
cp "$SRC"/assets/{sample.jpg,ORT_LICENSE.txt,U2Net-LICENSE.txt,u2netp.onnx} assets/
"$AAPT" compile --dir "$SRC/res" -o res.zip
"$AAPT" link --manifest "$SRC/AndroidManifest.xml" -I "$ANDROID" --java gen \
    --min-sdk-version 29 --target-sdk-version 35 --version-code 23 --version-name 1.9.0-preview12 \
    -A assets -o unsigned.apk res.zip
mapfile -d '' -t sources < <(find "$SRC/java" gen -name '*.java' -type f -print0 | sort -z)
javac --release 17 -encoding UTF-8 -proc:none -classpath "$ANDROID:classes.jar" -d classes "${sources[@]}"
jar cf app.jar -C classes .
java -Xmx1g -cp "$TOOLS/d8.jar" com.android.tools.r8.D8 --release --min-api 29 \
    --lib "$ANDROID" --output dex app.jar classes.jar
zip -q -j unsigned.apk dex/classes*.dex
zip -q -6 unsigned.apk lib/arm64-v8a/*.so
"$ZIPALIGN" -f 4 unsigned.apk aligned.apk
"$ZIPALIGN" -c 4 aligned.apk
python3 "$ROOT/tests/check_model.py" aligned.apk
if [[ ${1:-} == --unsigned ]]; then
    mv aligned.apk ../Luma-unsigned.apk
    exit 0
fi
(
    umask 077
    mkdir -p "$SIGN"
    exec 9>"$SIGN/lock"
    flock 9
    key="$SIGN/luma.p12"
    pass="$SIGN/password"
    [[ -s $key && -s $pass ]] || { echo "Incomplete signing identity: restore $SIGN from backup" >&2; exit 1; }
    java -jar "$TOOLS/apksigner.jar" sign --ks "$key" --ks-key-alias luma --ks-pass "file:$pass" \
        --v4-signing-enabled false --out Luma.apk aligned.apk
)
"$ZIPALIGN" -c 4 Luma.apk
java -jar "$TOOLS/apksigner.jar" verify --verbose Luma.apk
chmod 644 Luma.apk
mv -f Luma.apk ../Luma.apk
ls -lh ../Luma.apk
