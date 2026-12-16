# WTube

Public repo. Personal YouTube client for Android: Kotlin, Jetpack Compose, Media3/ExoPlayer, NewPipeExtractor.

## Layout
- `app/src/main/kotlin/dev/wahha/wtube/`: `data/` (YouTube, InnerTube, account, settings, caches), `player/` (PlaybackService), `download/`, `ui/<screen>/`.
- Versions only in `gradle/libs.versions.toml`; AGP 9 with built-in Kotlin (no `kotlin-android` plugin).

## Commands (JDK 21)
- Build: `./gradlew assembleDebug`; tests: `./gradlew testDebugUnitTest -Poffline` (without `-Poffline` the network smoke tests run).
- Lint: `./gradlew lintDebug`. Dependency bump: regenerate `gradle/verification-metadata.xml`.

## Rules
- Colors/typography only from `MaterialTheme`; dark theme only.
- New UI string: add to both `res/values/strings.xml` (ru) and `res/values-en/strings.xml`.
- Icons: one `WIcons.X` per file in `ui/icon/`.
- Background work belongs to `PlaybackService`. Before reusing a mechanic from a reference app, trace it fully.
- Releases (version bump, tag with changelog) only on request. No phone or emulator on this server.

## Git
- Base branch: `main`. Work on `agent/<slug>`, auto-push every verified step, merge into the base only on request (global rules).
- Tags and releases only on request (CI signs on tags).
