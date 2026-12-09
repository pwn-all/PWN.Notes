# Changelog

## 4.0.4 — 2026-12-09

- Audio recording in a note works again (broken since 4.0). Android does not let the media server write to the
  app's in-memory file descriptor, so recording stopped at once. New recordings are AAC (ADTS) passed through a
  pipe; there is still no unencrypted audio on disk. Older m4a recordings play as before.
- A recording in progress is no longer lost. The close button asks before deleting it, and Back asks before
  stopping it. Leaving the note or the app (Home, power button, a call) stops the recording and saves it to the note
  before the app locks. The screen stays on while recording.
- Tables work as simple databases. Each column has a type: text, number, checkbox, date or choice. A table can be
  sorted and filtered by a column; numbers get a sum and checkboxes a count. Sorting and filtering only change
  the view, and rows stay as entered. Changing a column type keeps the values. Numbers follow the phone language
  (`1,000` is a thousand in English).
- Fixed a crash on long-press in any text field of a note and in the note list search (since 4.0.2).
- Transcribing with an external engine asks for microphone access if it is missing: without it Android refuses the
  audio even from a file.
- Audio playback pauses when you leave the app.
- Returning from the camera or a file picker locks a protected note if the phone slept meanwhile.

## 4.0.3 — 2026-12-09

- Creating a space now requires confirming that the passwords of all other spaces were entered (or that there are
  none): an unknown space cannot be told apart from free space and could otherwise be overwritten.
- The upgrade from 3.x keeps folders and links of hidden notes out of the ordinary space.
- A broken map of a lower space no longer makes higher spaces read-only; deleting a space survives an interruption;
  growing the storage checks free space first.
- Restore: a file that is not a backup is an error instead of "0 restored"; cleanup touches only what the restore
  wrote; reminders of restored notes work right away.
- A reminder whose queue entry was lost shows a neutral card instead of staying silent.
- A momentary Android Keystore failure no longer replaces the fingerprint unlock key.
- Native memory of text-check models is released on failure; a model with extra files is no longer treated as one
  from the catalog.
- Guava in the app updated past a known vulnerability. GWP-ASan finds native memory errors on phones without MTE.

## 4.0.2 — 2026-12-09

- The storage upgrade from 3.x now follows the first-run flow. A first screen explains what changes, then the same
  slider picks the mode. Simple mode moves notes without a password, behind a recovery code, and warns that hidden
  notes become visible. Protected mode asks for a PIN or password, with a card for a separate hidden space.

## 4.0.1 — 2026-12-09

- Redesigned protected note creation to match the first-run password step: a large heading, a strength meter
  under the password, and the confirmation field appears as you type and turns green when it matches.
- The password hint is now optional behind "Add a password hint" and warns that it is shown on the unlock
  screen; biometric unlock is a single card you tap anywhere to toggle.

## 4.0 — 2026-12-09

First public release.

### Privacy and security
- No `INTERNET` permission: the app cannot send anything off the phone. No account, ads or analytics.
- One encrypted container for everything — notes, history and attachments: AES-256-GCM blocks, keys derived from
  your password with Argon2id, all unused space random.
- Spaces with plausible deniability: independent sets of notes, each behind its own password; nothing in the file
  shows whether other spaces exist.
- Protected notes with a second password, optional biometric unlock, screenshot protection for every secret, lock
  when the app leaves the screen, a recovery code for the password-free mode.
- Full encrypted backups that restore on any phone; offline sync between two phones over QR codes with an ECDH key
  exchange.

### Writing and organising
- Rich text or Markdown with live preview; checklists, tables, code blocks with highlighting, TeX formulas, Mermaid
  diagrams, drawings, photos, recordings and any file.
- `[[Links]]` with backlinks and a graph view, folders, favorites, archive, templates, trash and version history.
- Reminders by time (exact alarms when allowed) and by place; widget, Quick Settings tile and launcher shortcuts.
- Import from Evernote, Google Keep, Joplin, Notion, Obsidian, Bear and Standard Notes; export to Markdown, PDF and zip.
- Two-pane layout on tablets and foldables; Material 3 menus; TalkBack on every screen; 25 languages.

### On-device models
- Dictation and transcription with sherpa-onnx models in 26 languages, read aloud with offline system voices.
- Text in photos and PDFs with PaddleOCR (PP-OCRv5, and PP-OCRv6 tiny for low-end phones), searchable.
- Spell and grammar check for Russian, English, French, Vietnamese, Chinese and Korean.
- Every redistributable model is one zip on [Hugging Face](https://huggingface.co/pwn-all/notes-models) with a
  `model.json` manifest; pick the downloaded file and the app installs and verifies it.
