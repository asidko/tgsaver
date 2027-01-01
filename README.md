<p align="center">
  <img src="docs/screenshots/banner.png" alt="TG Saver: share anything to Telegram Saved Messages. The app's home screen with quick-send cards.">
</p>

# TG Saver 🔖 — share anything straight to your Telegram Saved Messages

[![Android](https://img.shields.io/badge/Android-7.0+-3DDC84?style=for-the-badge&logo=android&logoColor=white)](https://www.android.com)
[![TDLib](https://img.shields.io/badge/TDLib-native-26A5E4?style=for-the-badge&logo=telegram&logoColor=white)](https://core.telegram.org/tdlib)
[![Release](https://img.shields.io/github/v/release/asidko/tgsaver?style=for-the-badge&logo=github)](https://github.com/asidko/tgsaver/releases/latest)
[![CI](https://img.shields.io/github/actions/workflow/status/asidko/tgsaver/ci.yml?branch=main&style=for-the-badge&label=CI)](https://github.com/asidko/tgsaver/actions/workflows/ci.yml)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue?style=for-the-badge)](LICENSE)

<p align="center">
  <a href="#install">Install</a> · <a href="#first-run">First run</a> · <a href="#use">Use</a> · <a href="#permissions-and-privacy">Privacy</a> · <a href="#build-from-source">Build</a>
</p>

A small Android app with one job: put things into your Telegram Saved Messages.
Share a file, a photo, a link or some text, pick **Saved Messages**, and it uploads in
the background. No chat to choose, no send button.

## What's new in v1.2.0

- **Send several at once** - use - / + on the quick-send cards to send up to 10 of your latest downloads or screenshots as one grouped message.
- **No duplicates** - something already saved is skipped, and its card says "Sent".

## Why

Saved Messages is a handy place to keep things and move them between devices. Getting
something there usually means share, find the chat, confirm. TG Saver cuts that to
picking one entry in the share menu.

## Install

You need Android 7.0 or newer on an **arm64** device.

1. Download `TGSaver.apk` from the [latest release](https://github.com/asidko/tgsaver/releases/latest).
2. Open it, and allow your browser or file manager to install unknown apps if Android asks.

## First run

TG Saver signs in as you, with your own Telegram API keys. You do this once.

1. Open [my.telegram.org/apps](https://my.telegram.org/apps), log in and create an app (platform: Android).
2. Copy its `api_id` and `api_hash` into TG Saver.
3. Enter your phone number, then the code Telegram sends you, and your two-step verification password if you have one.

## Use

- **From any app** — Share → **Saved Messages**. Several files at once work too. A notification shows the progress and the result.
- **From TG Saver** — tap **Browse files & send**, or one of the quick-send cards.
  The last-download and last-screenshot cards need Android 11 or newer.
  Tap **+** on them to send the last 2, 3 or up to 10 files together.
- **Sending it again** - the same file or text is saved only once. If an upload failed or was cancelled, just send it again.
- **Log out** — in the ⋮ menu.

Files, including photos and videos, are sent as documents, so Telegram doesn't recompress them.

## How it compares

- **The official Telegram app** — it can share to Saved Messages too, needs no API keys, and lets you pick any chat and add a caption. If you save things only now and then, it's all you need. TG Saver is for doing it often: it skips the chat picker and adds the quick-send cards, at the cost of a one-time setup.

## Permissions and privacy

There is no TG Saver server, and no analytics or ads. The app talks to Telegram through
TDLib, Telegram's own client library.

| Permission | Why |
| --- | --- |
| Internet, network state | Connect to Telegram |
| Foreground service, wake lock | Finish uploads while the app is in the background or the screen is off |
| Notifications | Show upload progress and results |
| All files access | Find your last download and last screenshot. Optional: sharing and browsing work without it |

Your API keys and login session stay in the app's private storage, and Android backup is
turned off. To skip duplicates, the app also keeps fingerprints (SHA-256) of what you sent,
never the content itself. The TDLib database is **not** encrypted with a key of its own, so on a rooted
or compromised device it could be read. Logging out ends the session.

## Build from source

You need Termux or Linux with JDK 17+ and the Android build-tools (`aapt2`, `d8`,
`zipalign`, `apksigner`) on your `PATH`. There is no Gradle.

```sh
./fetch-deps.sh   # download the Android SDK jar and TDLib
./build.sh        # build TGSaver.apk
```

Without the release key, the APK is signed with a throwaway key. Android won't install it
over a release copy, so uninstall that one first.

## About the code

TG Saver is built with plain Java and Android's own tools, with no heavy
frameworks on top. The only extra inside is Telegram's official library,
which does the sending.

## Contributing

[Bug reports](https://github.com/asidko/tgsaver/issues/new?template=bug_report.md) and
pull requests are welcome. Reports from other devices are especially useful.

## Credits and licenses

- [TDLib](https://github.com/tdlib/td) — Boost Software License 1.0
- [tdlib-android](https://github.com/AkashPriyadarshii/tdlib-android), the prebuilt TDLib package for Android — Boost Software License 1.0

TG Saver is unofficial and is not affiliated with or endorsed by Telegram.

## License

[MIT](LICENSE) © Alexander Sidko
