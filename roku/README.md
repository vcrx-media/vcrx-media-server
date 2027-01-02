# VCRX for Roku

A first version. It has been run in a simulator against a real VCRX server, and **not yet on a Roku**. It is not in the Roku Channel Store.

## What it does

- You enter the address of your server once.
- Signs in with a phone (QR code or short code), a profile, or a name and password.
- The Google TV app's layout: one menu pill across the top (Home, films, shows, Settings and a magnifier for Search) with the time beside it, and a Home that opens on the picture of the title the remote is on, with a VCR's counter on a half-watched one, when a film would end, and the time left on Continue Watching.
- Home rows, movie and show libraries, search, details, seasons and episodes, trailers from the library.
- Plays the file as it is when the Roku can, and a converted stream when it cannot. The server decides, from what the Roku says it can decode.
- Resume, jump, text and picture subtitles, audio tracks, Skip Intro and Skip Credits, Up Next.

Not in this version: music, audiobooks, podcasts, live TV, titles from friends' servers.

## The remote in the menus

Up from the top row, or Back, leads to the menu; Back from there goes to Home, and from Home leaves the app. Star on the Search page asks for other words.

## The remote while a film plays

| Key | Does |
|---|---|
| OK, Play | Pause and go on |
| Left, Right | 10 seconds back, 30 seconds on; hold to go further |
| Rewind, Fast forward | A minute back or on |
| Down | The buttons: subtitles, audio, start over |
| Star | Subtitles |
| Back | Stop; the place is kept |

## Install it on a Roku

A Roku takes one app of your own at a time, in developer mode.

1. Build the file: `./roku/build.sh` makes `roku/build/vcrx-roku.zip`. It needs bash and python3.
2. On the Roku's remote press Home three times, Up twice, then Right, Left, Right, Left, Right. Turn on the installer, choose a password, and let the Roku restart.
3. On a computer on the same network open the address the Roku showed, sign in as `rokudev` with that password, and upload the zip.

## Not tested until it runs on a Roku

- Playback itself: direct play of MP4 and MKV, and converted (HLS) streams, where they start and how a jump behaves.
- That the Roku sends the sign-in header with every part of a converted stream.
- What each model says it can decode.
- How smoothly Home's picture changes, and how the menu's round shapes are drawn on an older model.
- The QR code: the simulator draws it skewed. The code under it works without it.

## Working on it

`npm ci --ignore-scripts` in this folder, then:

- `npm run lint`: builds, then checks every page with BrighterScript and bslint.
- `npm test`: the rules in `app/source/lib`, without a Roku.
- `npm run start-up`: starts the app in the simulator and fails if it stops or prints an error.
- `python3 test/walk.py OUT STEP...`: presses keys and saves pictures. Start `scripts/dev-server.sh` first. The film is played by a stand-in, `test/fake/FakeVideo`.

The images come from `brand/tools/make-assets.py`, the fonts from the TV app.
