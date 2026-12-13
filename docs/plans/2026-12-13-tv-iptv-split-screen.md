# TV: IPTV split screen

Asked by Pete, 2026-12-13: two IPTV channels side by side on the Google TV app.

Decided: 50/50 halves, sound follows focus, Right opens the second channel from the player. TV only: the server already tracks live viewers per channel, so one TV can hold two pulls, and each provider's `max_streams` and the server's `live_tv.max_streams` still apply.

## Features

Each one is something you can check with the remote.

1. While a channel plays, Right opens the next channel in the guide beside it, half the screen each. (Slice 1)
2. Left and Right move between the halves. The focused half has a green outline and the sound; the other plays muted. (Slice 1)
3. Up and Down change the channel on the focused half only, and never land on the channel the other half is showing. (Slice 1)
4. OK or Back keeps the focused channel full screen. Back again leaves the player. (Slice 1)
5. When a provider has no free stream, that half says so by the provider's name, and Up and Down reach a channel from the other provider. Right opens, and each half surfs, only channels whose provider has a stream free; each label names its provider when there are two. (Built 2026-12-13: the viewer channel list now carries `provider_id` and `providers` with each limit.)
6. Leaving the player, Home, or the TV sleeping releases both channels on the server. (Slice 1)

## Known limits

- Both halves are one viewer to the server, so they must never share a channel: leaving it from one half would stop the other. `LiveTv.step` skips the channels the other half shows or still holds, and `LiveRequests` (one for the whole app) sends every watch and leave in the order asked, so a leave never lands after a later watch of the same channel. Closing a half gives back a watch still on its way at once, in that order.
- A TV that cannot decode two live streams at once: on Pete's TV (2026-12-13) the left half stopped about 4 s after the right half started, and the server logs show the TV, not the server or the provider, giving the left channel back. A player error in the 4000s (Media3's decoder range) now says so in that half, so the next test on the TV names the cause.
- Confirmed 2026-12-13 from the TV's logcat: `c2.mtk.avc.decoder` fails mid-stream (ERROR_CODE_DECODING_FAILED) on a 1920x1080 H.264 High 4.2 stream when a second 1080p stream starts; pairs with a 720p channel (NFL game feeds, ESPN, ABC, FOX) play. Fix: the second half asks for `size=small`, which the server converts to 960x540 at 30 fps with libx264 as a pull of its own; the kept half returns to full size on OK or Back.
- The emulator smoke does not cover IPTV, so each slice is checked on the TV.
