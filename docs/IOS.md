# VCRX on iPhone and iPad: the playback trial

The question: can AVPlayer, Apple's own player, play what VCRX serves, well enough to build an app on?

**GO WITH CONDITIONS.** AVPlayer plays what VCRX serves, as a file and converted. Subtitles, seeking, resume, a cut
network and a restarted server all work, and the server needed no change. The conditions:

1. **Try it on a real iPhone before more is built.** HEVC, HDR and Dolby sound cannot be judged in a simulator. That
   needs a way to install the app, which is a choice for the owner (below).
2. **The server puts subtitles into its HLS** before picture in picture or AirPlay is built. Without that, they show
   a film without its subtitles.

**On hold since 2026-12-29.** The owner has not decided on Apple yet, and there is no paid membership. Nothing more is
built until then. "[What a free Apple account allows](#what-a-free-apple-account-allows)" and "[Not
measured](#not-measured)" are the two parts to decide by.

The app in `ios/` exists to answer that. It signs in by address, lists films and plays one. It is not the start of
the real app: its Swift client is to give way to the shared Kotlin module (PR #322).

## What works, and where it was seen

"Simulator" is a GitHub-hosted Mac: an iPhone 17 and an iPad (A16), both with iOS 26.5. "Mac" is
the app's own player code on a Mac mini. Between the player and the server stands a gate, which cuts the network
and restarts the server. Both used a real VCRX server with invented films.

| | A film as it is (MP4, H.264, AAC) | A converted film (MKV or AC-3, as HLS) |
|---|---|---|
| Plays, picture moves | Simulator, Mac | Simulator, Mac |
| Subtitle file on and off, in step | Simulator, Mac | Simulator, Mac |
| Seek forward and back | Simulator, Mac | Simulator, Mac |
| Resume at the saved place after the app was closed | Simulator, Mac | Simulator, Mac |
| Pause, then play | Simulator, Mac | Simulator, Mac; also for longer than the server keeps the stream (2 minutes) |
| Network gone for ten seconds | Simulator, Mac | Simulator, Mac |
| Server restarted | Simulator, Mac | Simulator, Mac |
| Server needs 8 seconds for the first piece | does not apply | Mac |

Also seen: 10-bit HEVC in MKV, copied into HLS; an old codec turned into H.264; HEVC that a file marks `hev1`; a
picture subtitle, drawn into the film by the server.

What the interruptions look like on the Mac: with the network gone for ten seconds, the film plays on from what it
holds, then waits 5 to 7 seconds and goes on at the same place. A server restart does not stop a film sent as it
is. A converted one shows that it reconnects for about 5 seconds.

GitHub's Macs are slow and stand still at times, so the tests wait long and check places, not speed. The pull
request (#332) says which test passed in which run.

## How the server and AVPlayer fit

- **Asking.** The app sends what the device decodes, in `POST /api/v1/playback/sessions`. It claims a format only
  when AVFoundation says yes for it, AV1 only with a hardware decoder, and HDR only when the screen can show it. It
  claims MP4 and MOV as files, never MKV.
- **Converted films.** `hls_stream` gives a playlist of fragmented MP4 pieces of about 4 seconds. That is the form
  Apple asks for with HEVC ([Apple, 1.5](https://developer.apple.com/documentation/http-live-streaming/hls-authoring-specification-for-apple-devices)).
  A seek asks the server for a new stream. A copied picture starts at the keyframe before the place, so the app
  skips the rest itself.
- **Signing in.** AVPlayer cannot send the app's token as a header in a supported way. It sends the server's own
  `vcrx_session` cookie, for the server's address alone. The token is in the Keychain.
- **Progress.** The same events as the other apps: start, heartbeat, pause, seek, stop.

## What does not work, or only just

- **Subtitles are drawn by the app.** AVPlayer cannot add a subtitle file to a film. The server's HLS has no
  subtitle track in it. So a subtitle is not there in picture in picture, over AirPlay, or in Apple's own player.
  Colour, italics and place of a styled subtitle (ASS) are lost: only its words stay.
- **HEVC marked `hev1` plays as sound over a black picture.** ffmpeg writes that mark unless told otherwise, so such
  files are common. The app asks AVFoundation whether the picture can be decoded, and if not asks the server again,
  which repackages the film without converting it. It costs one more question at the start.
- **AVPlayer does not say when pieces of a stream are gone,** as after a server restart. It skips them, and its clock
  ran on over a still picture once. The app reads AVPlayer's own error log, and opens the stream again.
- **AVPlayer must not wait for a slow server.** When the list of a converted stream took more than about four seconds,
  AVPlayer asked for it a second time and then never for a piece, and it gave no error. The film did not start. This
  was behind two failed tests of the picture subtitle on GitHub's Macs, and could be repeated on the Mac: four slow
  starts of four. The app now waits for the list itself and gives it to AVPlayer when it is there. A real app needs
  the same rule.
- **Picture subtitles** (Blu-ray, DVD) make the server convert the film. The test film's picture subtitle is empty:
  the switch was seen, a drawn subtitle was not.
- **Choice of audio.** The app has one since the Apple TV trial ([APPLE-TV.md](APPLE-TV.md)). It was tested there, not on
  the iPhone.

## Server changes worth making

None was needed for the trial, and none was made.

1. **A master playlist with the subtitles as WebVTT tracks, and with `CODECS`.** It brings subtitles to picture in
   picture, AirPlay and Apple's own player. Apple's rules ask for both. It is item 21 in
   [BACKLOG.md](BACKLOG.md). Not small: do it before picture in picture.
2. **Say in the session, or in the decision, whether HEVC is marked `hev1`.** Then the app need not find out by
   itself.

## Not measured

A simulator uses the Mac's decoders and network. Only a real iPhone or iPad can show these:

- HEVC and HDR as the device decodes and shows them, and 4K without lost frames
- Dolby Digital, Dolby Digital Plus and Atmos through its speakers or headphones
- battery and heat over a whole film
- AirPlay, the lock screen, picture in picture, sound with the app in the background: not built
- a mobile network, a change from Wi-Fi to mobile, and access from outside the home
- the permission question for the local network: a simulator does not ask it
- a phone call or an alarm in mid film

To check by hand on a real device, once there is a way to install the app: the seven rows above with one MP4 and one
MKV, a 4K HDR film, a film with Dolby sound, the lock button in mid film, and Wi-Fi off and on.

## How the test runs

`.github/workflows/ios.yml` builds the app, starts the dev server behind `ios/trial/gate.py`, and plays the films on
an iPhone and an iPad. Screenshots and logs are in the run's `evidence` files. It uses standard runners, which cost
a public repository nothing.

- **The films play on iOS 26 only.** The app is built with Xcode 27 as well. But on 2026-12-29 a simulator on GitHub's
  Xcode 27 machines never came to rest, and tests hung
  ([known fault](https://github.com/actions/runner-images/issues/15553)). The unit tests passed once on iOS 27;
  no film was seen to play there. Move one device to those machines when the fault is closed.
- It runs when `ios/`, the dev server script or the API description changes. It does not run for a change to the
  server's playback code: that is about 40 minutes of a Mac each time. Add it when an app is in people's hands.
- GitHub had few such Macs on 2026-12-29. Jobs waited 8 to 30 minutes, and many got none and had to be asked for again. `ci-gate` waits
  about an hour in all, so it can give up on a run that would have passed. Run it again then.

## Putting it on your own iPhone or iPad

Facts from Apple's pages, read on 2026-12-29. This is not legal advice. Every way needs a Mac with Xcode, or a
CI job with signing keys. The trial has neither: it is built for the simulator only and signed by nobody.

| Way | Cost | What it gives | Limits |
|---|---|---|---|
| Free Apple Account, app installed from Xcode | nothing | Your own devices | The app stops after 7 days and has to be built and installed again; 3 devices, 3 apps on each, 10 app ids ([Apple](https://developer.apple.com/support/compare-memberships/)) |
| Apple Developer Program, installed on registered devices | 99 USD a year ([Apple](https://developer.apple.com/programs/enroll/)) | Your devices and those of people you know, by a file | 100 devices of each kind a year ([Apple](https://developer.apple.com/help/account/devices/devices-overview/)) |
| The same membership, TestFlight | the same 99 USD | Up to 100 testers of your own team and 10,000 others, by a link | A build works for 90 days; the first build for outside testers goes through Apple's review ([Apple](https://developer.apple.com/help/app-store-connect/test-a-beta-version/testflight-overview)) |
| The same membership, App Store | the same 99 USD | Anybody | Full review, and the licence question below |

### What a free Apple account allows

It is enough to answer the open questions on your own iPhone, iPad or Apple TV. It is not enough to give the app to
anybody.

- **Allowed:** build the app in Xcode and install it on your own devices. Apple's limits are 3 devices, 3 apps on each
  and 10 app ids. All of them end after 7 days, and then the app has to be built and installed again
  ([Apple](https://developer.apple.com/support/compare-memberships/)). Whether the 3 count for iPhone, iPad and Apple TV
  together or for each is not clear: that page does not say so today, and an older version of it, seen only in a search
  engine's copy, said "for each platform". One iPhone, one iPad and one Apple TV fit either way.
- **Allowed:** "Background modes" and "Keychain sharing", by Apple's tables for
  [iPhone and iPad](https://developer.apple.com/help/account/reference/supported-capabilities-ios/) and for
  [Apple TV](https://developer.apple.com/help/account/reference/supported-capabilities-tvos/). Sound with the app in the
  background needs the first.
- **Not allowed:** giving the app to others. Apple says of the free account that "developers can't distribute apps"
  (the iPhone table's page). So no TestFlight and no App Store.
- **Not allowed,** by the same tables: push notifications, associated domains (a web link that opens the app), Siri,
  iCloud, and Sign in with Apple. The trial uses none of them.

**What it takes:** a Mac with Xcode, a free account, and somebody at the device. Nobody has done this with VCRX yet.

**If the owner decides to go on:** use the free account first, and go through the list under "Not measured" once.
That costs nothing and settles the verdict's first condition. Pay for the membership only if the films play well there
and somebody else is to have the app. TestFlight is then the simplest way: a family member gets updates without a cable.

**Review.** Apple wants a working account and server to test with
([guideline 2.1](https://developer.apple.com/app-store/review/guidelines/)), so a review needs a demo server with
invented films that Apple can reach, or a demo mode that Apple agreed to first.

**The licence.** VCRX is under AGPL-3.0. Apple's standard licence for App Store apps says that a user may not
"transfer, redistribute or sublicense" the app, with an exception for what the licences of open-source components
permit ([Apple](https://www.apple.com/legal/internet-services/itunes/dev/stdeula/)). A developer may put their own
licence in its place
([Apple](https://developer.apple.com/help/app-store-connect/manage-app-information/provide-a-custom-license-agreement/)).
The Free Software Foundation wrote that the App Store's usage rules are "further restrictions" that the GPL forbids
([FSF](https://www.fsf.org/blogs/licensing/more-about-the-app-store-gpl-enforcement)). That binds someone who ships
other people's GPL code. The owner of all the code may license it to Apple's users in any other way as well. So the
question is easy while one person owns all the code, and hard once it holds a contribution, or a library, from
someone who agreed to AGPL or GPL only. On 2026-12-29 every commit on `main` is by the owner. Before outside code
is accepted into the apps, decide on an App Store exception in the licence.

## The next three slices, if the owner decides to go on

1. **The app on a real iPhone,** with the free account, and the list for a real device above.
2. **A complete player.** The server's master playlist with subtitle tracks; choice of audio; the lock screen,
   sound in the background, picture in picture and AirPlay.
3. **The shared module in place of the Swift client** (PR #322), then the real screens: home, libraries, search.

