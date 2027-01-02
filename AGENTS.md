# Agent instructions

## Every change: branch + PR

Every change goes through a pull request. Do not push to `master` directly: it is
protected by a ruleset that only accepts squash merges of pull requests.

1. Branch from `master`, e.g. `fix/1-updated-time` or `ci/skip-version-tests`.
2. If the change resolves a GitHub issue, reference it in the PR body (not just
   the commit message) with a closing keyword so GitHub links the PR in the issue
   timeline:

   ```
   Fixes #1
   ```

   `Fixes`, `Closes` and `Resolves` all work. One keyword per issue; the merge
   commit then shows "closed this as completed in #<pr>".
3. Run `./gradlew :app:lintDebug :app:testDebugUnitTest spotlessCheck` locally
   (auto-format Kotlin and Gradle scripts with `./gradlew spotlessApply`) and
   let the `checks` job pass (enforced by the `master` ruleset): the non-Gradle
   pre-commit hooks (`trailing-whitespace`, `end-of-file-fixer`, `check-yaml`,
   `shellcheck`, `actionlint`) on every PR (including docs-only PRs), plus full
   `lintDebug` (warnings included), unit tests, and Spotless style checks when
   code or build files change. Docs-only PRs still run the non-Gradle pre-commit
   hooks, skip Gradle setup, and report success; a PR builds no APK, and the
   `master` push that follows builds and signs the release. On `master` pushes
   (excluding `v*` tags), `checks` also runs a path-filtered cache refresh: it
   refreshes the `master`-scoped `pre-commit` cache when
   `.pre-commit-config.yaml` or `.github/workflows/android.yml` changes, and
   refreshes the `checks`-scoped Gradle cache (with `--refresh-dependencies`)
   when build/Gradle configuration (`gradle/**`, `build.gradle*`,
   `settings.gradle*`, `gradle.properties`, or non-version changes in
   `app/build.gradle*`) or `.github/workflows/android.yml` changes, while
   skipping Python and Gradle setup on ordinary code or version-only pushes
   (daily `schedule` and manual `workflow_dispatch` runs continue to refresh
   both caches unconditionally). When upgrading
   Gradle in `gradle/wrapper/gradle-wrapper.properties`, also update
   `distributionSha256Sum` from the official `.sha256` endpoint (or run
   `./gradlew wrapper --gradle-version <version> --gradle-distribution-sha256-sum <sha256>`).
4. Merge with **Squash and merge** and delete the branch. The PR body keeps the
   keyword even when the squash commit message is rewritten.
5. If the change needs a released build before it can be verified, still merge the
   PR first, then follow `docs/release-process.md`.

## Pre-commit hooks

The `checks` job runs the non-Gradle pre-commit hooks (`trailing-whitespace`,
`end-of-file-fixer`, `check-yaml`, `shellcheck`, `actionlint`) on every PR
(including docs-only PRs), while `spotless-check` runs via Gradle when code or
build files change. Install the pre-commit hooks once per clone to check
trailing whitespace, end-of-file newlines, YAML syntax, shell scripts
(`tools/sync_module_repo.sh`), GitHub Actions workflows
(`.github/workflows/*.yml`, including workflow syntax, expressions, and embedded
shell scripts via `actionlint`), and Kotlin formatting before committing, or run
`SKIP=spotless-check pre-commit run --all-files` to reproduce the CI non-Gradle
check locally:

```bash
pre-commit install
pre-commit run --all-files
SKIP=spotless-check pre-commit run --all-files
```

## Releases

Follow `docs/release-process.md`: the version bump, `release-notes/<version>.md`
and `CHANGELOG.md` section go in a `release/<version>` pull request; merge it, wait
for the `build` artifact on the merge commit, then tag `v<version>` and push the
tag.

## Code and test discipline

- **Keep code compact and avoid defensive boilerplate.** Only add synchronization,
  generation flags, or guards for real concurrency/lifecycle bugs. Do not split
  classes into dual constructors or add extra indirection layers solely for unit
  testing, and avoid wrapping small screens or local logic in full
  `ViewModel`/`UiState`/`sealed interface` scaffolding when direct state suffices.
- **Merge tests into existing suites and keep them concise.** Add regression cases
  to the relevant module's existing `*Test.kt` and reuse `UiTestFixtures.kt` and
  in-file fixtures rather than creating per-PR grab-bag `*FixesTest.kt` files.
  Keep each test focused on one invariant without duplicating large HTTP server
  or reflection-proxy harnesses.
