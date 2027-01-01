# Video Editor Light

A small, fast video editor for Android 10 and newer. **[Download the app](https://github.com/MohamedYassineBenomar/android-video-editor-light/releases/latest/download/Video-Editor-Light.apk)**

- **Cut**: slide to a spot, tap *Cut here*, slide on, tap *Cut here* again, tap *Remove*. Or pull the grips at the ends.
- **Speed**: 0.1×, 0.25×, 0.5×, 1×, 1.5×, 2×, 3×, for the whole video or for one part. Voices keep their pitch.
- **Crop**: tap *Crop*, pull the frame or tap a shape (9:16, 4:5, 1:1, 16:9), tap *Done*.
- **Full screen**: the button on the picture. Wide videos lie down by themselves; *Back* returns to editing.
- **Instagram Story**: one tap saves the video and opens it in the story editor.
- **Save**: into the gallery (Movies/Video Editor Light), without a watermark. The original is never changed.
- No account, no ads, no internet permission.

## Why saving is fast

1. If nothing is cropped and every part begins at a complete picture (a *keyframe*, about one per second in phone videos), nothing is encoded: the stored pictures are copied with new times. That takes about as long as copying the file and loses no quality. The strip pulls the finger towards these places, and the Save button shows ⚡.
2. Otherwise the phone's video chip decodes and encodes at full speed, straight from one to the other over the graphics chip. The sound is made at the same time on another thread.

## Map

| File | What |
|---|---|
| `Edit.kt` | the parts: cut, remove, speed, borders; the cropped piece |
| `Film.kt` | what is known about a video; can it be copied? |
| `Export.kt`, `Gl.kt` | pictures: copy or encode; the new file |
| `Sound.kt` | sound: copy, or faster and slower at the same pitch |
| `Save.kt` | gallery, background service, Instagram and sharing |
| `Timeline.kt`, `MainActivity.kt` | the screen |

## Tests

GitHub Actions builds the app and uses it on emulators with Android 10, 14 and 16. In the test films every picture shows its own number and the pitch of the sound tells the time, so `tools/cases.py` can measure whether each picture and sound of a saved video is where it belongs. `tools/e2e.py` taps through the app; `fakegram` stands in for Instagram there.

Release: raise `appVersionName` in `gradle.properties`, push, wait for a green Build, `tools/publish.sh <run id>`.
