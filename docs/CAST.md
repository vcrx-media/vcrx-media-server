# Google Cast

Sending a film or an episode from the phone app to a Chromecast or a TV with Google Cast. This page says what is built, what Google's pages say, and what is still open.

**What works today:** the server's part only: a ticket that lets a Cast device play one title. The phone app has no Cast button yet.

**Cast is not offline.** The phone and the TV talk over your home network, but a Cast device loads its player page from Google, so casting needs the internet. Watching on the phone, the TV app or the web app does not.

## How the server lets a Cast device in

A Cast device cannot sign in. The phone starts playback as usual, then asks for a ticket: `POST /api/v1/playback/sessions/{session_id}/cast`. The answer holds a web address with a random secret in it, and the phone gives that address to the device.

A ticket:

- opens one playback session: its file or its converted stream, the text subtitles of that file, and that title's pictures. It changes nothing and lists nothing.
- can be asked for only by the sign-in that started the session, and only by an account or a household profile. Invited devices and linked servers are refused.
- works only on the home network. Addresses outside it, and Tailscale's, are refused.
- ends after 12 hours, or when playback stops, an admin stops it, the person signs out, or the account is disabled or may no longer see the title. The server asks again on every request, and every 30 seconds during a long one. An answer still being sent is cut when the ticket ends, also when the TV has stopped reading. If the server cannot check, twice in a row, it cuts the answer too.
- is kept in the server's memory as a hash. A restart ends it, and the phone must ask for a new one.
- is left out of the server's log. A proxy in front of the server keeps a log of its own. The Caddy file that VCRX offers for internet access refuses these addresses, so a Cast device must use the server's home address.

Anyone on the home network who gets hold of the address can watch that one title until the ticket ends. On a server without HTTPS the address crosses the home network unencrypted, as all of VCRX does there.

Pages from other sites may read the ticket addresses (CORS), because the Cast player is a page from Google. No other address of the server allows that. The server names the site that asks, because Google's page says: "Wildcards "*" cannot be used for the Access-Control-Allow-Origin header." ([web sender](https://developers.google.com/cast/docs/web_sender/advanced), last updated 2026-12-14)

`allowed_hosts` needs no change when the phone gives the device the server's IP address, which always passes. A name must be in the list, and the device must be able to look it up.

While the device reads the stream, the server keeps the session open even if the phone is gone. An admin sees it as playing, for up to five minutes after the device last read. It does not guess how far the person watched: the place in the film is saved only when the phone reports it. A device that has read the whole file ahead asks for nothing more, so a session can still close after ten minutes without the phone.

## What Google's pages say

Read on 2026-12-29. Google last updated the registration page on 2026-12-14, streaming protocols on 2024-12-19, and the overview, tracks, media, discovery and terms pages on 2024-09-18.

