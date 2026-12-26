# Changelog

## 4.0.6 — 2026-12-26

- An empty line directly above a table or a code block stays in the note when you edit it in Markdown mode. The first
  letter you typed used to remove it. An import keeps such a line too.
- The release build now also checks that every library is the newest stable version and that the bundle for Google Play
  is signed with the right key. The bundle is listed in `SHA256SUMS`.

## 4.0.5 — 2026-12-25

Your notes, passwords, PINs, fingerprints and backups keep working. A phone with 4.0.4 can still sync with this version.

### Notes are not lost
- Two windows on one note no longer overwrite each other's text without a trace: text a window has not seen goes to
  the version history. This also holds for leaving a blank note, deleting, restoring, changing the protection and after
  marking the note as a favourite in the list. A reminder or tag changed in one window stays when the other saves.
- An edit survives the next sync also if the clock of one phone is wrong, even by years. The older text came back, and
  with it the older password or no password at all. Each note now knows which versions it was made from. With 4.0.4 on
  the other phone the dates still decide, with one exception: a note taken back there to a state both phones had before
  is not followed until you choose "Take the received one".
- If a note got a password on one phone and was edited on the other, a sync keeps the password, and the edit goes to the
  version history. The later of the two used to win, and the other was gone. A password removed on a phone with 4.0.4 is
  removed here only if you choose "Take the received one".
- If the password of a note was changed on one phone and its text on the other, both texts stay. The one the sync
  replaces becomes a second note with "(copy)" in its title and opens with the password it was written under; the next
  sync brings it to the other phone too. No password opened it before. After a password change on a phone with 4.0.4 the
  older text stays this way as well: the app cannot tell whether it was known there.
- Any other text a sync replaces stays in the version history, also if the history is full and has later dates only.
- A reminder, a place or the colour of a background no longer changes the date of a note or moves it to the top of the
  list, also of a protected one. Its text was encrypted anew each time and counted as changed.
- The app asks before you leave a note whose last changes could not be stored, for example on a full disk.
- Protecting or deleting a note while a recording or dictation runs finishes and stores it first. The recording used to
  be lost. If the storage is full, the recording stays on the screen until it can be saved.
- Leaving a note waits for a photo, drawing or picked file that is still being stored. Going back right after taking a
  photo used to lose it. A second "back" leaves at once, for a file that never arrives.
- A recording, picture or file that arrives while you look at the preview of a note stays in it when you go on typing in
  Markdown. The next letter used to remove it.
- A Markdown export gives notes whose titles differ only in upper and lower case different file names. On Windows and
  macOS one of them replaced the other when unpacked.
- A line like `[Anna]: hello` stays in the note in Markdown and imports. It was taken for the address of a link, even if
  no link used it.
- Markdown mode, imports and exports no longer drop marks, line breaks or attachments at the edges. An archive that is
  partly broken is imported as far as it can be read, and the report names what is missing.
- A backup, Markdown export or sync with an unreadable attachment goes through and names it. Restore, import and sync
  replace an attachment whose data is lost, also when the note itself is the same on both phones.
- Setting a password on a note and leaving the app at once no longer risks the note. A picture or transcription that
  arrived right after that could store it as open text, and the password did not open it any more.
- Changing the protection of a note in a second window while a backup is being restored no longer deletes the pictures
  and files of the restored notes.
- A restore whose notes could not be stored says so. It reported success, and the notes were gone after the next lock.
- A caption typed or dictated right behind a picture, recording, file or place in Markdown mode stands below it. The
  attachment used to leave the note, and the clean-up deleted it. Imported text that comes before a picture in its line
  also stays before it.
- A picture or text put between a recording and its transcript in Markdown mode no longer doubles the transcript.
- A backup also succeeds, and can be restored, if the version history is larger than the memory of the phone allows at
  once. It ended with "Could not save the file", and restoring such a backup failed as well.
- One note whose history is too big to be stored no longer keeps all other changes from being stored. Its own text is
  stored as well, and the app says that some changes could not be saved. After a change of its password the note waits for
  its history: stored alone, it would leave the history unreadable. Clearing the history helps in both cases.
- A crafted backup with thousands of versions of a note no longer fills the memory. A restored note gets as many versions
  as the app keeps anyway, and a history too big for this phone is refused before anything is stored.
- A backup that finds no room on the phone for its temporary file says so. An older backup chosen to be replaced stays
  untouched then. An export or backup that fails before it starts writing leaves no empty file behind.
- A Mermaid chart with an arrow back, such as "try again", keeps its rows. All steps from the loop on stood side by side in
  the last row.
