# Phone remote and moving playback

A phone, or any browser, controls a VCRX TV, and playback moves between devices. This page is the design, the security rules and the protocol the apps follow. The API is in [openapi.yaml](../server/api/openapi.yaml) under `/api/v1/remote`.

The server, the browser remote (`#/remote` in the web app), the TV app's side and the phone app's remote are built. `node scripts/fake-tv.mjs` is a pretend TV to try the remote with against `scripts/dev-server.sh`.

## How it works

1. The TV app shows a code and a QR code (Settings, Phone remote).
2. The phone scans it, or someone types the code. That phone may now control that TV.
3. The TV holds an event stream open to the server and reports what it plays. The phone holds one too, and sees it.
4. A press on the phone is one POST. The server checks it and passes it down the TV's stream.

Everything goes through your own server. Nothing needs the internet, and the two devices never talk to each other directly.

## Who may control what

- **Only a paired device controls a TV.** Being in the same household, or signed in to the same account, gives nothing. The TV shows a code and the phone has to give it back.
- **A pairing joins two sign-ins,** the controller's and the TV's. It ends when either signs out, is revoked, expires, has its password changed or its account disabled. Streams already open end within ten seconds, commands are refused at once.
- **Either end can remove it,** and so can an admin (`/api/v1/admin/remotes`).
- **A TV can turn remote control off.** It then does not open its stream, and a TV without a stream cannot be controlled: nothing on the server can reach it.
- **A limited profile controls only its own.** A kid's profile, or one with a rating cap or label rules (allowed or denied), pairs only with a TV using that same profile. Through an adult's TV it would reach everything the adult may watch. This is checked again on every command, so an account that is made a kid's later loses its TVs at once.
- **A profile that sees less than the TV plays, but does not browse.** A phone keeps play, pause, volume and sending titles it can see itself. It gets no direction buttons and no typing: those would show things on the TV that are hidden from it. That is so when the TV's profile is an admin's and the phone's is not (an admin's TV also shows Activity, what everyone watches), when it has a library or IPTV the phone's lacks, when it is in the household and the phone's is not (friends' servers), and when the phone's resolution limit is lower, which hides titles that exist only above it. `can` leaves them out, and the server refuses them with 403 `no_browsing`. An admin in the household, and anyone on a TV using their own profile, has everything. This too is checked on every command.
- **Invited devices and linked servers are refused every route.** An invited device is a guest with a scope an admin chose, on hardware the household does not control. Letting it steer a TV would give it that TV's profile, which is more than its scope. A linked server is not a person in the room. If a guest wants to control a TV, make them an account.
- **Codes** are eight letters, last five minutes, pair one device (a phone that is refused does not use the code up, but its try counts as a wrong code), and are kept only as a hash and only in memory. A code belongs to the one sign-in that asked for it, and never to a later one. All live codes are compared in constant time. Ten wrong codes per address per 15 minutes lock the address out, and wrong ones are counted before they are looked at. A TV may make ten codes in 15 minutes. The QR code is an address like `http://192.168.1.10:3750/#/remote/pair/BCDFGHJK`: a browser never sends the part after `#`, so the code reaches no log.

### When the TV changes profile

A profile switch is a new sign-in on the TV. The server carries a pairing over to it only when the phone may control that profile at all and one of these holds:

- the phone is signed in as that same person, or
- both are in the household and the phone's profile could switch to the new one with nothing to enter, by the same rule as the profile picker.

Every other pairing ends, and the phone pairs again if it should. In practice:

| The TV switches to | Phones that stay paired |
|---|---|
| A profile with no PIN | Every adult household phone |
| A kid's profile | Every adult household phone, and that kid's own |
| A profile with a PIN | Only that person's own phone |
| An admin's profile | Only that admin's own phone, and another admin's if there is no PIN |

Someone who has opened a PIN profile on the TV can still pair any adult's phone with it: showing the code is their consent. A phone that changes profile is a new sign-in too, and always pairs again.

### What a controller may know

The TV never sends a title. It names its VCRX playback session, and the server reads the title from its own records, only from a session of that very TV. Then:

- If the controller's account may see the title, it gets the title, artwork, position, tracks and all commands.
- If it may not, it gets "Something is playing": the state, the volume, and play, pause, stop, next and skip by seconds. No title, picture, position, length, tracks or intro marker.
- Anything that is not a movie or episode of this server (music, live TV, podcasts, a friend's server, another media server) looks exactly the same as a hidden title, so the difference tells nothing.
- Sending a title to a TV needs both: the controller must see it (else 404) and so must the TV's profile (else 403).

The server's log gets the pairing, the device names and the request path. Text typed on a phone, titles and codes are never logged.

A paired phone's direction buttons do what the TV's own remote does, the profile picker included, where PINs are asked for as always.

## Why an event stream

The server uses only Go's standard library and had no push channel. Three were compared:

| | Server-sent events | Long polling | WebSocket |
|---|---|---|---|
| New dependency | None | None | A library, or our own framing code |
| Sign-in, cookies, limits, access checks | The usual ones on every POST | The usual ones | Once at the start, then our own for every message |
| Delay for a command | One trip down an open connection | The same, but a gap after every answer that needs a queue and a cursor to be safe | The same |
| Behind a proxy | An ordinary long response, like a film | Ordinary requests | Needs upgrade support |
| Browser reconnects | Built in | Written by hand | Written by hand |

Server-sent events down and plain POSTs up are the simplest that are also reliable: every command is an ordinary request with ordinary checks, and the stream is one more long response on a server built for long responses.

What had to be handled:

- **Read timeout (30 s).** It covers reading a request. Go lifts it once the request is read, and a test holds streams open past it.
- **No write timeout.** Each event gets its own ten-second limit, so a reader that stops reading is cut off and reconnects.
- **Shutdown (15 s budget).** Streams end the moment shutdown starts, so they use none of the time that scans need.
- **Proxies.** `Cache-Control: no-transform` and `X-Accel-Buffering: no` ask a proxy not to hold events back, and something is sent every ten seconds so no idle limit is reached. The supplied Caddy file passes streams through as they are written.

## Protocol

All times are Unix milliseconds on the **server's clock**. Every `hello`, `devices` and `ping` event carries `now`; keep the difference from your own clock and use it. An event held up on its way carries an old `now`, so within one stream only ever move your copy forward: a TV that moves it back would take an old press for a new one. Measure with a clock that runs on in sleep and is never set, such as `SystemClock.elapsedRealtime`.

Check `remote` in `GET /api/v1/me` first. If it is missing or false, the server is older or the caller may not use it: show nothing.

Events look like this, one JSON object per event:

```
event: ping
data: {"now":1767000000000}

```

Ignore events and fields you do not know. If nothing at all arrives for 30 seconds, close the stream and reconnect.

**Reconnecting,** both ends: wait 1 s, then 2, 4, 8, up to 30 s, each with up to 50% random extra. Go back to 1 s after a stream has given its first event. Try at once when the app comes to the front or the network returns. On 401 stop, and sign in again. On 503 wait for `Retry-After`.

### The TV

`GET /api/v1/remote/tv/events`, held open while the app is in front and remote control is on.

| Event | Data | Do |
|---|---|---|
| `hello` | `connection`, `now`, `report_every_ms`, `phones` | Report at once, with this `connection` and `seq` 1 |
| `command` | a command, see below | Carry it out, in order |
| `phones` | `phones`: `id`, `name`, `user`, `paired_at` | Update the paired list. It also comes, within ten seconds, when a phone signed out, expired or changed profile. If a code is on screen, an `id` that is new or has a new `paired_at` means pairing worked and the code is spent: get a new one. A phone that pairs again keeps its `id` |
| `ping` | `now` | Nothing |

**Reports.** `PUT /api/v1/remote/tv/state` with everything each time: after `hello`, on every change (at most about four a second, the latest wins), and at least every `report_every_ms` (15 s) even when idle, counted from when the last one was sent. Send one at a time, with a rising `seq`. A report the server does not hear for 40 seconds makes the TV offline; its stream is closed within ten seconds more, so **a TV that lost power is gone after 50 seconds at most**. On 409 `not_connected`, close the stream and reconnect, even if it still looks open.

```json
{"connection":"9f…","seq":12,"can":["open","play","pause","stop","seek","seek_by","next","key","text"],
 "volume":{"level":40,"muted":false},
 "playback":{"id":"a-new-id-per-playback","session_id":"…","state":"playing","position_ms":61000,"duration_ms":5400000,
  "audio":[{"id":"1","label":"English 5.1","selected":true}],"subtitles":[],"skip":"intro"}}
```

- `can` is what the TV can do **now**. The server refuses the rest. Leave `volume` out when the TV has a fixed volume, `next` when there is no next episode, `skip` when nothing can be skipped.
- `playback.id` is new for every playback, the next episode included. `session_id` is the VCRX playback session; leave it out for anything else.
- `playback` is null when nothing plays.
- `playback.just_this` is true when the `open` that started it said so, and is left out otherwise.

**Commands.** Before acting, drop a command whose `expires_at` has passed, or whose `playback_id` is not what plays now. For `open`, answer `POST /api/v1/remote/tv/results` with `{"id":"…","ok":true}` once the picture is up, or `false` when it cannot play. Do not start a title after its command has expired, and stop trying at that moment: the server sets `expires_at` a second before it stops waiting for the answer, which can be earlier than the phone asked for. Stop trying too when the stream is lost: the server has then told the phone that it failed, and what plays there goes on. Begin an `open` before looking at the command after it, but do not make that one wait until the title plays.

**Just this one.** `open` with `"just_this":true` is a title picked for kids, a family or several people ([RECOMMENDATIONS.md](RECOMMENDATIONS.md)). Trailers and the next episode go by the rules of the TV's profile alone, so nothing may start by itself before or after it: no trailers, no Up Next, no next episode. Report `just_this` with that playback, so that a move to another TV or to a browser keeps the rule. An app that does not know the field ignores it and plays the title as any other. A server older than the field refuses a command or a report that has it, so send it only when it is true: a TV hears it only from a server that knows it.

**Pairing screen.** `POST /api/v1/remote/tv/code` gives `code`, `url`, `qr_png` and `expires_in`. Ask for a new one shortly before it runs out, and after a reconnect, since a restarted server has forgotten it. `DELETE /api/v1/remote/tv/code` when the screen closes or the app leaves the front. `DELETE /api/v1/remote/tv/phones/{id}` removes a phone.

**Turning it off.** `DELETE /api/v1/remote/tv`, and do not open the stream again until it is turned on. Pairings are kept.

#### In the VCRX TV app

- **On by default,** for the TV and not per profile, in Settings, Phone remote. Nothing can control the TV before a phone is paired there. The page shows the code, a QR code and the paired phones, each with Remove. The code ends when the page is left, with the Home button too.
- **In front only.** The stream is open while VCRX is on the screen and closes when it leaves it. A phone cannot start the app.
- **Never past "Who's watching?".** On the sign-in and profile screens a TV shows at start, a phone has the direction buttons and nothing else: no titles, no search, no Home, no volume. A PIN is asked for as always.
- **Search** opens the TV's search page with the words typed in. It is not offered while a film is on, so a slip on the phone does not close it.
- **A title sent from a phone** starts at once, without the resume question and without what plays before a movie. It replaces a film that is on, which stops first: if the new title then cannot play, the TV says why and the old one does not come back. A pause on the way holds: the title then opens paused.
- **A title sent as "just this one"** closes the player when it ends, and the phone's Next button is off meanwhile.
- **Music, audiobooks, podcasts and live TV** show as nothing playing. The direction buttons still work there. When the screen has gone black during music, the first press only brings the picture back; Home and a search bring it back and are carried out.
- **Volume** is offered only when Android lets the app set it. Many TVs with a soundbar do not.

### The controller

`POST /api/v1/remote/pair` with the code. Then `GET /api/v1/remote/events`, held open while the remote is on screen. Each `devices` event is the whole list, sent at once and after every change. `GET /api/v1/remote/devices` answers the same once.

While `state` is `playing`, the position now is `position_ms` plus the server's time since `position_at`. An `item` of null means say "Something is playing". Artwork comes from `/api/v1/items/{id}/artwork/{kind}` as anywhere else.

`POST /api/v1/remote/devices/{id}/commands`:

```json
{"id":"c1f0…","type":"seek","expires_at":1767000005000,"playback_id":"…","position_ms":90000}
```

| Type | Needs | |
|---|---|---|
| `open` | `item_id`, optional `position_ms` and `just_this` | A movie or an episode |
| `play` `pause` `stop` `next` `skip` | `playback_id` | `skip` skips the intro or credits |
| `seek` | `playback_id`, `position_ms` | |
| `seek_by` | `playback_id`, `offset_ms` | Negative goes back |
| `audio` `subtitle` | `playback_id`, `track_id` | An empty `track_id` turns subtitles off |
| `key` | `key` | `up` `down` `left` `right` `select` `back` `home` |
| `text` | `text`, up to 200 characters | Goes to the TV's search |
| `volume` | `level` 0 to 100, `muted`, or both | |

- Fields a type does not use are dropped, never passed on.
- `id` is new and random for every press. The server remembers it until it expires, and a repeat gets 409 `duplicate_command`. After a network error, sending the very same request again is safe: a duplicate means the first one arrived.
- `expires_at` is at most 30 seconds ahead. Use 5 seconds, and 20 for `open`.
- **Order:** send the next command after the last one is answered, and the TV gets them in that order. `open` is the exception, since it answers only when the title plays. While a finger drags the scrubber, keep only the newest `seek`.
- 202 means it is on its way; the next `devices` event shows what came of it. `open` answers 204 when the title plays, 409 `tv_failed`, or 504 `no_answer` after 20 seconds.

Nothing is stored for a TV that is away. A command for it is refused with 409 `tv_offline`, and one still on its way when the TV's stream breaks is dropped, never sent again. So is one that waited for a slow TV while its pairing ended: whether the phone may still control the TV is asked again just before the command is written.

**Say what is meant, and look again before sending.** The TV goes on while someone holds a slider or reads a list. So:

- A command about a playback carries the `playback_id` that was on screen when the viewer took hold of the slider or opened the list. If another one plays when they let go, drop it and say so.
- After a choice from a list, go by what the TVs do now, not by what they did when the list opened: the position, whether the TV is still on, and whether the same title still plays.
- Read this device's own position when `open` is sent, not when the button is pressed.
- Send nothing before the server has told its time once.

### Moving playback

- **TV to TV:** `POST /api/v1/remote/devices/{id}/transfer` with `playback_id` and `to`, the other pairing. The server takes the position from the first TV's last report, starts the second, and stops the first only when the second plays. It checks again at that point that this phone may still control the first TV; if not, the first plays on. `"source_stopped":true` means the first TV itself has reported that it no longer plays this. It is `false` when the TV did not say so within three seconds or may no longer be controlled: it may still be playing, which the viewer should be told. If the second fails or does not answer, the first plays on. A TV that does not offer `stop` cannot be moved from (409 `not_supported`), so show no way to.
- **This device to a TV:** send `open` with your own position. Stop only on 204, not on any other 2xx. If no TV is paired, say so and keep playing.
- **A TV to this device:** start here at the TV's position. When it plays, send `stop` with the TV's `playback_id`. Ask for the list of TVs first: the same `playback_id` must still play, and the position comes from that answer. If the viewer leaves before it plays here, send nothing. Of the refusals to `stop`, only `playback_ended` means that the TV is done. After `tv_offline` it may be playing on: say so.
- **One move at a time.** The server checks the first TV before the second one starts, so two moves of one title sent together can both succeed. Offer no other move until the first has its answer.

The web app and the phone app do all three: **Move to…** on the remote, and **Play on TV** in the player and on a title's page.

In the phone app the remote is the TV button at the top of every screen. The phone's volume keys set the TV's volume while the remote is open, if the TV has a volume to set. With several TVs it stays on the first one shown until you choose another or that pairing ends. The code is typed: a phone's camera opens the QR code's address in the browser, and a pairing made there is the browser's, not the app's.

One case is left to the viewer: when the second TV's answer is lost on the way, both play. A TV app that follows the rule about expired commands does not start late.

## Limits

| | |
|---|---|
| Open streams | 200 in all, and 10 controllers and 10 TVs per account; opening one more ends that account's oldest |
| Pairings | 20 devices per TV, 20 TVs per device |
| Waiting commands | 32 per TV, then 503 `tv_busy` |
| Commands | 600 unexpired per device, then 429 `slow_down` |

After a restart the pairings are still there. Codes on screen, open streams and commands on their way are gone; TVs and phones reconnect and carry on.
