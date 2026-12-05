# Aura Media Player

Read the feature guide in the module you change. Module names and dependency versions live in `settings.gradle.kts` and `gradle/libs.versions.toml`.

- `:app` owns Android entry points, Hilt wiring and navigation between video and music.
- `:core:playback` owns Media3 construction, track selection and per-file video settings. Keep it independent of XR.
- `:core:spatial` owns shared hit geometry and grab motion.
- `:core:spatial-audio` maps decoded PCM to SceneCore point sources. Keep player and session ownership in the calling feature.
- `:ui:player` contains window playback and the controls shared with cinema.
- `:feature:cinema` owns the movie surface, spatial controls and hand interaction.
- `:feature:music` owns playlists, decoded-audio analysis and listening scenes.
- `:feature:mac-media` owns LAN pairing and remote folder browsing. `tools/mac-share` contains the foreground Mac helper.

Use the Gradle wrapper. Build and run JVM tests with `./gradlew :app:assembleDebug testDebugUnitTest`. For changes to XR or the decoder, check `adb devices -l` and use the attached Aura puck. The feature suites run with `./gradlew :feature:cinema:connectedDebugAndroidTest :feature:music:connectedDebugAndroidTest`. Preserve installed app data when updating with `adb -d install -r app/build/outputs/apk/debug/app-debug.apk`.

When reporting input or rendering changes, distinguish simulated input on the real XR runtime, a captured display frame, and a person wearing the glasses. Only the last can confirm hand comfort, perceived depth and follow smoothness.

## State and concurrency

Use Hilt-injected ViewModels and repositories at feature boundaries. Develop features around immutable UI state, explicit intents, and a unidirectional state flow. Keep Android and persistence access in repositories and expose state with Flow. Confine mutable state to its owner, use structured concurrency and coroutine dispatchers, and prefer channels or flows for cross-thread communication. Avoid mutexes, atomics and synchronized locks where coroutine ownership can safely replace them. Real-time decoder callbacks have threading and allocation constraints, so preserve their safety when changing synchronization.

## Product feature checklist

Use this list when changing playback, XR rendering, menus, or input. Preserve each item unless the user explicitly changes the behavior. Verify the related interaction sequence, including what happens on release, cancellation, and reopening a view.

