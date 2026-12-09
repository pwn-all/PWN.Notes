# Changelog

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
