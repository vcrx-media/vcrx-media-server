<p align="center"><img src="brand/generated/vcrx-wordmark-on-black.png" alt="VCRX" width="420"></p>

# VCRX Media Server

**Your media. Your hardware. Your rules.**

VCRX is a self-hosted media server with its own Google TV app, built from scratch. Point it at your movies, shows, music and audiobooks, and watch them in a browser or on your TV.

- **Nothing phones home.** No subscriptions, ads, telemetry or vendor accounts, and no required cloud service. It starts, scans and plays with the internet unplugged.
- **Access rules down to the file.** A friend can see the 1080p copy of a film and never the 4K one. Limit each person by library, resolution, content rating and label, and every route enforces it.
- **The add-ons are built in.** Activity history and stats, poster overlays, smart collections written as YAML files you own, Skip Intro, a weekly newsletter, and Radarr and Sonarr webhooks. No second program to run.
- **Share without accounts.** Invite a device with a link or a QR code, link a friend's VCRX server to yours, or lend one title for a few days. Everything streams; nothing is copied.

<p align="center"><img src="docs/screenshots/demo.gif" width="800" alt="Demo: browse a movie library, play a film, then invite a friend with a link. The friend joins with no account and sees only the 1080p copy, not the 4K one."></p>

<table>
  <tr>
    <td><img src="docs/screenshots/home.webp" alt="Home: a featured movie over its backdrop, with Continue Watching below"></td>
    <td><img src="docs/screenshots/library.webp" alt="Movies: a poster grid with rating badges, sorting and filters"></td>
  </tr>
  <tr>
    <td><img src="docs/screenshots/details.webp" alt="Details for Sintel: poster with 4K badge, plot, cast and a version picker"></td>
    <td><img src="docs/screenshots/users.webp" alt="Settings, Users: per-user library, resolution and rating limits in plain English"></td>
  </tr>
</table>

<sub>The web app with a demo library of <a href="https://studio.blender.org/films/">Blender Studio open movies</a> (CC BY) and US public-domain films. Artwork and plots from TMDb. The demo's posters are from Wikimedia Commons and its footage is the <a href="https://durian.blender.org/">Sintel</a> trailer; <a href="docs/screenshots/README.md">sources and credits</a>.</sub>

## What it does

| | |
|---|---|
| **Libraries** | Movies, TV, music and audiobooks. Incremental scans that trust your NFO files and local artwork first; TMDb and IMDb ratings if you want them. Automatic franchise collections. |
| **Playback** | Direct play whenever the device can. Otherwise the server converts on the fly: audio to AAC, video to H.264, HLS for Safari. Subtitles from the file, beside it, or OpenSubtitles. |
| **Home** | Rows built for each person: Continue Watching, Recently Added, Because You Watched, seasonal picks, Top Rated and more. Rearrange them and the layout follows you to the TV. |
| **Skip Intro and Credits** | Found overnight by matching each season's audio, or read from chapters and NFO markers. |
| **People** | Local accounts, household profiles with PINs, kids' profiles, invited devices, linked friends' servers. |
| **Activity** | Now playing, history, stats, stop a stream, webhooks and Discord messages. |
| **Music** | Albums and compilations from tags, live recordings with venue, source and checksums, gapless playback, a Music section on the TV. |
| **Audiobooks** | Books in one file with chapters or a folder of files, author, narrator and series, one saved place per book, speed and a sleep timer, Continue listening on Home and the TV, and a dashboard of each library's series and authors on the web and the phone. |
| **Podcasts** (optional) | Subscribe by RSS feed URL or OPML, new episodes every few hours, your place saved per person, played through the server so devices never contact podcast hosts. A dashboard on the web and the phone, and, if you turn search on, Apple's directory and Popular rows for the categories each person picks. |
| **Live Music Archive** (optional) | Search archive.org's live recordings by band, browse a band's shows by year, and stream them through the server in the web app. Nothing is downloaded or kept. |
| **IPTV** (in progress) | Your own M3U playlists and XMLTV guides, added in Settings or in `vcrx.yaml`, with one shared pull per channel. |
| **Clients** | A web app built into the server, the Google TV app, an Android phone and tablet app with downloads for offline playback and Android Auto, and a REST API described by an OpenAPI 3.1 spec. |

Every feature in detail: [docs/FEATURES.md](docs/FEATURES.md).

## Status

