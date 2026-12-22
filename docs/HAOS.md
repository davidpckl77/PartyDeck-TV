# Set up PartyDeck with Home Assistant OS

**Install Music Assistant Server on Home Assistant OS (HAOS) and PartyDeck on your Android TV or Google TV.** The TV connects directly to Music Assistant. Guests use a browser on their phones. You can skip the Home Assistant integration, dashboards and YAML for this setup.

If Music Assistant already runs on your network, keep that server and [prepare the TV account](#2-prepare-a-music-assistant-account-for-the-tv).

## 1. Start Music Assistant on HAOS

1. In Home Assistant, open **Settings → Apps → Install app**. Search for **Music Assistant**, choose the stable server app and select **Install**. HAOS includes the [Music Assistant app repository](https://www.home-assistant.io/common-tasks/os/) by default.
2. Enable **Start on boot**, choose **Start**, then open the web interface. In the [first-run wizard](https://www.music-assistant.io/first-run/), choose the full Music Assistant experience. Connect a music source, such as local files or a streaming service. Check that you can find a song.
3. In Music Assistant, open **Settings → Plugins → Add a plugin** and add **Party** if it is missing. You will select the playback device after the TV connects.

Keep the server and TV on the same trusted local network. Note the HAOS host’s LAN address. Music Assistant normally listens on TCP `8095`. See the [server installation guide](https://www.music-assistant.io/installation/) for hardware and network requirements.

## 2. Prepare a Music Assistant account for the TV

In **Music Assistant → Settings → User management**, create a dedicated local account. Give it a custom role with the built-in browsing, playback and queue permissions. The Guest role lacks playback control. Share the intended music sources with the account and restrict **Player filter** to the intended player. An empty filter can expose every player. For a new TV audio player, add it to the filter as soon as it appears in step 4.

Enable library writing only if you want to save requests or export playlists. It also allows changes to library items and favorites. See [Music Assistant roles and source sharing](https://www.music-assistant.io/settings/user-management/).

## 3. Install the signed TV app

The controller requires Android TV 5 or newer. Built-in audio requires Android 6 or newer and a saved sign-in. A Chromecast with Google TV can install the APK. A Cast-only receiver needs a separate Android TV device to display PartyDeck.

Download [PartyDeck-1.9.1-dev.apk](https://github.com/davidpckl77/PartyDeck-TV/releases/download/v1.9.1-dev/PartyDeck-1.9.1-dev.apk) from [the v1.9.1-dev release](https://github.com/davidpckl77/PartyDeck-TV/releases/tag/v1.9.1-dev). Verify its [SHA-256](../INSTALL.md#use-the-signed-download) before installing. If the TV supports installing from a USB drive, follow the [file manager instructions](../INSTALL.md#use-the-signed-download) and continue to step 4.

### Install from a computer with ADB

1. Install [Android SDK Platform-Tools](https://developer.android.com/tools/releases/platform-tools) and put `adb` on your path. On Android TV 13 or newer, open **Developer options → Wireless debugging** and select **Pair device with pairing code**. See [Android’s pairing guide](https://developer.android.com/tools/adb#wireless) or [pair and identify the TV](../INSTALL.md#2-pair-and-identify-the-correct-tv) for USB debugging and other options.
2. Run the following commands in the APK download folder, replacing each placeholder. Enter the temporary code at the first prompt. Use the connection port from the main Wireless debugging page for the second command. Skip those two commands for an authorized USB debugging connection.

   ```sh
   adb pair TV_IP:PAIRING_PORT
   adb connect TV_IP:CONNECTION_PORT
   adb devices -l
   ```

3. Copy the intended TV’s first-column serial from a row marked `device`. Verify the model before installing. Stop if you cannot identify the TV. Pause playback before updating.

   ```sh
   adb -s TV_SERIAL shell getprop ro.product.model
   adb -s TV_SERIAL install -r PartyDeck-1.9.1-dev.apk
   ```

4. Look for **Success**, open PartyDeck from **Apps** and turn debugging off when finished.

**Updates.** Use the new APK filename with [`install -r`](https://developer.android.com/tools/adb#pm) to preserve local data. Android checks the [signing identity](https://developer.android.com/studio/publish/app-signing#considerations). A self-built copy may have a different signer. If the update is rejected, keep the installed app and obtain a compatible signed update. Uninstalling or clearing storage erases the saved login, listening history, preferences and player identity.

## 4. Connect and choose where to play

On the TV, choose **Find servers** and verify the address. If discovery misses the server, choose **Enter IP or URL** and enter the HAOS host’s LAN IP or `IP:8095`. Use a direct Music Assistant address. Home Assistant’s port `8123` and sidebar URL lead to a different interface.

Sign in with the dedicated Music Assistant credentials or choose **Use access token** with that account’s [Music Assistant token](https://www.music-assistant.io/settings/profile/). Keep passwords and tokens out of URLs, terminal commands and screenshots.

| Where should sound come from? | What to do |
| --- | --- |
| An existing Music Assistant player | Leave **TV audio** off. Note the speaker or group name. |
| The TV showing PartyDeck | In PartyDeck, open **Settings → TV audio → Enable player**. Settings is also available on **Waiting for the party**. Wait for **Connected** and note the exact **PartyDeck TV** name including its six-character suffix. Add it to the account’s **Player filter**. |

TV audio uses [Sendspin](https://www.music-assistant.io/player-support/sendspin/) on TCP `8927` on the same host. This release uses an unencrypted legacy connection. Keep it on a trusted LAN and keep both ports private. If the server requires encrypted pairing, use an existing compatible speaker. With TV audio enabled, PartyDeck attempts to reconnect after a reboot. Open the board before playing.

## 5. Route requests and test the party

1. In Music Assistant, open **Settings → Plugins → Party**. Set **Party Mode** to **Venue** and **Party Player** to the exact device from step 4. The web player picker is separate. Each player keeps its own queue.
2. Enable **Guest Access via QR Code** and **Allow Add to Queue**. Choose whether to allow boosts and set limits and link duration. Save the [Party settings](https://www.music-assistant.io/plugins/party/).
3. **Turn the physical TV or receiver down first.** New players in 1.9.1 start at 100%. Older installations can retain a low level after upgrading. Follow the [volume check](../INSTALL.md#5-verify-before-guests-arrive), play one song and listen at the intended speakers. Open **View queue**, press **Back**, enlarge the QR and scan it from a phone. Check the party name before submitting a test request, which changes the real queue and may start playback. Pause when done.

Keep the guest link private. Music Assistant handles request status and wait times on the phone. [Keep the same browser tab open](HOST.md#if-guests-have-to-scan-again) so guests can return to the queue easily. To end guest access, turn off the QR access setting in the Party plugin.

## Troubleshooting

| Symptom | Check |
| --- | --- |
| The server is missing | Open the direct Music Assistant address from a device on the same network. Check Wi-Fi client isolation, the server port and multicast discovery. |
| Sign-in works but the queue is missing | Verify the Party plugin, the exact **Party Player**, the account’s **Player filter** and music source sharing. Choose **Try again** on the TV. |
| The phone cannot join | Check link expiry and whether the phone can reach the guest address. Isolated guest Wi-Fi can block it. |
| Casting replaces the music board | Choose the built-in PartyDeck player for same-TV sound or use an external speaker. |
| The TV player stays offline | Check the saved login, Sendspin support and LAN access to port `8927`. Open PartyDeck after a restart or force-stop. |

[Host controls and guest requests](HOST.md) · [Build, update and recovery](../INSTALL.md)
