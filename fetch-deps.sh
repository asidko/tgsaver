#!/usr/bin/env bash
# Downloads the two build dependencies into dl/, verified by SHA-256.
set -euo pipefail
cd "$(dirname "$0")"
TDLIB_VERSION=0.1.6

fetch() { # url sha256 output
    if [ -f "$3" ] && echo "$2  $3" | sha256sum -c --status; then return; fi
    echo "Downloading ${3##*/}"
    curl -fsSL --retry 3 -o "$3.part" "$1"
    echo "$2  $3.part" | sha256sum -c --quiet
    mv "$3.part" "$3"
}

mkdir -p dl
fetch "https://dl.google.com/android/repository/platform-33_r02.zip" \
    f851b13fe89f8510a1250df5e8593e86176b2428f4f3cbe0e304a85818c07bc8 dl/platform-33.zip
fetch "https://repo1.maven.org/maven2/io/github/tdlib-android/core/$TDLIB_VERSION/core-$TDLIB_VERSION.aar" \
    07457bd11b30a084af6ebda954a5d1dfb954dad8f24e9b3cf23e9a31ab57333a "dl/core-$TDLIB_VERSION.aar"

unzip -p dl/platform-33.zip android-13/android.jar > dl/android.jar
rm -rf dl/aar dl/tdlib-dex
mkdir -p dl/aar
unzip -q "dl/core-$TDLIB_VERSION.aar" classes.jar 'jni/arm64-v8a/*' -d dl/aar
echo "Dependencies ready in dl/"
