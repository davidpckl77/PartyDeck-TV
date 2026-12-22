# Testing PartyDeck

Run these commands from the repository root after [building the app](../INSTALL.md#1-build-a-signed-apk-on-windows). Use a disposable emulator for each emulator command. Put the Android SDK platform-tools and the JDK 17 bin directory on PATH. Change `emulator-5554` to your emulator serial. The harness verifies that the target is an emulator and refuses an existing PartyDeck install.

## Display modes

On a clean installation, check that **Settings → Display** has **Automatic** selected and the music board fills the screen. Choose a fixed layout and reopen the app to check the preference. Switch back to **Automatic** and verify that the current song, player and queue are unchanged.

## Queue and QR navigation

Run `python -B tests/emulator.py emulator-5554 --navigation` on a disposable landscape emulator. Both layouts use 814 simulated tracks. The test checks the Android screen hold on the board, queue and QR and its release in Settings. It delays an obsolete page response, edits guest flags without changing track IDs and reopens the queue during a track change while the new rows are still loading. It checks the boost guidance, decodes the original and replacement invites including an escaped query and fragment, and checks the playback write log.

Run `--protection-only` separately to put guest requests and boosts into the wrong positions during a simulated party. The test checks correction and order while Settings, playlists, the queue and enlarged QR are visible. It also drops a verification read after a successful insertion and checks that the app preserves the earlier boost, makes only one insertion and displays the recovered badges.

To measure a locally built APK on API 23+, run `python -B tests/emulator.py emulator-5554 --navigation-profile build/PartyDeck.apk`. Compare the same emulator, resolution and graphics backend, starting each run without PartyDeck installed. The fixture pauses on track 504 to exclude clock ticks. Each layout has four visits per action. The JSON under `.local/<serial>/` separates the first visit from the median of the next three.

The profile measures Android frame completion from the first new intended vsync in each action window. It samples after 550 ms, before checking the UI hierarchy. It excludes remote transport and time before the first frame. Real server latency, an overlay from a separate app and the TV GPU can all change the results.

## Sendspin player

The tests use local fixtures with simulated credentials and a reserved guest URL. All streams except the explicit signal test use digital silence. No real Music Assistant account, receiver or Chromecast is needed. The receiver tests require Android 6+ with working Keystore, an emulated audio output and TCP 8927 free on the emulator. Use a current Android TV image or an Android 15 landscape emulator with a hardware keyboard. Start the emulator with `-no-audio` to disable host audio.

| Command | What it verifies |
| --- | --- |
| `python -B tests/emulator.py emulator-5554 --sendspin-only` | 100% initial level, remote volume and mute, audio across queue and QR navigation, dropped socket, retained level, stable identity, stream end and sign-out |
| `python -B tests/emulator.py emulator-5554 --sendspin-upgrade old.apk` | Upgrade a muted 1.8.1 or 1.9.0 player limited to 2% with a 100% request. Check automatic reconnect, previous effective level and subsequent volume changes. Use a previous APK signed with the same key. |
| `python -B tests/emulator.py emulator-5554 --sendspin-unlimited-upgrade old.apk` | Repeat the upgrade with 100% already allowed. Verify full level survives. Use `--saved-level 2` or `--saved-level 0` to test a quieter player. |
| `python -B tests/emulator.py emulator-5554 --sendspin-signal` | On Android 15 with host audio disabled, send a quiet stereo tone. Check full gain, the old 2% level, a 25% signal and recovery to 100% using Android's mixer. |
| `python -B tests/emulator.py emulator-5554 --sendspin-reboot` | **Reboots that emulator.** Restores the loopback mapping after boot, checks the same player connects without launching the board or issuing Play, then tests a new stream |
| `python -B tests/emulator.py emulator-5554 --sendspin-reference` | Receives eight seconds of silent PCM from the official server library. Requires the optional packages below |

On the Android TV API 25 emulator the reboot test checks audio before opening the board. On API 35+ it checks background registration, opens the board, then tests audio. The Android 15 test image denied audio focus when a stream arrived before the first launch. A visible player in Music Assistant proves registration only.

Silent tests verify transport. The signal test also checks for actual samples at the mixer. Neither establishes that the intended speakers are audible. Before a hardware test verify the selected player, input, mute and low physical volume. Have someone at the speakers confirm music, pause and resume.

For the reference test, use Python 3.12 in an isolated environment. The server binds only to loopback and does not advertise over mDNS.

```powershell
python -m venv .local/spin-venv
& .local/spin-venv/Scripts/python.exe -m pip install 'aiosendspin[server]==14.0.0'
& .local/spin-venv/Scripts/python.exe -B tests/emulator.py emulator-5554 --sendspin-reference
```

The clock and PCM buffer tests are included in the offline loop below. The wire protocol test also needs an Android-compatible JSON library on the desktop JVM.

```powershell
$json = '.local/android-json.jar'
$url = 'https://repo.maven.apache.org/maven2/com/vaadin/external/google/android-json/0.0.20131108.vaadin1/android-json-0.0.20131108.vaadin1.jar'
Invoke-WebRequest -UseBasicParsing -Uri $url -OutFile $json
if ((Get-FileHash $json).Hash -ne 'DFB7BAE2F404CFE0B72B4D23944698CB716B7665171812A0A4D0F5926C0FAC79') { throw 'Unexpected JSON library' }
$src = 'app/src/main/java/app/partydeck'
New-Item -ItemType Directory -Force .local/guard-tests | Out-Null
javac --release 8 -encoding UTF-8 -cp $json -d .local/guard-tests "$src/SpinClock.java" "$src/SpinProtocol.java" tests/SpinProtocolTest.java
java -cp ".local/guard-tests;$json" app.partydeck.SpinProtocolTest
```

## Controller and offline tests

Use Python 3.10+ and the standard library. The unit tests check the fake server's behavior. The emulator suite separately exercises the installed Android app.

Use `--transport-only` on a fresh emulator to test delayed Play and Pause feedback, duplicate presses, an unresponsive player, and a song change while a command is waiting.

Use `--startup-profile path/to/locally-built.apk` on Android 6+ to compare five cold process launches with a saved sign-in and paused queue. Each run checks focus and playback and records launch and frame timings under `.local/`. Use the same emulator image and resolution for each build.

```powershell
python -B -m unittest discover -s tests -v
New-Item -ItemType Directory -Force .local/guard-tests | Out-Null
foreach ($name in 'GuestProtection','SmartMix','RequestObserver','ListenHistory','PilotSelector','PilotGate','FreshQueue','DeepSearch','PartyMemory','SkipLearning','PlaybackTime','SpinClock','SpinBuffer') {
    javac --release 8 -encoding UTF-8 -cp .local/guard-tests -d .local/guard-tests "app/src/main/java/app/partydeck/$name.java" "tests/${name}Test.java"
    java -cp .local/guard-tests "app.partydeck.${name}Test"
}
javac --release 8 -encoding UTF-8 -cp .local/guard-tests -d .local/guard-tests tests/PartyNightTest.java tests/RotationTrial.java
java -cp .local/guard-tests app.partydeck.PartyNightTest
java -cp .local/guard-tests app.partydeck.RotationTrial
python -B tests/emulator.py emulator-5554
```

For the emulator suite, start a fresh disposable Android emulator with a 16:9 landscape display and ADB available. Substitute the actual emulator serial. The script refuses physical devices and existing PartyDeck installations. It installs the local build, starts a loopback-only simulated server, uses a temporary ADB reverse mapping, tests remote controls, playlist ordering, queue pages, access errors and both QR sizes, then stops the app and removes the mapping. Screenshot evidence stays in `.local/`. Use a fresh emulator for each run. Pass `--adb` and `--java` if the tools are outside PATH.

On Android 6+ the emulator suite tests cancelling and confirming a TV token, ending the old session, restarting with the saved token, and checking the expiry date. It then runs the playback checks under that token. The suite also injects guest requests at position 501 on an 814-song queue, checks the upcoming tracks and retained playlist, and tests recovery while browsing Settings, playlists, the queue, and the enlarged QR screen. The standalone Java suite covers 814 and 1,000 songs, a playback transition, locked audio, boosts, repeated requests, changes of player, and lost or partial responses. An endurance test sends 300 requests across 100 playlist transitions, starting with 1,200 tracks.

Use `--mix-only` on the emulator test to run just the Smart Mix and PartyDeck Requests checks. These include a 100-song preview, an explicit append, permission denial, duplicate requests across sources, lost write acknowledgement and opting out.

Use `--pilot-only` for AutoPilot and listening history. The emulator follows two simulated tracks in real time, checks restart persistence on Android 6+, then exercises a paused queue, a different player, a lost response after a successful refill, cross-source exclusions and the switch back to an active Endless Mix. It also injects a boost and a request into an 814-song dynamic queue. For interactive testing use `--scenario autopilot` on the simulator.

Run `python -B tests/emulator.py emulator-5554 --interruptions-only` separately on a fresh emulator. This suite schedules a request and a boost at the instant the server handles Play next. It also interrupts a catalog read, simulates a server outage and changes the mix during a playlist confirmation. Android 6+ checks include a forced stop after a successful write, manual recovery, a guest outside the first 64 upcoming rows and a new pick that the player buffers immediately.

Run `python -B tests/emulator.py emulator-5554 --features-only` on a fresh emulator to check D-pad controls with a simulated server. It puts the only fresh YouTube tracks beyond the first page, skips a verified pick and checks that its local copy stays out of the next refill. It also tests guest boosts, recap persistence on Android 6+, playlist export, lost replies, permission denial, an ownership conflict and clearing local data.

Run these scenarios separately on clean emulators. For manual testing use `--scenario fresh` on the simulator.

- `--fresh-only` begins at song 504 of 814 and checks Cancel, two boosts, two requests for the same song, 306 standby IDs, a late phone boost, a boost matching a queued pick, a second refill and History only. It also changes a guest tag before confirmation and injects a boost during a move.
- `--fresh-faults` checks a paused player, a changed buffer and a lost reply after an append. On Android 6+ it restarts the TV app and checks for a second write.
- `--resilience` drops page four of an 814-song queue during refill verification. It checks one successful read retry, five late boosts and two consecutive read failures with no repeated write.
- `--guest-restart` delays Pause and Next while another controller changes playback. It checks a later boost on a recovered song, a lost Play next reply, the hold across restart and resumption after the guest track.
- `--preview-races` opens Start fresh while a previous refill is checking the queue and simulates a lost response after the first move. It compares every original ID after a restart.

The offline `FreshQueueTest` covers 501 to 3,000 queue entries, 250 randomized refill batches, nine partial appends and 128 interruptions across all 64 move positions. `GuestProtectionTest` simulates 7,680 arrivals in 640 bursts and checks the actual order against an independent model.

For an upgrade test, use a fresh Android 6+ emulator and pass `--upgrade-from path/to/PartyDeck-1.6.2.apk`. Both versions must be locally built with the same signing key. The test sets up a simulated TV token and request playlist, pauses Social mode, installs the current build in place and checks the token, playlist, paused position, mode and a new boosted request. Using a 1.3 APK instead checks that AutoPilot starts off.

The offline `PartyNightTest` uses a simulated clock and eight weekly parties. It checks the actual selector and listening observer across refills, intentional guest repeats, quick skips, library and YouTube copies, and a nearly exhausted catalog. `ListenHistoryTest` also varies poll timing to check pauses, seeking, repeat playback and short clips. Very short clips without sufficient observed progress are deliberately left out of history.

`DeepSearchTest` compares ten weekly parties with 800 automatic picks and 80 guest plays. It runs the same 500 songs under both rules, then adds three simulated YouTube pages containing 315 additional songs. `SkipLearningTest` checks eligibility, interruptions, hold durations, cross-source matches and resets. `PartyMemoryTest` checks grouping, retention, persisted badges, invalid data and removal.

`RotationTrial` is an offline experiment. It uses the same eight guest requests and 80 background slots per simulated week for ten weeks per rule and catalog size. It compares the current 14-day exclusion with hypothetical 30-day and 60-day filters, two 60-day preferences and an expanded sample. The expanded sample assumes each additional page of 150 YouTube tracks contains 105 new songs and 45 duplicates, with up to three extra pages. Music Assistant may return fewer fresh songs in practice. These experimental rules never change the TV settings.

For interactive testing, run `python -B tests/mock_ma.py` and `adb -s emulator-5554 reverse tcp:18195 tcp:18195`. Use `127.0.0.1:18195` with the simulated account `demo` / `demo` or `demo-token`. The test QR uses a reserved .test address. Use `--scenario long-queue` to start at song 504 of 814. Stop the fixture and remove the port mapping when finished.

### Measure TV rendering

Run `python -B tests/emulator.py emulator-5554 --clock-only` on a clean emulator. The test checks actual pixels and accessibility labels across minute and hour boundaries, backward seeks, pause, changed or unknown duration and playback while a server reply is delayed.

For a timing comparison run `python -B tests/emulator.py emulator-5554 --clock-profile path/to/build.apk` with each APK on the same clean Android 6+ emulator. It samples 48 seconds of simulated music and 12 seconds paused. Raw Android frame timestamps and a paused screenshot stay in `.local/<emulator serial>/clock-<version>-<run>.*`. The test reports the median and 90th percentile of the interval from DrawStart to SyncQueued and of the full interval from IntendedVsync to FrameCompleted. The draw interval excludes work done before drawing. Use multiple runs because host load affects frame timing. The clock should continue to draw once per displayed second and settle to zero frames while paused.

Use a disposable Android TV emulator with Android 6 or later and working `dumpsys gfxinfo` counters. Keep the display size, renderer and machine load consistent across builds. Run `python -B tests/emulator.py emulator-5554 --render-profile before` with the baseline APK in `build/PartyDeck.apk`. With a clean app installation and the updated APK, repeat with `--render-profile after`. Use the serial of the same emulator for both runs.

The test records Android frame counter differences over 30 seconds of playback, ten remote focus round trips, and 60 seconds stopped at 0:45. It checks focus at both ends of every trip and counts simulated queue reads. Results and idle screenshots stay in `.local/<emulator serial>/render-before.*` and `render-after.*`. Compare frames per second for navigation because the time spent checking focus can vary. A healthy idle board can draw zero frames while polling continues. The emulator measures app redraws under its own renderer. A physical TV needs a separate frame timing check.

For a fixed-time comparison, use `--focus-profile path/to/locally-built.apk` once per version. This sends the same 20 remote presses in 30 seconds and checks the final focus, leaving the slower focus inspection after each key to the separate rendering test. Results are saved as `render-focus-<version>.json`.

Run `--redraw-only` on a clean emulator to exercise metadata corrections, a paused seek, a duration correction, long titles, new artwork, a boost changing to a regular request, queue rows disappearing and returning, guest notices and QR renewal. The test checks rendered pixels and decodes the invitation using the bundled QR library. All media and links come from the local fixture.

### Test discovery separately

Build the test advertiser with `tests/discovery/build.ps1`. Install it only on a disposable emulator. The test app announces an endpoint and has no login or music service. Do not enter credentials for it.

```powershell
adb -s emulator-5554 install -t .local/Advertiser.apk
adb -s emulator-5554 shell am start -W -n app.partydeck.fixture/.Advertiser --ei port 18195
```

Launch a clean PartyDeck installation, press **Find servers**, and select **PartyDeck Test**. Confirm that the picked address ends with port 18195, then stop the test advertiser with `adb -s emulator-5554 shell am force-stop app.partydeck.fixture`.

To test the fallback alone, start the advertiser with the same command plus `--ez direct true` on a clean emulator. It only answers one-shot questions originating on the emulator for up to one minute. Confirm **Direct Reply** appears, select it, check the IP and port, and stop the fixture.

For a desktop check after building, compile the same Java discovery class used by the app. The first test runs offline with synthetic DNS responses, including a compressed optional NSEC record.

```powershell
New-Item -ItemType Directory -Force .local/discovery-check | Out-Null
$cp = '.local/discovery-check;app/libs/minidns-core-1.1.3.jar'
javac --release 8 -encoding UTF-8 -cp $cp -d .local/discovery-check app/src/main/java/app/partydeck/OneShotDiscovery.java tests/CheckDiscovery.java tests/DiscoveryReplyTest.java
java -cp $cp app.partydeck.DiscoveryReplyTest
```

Optionally run `java -cp $cp app.partydeck.CheckDiscovery` to check the default network or append the Java network interface index as the last argument to test a particular LAN. This sends only discovery questions. A default route pointing to a virtual adapter can miss a server that answers on the physical LAN.

### Read-only server compatibility

```powershell
python -B tests/check_server.py http://musicassistant.local:8095
```

This optional check reads `/info` and `/api-docs/commands.json` from the supplied Music Assistant origin. It compares published names and argument lists for the 20 commands the client uses. It never signs in or executes commands. The check cannot establish user permissions, guest availability or actual playback. Opening a real Party session can cause Music Assistant to issue a guest link, so keep that separate from read-only checks.
