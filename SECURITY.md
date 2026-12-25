# Security policy

## Reporting a vulnerability

Email **security@pwn-all.com**. English or Russian.

Please do not open a public issue and do not publish details until a fix has shipped. The app has no server:
a fix reaches people only through an update on each phone, and until then a published finding works against
everyone.

## What to include

- the app version and where it came from (Google Play or an APK);
- the phone model and Android version;
- what goes wrong and what an attacker gains: which data, and what they need — the phone in hand, an installed
  app, a file sent to the user;
- steps to reproduce, ideally a file that shows it: a backup, an import archive, a model, an image;
- the file and line, if you found it in the code.

Do not send real notes or passwords: an example that reproduces the problem is enough.

## What happens next

- We reply as soon as we can and say whether the finding is confirmed and how we rate it.
- A confirmed issue is fixed in the next release; when to publish details is agreed with you, usually after the
  update has rolled out.
- If you wish, we credit you in the release notes.

There is no bug bounty.

## Supported versions

Only the latest release. Fixes ship as an update from Google Play or a new APK.

## Not a vulnerability

- "Hide in recents" (`FLAG_SECURE`) is off by default for the ordinary space — by design. Protected notes and
  every password field are always protected from screenshots.
- Access by someone who controls the system while a space is open: root, a debugger, an unlocked bootloader.
  Bypassing a vault or protected-note password with the app closed, however, **is** a vulnerability — also on a
  phone without a screen lock.
- Multi-snapshot analysis: two copies of the vault file taken at different times show which blocks changed. The
  storage guarantee is single-snapshot ([vault/docs](vault/docs/DENIABLE_STORAGE_RFC.md), section 2.4); a physical
  flash image is the same thing. Behavioural traces — an empty-looking ordinary space, the file size, how often
  the app is used — are not vulnerabilities either.
- The reminder queue outside the vault: with root on an unlocked phone, someone can read the times and places of
  reminders in spaces that allow reminders while the app is closed, and the titles of notes in spaces that also
  allow detailed reminders. The settings say so.
- The home-screen widget of a space that allows it: if the system ends the app while the space is open, the launcher
  keeps showing up to 20 titles and the beginnings of these notes until the app is opened again. The settings of the
  space turn the widget off. Protected notes are never in it.
- What a model recognises or suggests is up to its author; you accept spelling fixes yourself. A crash, hang or
  memory corruption while parsing model files, however, **is** a vulnerability.

## Scope

The app in this repository and the storage core in [`vault/`](vault) — anything that breaks the guarantees in the
[storage design](vault/docs/DENIABLE_STORAGE_RFC.md): reading a space without its password, telling from one copy
of the vault whether a space you have no password for exists, a crafted file (backup, import, sync, model) that
makes the app crash, hang or exhaust memory instead of failing safely, or data leaving the phone.
