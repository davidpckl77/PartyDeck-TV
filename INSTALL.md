# Install PartyDeck on Android TV or Google TV

**1.9.1-dev · version code 17 · package `app.partydeck`**

PartyDeck runs on your TV. For a new server, follow the [Home Assistant OS setup](docs/HAOS.md). If Music Assistant is already running, you only need the Party plugin and the TV app.

## Use the signed download

Download [PartyDeck-1.9.1-dev.apk](https://github.com/davidpckl77/PartyDeck-TV/releases/download/v1.9.1-dev/PartyDeck-1.9.1-dev.apk) from the [versioned release](https://github.com/davidpckl77/PartyDeck-TV/releases/tag/v1.9.1-dev). Check the SHA-256 below before opening it. To install from a USB drive, open the file in a trusted TV file manager and follow Android's prompts. If needed, allow installation for that file manager only and turn the permission back off afterward. Open PartyDeck and [connect Music Assistant](#4-connect-music-assistant).

For an ADB install, download and extract [Android SDK Platform-Tools](https://developer.android.com/tools/releases/platform-tools). In PowerShell, start in the folder containing the APK. Keep the same window open and go to [pairing](#2-pair-and-identify-the-correct-tv).

```powershell
$adb = Join-Path (Read-Host 'Extracted platform-tools directory') 'adb.exe'
$apk = (Resolve-Path '.\PartyDeck-1.9.1-dev.apk').Path
$expected = '7F97AB83368C4899996499439B6DC666C18EA7BFDA211BC7D53143F1E549F08E'
if ((Get-FileHash -Algorithm SHA256 -LiteralPath $apk).Hash -ne $expected) { throw 'Unexpected APK. Stop here.' }
& $adb version
```

On an update, Android checks the signing identity. If it rejects an update, keep the old app installed and follow [troubleshooting](#recovery-and-troubleshooting). A fresh local build uses a different key from the public APK. Developers who want to inspect certificates manually can use the JDK and SDK Build-Tools in section 1.

[Build](#1-build-a-signed-apk-on-windows) · [Pair](#2-pair-and-identify-the-correct-tv) · [Install or update](#3-install-or-update-in-place) · [Set up Music Assistant](#4-connect-music-assistant) · [Verify](#5-verify-before-guests-arrive) · [Recover](#recovery-and-troubleshooting)

| What you want | TV setup | Music Assistant Party Player |
| --- | --- | --- |
| Music and the guest QR on one TV | Enable the built-in Sendspin player after signing in. | The exact **PartyDeck TV XXXXXX** name shown on that TV |
| QR and controls on the TV, music elsewhere | Leave TV audio off. Use a separate speaker, streamer or an existing standalone player. | That existing player |

The controller supports Android TV 5.0+ (API 21). Built-in audio requires Android 6+ (API 23), a saved sign-in and a compatible local server. A Chromecast **with Google TV** can install apps. A Cast-only receiver cannot run the APK. Casting directly to the same screen can replace the QR board with the Cast receiver.

**Before testing sound**, pause the current player and turn the physical TV, amplifier or receiver down to its lowest usable level. Check the correct input and room. A new player in 1.9.1 starts at 100% software volume. PartyDeck cannot set or verify the receiver's volume.

## 1. Build a signed APK on Windows

Open PowerShell in the project directory containing `build.ps1`. Use a full [JDK 17](https://adoptium.net/temurin/releases/?version=17). In [Android SDK Manager](https://developer.android.com/studio/intro/update#sdk-manager), install **Android SDK Platform 35**, **Android SDK Build-Tools 35.x** and **Android SDK Platform-Tools**. Use **Show Package Details** to select the versions. Platform-Tools supplies [ADB](https://developer.android.com/tools/releases/platform-tools).

If the two environment variables are unset, set them in this window. Enter the JDK and Android SDK root folders without enclosing quotes. Skip these two lines if the variables already point to those folders.

```powershell
$env:JAVA_HOME = Read-Host 'JDK 17 directory containing bin'
$env:ANDROID_HOME = Read-Host 'Android SDK directory containing platforms and platform-tools'
```

Run the preflight and build in the same PowerShell window. Stop if a command fails.

```powershell
$tools = .\build.ps1 -CheckTools
$tools
$adb = Join-Path $env:ANDROID_HOME 'platform-tools\adb.exe'
& $adb version
.\build.ps1
$apk = (Resolve-Path '.\build\PartyDeck.apk').Path
$java = Join-Path $tools.Jdk 'bin\java.exe'
$signer = Join-Path $tools.BuildTools 'lib\apksigner.jar'
& $java -jar $signer verify --print-certs $apk
& (Join-Path $tools.BuildTools 'aapt2.exe') dump badging $apk | Select-String '^package:'
Get-FileHash -Algorithm SHA256 -LiteralPath $apk
```

Check the package, version name and code against this guide. The script aligns, signs and verifies the APK. It downloads missing JARs from Maven Central into `app/libs/` and checks each SHA-256 against [build.ps1](build.ps1) on every build. The pinned dependencies are ZXing Core 3.5.3, MiniDNS Core 1.1.3, Java-WebSocket 1.6.0 and SLF4J API 2.0.17. For an offline build, populate that cache from a previously verified build first.

**Keep your signing identity.** The first build generates `.local/partydeck.jks` and `.local/partydeck.pass`. Keep both private, protect the original Windows profile and use the same checkout and Windows account for updates. The password file is tied to Windows protection on the original machine. A fresh clone creates a different key if the original is missing. Preserve the previous APK, source revision and signing certificate SHA-256 separately before rebuilding. Each build replaces `build/PartyDeck.apk`. The APK file hash can change between builds, while the [signing certificate](https://developer.android.com/studio/publish/app-signing#considerations) must match for an update.

For a development build, follow the [README's local and emulator tests](README.md) before installing on a real TV. Use a disposable emulator for tests that reset app data.

## 2. Pair and identify the correct TV

Use a trusted private network. On the TV, open **Settings → System → About** and select **Android TV OS build** seven times if Developer options are hidden. Menu names vary. Open **Developer options → Wireless debugging**. Android's [wireless pairing procedure](https://developer.android.com/tools/adb#wireless) covers Android TV 13 and newer. If the TV lacks that menu, use a supported USB debugging connection and approve this computer on the TV, then skip to `devices -l`.

1. Select **Pair device with pairing code**. Leave that dialog open. Enter its temporary IP address and port below. Enter the six-digit code only at the ADB prompt.

   ```powershell
   $pair = Read-Host 'Temporary pairing IP:port'
   & $adb pair $pair
   ```

2. Return to the main **Wireless debugging** page. The **IP address & port** there is the connection endpoint. Use that value if the paired TV did not connect automatically.

   ```powershell
   $endpoint = Read-Host 'Wireless debugging connection IP:port'
   & $adb connect $endpoint
   ```

3. Copy the exact first-column serial from the intended row marked `device`. It may be a service name. Verify the model, device name and hardware serial against the TV. Stop if the target is ambiguous, offline or unauthorized.

   ```powershell
   & $adb devices -l
   $tv = Read-Host 'Exact ADB serial of the intended TV'
   & $adb -s $tv shell getprop ro.product.model
   & $adb -s $tv shell settings get global device_name
   & $adb -s $tv shell getprop ro.serialno
   & $adb -s $tv shell pm path app.partydeck
   ```

## 3. Install or update in place

If `pm path` returned a package path, check the installed version. Stay with the same signing key. The following optional certificate check uses `$java` and `$signer` from the development setup in section 1. It copies the installed base APK without copying user data.

```powershell
& $adb -s $tv shell dumpsys package app.partydeck | Select-String 'versionCode=|versionName='
$base = & $adb -s $tv shell pm path app.partydeck | Select-String '^package:.+/base\.apk$'
if (@($base).Count -ne 1) { throw 'Check the installed package before updating' }
$previous = Join-Path ([IO.Path]::GetTempPath()) ("previous-" + [guid]::NewGuid() + ".apk")
& $adb -s $tv pull ($base.Line -replace '^package:', '') $previous
& $java -jar $signer verify --print-certs $previous
& $java -jar $signer verify --print-certs $apk
```

For a first install, skip that comparison. For an update, proceed only with the same signing certificate and a compatible version code at least as high as the installed one. Wait until the TV is idle and music is paused. [ADB's `-r` option](https://developer.android.com/tools/adb#pm) preserves app data.

```powershell
& $adb -s $tv install -r $apk
if ($LASTEXITCODE -ne 0) { throw 'Install failed. Keep the existing app and data.' }
& $adb -s $tv shell dumpsys package app.partydeck | Select-String 'versionCode=|versionName='
```

Expect **Success** and the version above. Open PartyDeck from the TV's Apps screen. For an update, verify the saved account, settings and history before starting music. Turn debugging off when finished. PartyDeck runs independently of ADB.

## 4. Connect Music Assistant

1. In Music Assistant, use [Settings → User management](https://www.music-assistant.io/settings/user-management/) to create a dedicated local TV account. A custom role with basic library browsing, playback and queue control is sufficient. Share the intended music sources with it. Restrict its **Player filter** to the venue player and any intended fallback. An empty filter can grant access to every player. The built-in Guest role cannot control playback. Only grant `library.write` if the TV should save requests or playlists. That permission also allows other library changes.
2. On the TV, select **Find servers** and verify the address. If discovery fails, choose **Enter IP or URL**. Enter the server's private LAN address, optionally with its port. The direct Music Assistant HTTP port defaults to `8095`. A full HTTPS origin with a trusted certificate also works for the controller. A Home Assistant ingress URL with a path will not work. On a real TV, `localhost` and `127.0.0.1` refer to that TV.
3. Use the Music Assistant account's own username and password or **Use access token** with a token created for that account under [Profile → Security](https://www.music-assistant.io/settings/profile/). Keep credentials out of URLs, ADB commands, screenshots and the repository. Use HTTP only on a trusted LAN. Android 6+ can save a session in secure storage. After password login, **Settings → Use 365-day token** is optional. Renew an expired token by signing in again.
4. **For TV audio**, open **Settings → TV audio → Enable player**. Settings is also available on **Waiting for the party** if the new player is not configured yet. Wait for **Connected**. Note the exact **PartyDeck TV XXXXXX** name. Its suffix identifies this installation across restarts. In Music Assistant, add that player to the TV account's **Player filter**. For controller-only use, leave the built-in player off and select the existing player in the next step.
5. In [Settings → Plugins → Party](https://www.music-assistant.io/plugins/party/), choose **Venue**. Set **Party Player** explicitly to the intended player, enable **Guest Access via QR Code** and **Allow Add to Queue**, choose guest limits and optional boosts, then save. The player picker in the web app controls a separate selection. Changing Party Player leaves the previous queue with its original player.

### Local playback requirements

PartyDeck 1.9.1-dev targets [Music Assistant 2.11.1 with aiosendspin 14.0.0](https://github.com/music-assistant/server/blob/2.11.1/music_assistant/providers/sendspin/manifest.json). It receives stereo 48 kHz, 16-bit PCM over `ws://<same-LAN-host>:8927/sendspin`. The TV must reach the Music Assistant host directly on TCP 8927, even if sign-in uses HTTPS or a custom port. No Music Assistant password or token travels over Sendspin.

This [Sendspin compatibility mode](https://www.music-assistant.io/player-support/sendspin/) is unencrypted. Use it only on a trusted LAN where the server already accepts legacy clients. Keep the ports private. If your network requires encrypted pairing, the server uses a different Sendspin host or port, or only an external proxy is reachable, use controller-only mode with a compatible player. Keep server security settings intact.

## 5. Verify before guests arrive

- Check the exact player suffix. The TV showing the board can be different from the device connected to the speakers. With the receiver low, play one song and listen in the intended room. Raise the physical volume slowly. Confirm that the music starts and pauses with the remote. The guest QR should remain visible.
- Scan the QR from a phone that can reach the guest URL. Check that it opens the correct party. A submitted request changes the real queue and can start playback. Keep the link private and set a suitable expiry. Run one foreground PartyDeck board per queue for guest protection and AutoPilot.
- To check reboot recovery, pause first and restart the TV at a convenient time. After networking returns, check in Music Assistant that the same player comes online. Open PartyDeck to show the board. Boot reconnects the enabled receiver without opening the app screen or issuing Play. Music Assistant can still send audio to a connected player.
- From 1.9.1, new players start at 100%. Upgrades keep the previous effective level and mute, even if an older version limited a higher request to 2%. To use only the receiver remote, pause, turn the receiver down, then select the correct player in Music Assistant and set it to 100%. Check the level before resuming. Reconnects and restarts retain later adjustments.
- On 1.9.0 or earlier, **TV audio → Volume limit → Allow up to 100%** removes a separate 2% ceiling immediately. Pause first and turn down the physical receiver. This menu is gone in 1.9.1.

## Recovery and troubleshooting

**After reboot, open PartyDeck before sending music.** We verified that the player reconnects in the background even if the network comes up late. The Android 15 emulator sometimes denied [audio focus](https://developer.android.com/media/optimize/audio-focus) before opening the board. If that happens, open PartyDeck, check **Settings → TV audio** for **Connected**, return to the board and start the track again. The player never changes your receiver volume.

| Symptom | What to check |
| --- | --- |
| Connection fails after pairing | Use the connection port shown outside the pairing dialog. It can change after a reboot. Run `devices -l` again and recheck the serial. |
| Signature mismatch or version downgrade | Stop. Recover the original signing setup or obtain a signed update from the original builder. Android normally [blocks downgrades](https://developer.android.com/studio/publish/versioning). Uninstalling or clearing storage loses the saved session, local history, player identity and settings. |
| TV audio button disabled | Check for Android 6+ and a saved sign-in. Temporary sessions support controller-only operation. |
| Offline or reconnecting | Check the selected host, TCP 8927, the Sendspin provider and local network isolation. The receiver retries automatically. If Android blocked startup or the app was force-stopped, open PartyDeck once and check **TV audio** again. |
| Connected but no music or wrong queue | Match the TV suffix in **Party Player** and **Player filter**. Check the selected player's level and mute in Music Assistant, source sharing, HDMI input and the physical receiver. A separate Cast or SendspinDroid player has its own queue. |
| Phone cannot join | Check QR access, link expiry and whether the phone can reach the server's guest address. An isolated guest network can block access. |

**Return to your old setup** by pausing, restoring the previous **Party Player** in Music Assistant and saving. Confirm the old queue on the board, then choose **Settings → TV audio → Turn off player**. This stops the built-in receiver and its automatic reconnect. You can keep PartyDeck installed and signed in. For a code rollback, use a tested, data-compatible build of the previous source with the same signer and a higher version code. An old APK by itself does not restore TV data. Avoid signing out as a troubleshooting shortcut because it clears local session history and preferences.
