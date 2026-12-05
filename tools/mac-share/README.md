# Mac media on Aura

1. Open **Start Aura Share.command** on the Mac and choose a folder. The Mac opens a page with a six-digit code.
2. On Aura, open **Mac media**, choose your Mac, enter the six digits, and select **Pair Mac**. Allow local network access if prompted. Both devices need to be on the same Wi-Fi network.
3. Open a folder or select a file. Videos use the cinema player and songs use the music player. Both devices need to be on the same local network. Leave the Mac’s Terminal window open while playing.

From Terminal, start with a folder already selected.

```sh
python3 tools/mac-share/share.py "/path/to/Movies"
```

The helper advertises the share with Bonjour and creates a temporary HTTPS certificate. The six-digit exchange verifies both devices and ties the connection to that certificate. The Mac can pair one Aura within ten minutes. Aura remembers the active share across app restarts. Press Control-C in the Mac window to stop sharing. Restart the helper to get a new code after it stops. If the default interface is unsuitable, pass the Mac’s private IPv4 address with `--host`.

If the Mac does not appear, open **Other ways to pair** on each device to use a QR code or copy the pairing link. Aura opens the Google Play services QR scanner with auto-zoom. The first scan may need to download the scanner module. Some guest Wi-Fi networks block connections between devices.

Only supported media files beneath the chosen folder appear. Files play directly with byte-range seeking. Format and codec support come from the Aura player.
