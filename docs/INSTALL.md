# Installing and running VCRX

Everything about the server after the README's quick start: users and access, the CLI, configuration and backups, updating, and the optional outside services.

## Run the server
Needs Docker with Compose on a Linux host that can read your media. There are two ways:

- **One file** (most people): the [README's quick start](../README.md#quick-start). The same file is [packaging/docker/compose.yaml](../packaging/docker/compose.yaml). It runs the released image, and you add libraries in the web app.
- **From a clone**: builds the server from source, or runs a release with the checks in `deploy/deploy.sh`. See [below](#from-a-clone).

Without Docker, on a Linux computer with systemd: [INSTALL-LINUX.md](INSTALL-LINUX.md). On a Synology NAS: [SYNOLOGY.md](SYNOLOGY.md). On a Mac: [INSTALL-MAC.md](INSTALL-MAC.md).

### The one-file install

Run every `docker compose` command from the folder that holds your `compose.yaml`. This guide was written for the clone, so two things differ:

- **"Set `VCRX_...` in `.env`"** means: add it under `environment:` in `compose.yaml`, then `docker compose up -d`. [deploy/.env.example](../deploy/.env.example) lists them. The media folder variables, `VCRX_DATA_DIR`, `VCRX_UID` and `VCRX_GID` are for the clone only. So are the container limits: change `mem_limit` and `pids_limit` in `compose.yaml`, and add `cpus: 4` to limit the processor. For Intel graphics, see [below](#video-conversion-on-intel-graphics-optional).
- **"In `vcrx.yaml`"** means a file you write yourself, with only the settings you want; [deploy/vcrx.example.yaml](../deploy/vcrx.example.yaml) lists them. Leave `libraries` out. Copy it in:

```bash
docker compose stop
docker compose run --rm --no-deps -T --entrypoint sh vcrx -c 'cat > /config/vcrx.yaml' < vcrx.yaml
docker compose start
```

If the server does not come back, `docker compose logs vcrx` names the mistake (an unknown setting stops it on purpose). Correct your file and run the same three commands again.

**Media in more than one place:** add a volume for each folder, such as `- /mnt/disk2/Music:/media/Music:ro`, with an empty `Music` folder already in the media folder it lands in. Or mount each under `/media` and remove the single media folder.

**The server cannot open the media:** it reads as user 1000. If your files are closed to other users, find the group that owns them with `stat -c %g /path/to/media` and add it to the service, for example `group_add: ["100"]`. Leave the user as it is, because the `config` and `cache` volumes belong to it.

**Update** with `docker compose pull && docker compose up -d`. Anything playing stops. To stay on one version, or to go back to it, put its number in place of `latest`; going back past a database change also needs the backup from before the upgrade.

**Backups** are in the `config` volume. Copy them to this folder with `docker compose cp vcrx:/config/backups ./backups` (the first one is made ten minutes after the first start, then one a day). To restore one, put its name in place of `BACKUP.db`:

```bash
docker compose stop
docker compose run --rm --no-deps -T --entrypoint sh vcrx -c 'cd /config && cp backups/BACKUP.db restored.db && old=before-restore-$(date +%s) && mkdir $old && mv vcrx.db* $old/ && mv restored.db vcrx.db'
docker compose start
```

A wrong name changes nothing, and the database you replaced is kept beside it in `/config`.

### From a clone

```bash
git clone https://github.com/vcrx-media/vcrx-media-server.git
cd vcrx-media-server/deploy
cp .env.example .env                       # set VCRX_MOVIES_DIR and VCRX_TV_DIR
mkdir -p data/config data/cache
cp vcrx.example.yaml data/config/vcrx.yaml # declares the Movies and TV libraries
docker compose up -d --build
docker compose logs -f vcrx                # watch the first scan
```

### First run

Open `http://<server-ip>:3750/` from a device on the same network and create the admin account on the **Set up** screen. It appears only while the server has no account, and only to the local network (loopback, private and link-local addresses; a client behind `trusted_proxies` counts by its forwarded address), and only from the web app itself (another site's page cannot do it through your browser). `remote_admin` does not widen it. **Finish setup before you expose the server:** a tunnel that ends on the host without forwarding the client's address (`ssh -R`, frp and the like) makes outside visitors look local. Until the admin exists, anyone on the local network can claim the server, and "local" includes Tailscale devices (IPv6) and containers on the same host, as it does for admin routes. From afar, or without a browser, use the CLI instead: `docker compose exec vcrx vcrx user add -username you -admin`.

Setup lands on **Settings > Libraries**. Under **Add a library**, pick the type (Movies, TV, Music or Audiobooks), open the folder it holds under the media folders the server was given (`media_roots`, `/media` in the container by default), check the name and press **Add library**: its first scan starts at once, and the table shows it until it finishes. Libraries in `vcrx.yaml` still work and are re-applied at every start; one added in the web app lives in the database, so leave it out of `vcrx.yaml`, or the file's settings for it win at the next start.

**Renaming a library:** do it in the web app, **Settings > Libraries > Rename**, not in `vcrx.yaml`. The library keeps its titles, grants, DLNA sharing and watch history, and every app shows the new name the next time it loads its list. A library declared in `vcrx.yaml` stays matched to its entry under the old name, so leave the file as it is; changing the name there to the new one as well is also fine. Once the file has the new name, putting the old name back there makes a second library. Changing the name only in `vcrx.yaml` adds a second library. A name is refused when another library is shown by it or has been listed under it in `vcrx.yaml`, whatever the letter case. The CLI's `-library`, `-libraries` and `-name` take the new name, and so does `library` in the watch export. In smart collection files, a library declared in `vcrx.yaml` answers to either name; for one added in the web app, change its `library:` to the new name, or that collection is dropped until you do. A release from before renaming cannot open a database from after it, so going back means restoring the backup taken before the upgrade, which has the old names: undo any name you changed in `vcrx.yaml` first.

From a clone, the container runs as `VCRX_UID:VCRX_GID` (1000 by default), which must be able to read the media and write `data/`. Media is mounted read-only. The server listens on port 3750 on the host's network.

Check it:

```bash
curl -s http://<server-ip>:3750/readyz     # {"status":"ok", "checks": {...}}
docker compose exec vcrx vcrx library list # item counts and the last scan
```

**On a released image from a clone** (`VCRX_IMAGE` in `.env`), update with `deploy/deploy.sh --release vX.Y.Z`, naming the [release](https://github.com/vcrx-media/vcrx-media-server/releases) to run. It pulls that image and records it in `deploy/.env`. Do not leave out `--release`: without it the script builds the newest `main` from source and removes `VCRX_IMAGE` from `.env`, and if `main` has a newer migration, the released image can no longer open the database.

**On a source build,** update with `deploy/deploy.sh`.

Either way, run it on the server from this clone. It refuses a checkout with local changes or commits origin does not have, refuses while someone is watching (checked as an admin whose password you keep in `deploy/.flexbot-password`; `--force` overrides), fast-forwards to `origin/main`, pulls the release or builds with the commit as the version, dry-runs the new image's migrations (below), waits for the server and runs `scripts/smoke-api.sh`.

**The migration dry run.** Before the running container is replaced, `deploy.sh` starts the new image once more in a throwaway container (`vcrx migrate-check`) with no network, as the server's own user. It copies the live database with SQLite's `VACUUM INTO`, opening it read-only, so the copy is consistent while the old server keeps serving; it then applies the new migrations to the copy and runs `PRAGMA integrity_check` and `PRAGMA foreign_key_check` on the result. The copy lives on a tmpfs inside that container, so it takes memory about the size of the database and no disk, and it is gone when the container exits, pass or fail. For a database of a few tens of megabytes the whole step takes a second or two. If it fails, the deploy stops with the error (for example the row a migration refused), the old server keeps running untouched, and nothing in `.env` changes; fix the data and deploy again. `--force` does not skip it. It also refuses a database newer than the image, which is what running an older release against it without restoring a backup would hit. An image built before `migrate-check` existed cannot run it, so a rollback to one deploys with a warning instead. The config folder is mounted read-write into the dry run only because SQLite readers share the `-shm` file with the server; the database file itself is opened read-only.

## More users

```bash
docker compose exec vcrx vcrx user add -username friend
docker compose exec vcrx vcrx user grant -username friend -libraries Movies,TV
```

A new user sees nothing until granted a library. Admins see everything. Set what each user sees in the web app under Settings > Users (from the local network): libraries, a highest resolution (a friend capped at 1080p never sees, streams or gets artwork from the 4K version), a highest content rating (PG-13 also allows TV-14; while one is set, titles with no rating are hidden), labels to hide or to require, and whether the server may convert streams for them. Each user gets a one-line summary such as "Sees Movies and TV, up to 1080p and PG-13, never titles labelled horror." The same settings are in the API:

```bash
curl -X PUT http://<server-ip>:3750/api/v1/admin/users/<id>/policy \
  -H "Authorization: Bearer <admin token>" -H "Content-Type: application/json" \
  -d '{"max_resolution": "1080p", "max_content_rating": "PG-13", "deny_labels": ["horror"], "allow_transcode": true}'
```

## CLI

Inside the container (`docker compose exec vcrx vcrx ...`):

```
vcrx migrate                  back up the database, apply migrations, exit
vcrx migrate-check -db PATH [-from LIVE]
                              copy LIVE to PATH, migrate PATH and check it (deploy.sh's dry run)
vcrx user add|grant|passwd|list
vcrx library add|list|scan
vcrx metadata refresh [-all]  fetch posters and plots from TMDb now
vcrx metadata status          matched and unmatched counts, and why each miss was skipped
vcrx watch export [-library NAME] [-unplayed-days N]
                              every movie and show with its files and watch state, as JSON lines
vcrx healthcheck              what the container HEALTHCHECK runs
```

`vcrx library scan -name Movies -path "Some Folder"` rescans one folder. A scan refuses to mark files missing when the library root is unreachable or suddenly empty, or when more than half the library would be missing, counting files earlier scans already marked missing (so a share that loses folders a scan at a time is caught too); `-force` overrides the last two after you have checked the mount.

## Configuration

Environment variables (`deploy/.env.example`) and `/config/vcrx.yaml` (`deploy/vcrx.example.yaml`). The database, its backups (before every migration, and a nightly snapshot kept for seven days, in `/config/backups`) and the settings file live in `/config`, as does `peer-token.key` once a friend's server is linked (see [Friends' servers](FEATURES.md#web-app): it is kept out of the database backups on purpose); resized artwork, Safari's HLS segments while they play, and other caches live in `/cache` and can be deleted at any time.

**Watching the backups.** From the local network, `/readyz` has a `backup` check: `ok`, or `failed: ...` when the last nightly snapshot could not be taken, or `overdue: ...` when the newest is more than 26 hours old (not counted in the first hour after a start), or `future: ...` when the newest is dated more than a day ahead, which stops new ones: check the server's clock. It does not change `status` or the response code, so a monitor has to read `checks.backup`. Only files named as the server names them (`vcrx-nightly-20261031T201000Z.db`) count, and only those are ever deleted: a copy you keep there under another name is left alone.

**Restoring a backup.** Each backup is a complete database. (For the one-file install, use the command [above](#the-one-file-install).) From `deploy/`, with `/config` being `${VCRX_DATA_DIR:-./data}/config` on the host:

1. `docker compose stop vcrx`.
2. Move `vcrx.db`, `vcrx.db-wal` and `vcrx.db-shm` out of `/config`. Never leave an old `-wal` or `-shm` beside a restored database: SQLite would replay it into the restored file.
3. Copy the backup you want (for example `backups/vcrx-nightly-20261031T201000Z.db`) to `/config/vcrx.db`.
4. `docker compose start vcrx`. A backup from before an upgrade is migrated forward at startup, and copied to `backups` first. A backup from a newer VCRX than the one starting is refused: the server stops with `refusing to run an older VCRX against a newer database` and changes nothing. Run the newer version, or restore an older backup.

Anything written after the backup was taken is gone, so pick the newest one from before the problem. `TestRestoreDrill` in `server/internal/db` runs these steps against a backup taken at an older schema, and `TestRestoreDrillRefusesANewerBackup` against one from a newer schema.

## Video conversion on Intel graphics (optional)

The server converts video on the CPU unless you turn this on. It needs a Linux host with Intel graphics (Broadwell, 2014, or newer) and the released `amd64` image or one built from this repository. On the host, `stat -c %g /dev/dri/renderD128` prints the group that owns the device. Put it in `deploy/.env` with the extra compose file:

```
COMPOSE_FILE=compose.yaml:compose.intel.yaml
VCRX_RENDER_GID=993
```

With the one-file install, add this to the service in `compose.yaml` instead, with that group's number, and `VCRX_TRANSCODE_DEVICE: /dev/dri/renderD128` under `environment:`:

```yaml
    devices: ["/dev/dri/renderD128:/dev/dri/renderD128"]
    group_add: ["993"]
```

Then run `docker compose up -d` (from `deploy/` in a clone). In a clone, for another device, also set `VCRX_TRANSCODE_DEVICE`. Remove the lines and run it again to turn it off.

Docker refuses to start the container while these lines are set and the host has no such device (no Intel graphics, or a driver that did not load). Remove the two lines from `.env` and run `docker compose up -d` to get the server back.

**Check it.** At startup the server encodes one second of test video on the chip. `docker compose logs vcrx | grep "graphics chip"` then says either `video is converted on the graphics chip` or `the graphics chip is not used`, with the reason, and **Activity > Now Playing** shows an admin the same. Each conversion the chip takes logs `converting video on the graphics chip`.

**What stays on the CPU.** HDR sources, so tone mapping looks as it did; the split-screen IPTV picture; and decoding of anything but 8-bit H.264 and 8-bit or 10-bit HEVC. If the test fails, or the chip fails a conversion before its first picture, the CPU does it instead and the log says so. `VCRX_MAX_TRANSCODES` counts both kinds.

**The driver** in the image is Debian's `intel-media-va-driver-non-free`: MIT licensed, but in Debian's non-free section because its shaders come without source. Intel chips before Gen 12 need them for this.

## Optional outside services

VCRX needs none of these. Each one is off until you give it a key or a token.

### TMDb posters and plots (optional)

Set `VCRX_TMDB_API_KEY` in `.env` to your own [TMDb](https://www.themoviedb.org/settings/api) API key or API Read Access Token, then `docker compose up -d`. Two minutes after startup, and every 15 minutes after that, the server fills new movies and shows with plot, tagline, genres, cast, studio or network, content rating, TMDb rating, poster and backdrop, and episodes with titles, plots and stills. The first pass over a large library takes a while; `vcrx metadata refresh` runs it in the foreground.

- **Your own data wins.** A value from an NFO, a local poster, or a field an admin locked is never replaced. Enrichment only writes a field that is empty or still holds what it wrote last time.
- **No guessing.** A movie or show is matched by the TMDb or IMDb id in its NFO, or else by title and year, and only when exactly one result has that title in that year (or one year off). Anything doubtful is left alone and listed by `vcrx metadata status` with the reason; a year in the folder name usually fixes it.
- Images are kept in `/config/metadata/tmdb`. `VCRX_TMDB_LANGUAGE` (default `en-US`) and `VCRX_TMDB_COUNTRY` (default `US`, for content ratings) are optional.

**Fix Match:** when matching found nothing or the wrong title, an admin opens the title in the web app, presses Fix match, searches TMDb and picks. The item fills from that title at once and later passes keep the choice. Settings, Libraries lists every unmatched title with the reason and a link straight to its Fix Match. As everywhere, values from an NFO or set by hand are kept.

This product uses the TMDB API but is not endorsed or certified by TMDB.

### Subtitles from OpenSubtitles (optional)

Set `VCRX_OPENSUBTITLES_API_KEY` in `.env` to a consumer key from [OpenSubtitles](https://www.opensubtitles.com/consumers) and the player's subtitle menu gets **Search for subtitles…**: it searches by the file's OpenSubtitles hash first (a subtitle made for that exact file), then by the IMDb or TMDb id (the show's, with season and episode, for an episode), then by title and year. Results list a hash match first, then trusted uploaders, then by download count, with badges for the language, a hash match and hearing-impaired. One click downloads a subtitle and switches to it.

- **Downloads** need `VCRX_OPENSUBTITLES_USERNAME` and `VCRX_OPENSUBTITLES_PASSWORD` too, because the daily quota belongs to an account (20 a day on a free one, shared by everyone on the server). Admins may download; for anyone else tick **May download subtitles** in Settings, Users. Anyone who can play a title can search and use subtitles already downloaded for it.
- **Where they go:** under `/config/subtitles/<version id>/`, never beside the media, which is mounted read-only. Each becomes a subtitle track every client lists, the TV app included, and scans leave it alone. An admin sees them on the movie or episode page with the quota left and can delete them.
- **Automatic:** with `subtitle_auto_fetch: true`, files added from then on that have no subtitle in `subtitle_languages` (default `en`) get the best hash or id match, once per file. Nothing found is retried after 6 hours, a day, 4 days and 16 days, then left alone. It stops when the quota runs out, until the reset the provider names, or for a day when it names none. A refused key or password also pauses it for a day, with a warning in the server log, and counts no try. A single refused download counts as a try for that file; a second one in the same pass pauses it. A new key, username or password takes effect at a restart, which also ends the pause.
- **Offline:** search says OpenSubtitles cannot be reached; nothing else changes.

**Subtitle timing:** in the player, Subtitle timing moves subtitles 250 ms earlier (−) or later (+), and Reset puts them back. The delay is kept per user and per file on the server, which shifts the WebVTT cues it serves, and the playback start response carries it as `subtitle_offset_ms` for players that read the subtitle files themselves.

### Radarr and Sonarr

New imports can show up in seconds instead of at the next scan. Set `VCRX_ARR_WEBHOOK_TOKEN` in `.env` (16 characters or more), restart, then in Radarr and in Sonarr add Settings, Connect, Webhook:

- URL: `http://<server-ip>:3750/api/v1/hooks/arr`, method POST
- Password: the token (the username can be anything), or put `?token=<token>` on the URL
- Triggers: On Import, On Upgrade, On Rename, and the delete triggers

VCRX scans just that movie's or series' folder; for a delete (a movie, a series or a file removed) it scans the folder's parent instead, usually the whole library, because the folder itself may be gone. It finds the folder by its name inside a library of the right kind; if Radarr or Sonarr see the NAS at a different path and the names differ, map the prefix with `arr_path_map` in `vcrx.yaml`. Webhooks are accepted only from the LAN. A Test from Radarr or Sonarr answers 200.

## DLNA for TVs and players (optional)

Smart TVs, game consoles, VLC and Kodi on your home network can find VCRX and play from it without a VCRX app, over DLNA (UPnP AV). It is off until you turn it on: in the web app, open **Settings > DLNA**, tick the libraries it may share, check **Share with TVs and players on the home network**, and save. It starts at once, with no restart, and TVs list the server under its `server_name`. Turning it off tells them it has gone and closes its ports.

DLNA has no sign-in, so whatever you tick plays for any device on your home network, and per-user limits, invites and stream-only rules do not apply to it. Read [SECURITY-AND-PRIVACY.md](SECURITY-AND-PRIVACY.md) first.

What a TV sees: one folder per ticked library. Movies are listed by title, each with its versions; TV goes show, season, episode; music goes artist, album, track; audiobooks go book, then its files in order. Posters and covers come along where VCRX has them. Files play as they are, seekable, with no converting (a TV that cannot play a file's format will not play it), and watch history and resume positions are not recorded.

**Ports.** DLNA needs, from the home network to the server:

- **TCP 3751** for browsing and streaming. It is DLNA's own listener, never the main port 3750, and it is bound only to the server's home network addresses. Change it in Settings > DLNA (1024 to 65535, not the main port); a port is stored only when you type one, so until then it follows `dlna.port` in `vcrx.yaml`, and **Use the default port** goes back to following it. The change applies at once: the new port opens, the old one closes, and TVs are told the new address. If the port is in use, Settings says so and DLNA stays as it was (off, or on its old port). The default for new installs is `dlna.port` in `vcrx.yaml`.
- **UDP 1900** for discovery (SSDP), inbound from the LAN and the multicast group 239.255.255.250. The UPnP standard fixes this port, so it cannot be changed. VCRX binds it with address and port reuse, so another media server on the same host (Plex's DLNA, minidlna) can keep it too. If that server holds the port without sharing it, Settings > DLNA says so and DLNA stays off; turn the other server's DLNA off, or let it share. VCRX answers at most 8 searches in a burst from one device and 64 from the whole network, then 2 and 32 a second, so a flood of searches cannot turn it into a reply cannon.

The container must use host networking (`network_mode: host`, as `deploy/compose.yaml` does), or multicast never reaches it. A host firewall must let those two in from the LAN.

**Which network.** VCRX offers DLNA only on interfaces that are up, take multicast and have a private IPv4 address, and skips Docker, Incus, libvirt, Tailscale and other virtual ones. It answers only devices whose address is inside those interfaces' subnets: loopback, Tailscale and everything else is refused, so it is never reachable through a reverse proxy, over Tailscale or from the internet. If it picks the wrong interface, name the right one with `dlna.interfaces` in `vcrx.yaml` (for example `[eth0]`); Settings > DLNA shows the interface, address and subnet it uses (or would use, while off), so a container bridge picked by mistake shows at once. A changed LAN address is picked up within five minutes.

**Hosts that restrict outbound traffic.** DLNA opens no outbound TCP connection. The only packets it starts are UDP, all from its socket on port 1900: replies to a device's search, sent back to that device on the LAN, and announcements to 239.255.255.250:1900 when it starts, every ten minutes, and when it stops or moves. An egress firewall that blocks new connections from VCRX's user to private addresses needs exactly those two allowed, for example with nftables and VCRX running as uid 3750 on 192.168.1.0/24:

```
meta skuid 3750 udp sport 1900 ip daddr 192.168.1.0/24 accept
meta skuid 3750 ip daddr 239.255.255.250 udp dport 1900 accept
```

UPnP event notifications are never sent (they would be outbound TCP connections to the TV). VCRX accepts event subscriptions so clients that ask for one are content, and nothing in a media server's browsing needs them.

## Finding the server on the network

The TV and phone apps list VCRX servers on the home network on their first screen, so a new owner presses the server's name instead of typing its address. The server advertises itself over multicast DNS (`_vcrx._tcp`) and is on by default. **Settings > Discovery** turns it off or on again at once, with no restart, and shows the interfaces and addresses it is advertised on; turning it off tells the apps it has gone. `mdns.enabled: false` in `vcrx.yaml` (or `VCRX_MDNS=false`) makes off the default until an admin chooses in Settings, and `mdns.interfaces` (`VCRX_MDNS_INTERFACES`) names the interfaces if the automatic choice (the same as DLNA's: up, multicast, private IPv4, never Docker, Incus, libvirt or Tailscale) is wrong.

What it advertises: the server's name, its random server id, its version, its main port (3750) and the path `/`. It answers only for its own names and only devices inside the home interfaces' subnets, never over Tailscale or from the internet. IPv4 only. If the server listens on one address (`VCRX_BIND`), it is advertised only on the interface that has it; on loopback it is not advertised at all, since nothing else could connect.

**Ports.** UDP 5353, inbound from the LAN and the multicast group 224.0.0.251. The standard fixes the port. VCRX binds it with address and port reuse, so the host's own mDNS responder (avahi, mDNSResponder) keeps it too; if a program holds it without sharing, Settings > Discovery says so and discovery stays off. A plain DNS query sent straight to the server's port 5353 may reach the other responder instead (the kernel gives a unicast packet to one of the sockets); the apps ask by multicast, which every socket receives. The container must use host networking, as `deploy/compose.yaml` does.

**Hosts that restrict outbound traffic.** Discovery opens no outbound TCP connection. Every packet it sends is UDP from its socket on port 5353: answers and announcements (at start, a second later, and a goodbye when it stops) to 224.0.0.251:5353, and a direct answer to a LAN device that asked for one. An egress firewall needs exactly those two allowed, for example with nftables and VCRX running as uid 3750 on 192.0.2.0/24:

```
meta skuid 3750 udp sport 5353 ip daddr 192.0.2.0/24 accept
meta skuid 3750 ip daddr 224.0.0.251 udp sport 5353 udp dport 5353 accept
```

Without them the server still runs and typing its address still works; the apps just do not list it.

## Run the TV app

Build the APK with one command and sideload it with ADB: [tv/README.md](../tv/README.md). On the TV, pick your server under **Servers on this network**, or enter `http://<server-ip>:3750`, and sign in.

## Acceptance test

The MVP is done when this passes end to end on real hardware:

1. On the server: `docker compose up -d --build` with read-only media mounts, then `vcrx library list` shows both libraries scanned with nonzero item counts.
2. Build the APK (`tv/build-apk.sh`) and sideload it (`adb install -r tv/build/out/vcrx-tv-release.apk`).
3. On the TV: connect to `http://<server-ip>:3750`, sign in, see Recently Added on Home.
4. Browse Movies and TV, open a show, pick a season and an episode.
5. Play a file that direct plays. Seek forward. Press Back to stop.
6. Open the same item again: it offers Resume at the position you stopped at, and Home shows it under Continue Watching.
7. The activity log has the session: `GET /api/v1/admin/activity/sessions` lists the device, the decision (`direct_play`), its reason, and the positions.

Any other media server on the same host keeps running untouched; VCRX only reads the media folders.
