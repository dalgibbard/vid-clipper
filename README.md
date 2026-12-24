# VidClipper

A minimal Android video trimmer. No library, no editor, no upload - just a cut.

- In any file manager, tap a video -> "Open with" -> VidClipper.
- Drag the handles on the filmstrip timeline to pick a range; pinch to zoom,
  drag the strip to scrub (or pan when zoomed), long-press a handle to jump
  into a zoomed window around it. +/- 0.1 s buttons nudge precisely.
- Preview loops the selection. "Trim and save" writes the cut back into the
  same folder as `originalfile_1.ext` (increments to `_2`, `_3`, ... on
  collision) and offers Open / Share.
- "Fast" mode transmuxes (instant, lossless, snaps start to the nearest
  keyframe). "Exact" re-encodes for frame-accurate cuts.
- "Adjust" opens a sheet for audio (mute, volume 0-200%), rotation (90 degree
  steps) and crop (aspect presets or a freeform crop box dragged in the
  sheet preview). Changes preview live as a draft; Apply commits them, Cancel
  restores the previous state. The Crop section carries its own small
  looping preview with a draggable crop box, so presets and freeform cropping
  happen inside the sheet. Any adjustment needs a re-encode, so Fast is
  locked out while one is active.
- Saves keep clean `_n` names: MediaStore videos get a new entry beside the
  original; when the system picker would auto-rename a collision (`name (2)`)
  the app offers to overwrite and renames the new file back to `name` (or the
  next free `_n`). Open/Share hand out a FileProvider copy carrying the real
  filename.
- Keeps no data between sessions: temp clips, logs and crash notes are
  purged on start and exit.

Works with `file://` and `content://` URIs (MediaStore or SAF providers),
Android 7+. No permissions required.

## Install

Download the signed APK from the [Releases](../../releases) page and open it
on the device. Android 7.0 or newer.

## Screenshots

| Trim timeline | Adjust sheet |
| --- | --- |
| ![Trim timeline](docs/screenshots/timeline.jpg) | ![Adjust sheet](docs/screenshots/adjust.jpg) |

## Build

    ./gradlew assembleDebug

Needs Android SDK platform 34. APK lands in `app/build/outputs/apk/debug/`.
Release builds are signed when `keystore.properties` exists in the repo root
(keys `storeFile`, `storePassword`, `keyAlias`, `keyPassword`) or when the
`KEYSTORE_PATH`, `KEYSTORE_PASSWORD`, `KEY_ALIAS` and `KEY_PASSWORD`
environment variables are set:

    ./gradlew assembleRelease

## Releases and CI

- Pushing or merging to `master` runs tests, lint and `assembleRelease`, then
  creates the GitHub Release `v<versionName>` with the signed APK and a SHA-256
  checksum. If that release already exists it is left unchanged, so bump
  `versionName` and `versionCode` in `app/build.gradle.kts` for each release;
  release tags are not moved.
- Pull requests never trigger workflows on their own. To build a PR, a
  repository writer dispatches the `pr-build` workflow with the PR number
  (Actions UI, or `gh workflow run pr-build.yml -f pr=<number>`). It runs the
  tests, lint and builds a debug APK artifact named `vidclipper-pr-<n>`, using
  only read permissions and no signing secrets.
- The signing key lives only in GitHub Actions secrets (`KEYSTORE_BASE64`,
  `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`); it is not in the repo.
- CodeQL runs on pushes to `master`, weekly, and on demand; Dependabot watches
  Gradle dependencies and GitHub Actions weekly, and Dependabot alerts, security
  updates, secret scanning, push protection and private vulnerability reporting
  are enabled in the repository settings. Dependabot PRs do not trigger CI on
  their own under the PR gating above; dispatch `pr-build` for them if needed.

## Tests

    ./gradlew testDebugUnitTest jacocoTestReport

JUnit + Robolectric tests cover the naming/selection helpers (`Clips`), the
timeline maths and view gestures (`TimelineState`, `TimelineView`), crop math
and adjustments (`Edits`, `CropRect`, `CropOverlayView`), the preview
transform (`PreviewTransform`), audio gain
(`GainAudioProcessor`), thumbnails (`Thumbs`) and the activity flow (intents,
nudges, mode toggle, adjust locking Fast, crop edit/apply/cancel, trim, save
beside the original for file:// and content:// URIs, save-picker fallback,
session cleanup, watchdog). HTML report at
`app/build/reports/jacoco/jacocoTestReport/html/index.html`.

The trim itself runs on Media3 Transformer (`TransformerClipExporter`): the
"Fast" path uses Transformer's trim optimisation (transmux, keyframe aligned),
"Exact" re-encodes for frame-accurate cuts. That adapter needs real codecs, so
it is excluded from the unit-coverage measure and exercised on-device. Current
line coverage: 82%.

## Privacy

VidClipper requests no permissions, has no internet access and collects no data. See [the privacy policy](docs/privacy.html).

## License

MIT. See [LICENSE](LICENSE).
