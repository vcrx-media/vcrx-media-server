# Google Cast

Sending a film or an episode from the phone app to a Chromecast or a TV with Google Cast. This page says what is built, what Google's pages say, and what is still open.

**What works today:** the server's part, a ticket that lets a Cast device play one title, and the phone's part that talks to a Cast device. The phone app has no Cast button yet, and no real Cast device has been used.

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

While the device reads the stream, the server keeps the session open even if the phone is gone. An admin sees it as playing, for up to five minutes after the device last read. It does not guess how far the person watched: the place in the film is saved only when the phone reports it. A device that has read the whole file ahead asks for nothing more, so a session can still close after ten minutes without the phone. While the film is paused, the phone says so again every two minutes, which keeps the session and its ticket open.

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

## How the phone talks to the device

The code is in `android/app/src/main/kotlin/io/github/pete_builds/vcrx/mobile/cast`. It opens Google's default player on the device, gives it the ticket's address, and then sends play, pause, seek, subtitles, volume and stop.

**Limits it keeps.** It connects only to an address on the home network that is not the phone's own, and checks that again just before it connects. It leaves out IPv6 addresses that work on one link only (`fe80::`). A message may be 64 KiB at most. Sending a request and its answer may take 10 seconds together, opening the player 30, and a device that says nothing for 15 seconds is given up. It reads only the fields it uses, and takes an answer only from where the question went.

**What the device is asked to play.** H.264 up to 1080p at 30 pictures a second with stereo AAC, unless the device names a model that is known to do more. Surround sound is converted to stereo for every model. HEVC is asked for in 8 bits only, so 10-bit HEVC, which HDR films use, is converted to normal colour for every model too: the phone cannot see whether the TV behind the device shows HDR. The names that models give themselves were not found in Google's pages, so the list of names needs a check by hand; a name that is not in the list gets the safe form.

**Another phone on the same device.** It may join the same player and put its own film there. The phone knows its own film by the number the device gave when it took it. When another film plays, casting ends here: its place is never saved as ours, and nothing sent from here acts on it.

**A long pause.** The server lets go of a converted stream two minutes after it was last read, and a paused device reads nothing. After a pause of more than 90 seconds the device must be given the stream again, from the same place, as the web player does. The phone does that when the person plays on, here or with the TV's own remote. A film that the device plays from the file itself just plays on.

**What that costs.** A 4K HDR film is converted on the server, also for a device that could play it as it is. On a server that converts on its processor this may be too slow to watch. It has not been measured yet. The way out later is to ask for 10-bit HEVC on the models that take it, once it is known what each of them does on a TV without HDR.

**Progress.** The phone reports the place in the film while it is connected. When it loses the device or is closed, the device plays on, and what it plays until the phone is back is not reported. The place then stays where the phone last saw it.

**When the connection is lost.** The phone tries four times, after 1, 3, 10 and 30 seconds, and then waits until the person asks. It takes up only the player it opened itself. When another player runs in its place, casting ends here and the saved place stays where the phone last knew it. While the connection is lost a move is refused, and a move that was cut off is made when the connection is back. The phone cannot stop the device then; ending the session ends its ticket.

**The next episode.** The phone decides, never the device. When the device says that an episode is finished, that is only a hint.

- The phone counts the time it knows the episode was playing. Paused time, waiting for data and a jump made on the TV do not count. A jump made on this phone does.
- When its own count comes within 15 seconds of the server's length, Up next counts down and the next episode starts. Cancel stops it.
- When it cannot be sure, it asks: the count is short, the phone slept, the connection was lost at any time in this episode, or the length the device gives differs from the server's.
- It opens only the episode that the server names as the next one, and once for each ending, however often the device says "finished".

Whether it goes on by itself, and after how many seconds, follows the TV app's rule and defaults (on, 10 seconds). The phone keeps its own two values, for casting only.

**Signing out** ends casting, and so does another person's sign-in or profile on this phone.

**Audio and subtitles.** For a title that the server converts, another audio track can be chosen: the stream starts again from the same place with that track. When the device plays the file itself only its default track plays, because Google's player offers no choice. When the subtitles cannot be turned on again after a move, the film plays on without them and the phone says so. An embedded subtitle that is not ready when the title starts is not offered for that start.

