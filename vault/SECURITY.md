# Security policy

## Reporting a vulnerability

Email **security@pwn-all.com**. English or Russian.

Please do not open a public issue and do not publish details until a fix has shipped. This code
runs inside the Notes app on people's phones: there is no server to patch, so a fix reaches users
only through an app update, and until then a published finding works against everyone.

## What to include

- the commit you looked at;
- what goes wrong and what an attacker gains: which data or which fact (for example, the existence
  of a space) becomes known, and what the attacker needs — a copy of the container, a password of
  some space, several copies taken at different times;
- steps to reproduce, ideally a JVM test or a container file that shows it;
- the file and line, if you found it in the code.

Do not send real notes or passwords: an example that reproduces the problem is enough.

## What happens next

- We reply as soon as we can and say whether the finding is confirmed and how we rate it.
- A confirmed issue is fixed in the next app release; when to publish details is agreed with
  you, usually after the update has rolled out.
- If you wish, we credit you in the app's changelog.

There is no bug bounty.

## Supported versions

Only the latest commit of this code and the latest release of the app. Old versions are not
patched.

## In scope

Anything that breaks the guarantees in [docs/DENIABLE_STORAGE_RFC.md](docs/DENIABLE_STORAGE_RFC.md)
(section 2 and section 12.1) under its single-snapshot model, for example:

- telling, from one copy of the container, whether it holds a space you have no password for;
- recovering data or keys of a space without its password, or faster than Argon2id with the
  parameters in the header allows;
- a write to a less secret space destroying a more secret one in a partitioned container;
- a crafted container that makes parsing crash, hang or exhaust memory instead of failing closed.

## Not a vulnerability

These are outside the stated guarantee (RFC section 2.4 and section 12):

- multi-snapshot analysis: two copies of the container taken at different times show which
  blocks changed; a physical flash image (F2FS, FTL) is the same thing;
- access by someone who controls the process while a space is open: root, a debugger, a memory
  dump;
- behavioural traces: the file size, how often the app is used, an empty-looking ordinary space;
- loss of data in one secret space caused by writes to another secret space of a different level:
  inside the shared reserve this risk is probabilistic by design (RFC 7.3) and is reduced by
  replicas and scrubbing.

Android Keystore and biometric unlock live in the app, not here. Report issues with them to the
same address.
