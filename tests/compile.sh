#!/bin/bash
set -eu
cd "$(dirname "$0")/.."
mkdir -p build/qa
src=app/src/main/java/studio/luma/photo
javac --release 17 -d build/qa "$src/BrushPixels.java" "$src/PortraitLayout.java" "$src/ToneCurve.java" "$src/Hsl.java" "$src/LevelFrame.java" "$src/QuadFrame.java" tests/PixelTest.java
java -cp build/qa studio.luma.photo.PixelTest
sdk=${ANDROID_SDK_ROOT:-/workspace/android-sdk}
lib=$sdk/platforms/android-35/android.jar
unzip -po "${APK:-build/Luma.apk}" classes.dex >build/qa/release.dex
# Use the project source for compile-time signatures; only the smoke entrypoint is dexed.
ort=${ORT_AAR:-$(find /root/.gradle/caches/modules-2/files-2.1/com.microsoft.onnxruntime/onnxruntime-android/1.30.0 -name '*.aar'|head -1)}
unzip -po "$ort" classes.jar >build/qa/ort.jar
aapt=${AAPT2:-"$sdk/build-tools/36.0.0/aapt2"}
mkdir -p build/qa/gen
"$aapt" compile --dir app/src/main/res -o build/qa/test-res.zip
"$aapt" link --manifest app/src/main/AndroidManifest.xml -I "$lib" --java build/qa/gen \
    --min-sdk-version 29 --target-sdk-version 35 -o build/qa/test-res.apk build/qa/test-res.zip
rm -f build/qa/test.zip
javac --release 17 -encoding UTF-8 -proc:none -classpath "$lib:build/qa/ort.jar" -sourcepath app/src/main/java:build/qa/gen -d build/qa tests/AndroidSmoke.java
java -cp "$sdk/build-tools/35.0.0/lib/d8.jar" com.android.tools.r8.D8 --min-api 29 --lib "$lib" --classpath build/qa --output build/qa/test.zip build/qa/studio/luma/photo/AndroidSmoke*.class
chmod 444 build/qa/test.zip
