# Contributing

Thank you for looking at this code. The most useful contribution is review: a finding that breaks the guarantees in
[docs/DENIABLE_STORAGE_RFC.md](docs/DENIABLE_STORAGE_RFC.md) is worth more than any feature.

- **Security findings** go by email, not into issues — see [SECURITY.md](SECURITY.md).
- **Bugs and questions** — open an issue. A failing JVM test or a small container file that reproduces the problem is
  the best bug report.
- **Pull requests** are welcome for fixes, tests and documentation. This code ships inside an app on people's phones,
  so changes to the file format or the key schedule need a reason in the RFC first; the API follows what the app
  needs and is not a general-purpose library.

Before sending a pull request:

```sh
./gradlew test
```

Every warning is a build error, and dependencies are pinned by SHA-256 in `gradle/verification-metadata.xml`: a new
or updated dependency needs its hashes there (`./gradlew --write-verification-metadata sha256 test`, then check the
diff by hand).

Code comments and the design document are in Russian; English in issues and pull requests is fine.

By contributing you agree that your contribution is licensed under the Apache License 2.0, as stated in section 5 of
the [LICENSE](LICENSE).
