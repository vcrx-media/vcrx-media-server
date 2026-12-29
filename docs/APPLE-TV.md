# VCRX on Apple TV: the playback trial

The question is the one of [IOS.md](IOS.md), for the TV: can Apple's player play what VCRX serves, and can a remote
work it?

**GO WITH CONDITIONS.** The films play, and the remote works them. Most of the code is the iPhone's. The conditions:

1. **The iPhone app comes first.** It proves the shared code on a real device, and a
   living room can have VCRX already, on Google TV.
2. **Try it on a real Apple TV before more is built.** HDR, Dolby Vision, Atmos and 4K speed are the reasons to own
   one, and a simulator shows none of them.
3. **Subtitles in the server's HLS** (item 21 in [BACKLOG.md](BACKLOG.md)) before Apple's own player is used.

**On hold since 2026-12-29,** like the iPhone app: the owner has not decided on Apple yet. A free Apple account allows
the check on an own Apple TV, and [IOS.md](IOS.md#what-a-free-apple-account-allows) says within which limits. What stays
unknown until then is under "[What a simulator cannot show](#what-a-simulator-cannot-show)".

`ios/VCRXTV/` is a small app that signs in, lists films and plays one. It uses the iPhone trial's player and server
code, in the target `VCRXCore`.

## What was seen

On a simulated Apple TV 4K (3rd generation) with tvOS 26.5, on a GitHub-hosted Mac, against a real VCRX server with
invented films. The test presses the buttons of the remote and nothing else.

| | A film as it is | A converted film |
|---|---|---|
| Plays, picture moves | yes | yes |
| Subtitle file on and off, in step | yes | yes |
| Two clicks to the right, one to the left | yes | yes |
| Pause and play | yes | yes |
| Back closes the choice, then the film | yes | yes |
| App closed, opened again: goes on at the same place | yes | yes |
| Network gone for ten seconds, then the server restarted | not tried on the TV | yes |

Also seen: signing in with a code, HEVC marked `hev1`, and a converted film opened again with
another audio track (nobody listened to it). The pull request
(#350) says which test passed in which run.

## What is shared

Lines of Swift, without blank ones:

| | Lines |
|---|---|
| Shared: player, server, sign-in, capabilities, subtitles, progress, a few small views | 991 |
| iPhone and iPad only: screens | 263 |
| Apple TV only: screens and remote | 307 |
| Apple TV only: the look at Apple's own player | 32 |

So 76 of 100 lines in the TV app are shared. The tests share the part that reads the screen and asks the server.

## The remote and the screen

- Play/Pause pauses and plays. Left and right move 10 seconds back and 30 forward, and clicks in a row add up to
  one move. Down opens the choice of subtitle and audio. Back closes that choice first, then the film.
- **Swiping** should count as the same steps here, because SwiftUI reports a click and a swipe alike. It was not
  tested: Apple's test tools press the remote's buttons only. There is no smooth scrubbing with preview pictures.
- **Apple's own player** gives the info panel, the choice of audio and subtitle, and scrubbing, and Apple asks apps
  not to add gestures to it ([WWDC21](https://developer.apple.com/videos/play/wwdc2021/10191/)). It takes its choices
  from the tracks inside the stream. In
  the trial it offered sound choices over both kinds of film, and no subtitle, because the stream has none in it.

**Recommendation:** use Apple's player on the TV once the server gives a master playlist with subtitle tracks. Until
then keep the app's own screen, because only that shows a subtitle.

## Signing in without a keyboard

The TV asks the server for a code and shows it with a QR code. An admin approves it in VCRX on a phone. This is the
server's existing sign-in for devices; nothing new was made. Only the server's address is typed. The server already
announces itself on the home network (`_vcrx._tcp`), so the app could find it and nothing would be typed at all.

The TV is a user of its own, with the libraries the admin gave it. So a film begun on a phone does not go on at the
same place on the TV. That is so for every TV that signs in with a code.

## What the system may delete

An Apple TV app has 500 KB of storage that stays; anything else may be deleted when the app is not running
([Apple](https://developer.apple.com/library/archive/documentation/General/Conceptual/AppleTV_PG/)). The app keeps
little: the token in the Keychain, and in the small storage the places in films the server has not heard of yet. A
full app can keep posters only as a cache. It cannot promise films to watch offline.

## What an Apple TV plays

Format claims are from Apple's pages for the
[3rd](https://support.apple.com/en-us/111839) and [4th generation](https://support.apple.com/en-us/149359).

| In the file | Apple TV 4K | VCRX has to |
|---|---|---|
| MP4, MOV | yes | nothing |
| MKV, AVI, TS | not listed | repackage into HLS; the picture stays as it is |
| H.264 to 4K at 60 frames, 8-bit | yes | nothing |
| HEVC to 4K at 60 frames, 8 and 10-bit | yes, marked `hvc1` | repackage files marked `hev1` |
| AV1, VP9 | 4th generation only | convert for the 3rd |
| MPEG-2, VC-1 | not listed | convert |
| MPEG-4 Part 2 (DivX, Xvid) | listed as "MPEG-4" for the 4th generation | convert: the app does not claim it |
| AAC, MP3, ALAC, FLAC, Dolby Digital, Dolby Digital Plus with Atmos | yes | nothing |
| DTS, Dolby TrueHD | not listed | convert the sound; Atmos inside TrueHD is lost |
| HDR10, HLG, HDR10+ | yes | nothing |
| Dolby Vision | profile 5; the 4th generation also 8.1 | profile 7, from Blu-ray, is not listed: show its HDR10 part |
| WebVTT subtitles in HLS | the only kind for HLS ([Apple, 5.2](https://developer.apple.com/documentation/http-live-streaming/hls-authoring-specification-for-apple-devices)) | turn SRT and ASS into WebVTT |

The app does not use this table. It asks AVFoundation on the device, and claims nothing it says no to.

## What a simulator cannot show

HDR, Dolby Vision, Atmos, the TV changing its frame rate to the film's, real decoding speed at 4K, HDMI and a sound
system, a swipe on the real remote, the TV going to sleep, and the system deleting files.

By hand on a real Apple TV, once an app can be installed on it (the same choices as in [IOS.md](IOS.md)):

1. Sign in with the code. Switch the TV off and on: still signed in.
2. One MP4 and one MKV: play, subtitle on and off, 30 seconds forward, back, pause for five minutes, Back.
3. A 4K HDR10 film, and one with Dolby Vision: the TV says HDR or Dolby Vision, colours are not grey, ten minutes
   without a jerk.
4. With "Match Content" on: the TV changes to 24 frames for a film.
5. Dolby Digital Plus with Atmos: the sound system says Atmos. A DTS film has sound.
6. Pull the network cable for ten seconds. Restart the server.
7. Put the TV to sleep in mid film and wake it.

## The next slices, if the owner decides to go on

1. **On a real Apple TV,** together with the iPhone app's first slice: the same free account, and the list above.
2. **Finding the server by itself** on the home network, and the films with posters: home, libraries, search.
3. **Apple's own player** once the server has item 21, with its info panel, scrubbing and choices. The app also
   needs its layered icon and a top shelf picture then; it has neither now.

