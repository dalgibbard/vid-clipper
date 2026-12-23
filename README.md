# VidClipper

A minimal Android video trimmer. No library, no editor, no upload - just a cut.

- In any file manager, tap a video -> "Open with" -> VidClipper.
- Drag the start/end sliders to pick a range.
- "Trim and save" writes the cut back into the same folder as
  `originalfile_1.ext` (increments to `_2`, `_3`, ... on collision).
- Default mode re-encodes (frame-accurate). "Fast cut" does a stream copy:
  instant and lossless, but the cut lands on the nearest keyframe.

Works with `file://` and `content://` URIs (MediaStore or SAF providers),
Android 7+. No permissions required.

## Build

    ./gradlew assembleDebug

Needs Android SDK platform 34. APK lands in `app/build/outputs/apk/debug/`.
CI builds the same APK on every push (Actions artifact `vidclipper-debug`).

## Tests

    ./gradlew testDebugUnitTest jacocoTestReport

JUnit + Robolectric tests cover the naming/range helpers (`Clips`), the trim
engine logic (`TrimEngine` via fake extractor/codec/muxer doubles) and the
activity flow (intents, sliders, trim, save-beside-original for file:// and
content:// URIs, save-picker fallback, watchdog). HTML report at
`app/build/reports/jacoco/jacocoTestReport/html/index.html`.

The trim itself runs on Media3 Transformer (`TransformerClipExporter`): the
"Fast cut" path uses Transformer's trim optimisation (transmux, keyframe
aligned), and unticked re-encodes for frame-accurate cuts. That adapter needs
real codecs, so it is excluded from the unit-coverage measure and exercised
on-device. Current line coverage: 80%.
