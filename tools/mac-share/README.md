# Mac media on Aura

1. In Finder, double-click **Start Aura Share.command** in `tools/mac-share`. The first time, choose a folder. The Mac opens a page with a six-digit code.
2. On Aura, open **Mac media**, choose your Mac, enter the six digits, and select **Pair Mac**. Allow local network access if prompted. Both devices need to be on the same Wi-Fi network.
3. Open a folder or select a file. Videos use the cinema player and songs use the music player. Both devices need to be on the same local network. Leave the Mac’s Terminal window open while playing.

From Terminal, start with a folder already selected.

```sh
python3 tools/mac-share/share.py "/path/to/Movies"
```

Double-click the same launcher again after stopping it. Aura Share reopens the last folder and keeps the same Aura paired. The older helper used temporary pairings, so upgrading from it requires pairing once with the new helper. Press Control-C in the Mac Terminal window to stop sharing.

### Share a folder from Finder

Double-click **Install Finder Quick Action.command** once. Then right-click a folder and choose **Share with Aura** directly from the menu. If Finder groups its services, look under **Services**. This starts Aura Share in Terminal or switches the folder in the running helper. The existing Aura pairing carries over. If an older helper is still running, stop it with Control-C once before using the action.

To choose a different folder, stop the helper and run `python3 tools/mac-share/share.py --choose-folder` from the project directory, or pass the new folder path as above. To revoke an old pairing and generate a new code, restart with `--reset-pairing`. Aura saves one pairing at a time. If it shows the old session, use **Forget Mac** before pairing again.

The helper advertises the share with Bonjour. It reuses its saved private key and issues a certificate for its current IP. The pairing exchange ties the connection to that key. A new code is available for ten minutes. If the default interface is unsuitable, pass the Mac’s private IPv4 address with `--host`.

If the Mac does not appear, open **Other ways to pair** on each device to use a QR code or copy the pairing link. Aura opens the Google Play services QR scanner with auto-zoom. The first scan may need to download the scanner module. Some guest Wi-Fi networks block connections between devices.

Only supported media files beneath the chosen folder appear. Files play directly with byte-range seeking. Format and codec support come from the Aura player.
