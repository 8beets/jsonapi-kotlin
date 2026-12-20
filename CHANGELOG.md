# Changelog

## 0.1.0 (unreleased)

First public version.

- Authentication is optional. `HeaderAuth` supports API keys and other header schemes alongside `BearerAuth`.
- The language is optional.
- `allowCleartext` permits an HTTP base URL for local development.
- The library publishes JVM and arm64 iOS artifacts as `com.8beets:jsonapi`. The package is `com.eightbeets.jsonapi`.
- Cursor errors are recognized only by their profile link or request parameter.
- `JsonApiClient(baseUrl) { … }` takes its settings in a `JsonApiConfig` block instead of constructor parameters.
- Timeouts (`timeouts { … }`), the GET retry count (`retries`), `userAgent` and a `RequestLogger` that sees every
  attempt without headers or bodies.
- A response that breaks the specification throws `JsonApiProtocolException`, a subclass of `IllegalArgumentException`.
- Public value types are plain classes with `equals`, `hashCode` and `toString`, so they can gain properties without
  breaking binary compatibility. They no longer have `copy` or `componentN`.
- `Document` is immutable.
- Targets: JVM, iOS, macOS, Linux (x64 and arm64), Windows, JavaScript and WebAssembly. The JVM bytecode targets Java 11.
- Extension member names in linkage are now recognized on every platform, not only the JVM.
