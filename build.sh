#!/usr/bin/env bash
# Builds and signs TGSaver.apk without Gradle. Run ./fetch-deps.sh once first.
# shellcheck disable=SC2046,SC2035  # our file names have no spaces or leading dashes
set -euo pipefail
cd "$(dirname "$0")"
SDK=dl/android.jar; TD=dl/aar
[ -f $SDK ] && [ -f $TD/classes.jar ] || { echo "Missing dependencies: run ./fetch-deps.sh first" >&2; exit 1; }

# Release key: tgsaver.jks + its password in $TGSAVER_KS_PASS or the file .ks-pass (both untracked).
# Without it, sign with a throwaway key: the APK works but can't update a release install.
if [ -f tgsaver.jks ]; then
    KS=tgsaver.jks
    [ -n "${TGSAVER_KS_PASS:-}" ] || TGSAVER_KS_PASS=$(cat .ks-pass)
else
    KS=dl/debug.jks; TGSAVER_KS_PASS=android
    echo "No tgsaver.jks: signing with a throwaway key" >&2
    [ -f $KS ] || { mkdir -p dl; keytool -genkeypair -keystore $KS -storepass android -keypass android -alias debug -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=TG Saver debug"; }
fi
export TGSAVER_KS_PASS

rm -rf build && mkdir -p build/gen build/classes build/dex build/apk/lib/arm64-v8a
aapt2 compile --dir app/res -o build/res.zip
aapt2 link -o build/unsigned.apk -I $SDK --manifest app/AndroidManifest.xml --java build/gen build/res.zip
javac -nowarn --release 8 -cp $SDK:$TD/classes.jar -d build/classes $(find app/src build/gen -name '*.java')
# TDLib's Java API never changes between our builds: dex it once.
[ -f dl/tdlib-dex/classes.dex ] || { mkdir -p dl/tdlib-dex; d8 --release --min-api 24 --lib $SDK --intermediate --output dl/tdlib-dex $TD/classes.jar; }
d8 --release --min-api 24 --lib $SDK --classpath $TD/classes.jar --output build/dex $(find build/classes -name '*.class') dl/tdlib-dex/classes.dex
cp $TD/jni/arm64-v8a/libtdjni.so build/apk/lib/arm64-v8a/
cp build/dex/*.dex build/apk/
# .so stored uncompressed (extractNativeLibs=false): loaded straight from the APK.
(cd build/apk && zip -q0 ../unsigned.apk lib/arm64-v8a/libtdjni.so && zip -q ../unsigned.apk *.dex)
zipalign -f -p 4 build/unsigned.apk build/aligned.apk
apksigner sign --ks $KS --ks-pass env:TGSAVER_KS_PASS --out TGSaver.apk build/aligned.apk
if [ -d ~/storage/downloads ]; then cp TGSaver.apk ~/storage/downloads/TGSaver.apk; fi # Termux
ls -la TGSaver.apk
