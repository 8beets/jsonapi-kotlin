# Changelog

## 0.1.0 (unreleased)

First public version.

- Authentication is optional. `HeaderAuth` supports API keys and other header schemes alongside `BearerAuth`.
- The language is optional.
- `allowCleartext` permits an HTTP base URL for local development.
- The library publishes JVM and arm64 iOS artifacts as `com.8beets:jsonapi`. The package is `com.eightbeets.jsonapi`.
- Cursor errors are recognized only by their profile link or request parameter.
