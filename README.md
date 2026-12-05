# Aura Media Player

The app plays local movies and music. Movie playback shares an activity-owned ViewModel across window and immersive modes. Music has a separate queue and pauses when you return to video or leave the app.

Open **Music** from the player header or the cinema’s **More** menu. In **Playlists**, choose **Add tracks** to import local audio. On Aura, tap a track or choose **Listen** to enter the surrounding scene. Look around and pinch-drag up or down to zoom. Tap the scene or press Back for the scene selector. **Terrariums** opens a passthrough garden where you can add and place individual reactive lanterns.

| Gradle module | Responsibility |
| --- | --- |
| `:app` | Hilt application, launcher activity, document picker, theme, and switching between window and immersive mode |
| `:core:playback` | Media3 player configuration, video outputs, track selection, per-file stereo settings, and stereo detection |
| `:ui:player` | Window player and the playback, seek, and track controls shared by both modes |
| `:feature:music` | Local audio playlists, audio analysis, and the window and 360° listening-space visualizer |
| `:feature:cinema` | Immersive UI, cinema preferences, XR session and surface integration, hand gestures, and screen geometry |

The cinema feature uses the shared player controls. Music uses the local player factory with decoded PCM analysis. Playback builds independently of XR and the app. Hilt provides one Media3 player per playback ViewModel, which releases the decoder when cleared. XR surfaces and hand tracking follow the active XR session.

Build the APK and run all modules’ unit tests with `./gradlew :app:assembleDebug testDebugUnitTest`. With an authorized Aura connected, run `./gradlew :app:connectedDebugAndroidTest :feature:cinema:connectedDebugAndroidTest :feature:music:connectedDebugAndroidTest` to check activity recreation, XR gestures, and the audio pipeline.