**Where the protocol comes from.** It was written from these pages, not from another project's code:

- The message format: [cast_channel.proto](https://chromium.googlesource.com/openscreen/+/refs/heads/main/cast/common/channel/proto/cast_channel.proto) in Open Screen (BSD 3-clause).
- Opening and stopping a player, connecting to it, and answering a PING: Open Screen's [streaming session protocol](https://chromium.googlesource.com/openscreen/+/refs/heads/main/cast/protocol/streaming_session_protocol.md). Finding devices: its [protocol flow](https://chromium.googlesource.com/openscreen/+/refs/heads/main/cast/docs/protocol_flow.md).
- Playing: Google's [media messages](https://developers.google.com/cast/docs/media/messages).
- The four length bytes before each message, and a PING about every 5 seconds: the README of [node-castv2](https://github.com/thibauts/node-castv2), which describes what its author saw. Google does not publish this. The 64 KiB limit too is known only from other projects.

**Not done: checking that the device is a real Cast device.** Only the format of that check is published, not the method. Open Screen's document calls it needed before anything else, so a device might refuse a phone that skips it. That is for the check by hand. What a false device could do is in [SECURITY-AND-PRIVACY.md](SECURITY-AND-PRIVACY.md).

**Known risk: Google can change this.** No promise from Google was found that the protocol stays as it is. If it changes, casting stops working until VCRX is updated. The phone then says what failed ("The Cast device did not answer", for example), and nothing else in the app depends on it: the code runs only when someone casts.

## Why VCRX speaks to the device itself

The owner chose this on 2026-12-29: the phone app speaks the Cast protocol directly, with no Google library, no Play services and no registration. What was compared:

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

## The first check, and what happens if devices refuse

The largest open question is whether a real device accepts a phone that skips Google's identity check. A debug build of the phone app has a second icon, **VCRX Cast check**, that answers it in under a minute. It is not in a release build.

1. Install the debug build, open it and sign in with the server's home address. Then open **VCRX Cast check**.
2. Pick the device and a title. The list shows the model name that each device gives itself.
3. Press **Start the check**. It plays the title for ten seconds and stops it. The saved place does not change.
4. Read the first line, and select and copy all of it to pass it on. The lines hold no ticket and no address.

| Answer | Meaning |
|---|---|
| NOT REACHED | Nothing answered. It says nothing about the identity check |
| REFUSED at step 2 | The device would not make a private connection |
| REFUSED at step 3 | It ended the connection or stayed silent at the first question. This is what the missing check is expected to look like |
| REFUSED at step 4 | It answered, but would not open its player. The lines below give its reason |
| ACCEPTED | The check is not needed. The text says whether the title played, and if not, what failed |

**If real devices refuse:**

1. The Cast button is not released. Nothing else in VCRX depends on it.
2. Try a second model, and the same device after a restart, to know whether all of them refuse.
3. The owner then chooses:
   - Send the question of the identity check in its published format, without judging the answer. This may be enough for the device, and the phone still would not know who answered.
   - Do the full check. Its method is only in Open Screen's source code (BSD 3-clause), so that code would have to be read, and this page would name it.
   - Use Google's library, with Play services and the terms below.
   - Leave Cast out. A Google TV device can run the VCRX TV app, and the phone remote controls it.

VCRX will not pretend to be another app, or copy another app's keys, to get in.

## To check by hand

No Cast device has played anything from VCRX yet. Once the phone app has a Cast button, check on a real device:

1. **VCRX Cast check** says ACCEPTED (see above). Do this first.
2. Plain `http` from the server's IP address plays in the default receiver.
3. A film that plays as it is, and one that is converted (HLS with fMP4 segments).
4. Subtitles show, and still match after a seek in a converted film.
5. Skipping forward and back, pausing for ten minutes, then playing on.
6. The phone locked, out of Wi-Fi range, and with the app closed: the TV plays on.
7. Signing out on the phone stops the TV once it has played what it had already loaded.
8. An older Chromecast gets H.264 and stereo sound from a 4K HEVC film.
9. The names that each model gives itself.
