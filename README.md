# PartyDeck

**Turn an Android TV or Google TV into the party jukebox for Music Assistant.** Guests scan a QR code and request songs from their phones. The TV shows what's playing, the next songs and which songs guests boosted. The host uses the TV remote.

[Download 1.9.1-dev](https://github.com/davidpckl77/PartyDeck-TV/releases/tag/v1.9.1-dev) · [Start with Home Assistant OS](docs/HAOS.md) · [Install and update](INSTALL.md) · [Host a party](docs/HOST.md) · [Tests](docs/TESTING.md)

![PartyDeck showing a demo song, TV playback controls, guest requests and an invitation QR](docs/party-board.png)

*Android TV emulator with simulated music data. The QR points to a reserved test address.*

## What’s new in PartyDeck 1.9.1

**Turn down the physical TV or receiver before pressing Play.** New Sendspin players start at 100% software volume. You can use the receiver remote for room volume or adjust the player in Music Assistant. The old 2% ceiling is gone.

Upgrades preserve mute and the previous output level. A player that was capped at 2% stays at 2% until you change it in Music Assistant. If the player sounds too quiet, [check the selected player and its volume](INSTALL.md#5-verify-before-guests-arrive). Reconnecting or reopening the app keeps your settings.

[See the audio test results](docs/RESULTS.md) · [Upgrade an existing TV](INSTALL.md)

## Choose how the music plays

| Setup | What to select in Music Assistant | Where PartyDeck runs |
| --- | --- | --- |
| **One TV for music and the QR** | Enable **Settings → TV audio → Enable player** in PartyDeck. Choose the matching **PartyDeck TV** player in the Party plugin. | The same TV plays audio over Sendspin while the board stays visible. |
| **Existing speaker or receiver** | Choose the speaker or group already in Music Assistant. Leave **TV audio** off. | The TV shows the board and controls the selected player. |
| **Existing Cast setup** | Keep the Cast receiver selected. | Use a separate display for the board if casting replaces the TV screen. |

**1.9.1-dev · Android TV preview**

Install the signed APK on Android TV or Google TV. Home Assistant OS can host the Music Assistant server. If that server is already running, no extra Home Assistant app is needed. The optional Sendspin player is experimental and built in.

## First party

1. **Prepare Music Assistant.** Enable the [Party plugin](https://www.music-assistant.io/plugins/party/), choose Venue mode and allow guests to add songs. Create a limited Music Assistant TV account.
2. **[Install the APK on the TV](INSTALL.md).** Use the signed release for normal installation. Developers can build from source with JDK 17, Android SDK Platform 35 and PowerShell. Keep the same signing key for updates.
3. **Sign in on the TV.** Choose **Find servers** or enter the Music Assistant server IP. Use a Music Assistant account or access token. A saved session on Android 6+ is required for built-in audio.
4. **Select the room.** If you enable TV audio, match the unique six-character suffix shown on the TV. Allow that player in the account's **Player filter** and select it under **Settings → Plugins → Party → Party Player**. Each player keeps its own queue.
5. **[Check the room before pressing Play](INSTALL.md#5-verify-before-guests-arrive).** Turn the physical receiver down first. Add a song or choose **+ Playlist**. Scan the QR from a phone that can reach Music Assistant.

## During the party

**Automatic display** fills the screen during normal playback and makes room for a compatible score overlay during a game. The board expands again when the score clears. Choose **Settings → Display → Full screen** to keep a fixed layout on that TV.

- **Remote controls** — Play, pause, skip, browse the queue or enlarge the QR. Press Up from the playback controls for Settings.
- **[Guest priority](docs/HOST.md#guest-request-protection)** — Boosts and requests go ahead of background music. Music already buffered can finish. Keep one PartyDeck board open for the player.
- **[AutoPilot](docs/HOST.md#autopilot)** — Choose Social, Chill, Party or Surprise Me. Deep Search, listening history and skip learning help vary the mix across local music and YouTube Music. **Start fresh** leaves earlier background tracks on standby.
- **[Save requests](docs/HOST.md#partydeck-requests)** — Opt in to save guest picks to a Music Assistant playlist. [Party memory](docs/HOST.md#party-memory) keeps local recaps. Exporting playlists needs library write access.

## Reconnect and volume

Enabling TV audio registers a stable Sendspin player. It retries after a network outage or reboot. **Open PartyDeck to show the board before starting music.** Boot does not open the TV interface, issue Play or restore a queue. Some Android 15 devices can deny background audio focus until the app is opened. Force-stopping the app can also require a manual launch.

**Turn down the TV or receiver before enabling audio.** New players start at **100%** in Music Assistant. At that setting PartyDeck passes the signal through at full level. Use the physical remote for room volume. Music Assistant can still lower or mute the player. PartyDeck remembers those choices across reconnects and upgrades. Turning the player off stops its service and automatic reconnect.

**Using two TVs?** Both boards control the player selected in the Music Assistant Party plugin. Pressing Play on a second TV starts the selected party player. To hear music through a receiver, choose the player connected to that receiver and check its input. Keep automatic queue management on one TV.

## Compatibility and privacy

- The controller targets Android API 21–35 and the Music Assistant 2.11 HTTP API. Android 5 supports session-only control.
- The native player targets [Music Assistant 2.11.1 and aiosendspin 14.0.0](https://github.com/music-assistant/server/blob/2.11.1/music_assistant/providers/sendspin/manifest.json). It receives 48 kHz stereo PCM on the same LAN host over TCP 8927.
- The compatibility audio connection is **unencrypted**. Use it only on a trusted LAN with existing compatibility support. It receives no Music Assistant password or token. Use an existing secure player if encrypted pairing is required.
- Guest invitations grant access. Keep real QR images, signing material and logs private. Download signed APKs from Releases. Read [networking and privacy](docs/HOST.md#networking-and-privacy) before sharing.
- See the [test results](docs/RESULTS.md) for playback, remote navigation, screen wake and QR checks. Multi-room audio synchronization and HDMI latency remain unmeasured.

## Development

[Install guide](INSTALL.md) covers building, signing, identifying the correct TV, in-place updates and returning to an external player. [Testing](docs/TESTING.md) covers the simulator, silent Sendspin streams, emulator reboot checks, upgrade tests and queue recovery.

The build verifies pinned Maven downloads. It uses [ZXing and MiniDNS](app/libs/LICENSE-ZXing.txt), [Java-WebSocket](app/src/main/assets/licenses/Java-WebSocket.txt) and [SLF4J](app/src/main/assets/licenses/SLF4J.txt). The player is an independent implementation of the [Sendspin protocol](https://github.com/Sendspin/spec) for the compatibility transport described above.