- Arrows of a Mermaid chart go round the boxes. One that skips a row or leads back was hidden under them, and in charts
  from left to right so were the texts of the arrows. A chart with more than eight such arrows is shown as code.
- The texts of three or more arrows out of one box of a Mermaid chart no longer cover each other.
- A title, tag or folder name that reaches its length limit no longer ends in half an emoji.
- "Add location" no longer waits without end when location is switched off on the phone, and leads to its settings.
- The time of a reminder is picked in the format of the phone, with AM and PM where it shows them. In
  landscape it is typed: the dial covered the minutes there and was cut off.
- A shared picture the phone cannot read, such as an SVG, is reported. The app made an empty note without a word.
- In Markdown, a paragraph below a list or a quote stands apart from it. Other programs showed it as a part of the last
  item, and an empty line between the two was lost when a note was edited in Markdown mode.
- One note with an emoji at the 80th character of its title no longer stops the export of all notes to Markdown.
- "Recommended models" of the grammar check waits while a model is being installed. A second installation took over the
  Cancel button of the first.
- "Remove protection" no longer says that the note will be stored unencrypted. It only loses its own password; all notes
  are stored encrypted.
- Leaving the app while the lock screen prepares the fingerprint prompt no longer leaves its buttons dead until the app is
  closed.
- Number columns of a table read the Arabic and Swiss separators and the typographic minus. The total left such cells out.
- The message about an own speech model no longer claims that its files were checked: a model without a `model.json` has
  nothing to check them against.
- A recording that cannot start says that it was not saved. Its bar closed without a word.
- The search and the previews in the list keep the text of table cells and transcripts that contains `<` and `>`. A cell
  with `<5` hid everything up to the next `>`.
- Deleting a space warns that quick unlock goes with it, whichever space it opens. The dialog said that other spaces are
  not affected, but someone who opens one by fingerprint only and forgot its password would have lost it.
- A new space can no longer be lost later, together with another space whose password you did not enter when you made
  it. If both got the same place in the storage, a password change in one of them removed the other.
- A link added with a text and an address without `https://`, such as `example.com`, opens. Nothing happened before.
- The import offers every file to choose. Archives from some cloud storages were greyed out. A picture or PDF chosen by
  mistake is named as unreadable; some became a note of random signs.
- A web address without a link text opens with a tap in the preview and in the version history.
- An emoji replaced by a similar one is shown whole in the version history. In Arabic, Persian and Urdu, TalkBack finds
  the notes of the graph where they are drawn.
- A link whose text or address has brackets or spaces works in Markdown mode too.
- A keyboard, mouse or second screen connected to the phone, and the bold text setting, no longer lock the notes.
- A picture, file or table added in Markdown mode while the cursor is inside a code block stands below the block. It
  became part of the code, and the picture was lost.
- An attachment that is itself a text, a web page or an archive stays an attachment when a Markdown export of the app is
  imported again. It became a note of its own.
- A long note with more than 4096 characters of tags keeps them all.
- Restoring a backup says how many of its notes were skipped because their record on this phone is damaged. Making one
  also counts the version history of such a note as not in the backup.
- Folders inside a folder whose record is damaged stand on the top level. They could not be opened, renamed or deleted.
- If the version history of a note is damaged, new versions are stored beside it. They were lost at the next lock.
- The import report gives its reasons in the language of the app. They were in Russian in every language, as was the
  file name of an exported note without a title.
- The import report names the properties of Obsidian notes that have no place here, and files without text. Both used
  to disappear without a word.
- If the phone runs out of space during an import or a restore, the app says so. It blamed the file.
- "Delete forever" and "Clear history" make room on a full phone also while an edit waits that does not fit. The edit
  held up every deletion, and the deleted text came back after the next lock.
- An export of all notes to Markdown or PDF says how many protected notes it left out, and how to export them. If all
  notes are protected, no empty file is made.
- A subject longer than 120 characters that another app shares is no longer cut.
- Content shared to the locked app waits for the unlock also if you tap a reminder or the widget first, or if Android
  closes the app while you fetch the password.
- A Whisper model transcribes a recording to its end. It heard the first 30 seconds only, and the text looked complete.
- The app no longer closes when you dictate with a Whisper model that does not know the dictation language you chose. The
  model then detects the language itself.
- An imported text file that starts with a line of dashes keeps everything up to the next one. It was taken for the
  properties of an Obsidian note.
- Several values of a Notion property arrive as separate tags, not as one word.
- A web page in an archive arrives without its style sheets and scripts in the text.
- A single Markdown file from Obsidian brings its title and tags, as it does in a zip. Tags are read in every form:
  in one line, in brackets over several lines or as a list.
