# The apps, brought up to date

What changed in the phone and TV apps in the work that began in December 2026, for people who work on the code. What comes next for shared code, with iPhone, iPad and Apple TV in mind, is in [How the apps share code](adr/SHARED-CLIENT-ARCHITECTURE.md). "What should we watch?" has [a page of its own](RECOMMENDATIONS.md).

## One copy of what both apps need

| Moved to `shared/src` | Change |
|---|---|
| The API client and all API models | #312 |
| Playback events, converted streams, skip markers, listens, podcast and book rules, the token store, the device probe | #313 |

`scripts/check-shared-kotlin.sh` fails CI on a copy, and its list of allowed copies is empty. It finds files that are the same. It cannot find two files that do the same thing in different words: that takes a reviewer.

Two copies had already cost something. When an invited TV could not ask the server who it was, it played music outside a listen, and the server refused every track. The phone had the fix and the TV did not. #313 gave both the same rule.

## What stays in each app, and why

| In the app | Why |
|---|---|
| All screens | A finger and a TV remote need different ones. |
| `DeviceInfo` | Each app says what it is. |
| TV: `FfmpegAudio` | Only the TV carries extra audio decoders. |
| TV: `SkipButton` | Focus and remote keys. The rules are shared. |
| TV: `PlaybackFailures` | Turns errors into the TV's own screens. |
| Phone: downloads, Android Auto | Only the phone has them. |

## Smaller parts

The two largest player files are split into parts that can be tested without a device.

| File | Before | After | Change |
|---|---|---|---|
| TV `PlaybackController.kt` | 1,233 lines | about 650 | #317 |
| Phone `PlaybackService.kt` | 1,101 lines | 593 | #321 |

On the TV, anything that is not a key acts on the film through `PlaybackRemote`. It has play, pause, stop, seek, track choice, the Skip button, the next episode and the current state. The remote's keys use it too. A command that makes no sense for what is on screen does nothing.

## Rules for the next change

- Code that both apps need goes in `shared/src`, once.
- Rules go in plain Kotlin with a test. The player and the screens call them.
- A new request goes in the shared client, also when one app uses it. R8 drops what an app never calls.
- R8 keeps classes by package, with the same rules in both apps. CI builds only debug APKs, so build a minified release of the phone app after moving a class that is read from JSON.

## Known limits

- The players, `PlaybackController` and `PlaybackService`, still need a device to test. Their parts do not.
- The minified TV app can only be built where the FFmpeg library is.
- On the phone, the old queue plays on while the server answers for a new one. A listen that an invited phone opens in that moment is closed only with the new queue. One that is being opened as the app closes gets no stop, so the server ends it when it has been idle.
