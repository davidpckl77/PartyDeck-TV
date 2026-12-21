# Host a party with PartyDeck

[Installation](../INSTALL.md) · [TV controls](#remote-controls) · [AutoPilot](#autopilot) · [Guest requests](#guest-request-protection) · [Privacy](#networking-and-privacy)

## Connect a TV

To play audio on the same Android TV while keeping the board visible, follow [the TV audio setup](../INSTALL.md#4-connect-music-assistant) before choosing the Party Player below. To control another speaker, leave the built-in player off. For either setup, Guest protection and AutoPilot run while the board or its menus are open. The audio service can stay connected separately.

1. In Music Assistant, open **Settings → Plugins → Party**. For a speaker in the room choose **Venue** and select the player. With **Auto**, the target can change as other rooms start playing.
2. Enable guest access by QR code and allow adding to the queue. Set request limits and link duration to suit the event. See [Party plugin settings](https://www.music-assistant.io/plugins/party/).
3. Select **Find servers** on the TV. The app looks for Music Assistant announcements on the local network for 12 seconds. Choose an address you recognize. Selection fills in the address. It never sends your credentials automatically to a discovered server.
4. If no server appears, choose **Enter IP or URL**. A bare private IPv4 address uses HTTP on port 8095. A custom port works as `IP:port`. You can also enter a full origin such as `http://musicassistant.local:8095` or `https://music.example.org`. Use HTTP only on a trusted LAN. A proxy with a URL path is unsupported.
5. Sign in with a Music Assistant local account, or use **Use access token** to paste a token from [Music Assistant → Settings → Profile → Security](https://www.music-assistant.io/settings/profile/). Use a user with permission to control the intended player. You do not need a Home Assistant token.
6. Select **+ Playlist** to append a saved playlist. Start playback if the player is idle. Guests can scan the TV and use **Request** on their phones. Unless remote access or an external address is configured in Music Assistant, their phones must be able to reach the local server.

The QR code opens Music Assistant’s guest page. Music Assistant handles each guest’s request status, wait times and error messages on their phone. The enlarged TV code gives general advice about upcoming and already-played songs when boosts are available.

### If guests have to scan again

Open the link in a regular Safari or Chrome tab. Leave that tab open and return to it between songs. A scanner preview may disappear when the phone locks. On Music Assistant 2.11.1, [the guest page saves the sign-in in the current tab](https://github.com/music-assistant/frontend/blob/2.17.405.post1/src/plugins/auth.ts#L117-L127). A [closed tab](https://developer.mozilla.org/en-US/docs/Web/API/Window/sessionStorage) or a [failed reconnect](https://github.com/music-assistant/frontend/blob/2.17.405.post1/src/App.vue#L644-L662) can require another scan.

The [Party invitation duration](https://www.music-assistant.io/plugins/party/) controls joining. It is separate from the [guest session lifetime](https://github.com/music-assistant/server/blob/2.11.1/music_assistant/controllers/webserver/auth.py#L652-L661) and the TV sign-in. If the same tab repeatedly loses access, note whether Wi-Fi changed or the phone locked, the time and the exact message. Avoid sharing the link or a screenshot of the code.

### Keep a dedicated TV signed in for a year

On Android 6+ with secure storage, sign in with a dedicated, limited Music Assistant account. From the main controls press Up and open **Settings → Use 365-day token**. Verify the username and server, then select **Create token**. Cancel leaves the session unchanged. The Guest role cannot issue long-lived tokens.

PartyDeck requests a token for that same user and checks the account and server-reported expiry. It saves the token encrypted on the TV and reads it back before ending the old session. Settings shows the expiry date in UTC. The token does not renew automatically. Sign in again when it expires. **Sign out** clears the saved token and asks Music Assistant to revoke it. If the TV goes offline or is lost, revoke the entry named **PartyDeck TV** followed by its short identifier in the account's security settings. A token pasted manually remains under your control.

### TV layout

**Automatic** is the default for new installations and for TVs that previously used the full screen. A TV that had a fixed compact layout keeps that selection after an upgrade. To change it, open **Settings → Display** on that TV. In compact view, press Up while the guest QR is selected to reach the same menu.

- **Automatic** uses the full screen unless a compatible local score overlay reports a visible match. It can check again if the overlay closes unexpectedly.
- **Full screen** keeps the full music board visible.
- The fixed compact option keeps the music board in the middle of the TV until you change the setting.

Switching layouts leaves playback alone. The queue keeps the page you’re reading when it’s still available. An enlarged invitation stays open. If a layout change happens in a menu, PartyDeck applies it when you return to the board.

## Remote controls

| Action | How to use it |
| --- | --- |
| Play or pause | Highlight the center button and press OK. The focused button is mint green. |
| Previous or next | Use the directional pad to select either side button and press OK. The app also handles media keys when delivered to it. |
| Add a playlist | Choose **+ Playlist** and confirm. PartyDeck asks the server to append, preserving the queue. |
| View the queue | Choose **View queue** to see the current song and its page of six tracks. **Current**, **Request** and **Boosted** update while you browse. Use the page buttons or press Back to return. |
| Enlarge the invitation | Select the QR panel. When boosts are enabled, the screen explains what to do if a song is already queued or has played. Press Back to return. |
| Rediscover older songs | Open Settings and press Up for **Smart Mix**. Browse the preview or choose **New mix**. |
| Keep music playing | Open **Settings → AutoPilot**. Choose a mode, then confirm **Start AutoPilot**. |
| Put the current background music on standby | Highlight a mode in **Settings → AutoPilot**. Choose **Start fresh** and review the counts before confirming. |
| Return to an active Endless Mix | Select **Settings → AutoPilot → Endless Mix**. Already queued songs stay in place. |
| Review or clear TV listening history | Open **Settings → AutoPilot → View history**. Clearing requires confirmation. |
| See the night's songs | Open **Settings → Party memory**, choose a party and press OK. Use **Save playlist** to keep it in Music Assistant. |
| Reset early skips | Select **Settings → Party memory → Reset skips**. |
| Keep guest requests | Open **Settings → Save requests** and confirm. Turn saving off with **Saving requests → Stop saving**. |
| Guest request protection | Always active during playback while PartyDeck is open, including menus and the enlarged QR screen. |
| Switch servers | Press Up from the playback controls, open Settings, sign out and choose a new server. |

[Previous follows Music Assistant's five-second rule](https://github.com/music-assistant/server/blob/2.11.0/music_assistant/controllers/player_queues/controller.py#L1199-L1222). After five seconds it restarts the song. Press Previous again within five seconds to go back one track.

PartyDeck checks the player, queue, current song and playback state again before a delayed remote command. If the song or playback state changed while the command was waiting, the TV refreshes and you can try again. The center button sends the specific Play or Pause action shown on screen so a delayed Pause cannot restart music.

**Starting…** or **Pausing…** appears as soon as the board accepts your press. While the player catches up, PartyDeck checks its status and ignores duplicate Play/Pause presses. If the player still reports the old state after about 12 seconds of checking, you’ll see a reminder to check the player. A lost reply never triggers an automatic second command. QR codes are prepared in the background so you can use the remote while the invite loads.

### TV display updates

PartyDeck continues to check Music Assistant every four seconds while the app is open. Each response updates the playback clock and queue data. The TV changes only the text, images, badges and controls whose visible values have changed. A later boost, corrected duration or new album cover can appear even when the queue item ID stays the same.

During playback the clock wakes for the next displayed second. One view draws the elapsed digits and progress bar together. It reuses the digits without laying out a text label on each tick. A paused or idle screen has no repeating clock timer, but a seek or duration correction still updates the display. Screen readers can query the elapsed time without a new announcement every second. A guest notification can still clear after 6.5 seconds. The default record sleeve is drawn once in the background while the app opens.

### AutoPilot

AutoPilot starts off. From the party controls, press Up and OK for Settings. Press Up, Right twice and OK for AutoPilot. Moving across the four cards previews the target proportions. Press OK to focus **Start AutoPilot** or **Apply mode**, then OK again to confirm. The player must already be playing a track. Starting AutoPilot never starts playback, skips music or clears the queue.

| Mode | Forgotten favorites | Other songs last heard 14+ days ago | YouTube Music | Past requests | Unknown date |
| --- | ---: | ---: | ---: | ---: | ---: |
| Social | 35% | 25% | 15% | 15% | 10% |
| Chill | 45% | 30% | 10% | 10% | 5% |
| Party | 20% | 15% | 20% | 40% | 5% |
| Surprise Me | 15% | 35% | 15% | 5% | 30% |

These targets run over a 20-song rotation. A forgotten favorite has a favorite flag or at least two library plays or two TV plays, with the latest known play at least 180 days ago. A song can fill only one category. Prior requests take precedence over YouTube, then play dates. Chill favors genres such as ambient and acoustic. Party favors dance and similar tags. No tempo analysis is required. Missing dates mean the play history is unknown.

AutoPilot uses the Smart Mix catalog below, plus up to 600 entries from this account’s built-in **PartyDeck Requests** playlist if available. It needs no library write permission. It skips the queue, sampled Replay Mix, and songs played in the last 14 days. When possible it spaces artists by ten intervening songs, including the songs before the insertion point. Older alternatives fill shortages first. Guests can still request any track accepted by Music Assistant.

#### Start fresh with AutoPilot

Use **Start fresh** when there are plenty of songs queued but you want new picks after the guests. Highlight a mode such as **Social**, press Down, then Right three times and OK. The preview counts boosts, other requests, fresh picks and songs going on standby. **Cancel** has focus by default. Press Right and OK to confirm.

PartyDeck reads the entire queue in pages of 150 and leaves played, current and buffered songs in place. The remaining songs play in this order.

1. Boosts in their current order.
2. Other guest requests in their current order, including separate requests for the same recording.
3. Up to ten new AutoPilot picks.
4. The previous background songs in their original order.

Standby songs stay in Music Assistant and count toward the queue total. PartyDeck follows individual queue IDs, including verified guest copies. It never clears the queue or deletes a song to make space. A paused player stays paused. Start fresh leaves saved playlists, listening history and volume alone.

With PartyDeck open and playback running, AutoPilot looks for the first standby song among the next three tracks. When four or fewer songs remain before standby, it can add another batch. It scans the entire queue for new boosts and requests, even if several standby songs gained boosts near the end. The TV remembers standby IDs across restarts with a saved session. **History only** or **Turn off** ends these refills. Everything already queued can still play, including the old songs.

Use an ordinary queue with a current track, shuffle, repeat and server Autoplay off, and room for ten songs under the 3,000-entry limit. Start fresh declines plans requiring more than 64 moves. For a dynamic Endless Mix, use **Start AutoPilot** for one pick at a time.

PartyDeck checks the preview against the queue again before adding songs. A change at this point cancels the operation. If a temporary network error interrupts a full queue scan, PartyDeck checks the player and playback position, then retries the scan once from the first page. Once additions or moves begin, a phone edit or lost reply can leave some changes in place. If **Check queue** appears, review **View queue** before starting again. PartyDeck stops without undoing moves or resending the batch.

#### Deep Search

AutoPilot can pick a recording again exactly 14 days after its latest known play. It can also pick tracks with unknown dates. It checks a 20-song rotation for at least 11 artists. If the rotation is short or too few artists are available, PartyDeck reads up to three extra pages of 150 tracks each from the random library sample, Liked Music and My Supermix. If only YouTube picks are missing, it looks deeper in those two playlists. Deep Search uses the sources already visible to the Music Assistant account.

Each page can reveal a different version of a song or a newer play date. PartyDeck checks the combined results and keeps the same 14-day cutoff even when there are too few songs to fill a batch. If every match played recently, the TV explains the wait. AutoPilot checks again in a minute. You can add a playlist manually at any time.

#### Skip learning

When AutoPilot is choosing songs, pressing **Next** on the TV early in one of its verified picks puts that recording on hold. The press must come before 30 seconds and before the halfway point. PartyDeck checks for a different playing item on the same queue within 12 seconds. A failed command, unknown duration, normal track change, phone skip, guest request or boost does not teach it a skip.

The first hold lasts 7 days, the second 30 days and subsequent holds 60 days. A counted listen clears the song's skip penalty across matched sources. The usual recent-play filter still applies. After 90 days without another skip the next one starts at 7 days. **Reset skips** clears all these preferences. Up to 256 songs and 256 verified queue item IDs are kept on this TV. Guest requests always bypass these holds.

#### Switching between AutoPilot and Endless Mix

- **Ordinary queue** — AutoPilot adds up to ten songs when four or fewer remain. It waits during pause, repeat, shuffle or Music Assistant Autoplay. Choose **History only** to record plays without filling the queue.
- **[Endless Mix](https://www.music-assistant.io/usage/#endless-mix)** — Load an existing mix from **+ Playlist** or Music Assistant. When playback changes from an ordinary queue to a dynamic queue, AutoPilot hands selection back to the server. On a dynamic queue, choose an AutoPilot mode to take over. PartyDeck uses [Play next](https://github.com/music-assistant/server/blob/2.11.0/music_assistant/controllers/player_queues/queue_loader.py#L250-L270) for **one** background pick at a time. It waits for pending guest requests and respects the buffer. The server’s original mix stays behind the pick.
- **Switch back** — Choose **Endless Mix** instead of a mode. PartyDeck stops picking songs and continues recording plays. The next song already lined up can play through. **Turn off** stops both selection and recording, keeping the saved history. Guest protection and request saving have separate controls.

The switch uses the queue’s [is_dynamic flag](https://github.com/music-assistant/models/blob/1.1.264/music_assistant_models/player_queue.py#L78-L103). Other dynamic sources use the same control. An external automation that keeps appending to an ordinary playlist is indistinguishable from manual additions.

Selection runs only while the app is open, on the chosen player and queue. Music Assistant keeps playing if you close the app. AutoPilot waits above 2,990 queue entries. The app rechecks the queue before writing and checks for the chosen songs afterward.

When a phone request arrives just as AutoPilot queues a pick on an Endless Mix, the TV checks for guest tracks behind its own pick. If the player, buffer, guest group and original next track are still identifiable, it moves only the AutoPilot pick behind the guests. Audio already buffered may still play first. If a refill or move cannot be confirmed, **AutoPilot · Check queue** appears on the party screen. Review **View queue** and then select a mode in **Settings → AutoPilot** and confirm **Start again**. The app never blindly resends an unconfirmed batch.

#### Listening history

While AutoPilot, Endless Mix tracking or History only is enabled, the TV counts a play after 30 seconds of observed progress or half the track for shorter songs. Queuing, quick skips, pauses, large seeks, disconnected intervals and time away from PartyDeck do not earn listening time. Very brief plays can fall between four-second polls. PartyDeck cannot import everything heard directly in the YouTube Music app.

The last 3,000 observed plays stay in private app storage on a TV with a saved session. Each includes title, artist, source, identifier and play time. If Music Assistant cannot identify a unique provider, the source appears as **Library**. Smart Mix also filters recent TV plays. Matching uses the track URI and normalized lead artist and title, so some editions may merge or spelling differences may slip through. Signing out or session expiry clears history and mode preferences. Without a saved session, both last only while the app runs. Clearing listening history leaves playlists and Music Assistant history intact.

#### Party memory

Recaps start automatically with a counted play while listening history is enabled. This works in AutoPilot, History only and while tracking an active Endless Mix. A different player, room or queue, or two hours between counted plays, starts a new party. **End party** closes the recap while music keeps playing. The next counted song starts a new recap.

Open **Settings → Party memory** to see up to 24 parties and 3,000 plays total. Each recap shows the play order, times, sources, requests and boosts without guest identities. A boost counts as a request. Reopen a recap to see new plays. **Forget party** removes that recap and leaves listening history intact. **Clear history** also removes all recaps and learned skips. Signing out or session expiry clears these on the TV. Without a saved session they last only while the app runs.

**Save playlist** asks for confirmation and needs library write permission. It creates a built-in Music Assistant playlist named with the party's local start time and a short ID. It keeps the first playable copy of each matched song in order, skipping missing track links. Saving again checks the existing owned playlist and adds only missing songs. The TV checks for the saved tracks even after a lost reply. Open **+ Playlist** to play it later. The separate **PartyDeck Requests** playlist is unchanged. Deleting local history or recaps leaves saved playlists in Music Assistant.

### Smart Mix

**Rediscover** previews up to 100 songs. Only confirming **Add to queue → Add songs** appends that batch. The preview never starts playback. **New mix** excludes the previous preview. On TVs with a saved session, the last 300 Smart Mix selections sent to the queue stay out of future mixes. Their titles, artists and URIs stay in private TV preferences until sign-out or session expiry.

When enough songs are available, the mix aims for 85 tracks last played at least 14 days ago and 15 with unknown dates. Longer absences carry extra weight at 90 and 180 days. The app favors ten intervening tracks per artist, fills shortages from the other eligible group, and labels missing dates **Unknown**. It skips known plays from the past 14 days, songs in the queue and the sampled YouTube Replay Mix. A guest can still request any song the Party plugin accepts.

When all matches played within the last 14 days, the preview explains how to hear one sooner. If other filters also ruled out songs, it explains those separately. The 14-day rule governs PartyDeck picks. Music Assistant handles guest requests, boosts, skips and messages on guests’ phones. Guests can boost an upcoming track. Once it starts playing, they can choose a different upcoming song.

Music Assistant's [library play dates](https://github.com/music-assistant/server/blob/2.11.0/music_assistant/controllers/music/controller.py#L2172-L2185) reflect recorded plays across the library. The app also checks recent track IDs for the TV account. YouTube Music's Replay Mix is a proxy for recent favorites. PartyDeck has no complete history of what you heard in the YouTube app. It compares track URIs and normalized lead artist and title, including common live and remaster suffixes. This can group different versions or miss different spellings.

The preview reads bounded samples of up to 600 older library tracks, 150 random library tracks, 150 each from **Liked Music (YouTube Music)** and **My Supermix (YouTube Music)**, and up to 600 exclusions from **Replay Mix (YouTube Music)**. YouTube playlists are recognized by those library names. It checks up to 150 recent account entries and scans recent dated library rows. For queues over 3,000 tracks or when the recent library scan reaches 1,800 tracks without finding its cutoff, the preview stops.

### PartyDeck Requests

Saving is off by default. The first confirmation creates **PartyDeck Requests** in Music Assistant's built-in library or reuses that account's own built-in playlist of the same name. [New playlists are shared with non-guest members](https://github.com/music-assistant/server/blob/2.11.0/music_assistant/controllers/music/media/playlists.py#L951-L961). The TV account needs `library.write`, which also permits other library changes. The app never grants that permission and does not write to a YouTube playlist. Existing queue control and Smart Mix previews work without it.

While PartyDeck is open, it watches for newly tagged guest tracks and boosts, including verified arrivals misplaced at position 501. The first observation on opening or changing queues sets a baseline. Regular background tracks and untagged recovery copies stay out. A duplicate guest request can still play but is saved only once. To play your saved requests later, use **+ Playlist**.

The observer checks the current track and next 64 tracks plus at most 33 rows near position 501. It can miss changes outside those windows, during outages or while the TV sleeps. Saves run in the server's background. PartyDeck checks the playlist for confirmation and avoids repeating a write after a lost reply. Pending confirmations are in memory only. A missing or changed destination, denied permission or a playlist of more than 5,000 entries turns saving off. Stopping saves or signing out leaves the playlist in Music Assistant.

### Guest request protection

**Use one PartyDeck TV per player.** Protection runs automatically every four seconds while the signed-in app is in the foreground, including Settings, playlist selection, the queue, and the enlarged QR screen. It cannot monitor a sleeping TV or a closed app. The TV account needs normal queue read and control access. A custom Music Assistant role with the default permissions and a filter for the venue player is sufficient when the music sources are shared with that account.

Music Assistant 2.11.0 can accept a phone request and put it at song 501 even when playback has already passed that position. The [Party plugin](https://github.com/music-assistant/server/blob/2.11.0/music_assistant/providers/party/__init__.py#L1002-L1062) uses the [default 500-song page](https://github.com/music-assistant/server/blob/2.11.0/music_assistant/controllers/player_queues/controller.py#L528-L538) when deciding where to insert.

Protection starts once PartyDeck has observed playback at song 501 or later. It remembers the entry at position 501. When new guest entries push that entry and the playing position back, it checks the player, queue, track IDs, and buffered position before acting. It ignores historical requests on first observation and does not scan a whole playlist on each poll.

Music Assistant [locks past entries](https://github.com/music-assistant/server/blob/2.11.0/music_assistant/controllers/player_queues/controller.py#L974-L1001). PartyDeck uses [Play next](https://github.com/music-assistant/server/blob/2.11.0/music_assistant/controllers/player_queues/queue_loader.py#L263-L282) to insert fresh copies after buffered audio. If a new arrival matches the URI of the first ordinary song after guests, PartyDeck gives that existing entry a guest badge on the TV. A boost can move that entry ahead of ordinary requests without adding a second playable copy. Originals remain in history and can play on repeat-all. A boost or request rejected by the server never enters the queue and cannot be recovered.

Protection covers new track requests during active playback, up to 32 arrivals between polls and a priority section of 64. It skips uncertain changes, the last playing track, and items it cannot identify safely. A timeout or partial write can mean some songs have already been queued. Check the queue if warned. PartyDeck never blindly repeats a recovery write.

A later boost for a pending guest song with the same track URI moves the first eligible copy ahead of ordinary requests. Its queue ID stays the same. Earlier boosts and buffered songs keep their places.

If Music Assistant may have inserted an untagged guest copy but PartyDeck cannot verify it, AutoPilot waits. With a saved session, the TV remembers the ID of the song that was due next, even after restart. Selection can resume once PartyDeck sees that song or the last song playing. Removing that song or skipping past it while the TV is offline can extend the wait. The hold is specific to the player and queue.

### Networking and privacy

- Discovery starts with Android DNS-SD for `_mass._tcp.`. If no server appears after 1.8 seconds, PartyDeck also sends up to two [one-shot mDNS questions](https://www.rfc-editor.org/rfc/rfc6762.html#section-5.1) for that service. Servers reply directly to a temporary UDP port. The fallback checks that the service, host and private IPv4 sender match. It never scans a range of addresses.
- Android 6+ uses the active Wi-Fi or Ethernet interface for those questions, skipping the fallback on VPN or cellular connections. Android 5 uses the system route. Both discovery methods still need local multicast queries to reach the server. Network isolation, VLANs and filtering can prevent discovery even when the server is reachable by IP.
- Check the selected address. Announcements and the initial `/info` compatibility check cannot authenticate the server. Use HTTPS with a trusted certificate for transport protection. Local HTTP is unencrypted.
- The TV remembers the last address. Sign-in persists automatically with an encrypted session token through Android Keystore on supported Android 6+ devices. If the Keystore is unavailable, including Android 5, the session stays in memory only. PartyDeck never saves passwords. To retain request priority when reopening the app, a saved session also keeps up to 256 recovered queue item IDs and boost flags for the player in private app preferences. Sign-out clears the token and badges.
- With a regular TV account and password, [Music Assistant 2.11.0](https://github.com/music-assistant/server/blob/2.11.0/music_assistant/controllers/webserver/auth.py#L638-L666) allows 30 days of inactivity and up to 90 days from sign-in. [Using the app renews the inactivity window](https://github.com/music-assistant/server/blob/2.11.0/music_assistant/controllers/webserver/auth.py#L2536-L2565). Signing out clears the saved session and asks Music Assistant to revoke it. Pasted long-lived tokens remain valid until they expire or are revoked in Music Assistant.
- The QR code is generated locally from the server's guest link. Treat it as an invitation. Disable guest access in the Party plugin to end guest access.
- PartyDeck keeps the party board, queue and enlarged QR awake, even when music is paused. This prevents Android’s idle timeout while the app is in front. A TV or receiver can still send HDMI standby. Exit after use to avoid leaving a static image on screen indefinitely.
- No Home Assistant automations, helpers, dashboards or additional servers are required.