- Code blocks marked `python3` or `js {1,2}` stay code in Markdown, and the text after them stays text.
- Links to websites, mail and phone numbers survive an import from Evernote and Notion; the report names other links.
- A link with brackets in its address, such as `https://en.wikipedia.org/wiki/Mercury_(planet)`, or with a title behind
  it arrives whole from Markdown, Joplin and Bear. It was cut at the first bracket or stayed as text. A bare address
  like `https://e.org/pkg/__init__.py` keeps its underscores.
- Pictures and files that Joplin, Obsidian or Bear write into Markdown as an HTML tag, such as a resized picture, arrive
  with the note. So do those in the cells of a Markdown table, which now stand below it. Both were deleted after the
  import.
- `&nbsp;`, `&mdash;` and `<br>` in imported Markdown arrive as signs and line breaks. They stood there as letters. Code
  stays as it is, and a Markdown export marks such letters if you typed them yourself.
- Line breaks and indents in the source of a web page, an Evernote or a Keep note count as one space, as in a browser.
  They split sentences into several lines. Comments in the source no longer arrive as text.
- Pictures, links, styles and check boxes in a web page are found in any way of quoting, such as `src='cat.png'`. Such a
  picture disappeared without a word in the report.
- Headings, quotes, lists and to-dos survive an import from Evernote and Notion. They arrived as plain text. Lists
  inside lists end up on one level, and the report says so.
- Underlined, struck out and highlighted text, bold and italic written as a style, check boxes in tables and the
  language of code survive an import from Evernote, Notion and Google Keep. They were lost. A formula from Notion
  arrives once; it stood in the note three times.
- An archive of Markdown files keeps its folders inside folders and the date of each file. Only the last folder was
  kept, and every note got the date of the import.
- A single web page (`.html`) is imported with its headings, lists and links, not as its source text. An `index.html`
  in an archive arrives as well, unless it is the table of contents of a Notion export. It was left out without a word.
- An Evernote note with a task keeps its own title and date. It took those of the task. The report names reminders, web
  addresses of clipped pages and encrypted parts, and a file the text does not show is added at the end of the note.
- A Google Keep import brings each note once, not a second time from its web page, and leaves the Keep trash out. The
  report names what was in the trash, and reminders. Web pages saved in Keep arrive as links.
- An import skips a note only if you already have one with the same title, text and attachments, including the cells of
  tables, the indents of code and the addresses of links. A different note with the same title used to be left out, and
  notes without a title came twice.
- A Joplin import keeps notebooks inside notebooks, tags, the dates of notes and the state of to-dos. Notes in HTML,
  such as saved web pages, arrive with their headings, lists and pictures instead of a text full of tags. The report
  names encrypted notes and what was in the trash.
- A Standard Notes import keeps the marks "pinned", "archived" and "starred", tags inside tags and the date of your last
  edit, and leaves the trash out. The report names what was in the trash, encrypted notes and the files of a note, which
  the backup does not contain.
- A Bear backup is read. The app gave up at the first file of a real one and found no note. The marks "pinned" and
  "archived", dates, titles and tags of several words arrive, the trash stays out. The report names what was in it, and
  encrypted notes, whose text the backup does not contain.
- Code in imported notes stays as it was. From Bear, `cp ~/a ~/b` lost its tildes and `#include` became a tag; from
  Obsidian and others, an example of a link inside code was replaced by the link itself. Lines of code that a web page
  or Evernote separates with tags instead of line breaks stay separate. Code between lines of `~~~` is code as well.
- Tildes that mean "about", as in `~100 MB`, and those in web addresses stay in notes from Bear. The text between two of
  them was underlined.
- The service files a Mac adds to a zip (`__MACOSX`, `._name`) no longer arrive as notes.
- `.csv` and `.json` files in an imported archive are attached to the note that links them, or named in the report.
- The upgrade from 3.x also takes over attachments with a backslash in their name. It left them out without a word and
  then erased them.
- Attachments from 3.x with spaces, brackets or other signs in their name arrive in a QR sync. They were left out while
  the sync reported success. Typing in Markdown no longer drops them from the note, a Markdown export links them, and
  "Delete forever" removes them at once. The sync names files that cannot be sent, such as those with a backslash in
  their name to a phone with 4.0.4.
- An interrupted upgrade from 3.x, vault creation or model replacement leaves the old data in place. A storage set
  aside by an interrupted upgrade is reported, and you choose whether to keep or delete it.

