# PartyDeck 1.9.1 test results

## Sendspin volume and upgrades

Two Android TV devices received the [same signed APK](https://github.com/davidpckl77/PartyDeck-TV/releases/tag/v1.9.1-dev) as in-place updates. Both retained the signed-in board and their individual Sendspin players. Each played music separately and crossed a track boundary. Both were idle at the final check.

| Device | Upgraded from | Active 48 kHz stereo samples | Reported buffer underruns | Listening check |
| --- | --- | ---: | ---: | --- |
| Chromecast with Google TV | 1.8.1-dev | 51 | 0 | Music heard through the receiver |
| onn. Full HD Streaming Device | 1.9.0-dev | 125 | 0 | HDMI signal measured, no sound heard from the second TV |

The Chromecast ran at 100%. The onn. player went from 22% to 100% in steps. At 100% both devices reported 0 dB track gain on both channels. The meters show digital output. They cannot verify speaker volume or the path from the TV to a receiver.

Both boards controlled the same Party player. We tested the second player directly from Music Assistant. The receiver stayed on the Chromecast input. For a listening check, [verify the output and start with the physical volume low](../INSTALL.md#5-verify-before-guests-arrive).

### Emulator checks

New players reported 100% after opt-in. Upgrade tests preserved mute, deliberate 0%, 2% and 100% settings, and the previous effective level on a capped player. A subsequent volume change persisted. A nonzero test signal verified gain changes in the Android mixer with host audio disabled. The navigation tests covered both layouts, the queue and QR with 814 simulated tracks. See the [test instructions](TESTING.md).

## Earlier 1.9.0-dev results

### Automatic layout during playback

The [1.9.0-dev release](https://github.com/davidpckl77/PartyDeck-TV/releases/tag/v1.9.0-dev) was installed over 1.8.1-dev on an Android 14 TV stick at 1080p. The saved TV login still worked. The same device played music over built-in Sendspin and displayed the music board and a compatible score overlay.

| Check | Observation |
| --- | --- |
| Waiting for a match | PartyDeck stayed full screen with the overlay service running. |
| Score appeared | The board changed to compact without reopening the app. Both queue pages, the enlarged QR and the remote controls fit between the score graphics. |
| Score cleared | The full music board returned without a remote press. Focus stayed on the QR button. |
| Guest access | The compact board, enlarged invitation and restored board all produced readable QR codes. |
| Playback | All 111 samples had an active 48 kHz audio stream and screen hold. Android reported no buffer underruns. The test included a track change. |

This was one live run of about four minutes. The samples cannot establish audible quality or exact transition latency. Results vary with the TV and network.

On a separate 1080p Android 15 emulator, the queue stayed on page two through a layout change. The enlarged QR stayed open across both changes, and all 13 screenshots decoded to the same test invitation. The board recovered after the overlay process ended. Standalone checks with no companion app also passed with an 814-song queue, both fixed layouts and three decoded guest codes.

## Earlier 1.8.1-dev results

The measurements below compare versions 1.8.0 and 1.8.1. They predate Automatic mode.

**The queue stayed awake on all eight visits in 1.8.1.** Version 1.8.0 released the screen hold on all eight. Both builds held the display awake on the main board and enlarged guest invitation.

### Physical TV test

20 December 2026 · onn. Full HD Streaming Device · Android 14 · 1920 × 1080 · built-in Sendspin at 48 kHz

The same stick ran both signed builds, in order, using the same Music Assistant player and continuing its existing queue. Each version opened and closed the queue four times, then the guest code four times, in each layout. No overlay was active. The test checked foreground focus, audio activity and the screen hold. The small and enlarged codes decoded to the same guest link in each run. Live links and screenshots were discarded.

| Layout and action | 1.8.0 first frame | 1.8.1 first frame | 1.8.0 late / drawn | 1.8.1 late / drawn |
| --- | ---: | ---: | ---: | ---: |
| Full screen, open queue | 27.7 ms | 11.6 ms | 5 / 17 | 1 / 8 |
| Full screen, back from queue | 44.0 ms | 17.8 ms | 6 / 10 | 3 / 7 |
| Full screen, enlarge QR | 27.9 ms | 22.2 ms | 8 / 13 | 3 / 6 |
| Full screen, back from QR | 39.0 ms | 16.5 ms | 6 / 10 | 1 / 6 |
| Compact layout, open queue | 21.8 ms | 18.4 ms | 6 / 17 | 3 / 5 |
| Compact layout, back from queue | 42.2 ms | 15.1 ms | 5 / 9 | 1 / 8 |
| Compact layout, enlarge QR | 21.9 ms | 17.3 ms | 6 / 12 | 2 / 6 |
| Compact layout, back from QR | 33.4 ms | 17.6 ms | 5 / 10 | 3 / 8 |
| **All 32 actions** | **34.6 ms** | **16.7 ms** | **47 / 98** | **17 / 54** |

First-frame figures are medians across visits, measured from Android’s intended vsync to frame completion for the first new unflagged frame. Each action had its own graphics counter window ending about 550 ms after the input command returned. The windows include any playback ticks or polling draws. They exclude the earlier D-pad focus steps. The numbers do not measure end-to-end remote response or guarantee a particular frame rate.

The new build drew 45% fewer frames and recorded 64% fewer late frames. The number of actions with at least one late frame fell from 32 to 17. First visits and changes of artwork can still be slower. The new build played through a track transition during the comparison, so the music and artwork were not identical across runs.

### Playback and guest checks

On 1.8.1 the full-screen queue stayed open for 630 seconds without remote input, past Android’s configured 600-second screen timeout. All 132 checks found the window awake and the app’s audio track active. The queue drew four frames, all on time, across two song changes. The invitation still decoded afterward. Across both builds and the guest test, all 187 sampled audio observations showed an active track with zero reported underruns.

Five separate Music Assistant guest sessions joined through the live invitation on one test computer. Each submitted one different song using the guest API. Boosting the fifth and third requests put the requests in order 5, 3, 1, 2, 4 immediately after the current song. Three checks found the same order and the 11 original queue items kept their relative order. The music board showed both boost badges. All five sessions read the same 16-item queue again over fresh connections without another scan. The test clients then signed out.

This checks Android’s audio activity and queue state. It does not measure room acoustics, HDMI latency, or a real phone browser retaining a tab. HDMI standby and external device timers can still switch off the TV.

### Simulated server and emulator checks

- Android 15 at 1080p and Android TV 7.1 at 720p, both layouts, 814 tracks. Checked rapid navigation, delayed responses, a changed current track, live badges, QR replacement and guest access revocation. All 12 generated QR screenshots decoded. A contrast check caught a lingering popup in an earlier build and passed after the status moved into the refresh control.
- An in-place upgrade retained the simulated TV token, playlist and paused Social mode. A new boost was saved. The guest recovery test interrupted a verification read after one successful write and checked for duplicate insertion and incorrect priority.
- The simulated Sendspin stream remained active across page changes. Reconnect and sign-out worked.
- 15 Java suites included 7,680 randomized guest arrivals and 50 simulated party hours. 39 Python tests cover release metadata, queue simulations and frame counter parsing.

See [test instructions](TESTING.md) and [the signed release](https://github.com/davidpckl77/PartyDeck-TV/releases/tag/v1.8.1-dev).