**Receivers**, the player on the TV ([overview](https://developers.google.com/cast/docs/web_receiver), [registration](https://developers.google.com/cast/docs/registration)):

| | Default | Styled | Custom |
|---|---|---|---|
| Registration | "you do not have to register your application" | needed | needed |
| Cost | none | "The $5 developer account registration fee is non-refundable." | the same |
| Look | Google's, cannot be changed | your own, by CSS | your own page |
| Hosting | Google | Google, with your CSS | you: "when the app is published it has to use HTTPS" |

VCRX uses the default receiver only. Its limits: no VCRX look, and a file's other audio tracks cannot be chosen on the device: "the Styled Media Receiver and Default Media Receiver allow you to use only the text tracks" ([tracks](https://developers.google.com/cast/docs/android_sender/media_tracks)). Another audio track means a new stream from the server.

**Media addresses.** The HTTPS rule above is for receivers. No page was found that says whether the default receiver plays plain `http` from a home server, so that is the first thing to check by hand. HLS and text tracks need CORS, with at least the headers `Content-Type`, `Accept-Encoding` and `Range` ([tracks](https://developers.google.com/cast/docs/android_sender/media_tracks)).

**HLS.** The receiver expects MPEG-TS segments unless the sender says `FMP4` ([streaming protocols](https://developers.google.com/cast/docs/web_receiver/streaming_protocols)). VCRX makes fMP4, so the phone must say so.

**Formats** ([supported media](https://developers.google.com/cast/docs/media)):

| Device | Video |
|---|---|
| Chromecast 1st and 2nd generation | H.264 High to level 4.1, 1080p at 30 or 720p at 60; VP8 |
| Chromecast 3rd generation | H.264 High to 4.2, 1080p at 60; VP8 |
| Chromecast Ultra | as 3rd generation, and HEVC Main and Main10 to 5.1 and VP9, 4K at 60, HDR10 and Dolby Vision |
| Chromecast with Google TV | H.264 to 5.1, HEVC Main and Main10 to 5.1, VP9 profile 2, 4K |
| Google TV Streamer | H.264 to 5.2, HEVC to 5.1, VP9 profile 2, AV1 Main to 5.1, 4K |
| Nest Hub, Nest Hub Max | H.264 High to 4.1 and VP9 to 4.0, 720p |

Containers are MP4, WebM, MPEG-TS, MP3, OGG and WAV. MKV is not among them, so an MKV file has to be repackaged. AC-3 and E-AC-3 are listed for passthrough only. The plan for an unknown device is the safest form: H.264 High up to 1080p with stereo AAC.

**Finding devices** needs the same Wi-Fi network, multicast allowed and client isolation off ([discovery](https://developers.google.com/cast/docs/discovery)).

## Why VCRX speaks to the device itself

The owner chose this on 2026-12-29: the phone app will speak the Cast protocol directly, with no Google library, no Play services and no registration. It is not built yet. What was compared:

| | Google's SDK, through `media3-cast` | Speaking the protocol ourselves (chosen) |
|---|---|---|
| Google Play services on the phone | needed; no Cast without them | not needed |
| Internet on the TV | needed | needed |
| Added code | Google's libraries. Size not measured | ours: finding devices, a TLS connection to port 8009, the messages |
| Upkeep | Google and AndroidX | ours. No promise from Google to keep the protocol as it is was found |
| Security | Google's library handles the connection | ours |
| Licence | the AndroidX part is Apache 2.0; Google's Cast library is closed, under the terms below | the message format is published in Open Screen, under a [BSD 3-clause licence](https://raw.githubusercontent.com/chromium/openscreen/main/LICENSE) |

`media3-cast` starts the default receiver when nothing else is set ([guide](https://developer.android.com/media/media3/cast/create-castplayer)).

Facts on licences and terms, given without a conclusion or legal advice:

- VCRX is AGPL-3.0-or-later. Google's Cast library is not free software.
- [Google Cast SDK Additional Developer Terms of Service](https://developers.google.com/cast/docs/terms) (last updated 2024-09-18):
  - 1.1: "By using the Google Cast SDK, you consent to be bound by these Terms, as well as the Google APIs Terms of Service"
  - 3.2: "You may not use the Google Cast SDK, either directly or by using the contents of the Google Cast SDK, to develop a standalone technology [...] For example, you may not build functionality equivalent to the APIs provided by the Google Cast SDK."
  - 3.3: "You must register your application through the developer console". The registration page says the default receiver needs none.
  - 3.4 and 3.4.2: "Your application (including the sender and receiver elements) utilizing the Google Cast SDK: [...] must not create a means by which applications can cast content to a Cast device without incorporating the Google Cast SDK into their applications;"

## The web app

Not planned. Casting from a web page needs Google's sender script, loaded from Google's servers, in Chrome. The web app loads nothing from the internet, by design.

## To check by hand

No Cast device has played anything from VCRX yet. Once the phone part exists, check on a real device:

1. Plain `http` from the server's IP address plays in the default receiver.
2. A film that plays as it is, and one that is converted (HLS with fMP4 segments).
3. Subtitles show, and still match after a seek in a converted film.
4. Skipping forward and back, pausing for ten minutes, then playing on.
5. The phone locked, out of Wi-Fi range, and with the app closed: the TV plays on.
6. Signing out on the phone stops the TV once it has played what it had already loaded.
7. An older Chromecast gets H.264 and stereo sound from a 4K HEVC film.