### Privacy
- The vault locks if you leave the app while it is still opening or while a password is being set. The mode without a
  password ends completely with the first password, and the lock turns on. It is also on after an upgrade from 3.x to
  the mode with a password.
- New PINs need 8 digits, as the texts always said. Shorter ones keep working.
- "Lock when leaving" and a second space ask for a password first if there is none. Without a password the app no longer
  closes the notes when you leave it, also if the switch was turned on in an older version.
- If a space could not be deleted because of a storage error, the lock screen says so, also in the mode without a
  password. It looked deleted before.
- Deleting a note, clearing its history or setting its password removes the old attachments and versions also when a
  record of the vault is damaged. They stayed in the vault and in backups. Files a damaged note may still need are kept,
  and backups leave out files that certainly belong to no note.
- A backup that cannot be read back for its check is deleted. The app said that it was not saved, but the file stayed.
- A backup without a password leaves out versions of a protected note that are still open text, such as an edit that came
  with a sync, and names the note. The app protects them when you open it.
- A picture of a protected note that another app has open can no longer be read there after the lock.
- Text that another window put into the history of a protected note can be read and restored while the note is open. It
  looked empty until the note was opened again.
- In Markdown, a table, picture or file inserted while the cursor is in a table goes below that table. It split the table.
- An upgrade from 3.x that runs out of storage says so. It asked you to choose a larger reserve, which the app no longer has.
- Deleting a note from a window where you typed nothing moves the note to the trash as it is. The older text of that window
  used to replace an edit from another window, and lay unprotected in the history if the password was changed there.
- If the settings of a space are damaged, reminders in the background, note titles in them and the widget are off until
  you turn them on again, and the app says so. It used to allow all of them, and forgot changed settings at each lock.
- The upgrade from 3.x no longer leaves the number of a hidden note in an ordinary note that was chained to it.
- The lock screen no longer asks for a fingerprint for a space that is just being deleted.
- A note is closed if you leave the app while its new password is still being set. It stayed open for whoever came next.
- If the system ended the app while the vault was open, the widget drops its notes when the app is opened, not only after
  the password.
- If the screen went dark while a note waited for a photo or a file, the note is closed on Android 14 and newer too. A
  file picked for an export only after the app has locked, or after a protected note was closed, is not written.
- Wrong guesses while adding a space or changing a password count like those on the lock screen, with the same pauses.
- The reminder card shows the time and title, never the text of the note.
- Restoring a backup brings back looks and habits only, not the lock or the choice of recogniser. The place of a
  protected note's reminder stays out of backups and sync.
- An encrypted export whose password was lost fails instead of writing an open file.
- Dictation started from outside the app needs one tap before the microphone turns on.

### Fixes
- An imported note changed on a date in the future gets the date it was created, or the date of the import. It stood on
  top of the list for good.
- A note with thousands of list items, or with a table of thousands of rows, opens in parts with a "More" button below.
  The app stopped responding each time such a note was opened.
- A drawing stays inside its canvas when the phone is turned while you draw. Its lower part was out of reach.
- A title of megabytes in an imported file, a backup or a sync no longer closes the app each time a note is opened. An
  import and the editor keep its first 4096 characters as the title and put the whole line into the text.
- Neither does a folder name or a preview text of that size in a damaged or forged backup.
- An attachment whose line is pasted twice in Markdown mode is two attachments. Deleting one removed both.
- The question before a backup counts the notes in the trash, which the backup contains, and names their number.
- An attachment is deleted also if its transcription or recognised text arrives while the app asks. It stayed.
- The history shows a changed line of a list, a heading or a quote with its mark once. A changed third item read
  "3. 3. 1. text".
- A long note no longer holds up the screen while an older version is compared with it.
- A link of a note to itself no longer opens the note on top of itself. "Back" had to be pressed twice, and could stop
  working if the protection was changed in a second window.
- The preview shows a Mermaid chart as code if it cannot draw all of it. It left out arrows, nodes and groups, drew
  plain lines as arrows and cut brackets off a text like `f(x)`.
- Text the attachment search reads from a picture stays when you go on typing in the open note. The next letter removed
  it, and the search no longer found the picture.
- Pinning a note, and text the attachment search reads from its pictures, reach the other phone with the next sync. The
  two phones kept different versions for good.
- A restore or an import does not start while an export is still being written.
- Locking the app stops an import, a restore or a file shared to the app at once, also in the middle of a very long or
  crafted note. A large Evernote or Standard Notes file was read to its end first. In a long note the import also no
  longer copies the whole text for every mark it finds.
