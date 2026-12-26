# Epost for Android

## Project layout

- `src/` contains the Rust 2024 mail engine and the JNI entry point. Keep the
  request and response formats in sync with `Mail.kt`.
- `app/` contains the Kotlin and Jetpack Compose interface, Android Keystore
  storage, and browser-based Microsoft sign-in.
- Gradle runs `build-android.sh` to build both native libraries. Keep the SDK,
  NDK, and Rust targets consistent across Gradle, devenv, and CI.
- `prototype/` contains separate TypeScript protocol checks for Linux.

## Validation

Use `devenv shell -- <command>` for non-interactive work. Run these checks
inside the project shell.

```sh
cargo fmt --all -- --check
cargo clippy --locked --all-targets --all-features -- -D warnings
cargo test --locked --all-features
RUSTDOCFLAGS="-D warnings" cargo doc --locked --no-deps --all-features
ktfmt --kotlinlang-style --dry-run --set-exit-if-changed app/src app/build.gradle.kts build.gradle.kts settings.gradle.kts
./gradlew :app:assembleDebug :app:assemblePersonal :app:lintDebug :app:testDebugUnitTest
panache format --check .
panache lint .
actionlint .github/workflows/ci.yml
```

With a dedicated test emulator connected, run
`./gradlew :app:connectedDebugAndroidTest`. Instrumentation uses a simulated
mailbox. The debug application ID and OAuth redirect scheme end in `.debug`. The
personal build uses `co.jolars.epost`.

For prototype changes, run `npm --prefix prototype ci` and
`npm --prefix prototype run check`. Keep automated tests offline. Do not send
live mail or change mailbox state without explicit permission. Keep credentials,
real messages, and signing keys out of logs and source control.

## Repository conventions

- Keep Rust 1.100 compatibility. Track the Cargo, devenv, and npm lockfiles and
  the Gradle wrapper.
- Add a regression test when fixing observable behavior.
- Use Conventional Commits. Versionary uses direct mode after CI on `main`. It
  updates `Cargo.toml`, `Cargo.lock`, and `CHANGELOG.md` and creates the release
  tag. Let Versionary manage those changes. The APK version code uses three
  decimal places per component of the stable version.
- On cirrus7, work in `~/projects/epost-android` as `dev`. Run the checks above
  headlessly. Keep signing keys on the signing runner.
- When asked to push, check for remote changes first. Watch the CI run for the
  pushed commit. For a release, verify the signed APK is attached before
  reporting success. Fast-forward a clean checkout after Versionary pushes its
  release commit. Never force-push over a release or local changes.
