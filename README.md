# Aura Media Player

Aura Media Player plays local movies and music on XREAL Aura. Use Home Space for windowed playback or enter Full Space for an adjustable cinema screen, immersive music visualizers, and spatial audio. Aura Share streams files from your Mac over the local network and lets you save movies for offline playback.

## Video playback

- Open MP4, MKV, AVI, and other video files through **Open video**. Container and codec support depend on the file and device. **Photos** uses the Android Photo Picker, including supported cloud media providers. You can also share a video from Google Photos through Android’s share sheet.
- Reopen files from **Recents**. Choose a **Series folder** or browse episodes on the Mac to get a next-episode prompt for filenames such as `S02E09` and `S02E10`. Play the next episode immediately, dismiss the prompt, or stop after the current episode.
- Switch between Home Space and Full Space without restarting playback. Use Play/Pause, replay, a wide scrubber, or the 10-second skip buttons.
- Choose audio and subtitle tracks, turn subtitles off, or try a compatible alternate track when one is available. **Night listening** softens loud effects and makes quiet dialogue easier to hear. Subtitle controls include a live sample, text size, background opacity, vertical position, and per-movie timing adjustment.
- Play native stereoscopic movies with automatic detection or select **Mono**, **Half SBS**, or **Full SBS** for a title. The Full Space **3D** button can also generate depth for mono movies at a default strength of 35%. Choose ZipDepth, ZipDepth Fast, or MiDaS. Compare 2D and 3D on the same paused frame. Supported local movies can prepare depth ahead of cuts. This feature runs in the player and is independent of Aura’s system Spatial View.

## Full Space cinema

- Pinch the movie briefly to show or hide controls. Choose **Hand detection** or **Hand pinch** as the overlay trigger. Hover an icon for its label. The toolbar opens at a comfortable distance and stays accessible when you push the movie farther away. Android Back brings options into view and a second Back dismisses them.
- Hold a pinch on the movie or a move handle to place the screen with either hand. Enable hand controls to rotate it by twisting your wrist. Choose **Follow** to keep a smoothed offset from your head or pin the screen to the room. **Center** places it where you’re looking.
- Drag a corner to resize about the opposite corner, or spread and squeeze with both hands. The side handles adjust horizontal curvature up to a full wrap. Top and bottom handles adjust vertical curvature for a dome. Drag a curve handle down to bend the edges toward you or up to bend them away. Both axes accept positive and negative curvature.
- Choose **Theater**, **XD-style**, or **IMAX-style** with a suggested seat, or choose a different row and side. Save named screen presets, pin up to three for quick access, and choose a default for new movies. Use **Room setups** to recall a screen and saved speaker or terrarium arrangements. **Center here** restores the setup relative to your current view.
- Choose **Device**, **From screen**, or **Surround** audio in cinema. Spatial output depends on the device and audio route.
- Use **Clear View** to pause the movie and reveal passthrough. You can also enable an open-palm shortcut with an adjustable hold time.

## Music and spatial audio

- Open **Music** from the player header or cinema options. Import tracks into playlists, reorder or remove them, or play music from a paired Mac. Music has its own queue.
- Preview visualizers in a window or choose **Listen** for Full Space. Fly through **Helix Flight** or **Prism Tunnel**, watch **Resonance**, visit **Constellation Camp** or **Aurora Lake**, or choose the music-driven rhythm scenes **Comet Run**, **Signal Circuit**, and **Step Grid**. The visuals use the playing audio’s waveform and frequency bands. Choose **Calm**, **Standard**, or **Energetic** motion.
- In Full Space, look around and pinch-drag vertically to zoom. Short-pinch the scene’s control area or press Back to recover the selector when it’s hidden.
- Open **Terrariums** to place reactive objects in passthrough. Styles include crystal lanterns, lava lamps, ferrofluids, plasma globes, and volumetric Galaxy Cubes and Nebula Globes. You can also place bookshelf speakers and subwoofers, turn them, and set speaker dispersion.
- Route the full mix, left or right channel, or bass, mids, and treble to different objects. Use presets to place a stereo pair or split frequency ranges across the room. Sound follows each object’s placement when spatial output is available.

## Mac sharing and offline playback

1. Open **Aura Share.app** on your Mac, click its menu bar icon, and choose **Add Folder**. You can also install the Finder **Share with Aura** Quick Action.
2. On Aura, open **Mac media**, select your Mac on the same network, and enter the six-digit code shown by **Pair an Aura**. QR scanning and a pairing link are available under **Other ways to pair**. Shared folders and paired devices survive helper restarts.
3. Browse and stream movies or music. For offline video, choose **Save** next to a movie and wait for **On Aura**. That view shows saved movies, transfer progress, and retry and removal controls.
4. With the updated helper, interrupted transfers resume when Aura can confirm the source movie is unchanged. The app restores its download queue on reopening. If the source changes, the transfer starts again from the beginning.

See the [Aura Share setup guide](tools/mac-share/README.md) for the Mac app build, Finder installation, and troubleshooting.

## Build and test

```sh
./gradlew :app:assembleDebug testDebugUnitTest
```

Connect and authorize the Aura puck over USB to run the Android and XR tests.

```sh
./gradlew :app:connectedDebugAndroidTest :feature:cinema:connectedDebugAndroidTest :feature:music:connectedDebugAndroidTest :feature:mac-media:connectedDebugAndroidTest
python3 -m unittest discover -s tools/mac-share -p 'test_*.py'
```

| Gradle module | Responsibility |
| --- | --- |
| `:app` | Android entry points, Hilt wiring, and navigation |
| `:core:playback` | Media3 configuration, tracks, library, and per-file playback settings |
| `:core:spatial` | Shared geometry, grab motion, and room persistence |
| `:core:spatial-audio` | PCM routing and spatial point sources |
| `:ui:player` | Shared theme, window player, and reusable controls |
| `:feature:cinema` | Full Space cinema, scene geometry, hand input, 3D conversion, and presets |
| `:feature:music` | Playlists, audio analysis, visualizers, and listening layouts |
| `:feature:mac-media` | Local discovery, pairing, browsing, and offline download queue |

See [AGENTS.md](AGENTS.md) for architecture conventions and regression checks.
