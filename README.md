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
