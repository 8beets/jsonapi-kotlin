# Contributing

Open an issue before a large change, so we can agree on the approach. By contributing, you agree to license your work
under the [Apache License 2.0](LICENSE).

## Building

You need JDK 17 or newer. The library targets Java 11. The Android SDK is not required.

```sh
./gradlew check checkKotlinAbi                # JVM tests and public API check
./gradlew dokkaGeneratePublicationHtml         # API reference
./gradlew publishToMavenLocal                 # local snapshot
```

iOS tests need macOS with Xcode: `./gradlew iosSimulatorArm64Test`.

The generated document tests use seeds 0 through 127. Reproduce a failure with the seed in its assertion message.
Tests use Ktor's `MockEngine` and need no server or credentials.

## Changing the public API

- Document every public declaration. The API reference build fails on undocumented ones.
- The files in `api` record the public API for the JVM and iOS. After an intentional change, run
  `./gradlew updateKotlinAbi`, review the diff and commit it.
- Add an entry to the [changelog](CHANGELOG.md) and cover behavior changes with tests.

## Releasing

Releases are cut from tags. Update the changelog, then push a tag such as `v0.1.0`. The
[release workflow](.github/workflows/release.yml) verifies the build and, once publishing is switched on, uploads signed
artifacts to the Maven Central Portal, where a maintainer presses Publish. Publishing stays off until the repository
variable `PUBLISH_TO_CENTRAL` is `true` and these secrets exist in the `maven-central` environment:
`MAVEN_CENTRAL_USERNAME`, `MAVEN_CENTRAL_PASSWORD` (a Central Portal user token), `SIGNING_KEY` (an ASCII-armored GPG
private key) and `SIGNING_KEY_PASSWORD`.
