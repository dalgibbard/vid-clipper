# App Inclusion Request: VidClipper

- [x] I am the developer of the app.
- [x] The app complies with the App Inclusion Policy.
- [x] The app is not already listed in the repo or issue tracker.
- [x] The Fastlane folder is available in the app's repo.

## App meta-data

**Link to the source code:** https://github.com/dalgibbard/vid-clipper

**Link to app in another app store:** Not listed yet (GitHub Releases only: https://github.com/dalgibbard/vid-clipper/releases)

**License used:** MIT

**Summary:**
Minimal Android video trimmer with fast or frame-exact cuts, a filmstrip timeline with looping preview, and an Adjust sheet for mute, volume, rotation and crop. No permissions, no ads, no network, no persistent data.

**Description:**
VidClipper is a focused video trimmer that appears in the launcher and in file managers' "Open with" list. Pick a range on the filmstrip timeline (pinch/drag to zoom, long-press a handle to zoom around it, +/- 0.1 s nudges), preview the selection looped, then trim and save beside the original as name_1.ext with overwrite confirmation. Fast mode transmuxes; Exact mode re-encodes for frame-accurate cuts. Adjust offers mute, volume 0-200%, rotation in 90 degree steps and crop presets (1:1, 16:9, 9:16, 4:3) plus freeform crop in an embedded preview, with Apply/Cancel. Stateless: temp files, logs and crash notes are purged on start and exit.

**Build instructions:**
Standard Android Gradle project: `./gradlew assembleRelease` (or `assembleDebug`) with Android SDK platform 36 and JDK 17. Signing is optional: release builds are unsigned unless signing environment variables or a local keystore.properties are provided. No proprietary dependencies or build steps.

**"AI" Tool(s):**
Hermes Agent (AI coding assistant) was used during implementation and test authoring. All changes were reviewed by the developer and manually tested on a physical Android device, including trim, save, crop, rotation, volume and preview playback.

- [x] The human developer(s) reviewed and edited all "AI"-generated outputs
- [x] The human developer(s) ran manual tests and manually verified all changes

**Further Notices:**
Package id: info.fingaz.vidclipper. Fastlane metadata is in fastlane/metadata/android/en-US. Signed APK releases are published at the GitHub Releases link above. Privacy policy: https://dalgibbard.github.io/vid-clipper/privacy.html