Milestones 1 to 8 of [the plan](docs/PLAN.md) are done, plus the first parts of 9 and 10. The [latest release](https://github.com/vcrx-media/vcrx-media-server/releases/latest) has the server image and the signed TV and phone apps.

Still to come: online lists such as the IMDb Top 250, playlists, setlists and tape trading, and TV platforms beyond Google TV.

## Quick start

You need Docker with Compose on a Linux host that can read your media. Save this as `compose.yaml` in a new folder and change one line, the path to your media:

```yaml
name: vcrx
services:
  vcrx:
    image: ghcr.io/vcrx-media/vcrx-media-server:latest
    container_name: vcrx
    network_mode: host # port 3750; the apps find the server by themselves
    environment:
      TZ: Etc/UTC # your time zone, such as America/New_York
      VCRX_TMDB_API_KEY: "" # optional: a free themoviedb.org key, for posters and plots
    volumes:
      - config:/config
      - cache:/cache
      - type: bind
        source: /path/to/media # CHANGE: the folder that holds your Movies and TV folders
        target: /media
        read_only: true
        bind: { create_host_path: false }
    init: true
    restart: unless-stopped
    read_only: true
    tmpfs: ["/tmp:size=64m"]
    cap_drop: [ALL]
    security_opt: ["no-new-privileges:true"]
    mem_limit: 6g
    pids_limit: 512
    logging: { driver: json-file, options: { max-size: "10m", max-file: "3" } }
    stop_grace_period: 15s
volumes:
  config:
  cache:
```

```bash
docker compose up -d
```

That is the whole install: no clone, no build and no settings file. The released image is `linux/amd64`, and `linux/arm64` too from v0.5.0. Update with `docker compose pull && docker compose up -d`; the database is backed up before every upgrade. Your settings and watch history live in the `config` volume, which `docker compose down -v` deletes.

Then open `http://<server-ip>:3750/` in a browser on the same network. A new server opens on **Set up**: choose the admin's username and password, and you land in Settings, Libraries, signed in. Add a library for each folder there: pick its type, open the folder, and the first scan starts. Setup is offered only while the server has no account and only on its local network; once it has run, everyone gets the normal sign-in. Finish it before exposing the server to the internet. (No browser handy? `docker compose exec vcrx vcrx user add -username you -admin` does the same.) Your media is mounted read-only, so VCRX never changes it, and any other media server on the same host keeps running untouched.

**On the TV:** download `vcrx-tv-<version>.apk` from the [latest release](https://github.com/vcrx-media/vcrx-media-server/releases/latest) and sideload it with ADB, as [tv/README.md](tv/README.md) describes (or build it yourself with one command), then pick your server under **Servers on this network** (or enter `http://<server-ip>:3750`) and sign in.

**On a phone or tablet:** download `vcrx-phone-<version>.apk` from the [latest release](https://github.com/vcrx-media/vcrx-media-server/releases/latest) and open it on the phone, as [android/README.md](android/README.md) describes (or build it yourself with `./android/build-apk.sh`), then pick your server the same way (or enter its address) and sign in.

The apps find the server because it advertises itself on the home network (mDNS, `_vcrx._tcp`: its name, id, version and port, nothing more). It is on by default; turn it off in Settings > Discovery or with `mdns.enabled: false`. Details in [docs/INSTALL.md](docs/INSTALL.md#finding-the-server-on-the-network).

Not on a Linux host with Docker? [Linux without Docker](docs/INSTALL-LINUX.md), [Synology](docs/SYNOLOGY.md) or [Mac](docs/INSTALL-MAC.md).

Adding users, backups, updates, building from source and the optional services (TMDb, OpenSubtitles, Radarr and Sonarr): [docs/INSTALL.md](docs/INSTALL.md).

## Documentation

| Guide | What it covers |
|---|---|
| [Installing and running](docs/INSTALL.md) | Setup, users and access, the CLI, configuration, backups and restore, updating, optional services |
| [Features](docs/FEATURES.md) | The web app, playback, Home, music, audiobooks, collections, overlays, trailers, Skip Intro, activity and notifications |
| [What should we watch?](docs/RECOMMENDATIONS.md) | How picks are chosen, and what stays private when picking together |
| [Security and privacy](docs/SECURITY-AND-PRIVACY.md) | Sign-in, invites, linked servers, and exactly what leaves your network |
| [Internet access](docs/INTERNET-ACCESS.md) | Reaching VCRX from outside your home through Caddy |
| [Playback compatibility](docs/PLAYBACK-COMPATIBILITY.md) | What happens to each kind of file on each kind of client, and what has been tested |
| [Phone remote](docs/REMOTE-CONTROL.md) | Controlling a TV from a phone or browser: pairing, who may control what, and the protocol |
| [TV app](tv/README.md) | Building, installing and using the Google TV app |
| [Android app](android/README.md) | Building and sideloading the phone and tablet app, downloads, Android Auto |
| [Roku app](roku/README.md) | A first version for Roku: building, sideloading, what it does and what is not tested yet |
| [Google Cast](docs/CAST.md) | How a Cast device is let in, what Google requires, and what is not built yet |
| [Updates](docs/APP-UPDATES.md) | New releases, and app updates with or without the internet |
| [Development](docs/DEVELOPMENT.md) | Building and testing the server and the web app |

## Security and privacy in brief

- **LAN first.** Never forward port 3750 on your router. For access from outside, follow the [internet access guide](docs/INTERNET-ACCESS.md) or use a VPN. Admin routes answer only from your own network unless you allow otherwise.
- **Locked down by default.** Passwords and PINs are hashed with argon2id, tokens and invites are stored only as hashes, and sign-in attempts are rate limited.
- **Quiet.** No telemetry and no usage reports. VCRX looks for updates, or contacts TMDb, OpenSubtitles or YouTube, only if you turn that on, and who watched what stays in your own database.

## Licence

AGPL-3.0-or-later. If you run a modified VCRX as a service, share your changes.

This product uses the TMDB API but is not endorsed or certified by TMDB. The VCRX name and artwork live in [brand/](brand/README.md).
