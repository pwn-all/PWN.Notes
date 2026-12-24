# Contributing

Thank you for looking at this project. The most valuable contribution is review: a finding that breaks a privacy or
security guarantee matters more than any feature — please report those privately, see [SECURITY.md](SECURITY.md).

- **Bugs and ideas** — open an issue. Steps to reproduce, the Android version and the phone model help a lot.
- **Pull requests** are welcome for fixes, tests, translations and documentation. For larger changes, open an issue
  first so we can agree on the approach.

## Ground rules

- **No network.** The app must keep working without the `INTERNET` permission; `./gradlew :app:checkNoNetwork`
  enforces it. No analytics, ads or telemetry.
- **Warnings are errors.** Every Kotlin and lint warning fails the build — fix the cause instead of suppressing it,
  and prefer current APIs over deprecated ones. One exception: an unused return value is only printed, so read the
  compiler output and check that the ignored result does not matter.
- **Pinned dependencies.** Every artifact is pinned by SHA-256 in `gradle/verification-metadata.xml`; a new or
  updated dependency needs its hashes there, and the diff deserves a careful look. The vault has its own file:

  ```sh
  ./gradlew --write-verification-metadata sha256 assembleDebug :app:qualityGate
  (cd vault && ./gradlew --write-verification-metadata sha256 test)
  ```

- **Tests.** New logic comes with a unit test. Before sending a pull request:

```sh
./gradlew :app:qualityGate
cd vault && ./gradlew test
```

Code comments and design notes are in Russian; English in issues and pull requests is perfectly fine.

By contributing you agree that your contribution is licensed under the Apache License 2.0, as stated in section 5 of
the [LICENSE](LICENSE).
