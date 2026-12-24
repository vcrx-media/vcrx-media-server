# Production readiness

Can VCRX replace Plex for 30 consecutive days of household use, with no critical playback failure, no unauthorized
data exposure and no unrecoverable data loss? This is the answer as of 2026-12-11, and what is still needed. The
score below is an independent reassessment: an engineer who had not seen the code or this pass scored main
(24e2bb6) from the code, its tests and these docs alone. It replaces the 2026-11-01 score of 6, which predated
podcasts, audiobooks, IPTV with paid sources, the Live Music Archive, the phone app, internet access and DLNA. What
was fixed after that assessment is marked with its date; the score itself has not been redone.

## Readiness score: 5 / 10

| Area | Score | Why |
|---|---|---|
| Security | 6 | The route gate, an access walk that fails on any route without probes, path containment with symlink tests, CSRF with SameSite=Strict, and proxy headers that fail closed hold up. Fixed 2026-12-11: concurrent wrong passwords passed the sign-in limit (#204), kids' profiles reached every audiobook and album (#206), live TV's address check was weaker than the podcast guard (#213). Open: an admin can be the `auto_sign_in_user` (see Open risks); a provider's IPTV stream can make ffmpeg fetch internal addresses through redirects (the code checks only the first host); "LAN" is decided by address, so a forwarder that adds no proxy headers passes as local. |
| Data integrity | 6 | Backups are checked before they are named and never leave a partial copy (#203); migrations are dry-run on a copy before a deploy and refused when they would edit a shipped one (#211); an empty IPTV read no longer empties Live TV (#200); a scan reports unreadable folders and what its 30-day purge removed (#207). Open: a rollback across a schema change loses every write since the backup it restores. Fixed 2026-12-21: tracks of a music album whose folder is gone are marked missing (#208). |
| Playback | 5 | The decision table covers 17 file shapes for three browser profiles, and the deploy smoke on the live server reads bytes from a movie and a TV episode. It does the same for a music track and an audiobook part when the file plays as it is; when the audio needs converting it only opens and stops the stream, and it skips a kind the server has none of. Not covered: rendering in real browsers over a corpus, Safari HLS, Dolby Vision, the TV and phone apps except by hand; ffmpeg in the image is Debian's, unpinned. One account can hold every conversion slot through several sessions. |
| Operations | 4 | The deploy refuses while anything plays (every kind of stream now counts, #199), dry-runs migrations, checks the served version and runs a smoke test that fails when a library root is down (#209). A rollback across migrations was drilled with the released images on throwaway data (2026-12-24), not on the host; v0.3.0 is the first release since v0.2.0, so until it the host ran local builds with nothing to roll back to but a release eleven migrations old. |
| Tests and CI | 7 | Race-enabled Go tests with real ffmpeg, golangci-lint, govulncheck (it caught Go 1.26.12's fixes, #201), the append-only migration check against the base branch, gitleaks and the private-address check, shellcheck, headless Chrome, and the deploy smoke run against the dev server on every change to the server, the scripts or the deploy files. One required check, `ci-gate`, now waits for every workflow (#212). Missing: a dependency update bot, an image scan, TV instrumented tests, the playback corpus in CI. App builds fail intermittently on Maven Central 429s. |

A 5 means it runs the household day to day with Plex installed as the fallback. It cannot yet be the only server:
the way back across a schema change is drilled only on throwaway data, and nothing on real devices is checked but by hand.

## What would raise it

1. Drill `--release` back across a migration on the host. Deploying by release is done: nix1 has run v0.3.0, pulled from the public image, since 2026-12-11 (and local builds of `main` since 2026-12-13).
2. Refuse an admin as `auto_sign_in_user`, or have Pete confirm the risk in writing here.
3. Guard IPTV streams in ffmpeg's path (a guarded local proxy; on nix1 that needs an egress firewall change).
4. ~~Fix #208 (music), #205 (the PIN limiter) and #202 (near-empty IPTV reads).~~ Done 2026-12-21.
5. A dependency update bot and an image scan; a mirror or cache for the app builds' Gradle dependencies.

## Open risks (2026-12-11)

- **Admin auto sign-in.** Nothing refuses an admin as `auto_sign_in_user`. With the picker off, every device on a trusted network is a full admin with no password. On nix1 the auto sign-in user is a non-admin household profile with the picker on.
- **IPTV stream SSRF.** Only the first host of a stream URL is checked. A provider's redirect or nested playlist can make ffmpeg send a GET to a LAN or metadata address. On nix1 the egress firewall for uid 3750 blocks those, but the code does not rely on that.
- **Rollback loses writes.** Rolling back across a migration restores an older copy of the database. Devices revoked since that copy work again until they are revoked again, so the procedure keeps the server closed until that is done ([RELEASE-CHECKLIST.md](RELEASE-CHECKLIST.md#rolling-back)).
- **Stale sessions keep their streams.** A session swept as stale is closed in the database, but an open stream for it is not cut until the client disconnects.
- **The no-copy line is a playback rule, not copy protection.** Invited devices and friends' servers get a file only inside their own playback session, but inside it the file is served as any player asks.
- **DLNA ignores every per-user policy.** That includes kids' limits. It is off by default and on nix1.

## Measured on the host (2026-12-11, read only)

- VCRX idle: 144 MiB of a 6 GiB limit, 0.03% CPU, 20 processes.
- `/readyz` ok for every library root.
- Image: 826 MB, built on the host until v0.3.0.

## During the trial

Plex stays installed and running. A daily check records:
- crashes and restarts (`docker inspect` restart count)
- playback refusals and failures from the activity log
- ffmpeg processes with no session
- `PRAGMA integrity_check`
- the age of the newest backup
- free disk

Any critical playback failure, any data loss, or any access outside a user's policy restarts the 30-day count.

## Remote access and multiuser

Multiuser works: household profiles, PINs, kids' limits (now without music and audiobooks unless ticked), invited devices and friends' servers.

Remote access goes through Caddy with a Let's Encrypt name ([INTERNET-ACCESS.md](INTERNET-ACCESS.md)) or a private VPN. Admin routes stay LAN-only. NAT traversal without a vendor relay is not built. No friend's server is linked until the federation hardening in `PLAN.md` is complete.
