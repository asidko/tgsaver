# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## What this is

TG Saver: a single-purpose Android app. You share any file or text to it, and it uploads that to your own Telegram **Saved Messages** through TDLib. It is built with plain Android command-line tools (in Termux on the target tablet, or on Linux), arm64 only, with no Gradle and no Android Studio.

## Build

```sh
./fetch-deps.sh   # once: downloads android.jar and TDLib into dl/, SHA-256 pinned
./build.sh
```

`build.sh` runs aapt2 (resources + R.java), then `javac --release 8`, then d8 (min API 24), then zip, zipalign and apksigner. Its output is `TGSaver.apk`, which it also copies to `~/storage/downloads/TGSaver.apk`.

- `dl/android.jar` is the compile SDK. `dl/aar/` is the unpacked TDLib AAR (`io.github.tdlib-android:core:0.1.6`). Only `jni/arm64-v8a/libtdjni.so` is packaged, and it is stored uncompressed (`extractNativeLibs=false`).
- TDLib's Java classes are dexed once into `dl/tdlib-dex/classes.dex`. Delete that file to re-dex them, for example after upgrading the AAR.
- **Signing:** `tgsaver.jks`, with its password in `.ks-pass` or `$TGSAVER_KS_PASS`. Both are untracked: never commit them, never lose them. A different key breaks in-place updates of the installed app. Without the key, `build.sh` signs with a throwaway one.
- CI (`.github/workflows/ci.yml`) builds an APK artifact on every push and PR. A `v*` tag publishes a signed release and needs the `KEYSTORE_BASE64` and `KEYSTORE_PASSWORD` secrets. The tag must match `versionName`.
- Bump `versionCode`/`versionName` in `app/AndroidManifest.xml` when shipping a new build.
- There is no lint and no unit-test suite. To verify a change, install it on the tablet over wireless adb (see the `tablet-adb` skill), then check with screenshots and logcat.

## Architecture (`app/src/com/tgsaver/`)

- **`Td`**: a process-wide singleton that wraps one TDLib `Client`.
  - It drives the auth state machine and sends `SetTdlibParameters` using the api_id/api_hash the user typed in, stored in the SharedPreferences file `"tg"`.
  - When auth is Ready, it resolves the Saved Messages chat (`CreatePrivateChat(me.id)`) into a `CompletableFuture`.
  - It fans every TDLib update out to registered `Listener`s.
  - `isConfigured()` is a cheap prefs check (`my_id`) that does not start TDLib.
  - On `AuthorizationStateClosed`, it recreates the client. Logout and API-key reset depend on this.
- **`ShareActivity`**: an invisible, translucent activity that handles `SEND`/`SEND_MULTIPLE`. It forwards ClipData URIs (passing the read grant along), plus text and subject, to `UploadService`, then finishes immediately. The aim is no extra taps.
- **`UploadService`**: a foreground service with a single-thread worker.
  - The worker blocks in `awaitSavedChat` and copies content:// URIs to the cache.
  - It sends each file as `InputMessageDocument`, so files upload unconverted.
  - Quick-send cards pass `EXTRA_ALBUM`: 2-10 files then go out as one `SendMessageAlbum`. TDLib validates an album as a whole, so if it rejects the call the files are sent one by one. Shares and Browse always send separate messages.
  - Every item is checked against `Sent` (and against what is uploading right now) before sending. Duplicates are skipped and counted in the final notification.
  - It tracks the temp message ids until `UpdateMessageSendSucceeded`/`Failed` arrives (or `UpdateDeleteMessages`, when a send is cancelled), and shows aggregate progress in a notification.
  - It stops itself when `inFlight` reaches 0. The stop check runs on the main thread to avoid racing a new share.
- **`Sent`**: the per-account history of confirmed sends, in the SharedPreferences file `sent_<user id>`. Keys are content hashes (size + SHA-256, plus the caption's hash if there is one), so the same file is recognized whichever way it was sent. Only `UpdateMessageSendSucceeded` adds to it.
- **`MainActivity`**: the whole UI, built in code (no layout XML).
  - It shows the login steps, then the home screen: Browse & send; quick-send cards for clipboard, newest files in Downloads, and newest screenshots (needs `MANAGE_EXTERNAL_STORAGE`), with a - / + count from 1 to 10 and a "Sent" mark; and the last 5 Saved Messages, which update live from TDLib updates and use the inline minithumbnails.
  - Colors come from theme attributes, and the app follows the system light/dark theme (`values/` and `values-night/` styles).

## UI preferences (from the user)

- Keep the UI minimal: no tips or explanatory text. Account info and logout go in the ⋮ menu.
- In the light theme, the primary button is light, not dark.
- Never send test or automatic messages to the user's account.
