# Commit and release rules

Run `git config --local core.hooksPath .githooks` to build and activate the commit hook. Existing custom hooks take precedence.
Use Conventional Commits for every non-merge commit and squash title. Never bypass the hook.

- Use `fix(client): preserve pagination links` or `perf: reduce allocations` for patches.
- Use `feat: support sparse fieldsets` for minor releases.
- Mark incompatible changes with `!` before the colon or a `BREAKING CHANGE:` footer.
  Include migration guidance. These changes trigger a major release, including on 0.x.
- Other accepted types are `build`, `chore`, `ci`, `docs`, `refactor`, `revert`, `style` and `test`.
  Use a concise description after a colon and space. Scopes are optional.

Run `./gradlew check` and `./gradlew checkKotlinAbi` before submitting code changes.
Leave version numbers and tags to the automatic Release workflow on main.
