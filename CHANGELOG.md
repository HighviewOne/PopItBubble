# Changelog

## 1.4.3

### Changed
- Taps just outside a bubble's edge count: the touch area is 15% larger than the bubble.
- Pop sounds vary less in pitch, and the thump is higher so phone speakers can play it.
- Fast swipes buzz at most once every 40 ms, so the pulses stay distinct.
- Releases also include the APK as `PopItBubble.apk`, a fixed name to link to.

## 1.4.2

### Fixed
- The Reset button no longer covers the bottom-right bubble. On big grids, tapping that bubble reset the game.
- TalkBack reads the name of each Settings switch, and tapping anywhere on the row toggles it.
- TalkBack announces "All Popped!" when the board is cleared.
- Popped bubbles and the Challenge clock survive the screen being recreated twice in quick succession.
- Pops are no longer silent when one of the sounds is still loading or failed to load.
- A failed sound file write (such as full storage) no longer crashes the app.

### Changed
- One Reset button, next to the pop counter. The toolbar icon is gone.
- The bubble with keyboard focus has a white ring.
- Releases stop if the signing key is missing, instead of publishing a debug-signed APK.
- Toolchain: AGP 9.5.3, Kotlin 2.5.0, Gradle 9.9.4, core-ktx 1.20.0.

## 1.4.1

### Fixed
- Fast swipes pop every bubble the finger crosses, not just the ones under each touch sample.
- Changing font size or language, or resizing into split screen, no longer clears the board; an unfinished Challenge run carries on with its time.
- The Challenge Mode clock pauses while the app is in the background.
- A Challenge best time is saved the moment the last bubble pops, so leaving during the celebration can't lose it.

### Changed
- Haptics use the phone's built-in click effect where it has one, for a crisper pop.
- The Grid Size and Color Theme menus show a checkmark on the current choice.
- Toolchain: AGP 9.5.1, Gradle 9.9.0.

## 1.4.0

### Added
- Challenge Mode keeps a best time for each grid size. An existing best time moves to the grid size you last played.
- TalkBack support: each bubble is announced by row, column and state, and can be popped with a double-tap.
- Adaptive launcher icon for Android 8+, with a monochrome layer for themed icons on Android 13+.
- The Challenge Mode menu item shows a checkmark while it's on.

### Changed
- All on-screen text moved into `strings.xml`, so the app can be translated.
- Settings are read and written directly through SharedPreferences (simpler and no in-memory copy to drift).

## 1.3.1

Maintenance release: no gameplay changes.

### Changed
- Toolchain: AGP 9.4.1 with built-in Kotlin (the `kotlin-android` plugin is no longer applied), Gradle 9.8.0, compileSdk 37.
- core-ktx 1.19.1 (needed compileSdk 37 and AGP 9.1+); kotlinx-coroutines 1.11.0.
- Release APK is ~1.2 MB (was ~1.7 MB in 1.3.0).

## 1.3.0

> **Upgrading from an earlier release APK:** releases are now signed with a
> release key instead of the debug key. Uninstall the old version once before
> installing 1.3.0; later updates install normally.

### Fixed
- Pop counter showed "0 / 0" until the first pop.
- Challenge Mode times included the 400 ms celebration delay.
- Changing theme mid-game left the counter stale; theme changes now keep popped bubbles.
- Changing grid size mid-challenge kept the previous run's clock going.
- Resetting during the celebration could wipe out the next game.
- A best time could be saved from a broken run after the activity was recreated.
- On Android 15 the toolbar drew under the status bar and the FAB under the navigation bar.
- The overflow menu icon could be invisible when the system was in light mode.
- A second finger tapping without moving didn't pop a bubble.
- An inflated bubble drawn right after a popped one could appear faded.
- Possible crash on devices without a vibrator.
- Sound loading could race with shutdown, and an interrupted write could leave a broken cached sound.

### Changed
- Bubbles are rendered from cached sprites with hardware acceleration instead of a software layer.
- Release builds use R8 with resource shrinking (~5.9 MB → ~1.5 MB).
- Toolchain: AGP 8.13, Kotlin 2.4, Gradle 8.14, Java 17, compileSdk 36.
- Libraries: core-ktx 1.18, AppCompat 1.8, Material 1.14, ConstraintLayout 2.2, plus newer AndroidX Test.
- Releases are signed with a release key when signing secrets are configured, and the tag must match `versionName`.

### Added
- Espresso tests run in CI on an emulator; Gradle wrapper validation.
- `gradlew.bat` for Windows builds.

## 1.2.0

### Fixed
- Thread-safety issue in `SoundManager` between the sound-loading callback and playback.

### Added
- Release workflow: pushing a `v*` tag builds the APK and creates a GitHub Release.
- Dependabot for Gradle and GitHub Actions updates.
- README banner, issue and pull request templates.

## 1.1.0

### Added
- ⚡ Neon theme — electric magenta, cyan, matrix green, orange, yellow, blue.
- 🍬 Candy theme — bubblegum pink, tangerine, lemon, lime, sky blue, grape.
- ⏱️ Challenge Mode — timed runs with a personal best stored in SharedPreferences.
- ⚙️ Settings screen — sound and haptic toggles that persist across launches.
- 🧪 Unit tests (`GridMathTest`) and Espresso tests (`BubblePopTest`).
- 🏗️ CI — GitHub Actions builds the APK and runs lint on every push.

### Fixed
- Preferences not persisting between launches.
