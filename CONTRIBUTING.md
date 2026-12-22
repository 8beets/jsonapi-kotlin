# Contributing

Open an issue before a large change, so we can agree on the approach. By contributing, you agree to license your work
under the [Apache License 2.0](LICENSE).

## Building

You need JDK 17 or newer. The library targets Java 11. The Android SDK is not required.

```sh
./gradlew spotlessApply                       # format with ktlint
./gradlew check                               # tests on this host, ktlint, coverage and public API checks
./gradlew dokkaGeneratePublicationHtml         # API reference
./gradlew publishToMavenLocal                 # local snapshot
```

`check` runs the JVM, JavaScript, WebAssembly and host native tests. Apple tests need macOS with Xcode
(`./gradlew iosSimulatorArm64Test macosArm64Test`) and Windows tests need Windows (`./gradlew mingwX64Test`). CI runs
all of them on pull requests. Releases do not repeat the Apple tests, so that they never wait for a macOS runner.
Coverage comes from the JVM tests and must stay at 99% of lines and 88% of branches (set in
`gradle.properties`).

The generated document tests use seeds 0 through 127. Reproduce a failure with the seed in its assertion message.
Tests use Ktor's `MockEngine` and need no server or credentials.

## Code Quality report

CI attaches a **Code Quality** artifact to every pull request from this repository. It compares
JVM coverage with the base commit and fails if line coverage drops or less than 80% of added executable lines are
covered. As advice only, it also shows the [Kimün](https://github.com/lnds/kimun) health score, functions above
cyclomatic complexity 15 and [Detekt](https://detekt.dev) findings. Detekt uses its default rules with the
changes in `config/detekt.yml`; keep it at zero findings. CI sends raw reports and thresholds to
[quality-report-action](https://github.com/8beets/quality-report-action) for evaluation.

## Modules

The root project is the client, published as `com.8beets:jsonapi`. `jsonapi-paging` is an optional add-on with its own
dependencies. Both share one version, and every release publishes both.

## Changing the public API

- Document every public declaration. The API reference build fails on undocumented ones.
- Explicit API mode is on, so every public declaration needs `public` and a return type. Compiler warnings fail the
  build.
- Avoid `data class` in the public API, because adding a property breaks binary compatibility. Use a plain class with
  `@Poko` for `equals`, `hashCode` and `toString`.
- The files in `api` and `jsonapi-paging/api` record the public API for every target. After an intentional change, run
  `./gradlew updateKotlinAbi`, review the diff and commit it. If your machine cannot build every native target, the
  failed CI job prints the updated dump.
- Add an entry to the [changelog](CHANGELOG.md) and cover behavior changes with tests.

## Releasing

Use Conventional Commits for commits and squash titles. After checks pass on main,
[release-action](https://github.com/8beets/release-action) runs semantic-release, which creates a patch for `fix:` or `perf:`, a minor for `feat:`, and a major
for a breaking change such as `feat!:`. Documentation and CI changes alone skip release.

To enable the local commit check in a checkout without custom hooks, run
`git config --local core.hooksPath .githooks`.

GitHub Releases contains the generated notes. The workflow tags the verified commit
without writing to main. Gradle receives the tag version through `-PreleaseVersion`.
Once enabled, the publishing job uploads signed
artifacts to the Maven Central Portal, where a maintainer presses Publish. Publishing stays off until the repository
variable `PUBLISH_TO_CENTRAL` is `true` and these secrets exist in the `maven-central` environment:
`MAVEN_CENTRAL_USERNAME`, `MAVEN_CENTRAL_PASSWORD` (a Central Portal user token), `SIGNING_KEY` (an ASCII-armored GPG
private key) and `SIGNING_KEY_PASSWORD`.

For a failed upload, check the registry for the version first. If absent, use
**Re-run failed jobs** on the original release run to retry the same tag.
This cannot recover a skipped publication.