- The list of licenses in the settings names everything the app contains or offers, with the authors and texts the MIT
  and BSD licenses ask for. Bouncy Castle, the parts of the native libraries and several models were missing. Speech
  models with stricter terms, such as no commercial use, name them where you pick a model.
- Pictures stay sharp. A screenshot is stored in full size instead of half of it, a long one stays readable, and a note
  shows pictures as wide as the screen. Pictures added earlier keep the size they were stored in. In a note with more
  than eight pictures they share the memory of the phone and are shown less sharp.
- A picture with a transparent background stays transparent, also in a PDF. It used to turn black.
- A PDF export no longer closes the app if the phone runs out of memory on the way. The PDF then has the text only, and
  the app says that pictures are missing.
- Every dialog and every sheet scrolls if it does not fit. In landscape, with a large font or with many tags the lower
  part was cut off, such as the date filter, the last speech engines or the button to close.
- Every screen can be used in landscape, in a small window and with a large font. A note could not be opened from the
  graph, the calendar had no room for the notes of the day, the tools of the editor covered its text, and the code of a
  sync did not fit the screen. A camera cutout at the side no longer covers buttons.
- On a narrow phone "Redo" is there while drawing. It had no room beside the other tools.
- A zip with a Whisper speech model is recognised if its files carry the name of the model, such as `base-tokens.txt`.
- A mirrored photo, as some front cameras store it, is attached the right way round.
- A reminder that came due while the phone was off, or while the app was force-stopped, is shown at the next start.
- An import of thousands of notes that link each other, or of photos without text, no longer takes minutes.
- Crafted or very long text, a crafted picture or a crafted backup no longer freezes the preview, an import or a
  restore. A small crafted backup or import file no longer fills the whole phone.
- A backup stores attachments as they are, without compressing them again. Pictures and sound did not get smaller, and
  a backup with large text files takes more space now.
- Folders many levels deep keep their names on the screen, and folders that lie in each other can be opened and deleted.
- Codes such as `&#169;` that you typed yourself stay in the list and in the search after a restart. The app put the
  sign there instead, and the note counted as changed at the next sync.
- Dictation with the recogniser of the phone keeps the last phrase if you stop right after it.
- A reminder moved to a later time while the old one goes off is still there after a restart of the phone.
- The preview scrolls a wide table sideways instead of squeezing its columns, and shorter rows stay below their headings.
- Tables with the same heading keep their column types in Markdown mode, each its own.
- The widget shows long notes too, and says that it is locked if a space does not allow it. They were left out, and it
  said that there are no notes.
- A PDF export of a long text without spaces, such as Japanese, no longer takes minutes.
- A date before 1900 in a date column of a table no longer crashes the app when you tap it.
- Text on a note's own background is readable in both themes, including tables, links, footnotes and similar notes.
- A template can stop being one, or be deleted, on the templates screen.
- A file too large for a protected note is refused with a message that names the limit of the phone. The app used to
  crash. The same goes for protecting a note that has such a file, and a long recording is saved before the limit.
- In a table, `0.125` is a fraction in every phone language. In German it was read as 125, and `0,125` in English.
- Exporting a note with its files works for files larger than the memory of the phone.
- An export names an attached file as you see it in the note, not by a random name. A file shared to the app keeps its
  name.
- The PDF of a protected note has its pictures. A PDF with too many pictures for the memory of the phone is written with
  as many as fit, and the message reports the rest, also for a PDF in an archive with files. An export over an existing
  file no longer leaves the end of the old one.
- Importing the same archive again no longer brings back folders you removed.
- Locking the app while it prepares the codes for a sync no longer crashes it.
- The result of a restore or an import is no longer shown under the title "Export".
- A speech model that you replaced in another space works in this one too. Dictation used it with the settings of the
  old one and failed. The settings name the speech, proofreading and text recognition model that is really there.
- The help for the proofreading model describes the single download it is, no longer a list of files.
- Back in the version history closes the open version. It closed the whole history.
- Cancelling the installation of a speech model keeps the one you had. Near the end it was replaced all the same.
- A recording that waits for its transcription is still transcribed if you change the protection of the note meanwhile.
- A place next to the equator or the zero meridian goes to the map app in plain digits. It went out as `1.0E-5`.
- Archived notes and templates stay off the widget. A new note is created in the open folder.
- Players, cameras, recognisers and models are released when nobody uses them.
- Libraries updated: Activity 1.13.1, ZXing 3.6.0, sherpa-onnx 2.0.4. The build tools use Bouncy Castle 1.87
  (GHSA-cggx-vw4r-j93f; the app already did).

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
