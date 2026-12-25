# vault

The storage core of the Notes Android app, published so that anyone can check its security
claims. It keeps all data in one encrypted container file with up to eight password-protected
**spaces** and plausible deniability: a password opens one space, and nothing in the file shows
whether other spaces exist.

This is pure Kotlin on the JVM: no Android code, no Android SDK. Its only dependencies are the
Kotlin standard library and BouncyCastle (`bcprov`, for Argon2id). The package is
`com.pwnall.note.vault`. Code comments and the design document are in Russian.

It is not a general-purpose library. The API is shaped by one app and may change in any commit.

**Status.** In production inside the Notes app. It has unit tests (`./gradlew test`) but **no independent audit
yet** — that is why it is public. Reviews and findings are welcome: see [SECURITY.md](SECURITY.md).

## Repository layout

| Path | What |
| --- | --- |
| `src/main/kotlin/com/pwnall/note/vault/` | the core: `Container` (file and blocks), `Slots` (key slots), `Space` (transactions), `SpaceIndex` (index and root), `Blocks` (record ↔ block codec), `VaultCrypto` (AES-GCM, HKDF, Argon2id, random filler) |
| `src/test/kotlin/com/pwnall/note/vault/` | JVM tests: primitives, format, spaces (a write in the ordinary space never touches a secret one), crashes and corruption |
| `docs/DENIABLE_STORAGE_RFC.md` | design and threat model (Russian) |
| `gradle/verification-metadata.xml` | SHA-256 of every dependency and plugin |

## Threat model in short

The full design and threat model are in [docs/DENIABLE_STORAGE_RFC.md](docs/DENIABLE_STORAGE_RFC.md)
(section 2 for the threat model, section 12 for residual risks). Its sections 1, 8, 9 and 10 are about the app
itself (the old database, Android integration, migration, the work plan) and are not part of it; only
their headings are kept here so that section numbers match the references in the code.

- **Format.** A 512 KiB header and 4 KiB blocks. In clear text there are only the magic, the
  version, a flags byte, the salt and the Argon2id parameters. Everything else is either AES-256-GCM
  ciphertext or random bytes: 8 key slots × 2 generations, a quick-unlock area, 8 root areas × 2
  generations, then the blocks. Each block is a separate GCM ciphertext with a fresh random nonce
  and its block number in the AAD; free and freed blocks are overwritten with random bytes. The
  file never shrinks.
- **Keys.** Password → Argon2id (64 MiB, 3 passes, 1 lane by default; `Container.open` refuses
  weaker parameters) → HKDF-SHA256 → per-slot key. A slot holds the space's random data key and
  map key, its level and the map keys of all less secret spaces. Unlocking always tries all 16
  slot copies, so it does not reveal which one opened.
- **Spaces.** Ordered by secrecy: a more secret space knows the block maps of the less secret
  ones, never the other way round. In a partitioned container every fourth block is reserved for
  secret spaces, so work in the ordinary space (level 0), even under coercion, cannot overwrite a
  secret one. Secret spaces of different levels share the reserve; between them the risk is
  probabilistic and is reduced by replicas (`r ≥ 2`), repair on read and scrubbing.
- **Guarantee.** Single-snapshot indistinguishability: whoever holds one copy of the file and the
  password of space A gets neither the data nor cryptographic evidence of space B.
- **Out of scope.** Several copies taken at different times (they show which blocks changed), a
  physical flash image, root or a debugger while a space is open, behavioural traces such as the
  file size or an unused ordinary space.

## Build and test

Requires JDK 17 or newer (CI and the app use JDK 21). Nothing else: no Android SDK.

```sh
./gradlew test
```

The Gradle wrapper pins its distribution by SHA-256 (`distributionSha256Sum` in
`gradle/wrapper/gradle-wrapper.properties`), and `gradle/verification-metadata.xml` pins every dependency and plugin
by SHA-256, so a tampered artifact fails the build. CI runs the same command on every push and pull request.

## Public API

Everything else is `internal`, including the on-disk index and root (`SpaceIndex`, `Root`, `Ref`,
`Op`), the record block codec (`RecordBlocks`), the reserve rule (`Reserve`) and the crypto
primitives (`VaultCrypto.seal`, `open`, `hkdf`, `argon2id`).

| Declaration | What it is |
| --- | --- |
| `Container` | The file: `create`, `open`, `grow`, `force`, `close`; raw slot, quick-unlock area, root and block I/O; constants such as `BLOCK`, `SLOTS`, `ROOT_AREAS`. |
| `KdfParams` | Argon2id parameters stored in the header; `KdfParams.DEFAULT`. |
| `Slots` | Password to key (`deriveKey`), `unlock`, `write`, `replace` (the first write for a new space in an existing container: it also clears the other generation of the slot), `erase`, `changePassword`, `pickFree`; `normalizeSecret` and `foldDigits`, so the app's PIN field and strength meter see the secret the way the key does. |
| `SlotPayload`, `LowerRef` | What a slot holds: the space's keys, level, root area, replicas and the maps of lower spaces; `levelAbove` picks the level of a new space. |
| `Space` | Transactions over one space: `create`, `exists`, `open`, `put`, `get`, `del`, `commit` (`Space.Change`), `openRead` (`Space.RecordStream`), `remains` (what is left of a damaged record), `entries`, `entry` (`Entry`), `usage`, `sequence` and `writes` (counters of the current root), `scrub`, `openingScrub` (what the check at opening found), `knownLost` (whether a loss of a record has been noticed), `compact`, `grow`, `destroy`, `close`, `diskRoom`. |
| `VaultCrypto` | Only `KEY`, `NONCE`, `TAG`, `random`, `randomInt` and `Filler` (a fast random filler) are public. |
| `ByteArray.wipe()` | Zero a key or plaintext buffer. |

## How the app uses it

The app repository contains this directory as `vault/` and builds it as a Gradle composite build:
`includeBuild("vault")` in its `settings.gradle.kts` and an ordinary `com.pwnall:vault` dependency,
which Gradle replaces with this build. The package name is the same on both sides.

The Android-only parts stay in the app: biometric quick unlock and the device-bound secret of the
mode without a password (`QuickAccess`, `PlainSecret`, both on Android Keystore), the in-memory Room database,
attachments and the UI. They call only the public API above.

## Reporting a vulnerability

See [SECURITY.md](SECURITY.md). Do not open a public issue.

## Contributing

See [CONTRIBUTING.md](CONTRIBUTING.md).

## License

Copyright 2026 PWN-ALL Auditing, Reviewing & Testing Cyber Risks CO. L.L.C.
Licensed under the [Apache License 2.0](LICENSE); see also [NOTICE](NOTICE).
