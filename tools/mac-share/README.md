# Mac media on Aura

1. Open **Aura Share.app** in Finder and click its menu bar icon. Use **Add Folder** to share media. The app resumes previously saved folders when you open it. **Start Sharing** resumes a library you stopped from the menu.
2. Click **Pair an Aura** to display the QR and six-digit code together. In Aura’s **Mac media**, choose the Mac to enter the code or use **Other ways to pair** to scan the QR. Allow local network access if prompted. Both devices need to be on the same local network.
3. The Mac menu shows when Aura pairs, connects, or streams. Open **Shared folders** on Aura and choose a folder or file. Use **Stop Sharing** to take the library offline and keep the selected folders.

### Build the Mac app

Run `tools/mac-share/build-macos-app.sh` on a Mac with Xcode Command Line Tools. It outputs `tools/mac-share/build/Aura Share.app` for the build Mac's architecture and bundles a checksum-pinned Python runtime. Running the built app only requires macOS 13 or later. The local build uses an ad hoc signature.

### Terminal launcher

**Start Aura Share.command** remains available for the original Terminal workflow.

From Terminal, start with a folder already selected.

```sh
python3 tools/mac-share/share.py "/path/to/Movies"
```

Double-click the same launcher again after stopping it. Aura Share reopens every saved folder and keeps existing Auras paired. The older helper used temporary pairings, so upgrading from it requires pairing once with the new helper. Press Control-C in the Mac Terminal window to stop sharing.

### Share a folder from Finder

Double-click **Install Finder Quick Action.command** once. Then right-click a folder and choose **Share with Aura** directly from the menu. If Finder groups its services, look under **Services**. This starts Aura Share in Terminal or adds the folder to the running helper. Choose **Refresh** in Aura’s Mac media browser to see folders added while it is open. The existing Aura pairing carries over. If an older helper is still running, stop it with Control-C once before using the action.

To add another folder, run `python3 tools/mac-share/share.py --choose-folder` from the project directory or pass its path as above. Run `python3 tools/mac-share/share.py --list-folders` to see the saved list. To remove a folder, run `python3 tools/mac-share/share.py --remove-folder "/path/to/Movies"`. These commands can be used while sharing; each folder remains read-only. If Aura asks for a code, open **Start Aura Share.command** again. The running helper shows a usable code and keeps your folders and existing pairings. The same launcher replaces a used or expired code. To intentionally revoke every device, stop the helper and restart `share.py` with `--reset-pairing`.

The helper advertises the share with Bonjour. It reuses its saved private key and issues a certificate for its current IP. The pairing exchange ties the connection to that key. A new code is available for ten minutes. Aura Share looks for a private IPv4 address on Wi-Fi or Ethernet when the default route is through a VPN tunnel. If your Mac is on multiple networks and picks the wrong one, start the Terminal helper with `--host` and the Mac’s private IPv4 address on Aura’s network.

If the Mac does not appear, open **Other ways to pair** on each device to use a QR code or copy the pairing link. Aura opens the Google Play services QR scanner with auto-zoom. The first scan may need to download the scanner module. Some guest Wi-Fi networks block connections between devices.

Only supported media files beneath a shared folder appear. Files play directly with byte-range seeking. Format and codec support come from the Aura player.

### Save a movie for travel

Open **Mac media** on Aura, open a shared folder, and choose **Save** beside each movie you want to take with you. The button includes the size when the helper supplies it. Wait for **On Aura** before disconnecting. Open **Mac media → On Aura** to play or remove downloaded movies without Wi-Fi. Opening the same movie from its Mac folder also uses the saved copy.

**Interrupted downloads** keep their progress. If Wi-Fi drops, the player retries while open. Reopening the player restores the queue. In **Mac media → On Aura**, use **Retry** to reconnect immediately or **Remove** to discard the partial copy. Restart Aura Share with the updated Mac app to enable byte-range resumption. If a movie has changed or the helper cannot identify its version, Aura downloads it again from the beginning.
