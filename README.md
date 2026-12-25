<div align="center">

<img src=".github/assets/icon.png" width="112" alt="Notes app icon">

# PWN.Notes

**Private notes for Android that never leave your phone.**

No account. No cloud. No ads. No analytics. Not even the permission to go online.

[![Build](https://github.com/pwn-all/PWN.Notes/actions/workflows/build.yml/badge.svg)](https://github.com/pwn-all/PWN.Notes/actions/workflows/build.yml)
[![Android 8.0+](https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white)](#build)
[![No INTERNET permission](https://img.shields.io/badge/network-none-4F46E5)](#privacy-you-can-check)
[![License: Apache-2.0](https://img.shields.io/badge/license-Apache--2.0-blue)](LICENSE)

<img src=".github/assets/screen-1-theme.png" width="23%" alt="Light and dark themes">&nbsp;
<img src=".github/assets/screen-2-list.png" width="23%" alt="Note list with folders, favorites and search">&nbsp;
<img src=".github/assets/screen-3-protected.png" width="23%" alt="Plain or protected note">&nbsp;
<img src=".github/assets/screen-4-dictation.png" width="23%" alt="Live dictation in a note">

</div>

## Privacy you can check

Most note apps promise privacy. This one cannot break the promise: the app has **no `INTERNET` permission**, so
Android itself stops it from sending anything anywhere. Check any build yourself:

```sh
aapt2 dump permissions app-arm64-v8a-release.apk | grep -iE 'internet|network'   # prints nothing
```

The build enforces it too — `./gradlew :app:checkNoNetwork` fails if any dependency sneaks the permission in.

## Features

**Encrypted storage**
- Everything — notes, history, attachments — lives in one encrypted container: 4 KiB blocks under AES-256-GCM,
  keys derived from your password with Argon2id, every unused byte random.
- **Spaces with plausible deniability.** Several independent sets of notes, each behind its own password. One
  password opens one space, and nothing in the file shows whether others exist.
- Protected notes with a second password of their own, optional biometric unlock, screenshot and screen-recording
  protection on every secret, lock when the app leaves the screen.
- Full encrypted backups you can restore on any phone.

**Writing**
- Rich text or Markdown — switch at any time, with live preview.
- Checklists, tables, code blocks with syntax highlighting, TeX formulas and Mermaid diagrams.
- Photos, drawings, voice recordings and any file, stored inside the encrypted container.
- `[[Links]]` between notes with backlinks and a graph view; folders, favorites, archive, templates, trash and
  version history with a visual diff.

**On-device intelligence** — the app's own models run on the phone's CPU and upload nothing
- **Dictation** in 26 languages with your choice of engine: sherpa-onnx models, or any recogniser you trust. Another
  app's recogniser gets the audio, and what it does with it is up to that app; in a protected note you are warned
  first.
- **Transcription** of voice recordings, searchable.
- **Text in photos and PDFs** (PaddleOCR) — tap the icon on an attachment, then find it with search.
- **Spell and grammar check** for Russian, English, French, Vietnamese, Chinese and Korean.
- **Read aloud** with the system text-to-speech: offline voices only, but the engine is a separate app and gets the
  text.

**Everyday**
- Reminders by time and by place, a home-screen widget, a Quick Settings tile and launcher shortcuts.
- Calendar view, filters and full-text search.
- Import from Evernote, Google Keep, Joplin, Notion, Obsidian, Bear and Standard Notes; export to Markdown, PDF
  or a zip with all files.
- **Sync between two phones over QR codes** — camera to screen, no network, no server. Notes and files travel
  encrypted for the other phone; the list shown first — device name, note ids, dates, content hashes and
  attachment names — is not encrypted, so nobody else should film the screen.
- 25 languages with right-to-left layouts, TalkBack on every screen, light and dark themes, two-pane layout on
  tablets and foldables.

## Models

Speech recognition, text recognition and spell checking use models that are **not** bundled with the app. Every
model we are allowed to redistribute is one zip file in
[**pwn-all/notes-models**](https://huggingface.co/pwn-all/notes-models) on Hugging Face.

1. In the app, open a model picker and tap **Download as one file** — your browser downloads the zip.
2. Pick the downloaded file in the app. That's it.

Each zip carries a `model.json` describing the model type, its license and every file with its size and SHA-256;
the app verifies all of them before installing. Zips from the catalog are recognised by their own SHA-256. You can
package your own model the same way — it installs as your own model, still verified file by file. Every model keeps
its original license (Apache-2.0, MIT, CC-BY-4.0 or CC-BY-SA-4.0); see the table in the model repository.

## How it is built

| Part | What it is |
| --- | --- |
| [`app/`](app) | the Android app: Kotlin, Jetpack Compose, Room (in memory, filled from the vault) |
| [`vault/`](vault) | the storage core — container, key slots, spaces, crypto. Pure Kotlin/JVM, tested without the Android SDK; design and threat model in [`vault/docs`](vault/docs/DENIABLE_STORAGE_RFC.md) |
| [`models/`](models) | SHA-256 of the model zips and the model repository card |
| [`scripts/`](scripts) | model catalog checks, model packaging, dependency version audit, pre-commit hook |

Native code is limited to a ~10 KB bridge to the ONNX Runtime that ships with sherpa-onnx, used for spell
checking and text recognition. Every dependency is pinned by SHA-256 in `gradle/verification-metadata.xml`, and
every compiler and lint warning fails the build, except for the compiler's note on an unused return value.

## Build

You need JDK 21, the Android SDK with **platform 37.1** and **build-tools 37**, and the NDK with CMake (the Android
Gradle Plugin downloads missing pieces on the first build).

```sh
export ANDROID_HOME=/path/to/android-sdk
export JAVA_HOME=/path/to/jdk-21

./gradlew :app:qualityGate        # both variants, lint, unit tests, no-network check
./gradlew :app:assembleDebug      # debug APKs per ABI in app/build/outputs/apk/debug
cd vault && ./gradlew test        # the storage core alone, JDK only
```

Signed release builds read `keystore.properties` from the project root (it is in `.gitignore`):

```properties
storeFile=/path/to/release.jks
storePassword=…
keyAlias=…
keyPassword=…
```

```sh
./gradlew :app:assembleRelease    # signed APKs, one per ABI
./gradlew :app:bundleRelease -Pplay
```

Instrumented tests run on a device or emulator: `./gradlew :app:connectedDebugAndroidTest`.
CI builds every pull request; tagged releases (`v*`) are built and signed by
[`.github/workflows/release.yml`](.github/workflows/release.yml).

## Changelog

See [CHANGELOG.md](CHANGELOG.md) and the [releases](https://github.com/pwn-all/PWN.Notes/releases).

## Security

Found a vulnerability? Please report it privately — see [SECURITY.md](SECURITY.md). Do not open a public issue.

## Contributing

Bug reports, reviews and pull requests are welcome — see [CONTRIBUTING.md](CONTRIBUTING.md). Code comments and
design notes are in Russian; English in issues and pull requests is perfectly fine.

## License

Copyright 2026 PWN-ALL Auditing, Reviewing & Testing Cyber Risks CO. L.L.C.
Licensed under the [Apache License 2.0](LICENSE). Models are not part of this repository and keep their own
licenses.