| Area | Behavior to preserve |
| --- | --- |
| Local video | Open MP4, MKV, AVI, and other local containers through the document picker. Photos opens the Android Photo Picker for videos, including cloud providers enabled on the device. The app also accepts one video shared through Android’s share sheet. Codec support depends on the file and device. Recents uses persisted access where the provider supports it. |
| Mac media | Discover the Mac on the local network and pair with its six-digit code. Keep QR and pairing links as alternatives. Restore the share folder and pairing after a Mac helper restart. Finder’s **Share with Aura** Quick Action selects a single folder and preserves pairing when switching the live share. Reconnect to the same pinned key when an advertised address changes. Browse the shared folder and stream through the existing players. Preserve seeking and keep authorization separate from media IDs. |
| Playback | Keep the same video transport when switching between Home Space and Full Space. Preserve play, pause, replay, scrub, audio track selection, subtitle track selection and Off, and visible captions. |
| Stereo and preferences | Support Auto detection, Mono, Half SBS, and Full SBS. Restore a file's stereo choice, audio and subtitle choices, screen size, and both curvatures when reopening it. Preserve user preferences for Follow, overlay trigger, and open-palm shortcut timing. |
| Cinema setup | Restore per-movie size, signed curvatures, seat, and requested audio. Offer Theater, XD-style, and IMAX-style at their recommended seats, labeled Reset screen, and named presets with update, delete, and default selection. Center confirms from a new pinch in the user's view. Writes are committed after a discrete change or a grab completes. |
| Experimental 2D-to-3D | In Full Space, optionally generate spatial depth for mono video. Keep the original playback session and audio. Reset estimates on cuts and seeks, preserve direct playback for SBS, and verify both steady playback and rapid cuts on Aura. |
| Cinema display | Launch level and in view. Keep the movie's proportions while resizing and curving. Support signed horizontal curvature up to a full wrap and signed vertical curvature for a dome. Offer explicit size and curve controls with reset. Preserve large sizes beyond system window sizing limits. |
| Placement | Either hand can pinch and drag the video or a move handle. A deliberate wrist turn can rotate the screen. Center places the movie in the current view. Room pinning fixes the screen in space. Smooth Follow preserves the chosen offset from the head and yields during manual placement. Recovering the menu preserves movie placement and pinning. |
| Resize and curve input | A visible corner captures on pinch-down and resizes about the opposite corner. Two hands on the surface or on different corners resize by changing their separation. Support two native pointers and the single gaze pointer with tracked hands. Curve handles along the sides bend horizontally. The top and bottom curve handles change vertical curvature. Pinch and drag these handles vertically. |
| Cinema overlay | Show a surface pointer independently of the menus. Keep visible handles clear and highlight the hovered or held target. Play/Pause owns a press through release. Scrubbing, handle adjustment, and playback controls must leave other gesture targets alone. Short surface pinches toggle cinema controls on release. A deliberate hold moves or rotates the movie. Release keeps the last held pose. Pinch-only mode requires a pinch for automatic reveal and ignores head movement and hover. Showing and hiding start immediately with 300 ms fades. Hiding disables menu input at the start of the fade. |
| Menu recovery and clear view | Android Back first recalls the cinema options or the music controls into the current field of view. A second Back dismisses the recalled cinema menu or exits the music listening space. Clear View pauses video and removes the cinema content for passthrough. The optional open-palm dwell shortcut toggles clear view and restores prior playback intent. |
| Music library | Import local tracks through the document picker. Preserve playlist creation, selection, rename, deletion, order, track removal, and persistent access. Support playback, seeking, previous and next tracks, and switching between music and video. |
| Music visualizers | Keep a window preview and Full Space visualization. Maintain Resonance, Helix Flight, and Prism Tunnel. Comet Run, Signal Circuit, and Step Grid play distinct charts from sixteen frequency bands with up to 2.6 seconds of rolling preview. Share timestamped stereo analysis across scenes and let the audible playhead drive cue arrivals and traveling waves. Keep the forward view detailed, the panorama free of a center seam, and scene placement stable while menus are visible. Preserve pinch-drag zoom and tap to reveal controls. Keep the view clear while the panel is hidden. Use a scene tap or Back to recall controls. Pulse Kaleidoscope is retired. |
| Terrariums | In Full Space with passthrough, independently add, place, and remove crystal lanterns, lava lamps, ferrofluids, plasma globes, Galaxy Cubes, and Nebula Globes. The galaxy and nebula render an audio-reactive density field for each eye as the viewer moves around the housing. Assign each object Full mix, Left, Right, Bass, Mids, Treble, or Silent. Stereo Pair and Bass/Mids/Treble presets set up multiple speakers. Move a terrarium to move its audio source. Placements live for the music session. Normal player output remains available if the active route cannot render point sources. |
| Platform boundaries | Test real picture and sound on Aura with representative files. System Spatial View conversion and automatic eyewear dimming depend on the device and mode. Native home-space window sizing and app-level cinema resizing are separate controls. |

## Gesture regression checklist

- In both overlay modes, start with controls hidden. Try a short pinch with each hand, dismiss by surface pinch and Hide, and confirm the full panel and edge handles disappear. In pinch-only mode, move the head and hover after dismissal. Press Android Back while looking away from the movie. Check that the options open in front of the current view and the movie stays where it was. Repeat with a pinned screen and from Clear View.
- Pinch Play/Pause and scrub through the toolbar. Check that the movie pose and scale stay fixed. Pinch a corner without a preceding hover and resize, then release away from the handle. Confirm a pinch next to the handle moves the movie. Check both axes of curvature with a known-aspect clip.
- Spread and squeeze two hands on the surface and on different corners. Release one hand and try a new gesture. Cover separate XR pointers, a single gaze pointer plus tracked joints, and transient loss of a hand. Confirm a canceled gesture cannot toggle or move anything afterward.
- Repeat the controls flow on the puck during actual media playback, with the movie off to one side and with settings expanded. Open and close music controls while audio is playing. Check menu position, frame stability, zoom, pause, seek, and track change. Record whether a check used automated input, a display capture, or a person wearing the glasses.

- For spatial terrarium audio, verify a known left/right signal and separate bass, midrange, and treble tones. Start playback, move the objects, apply a preset, seek, pause, switch tracks, and leave Terrariums. Check for duplicate audio, stale sound from removed objects, and normal audio fallback.
