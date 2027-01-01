# VCRX feature backlog

A running list of features to build over time, in no fixed order. `docs/PLAN.md` holds the milestones and `docs/plans/` the plans being built now; an item here moves into a plan when it is picked up, and gets struck through here with the PR that shipped it.

Each item says what was asked, what exists today, and the shape of the work, so whoever picks it up starts from the real code rather than from scratch.

## TV roadmap (Pete, 2026-12-10)

1. ~~Movies tab opens on rows like the TV tab: Continue Watching, Up Next, holidays, genres (item 5)~~ (built in #194)
2. ~~Podcasts dashboard on the TV, like the phone's and the web's~~ (built in #193)
3. ~~A better IPTV screen (item 6)~~ (built in #195; the guide grid is item 11)

## Order of work (Pete, 2026-12-24)

What VCRX lacks most is maturity rather than features. In this order:

1. ~~Fix the bugs from the 2026-12-24 scan~~ (the five listed in item 16 are fixed).
2. ~~Hardware transcoding on Intel graphics (item 17)~~ (built in #262; measuring the real host is left).
3. **Playback tests with real files** (item 18): Dolby Vision, 4K HDR and surround sound on a real TV.
4. ~~An ARM image and a Linux installer (item 19)~~ (built; not yet published from a real tag).
5. **Two or three installs by friends**, on their own machines, fixing whatever trips them up (item 20).
6. **The next devices: iPhone and iPad, then Apple TV** (chosen 2026-12-29). A playback trial comes first; if it is not good enough, the work stops there. Apple TV gets screens of its own, made for its remote. The plan and its costs are in [How the apps share code](adr/SHARED-CLIENT-ARCHITECTURE.md). Any device after those is chosen by what those people use.

## Asked for (Pete, 2026-11-30)

### 1. ~~A quick splash animation when the app opens~~ (built in #271)

**Asked (2026-12-24):** a short VCRX splash animation when the app loads. This replaces the first ask, a new loading animation: **the blinking cursor stays** as the sign that movies and shows are loading.

**Today:** neither Android app has a splash of its own, so opening one shows Android's default launch screen. `tv/.../ui/components/LoadingCursor.kt` draws the blinking cursor while a page loads.

**Shape of the work:** the TV app first, then the phone. One short animation of the VCRX name on black, about a second, in the brand's phosphor green, played only on a cold start. It never adds waiting: Home loads behind it, and it ends when its second is up, with the usual cursor if Home is not ready yet. A tap or key press skips it, and reduced motion shows a still frame. One idea for the look is a VCR tracking line that settles into `VCRX`. Leave `LoadingCursor`, the web's `.load-cursor` and `NoSpinnerTest` as they are.

### 2. ~~Related movies on each movie~~ (built in #268)

**Asked:** related titles on every movie page. **Widened 2026-12-24:** on every TV show page too, below the title, in the web app and the Android apps.

**Today:** no per-title related route. Home's "Because You Watched" row (`becauseYouWatched` in `server/internal/catalog/home.go`) already scores titles of the same kind against one finished title: shared franchise 4, director 3, genre or lead actor 1 each, finished titles skipped. TMDb enrichment and franchise collections already run.

**Shape of the work:** server first, then the web, TV and phone apps. A "More like this" row built only from titles in the library (never a title the server does not have), in this order: the rest of its TMDb collection, then TMDb's recommendations for it filtered to owned titles (fetched during enrichment and stored as ids, so the page makes no TMDb call; check enrichment does not already fetch them), then the local score. Reuse `becauseYouWatched`'s scoring with the page's title as the anchor rather than writing a second one, so the two rows never disagree about what is alike. It goes through the same access policy as every other list, so a restricted profile never sees a title it cannot open, and the access walk in `server/internal/api/access_test.go` covers the new route. Shows get the same row in the same slice, holding shows only.

### 3. ~~A 16x9 thumbnail on the "Up next" countdown~~ (built in #272; the corner card over the credits is left)

**Asked:** the next episode's widescreen thumbnail on the countdown screen.

**Today:** `player/PlayerScreen.kt` (`Phase.UpNext`) shows text on black: "Up next", the episode code and title, "starts in N s", Play now and Back. The server already serves episode thumbnails, and extracts a frame for any episode without one.

**Shape of the work:** TV only. The next episode's 16x9 thumbnail, its code and title, a short description, and the countdown drawn as a thin green bar filling under the image rather than a number in a sentence. A later step: show it as a card in the corner over the credits instead of cutting to black, using the credits markers that already exist.

### 4. ~~File details behind an expand button~~ (built in #254)

**Asked:** the file's technical details hidden behind a details button instead of always showing. **Widened 2026-12-24:** on the web and the Android apps, for movies and TV shows, hidden until the button is clicked.

**Today:** `ui/details/DetailsScreen.kt` and `ShowDetails.kt` both put `FactsList(webFacts(...))` on the page whenever the title has a file. `webFacts` (`ui/details/DetailsFacts.kt`) mixes two kinds of fact: credits and context (Directed by, Written by, Studio or Network, Country, Released or Aired, Ratings) and, per version, the file's own (File, Video, Audio, Subtitles, Size with bitrate and container). The web does the same in `techFacts` (`server/web/static/js/views/item.js`). The phone's `ui/DetailsScreen.kt` shows no file facts at all.

**Shape of the work:** TV, web and phone. On the TV, split `webFacts` in two. The credits and ratings stay on the page as now. The file facts go behind a "Technical details" button at the foot of the movie and episode pages that opens them in place, closed by default and closed again on Back. Focus lands on the first fact when it opens and returns to the button when it closes. The hero's chips (4K, HDR, audio) stay where they are, since they are the summary. The web splits `techFacts` the same way, with the same button, closed by default and usable from the keyboard. The phone gains the same button and facts, so the three apps match.

### 5. ~~Movies library with rows, like TV shows~~ (built in #194)

**Asked:** the Movies section to open on rows (Continue Watching, Recently Added and the rest) the way the TV Shows section does.

**Today:** Movies opens on a sortable grid (`ui/browse/LibrarySection.kt`). TV Shows opens on rows built by `ui/browse/ShowRows.kt` from Home's rows plus genre rows. The server already returns the movie rows this needs: `recently_added_movies:<library>`, Recently Released, Unwatched Gems, genres, and Continue Watching, and collections come from Home's collections row and `GET /api/v1/libraries/{id}/collections`.

**Shape of the work:** TV mostly. A `MovieRows` built the way `ShowRows` is: Continue Watching (movies only), Recently Added, Recently Released, Unwatched Gems, collections, then the top genres, with the full grid and its sort one button away ("All movies"). Reuse the show rows' focus restoring so Back lands on the card you left. A test like `ShowRowsTest` pins the order and the minimum row size.

### 6. ~~A better IPTV screen~~ (built in #195; the guide grid is item 11)

**Asked:** a hero section, 16x9 cards or a logo layout for IPTV instead of the plain list.

**Today:** `ui/browse/LiveSection.kt` is one vertical list: number, a 72x40 logo, what is on now with a progress bar, and what is next. Channels already carry a `group` from the playlist, and guide entries carry a title, description and categories.

**Shape of the work:** TV first. A hero at the top for the focused channel: its logo large, what is on now with its description and time left, and what is next. Below it, rows by playlist group of 16x9 channel cards (the logo centred on a tinted tile, the programme title and a progress line under it), plus Recently Watched and Favourites rows at the top. Programme artwork when the guide has it: the XMLTV `icon` would need to be kept by the server, which it does not do today. A full guide grid (channels by time) is a later item.

### 8. ~~Podcasts, Audiobooks and Live Music under "More" on the web and the TV~~ (built in #174)

**Asked (later the same evening):** podcasts and audiobooks on the web app and the TV moved into a "More" menu, and the Live Music Archive with them.

**Today:** the web's top bar (`drawNav` in `server/web/static/js/app.js`) lists Home, every library (an audiobook library among them), IPTV, Podcasts, Live Music and Activity. At phone width a tab bar (`drawTabs`) holds Home, the first movie and the first TV library (else the first two libraries), Search and More, and the More sheet carries everything else: the other libraries, IPTV, Podcasts, Live Music, Activity and Settings. The TV's rail (`tv/.../ui/browse/BrowseScreen.kt`) has an entry each for every library, IPTV, Podcasts and Live Music (since #170).

**Shape of the work:** web and TV. Web: a More menu in the top bar holding Podcasts, Audiobooks (the audiobook libraries) and Live Music, so the bar keeps Home, the video and music libraries, IPTV and (for admins) Activity; the phone's More sheet keeps them as now. TV: one More entry in the rail that opens a small page of those three, each with its icon; Back returns to the rail on More. The More entry shows only when at least one of the three is on for the user, and goes straight to the section when only one is. Keep `drawTabs`' behaviour and the web smoke's nav checks, updated for the new place.

### 9. ~~Podcast and audiobook dashboards on the Android phone and the web~~ (built: phone slice 1 in #178, slice 2 in #179; the web app in #182; the TV in #193)

**Asked (later the same evening):** dashboards for podcasts and audiobooks in the phone app, a podcast search, and popular podcasts by category, with the categories each user picks.

**Today:** the phone's Podcasts screen (`android/.../ui/PodcastScreens.kt`, `PodcastsScreen`) lists new episodes and your shows; adding a show is by feed URL or, when the server has `podcasts.search` on, by name through Apple's directory (`server/internal/podcasts/search.go`, which already reads each result's genre). Audiobooks (`ui/AudiobookScreens.kt`, `AudiobooksScreen`) is a grid of books.

**Shape of the work:** server first, then the phone. Podcasts: a dashboard of Continue listening (episodes part way), New episodes, Your shows, then Popular rows for the categories this person picked, from Apple's public podcast charts by genre (not yet checked: which Apple endpoint still serves a chart per genre; confirm before building), fetched by the server and kept a few hours (the phone never contacts Apple, as with search today), each show one tap from subscribing; a search box at the top. The categories are a per-person setting (Comedy, News, True Crime, Sports, Music, Technology and the rest of Apple's top-level genres), chosen on first open and changeable later. Only when `podcasts.search` is on, since it sends requests to Apple. Audiobooks: Continue listening, Recently added, then by author or series. The web app can share the server routes later.

**Slice 1 (built, phone and server):**

- **Pick categories.** The first time someone opens Podcasts on the phone (with `podcasts.search` on), they pick the categories they care about from Apple's 19 top-level podcast genres, or skip; Categories on the Popular tab changes them later. Picks are each person's own, kept on the server (`GET`/`PUT /api/v1/podcasts/categories`), so profiles sharing a phone keep their own.
- **Popular rows.** The Podcasts screen's Popular tab shows a "Popular in <category>" row for each pick, in the order picked, up to 20 shows each from Apple's top podcasts chart for that genre (`GET /api/v1/podcasts/charts/{genre_id}`; the server fetches the chart once however many ask, keeps it 4 hours and keeps showing the last good one while Apple fails, and leaves out shows Apple marks explicit for a kids profile). Each show is one tap from subscribing, and then reads Subscribed and opens the show.
- **Search on top.** A search box sits at the top of the Podcasts screen and searches Apple's directory by name through the server, as Add podcast already did, each result one tap from subscribing.

**Slice 2 (built, phone and server):**

- **Podcasts dashboard.** One scrolling page in place of the tabs: the search box on top (with `podcasts.search` on), Continue listening, New episodes (the first five, then "All new episodes"), Your shows, then the Popular rows. An empty row is not drawn, nor a Popular row whose chart is empty.
- **Continue listening.** `GET /api/v1/podcasts/continue`: the person's episodes part way through (a place saved, not played), only from shows they subscribe to, most recently listened first, at most 20, under the same rules as every podcast route (accounts and profiles only, nothing explicit for a kids profile). On the phone each card shows the episode's artwork, how far through it is and the time left, and one tap plays it from where it stopped.
- **Subscribed comes from the server.** Search results now carry `subscribed` and `podcast_id` as Popular rows do. The phone's subscribe tracker (`music/PodcastSubscribing.kt`) keeps only what is running, errors, and a mark for a show subscribed since a row was loaded; every finished subscribe or unsubscribe moves a revision on, every row reloads, and the server's answer replaces the mark. Unsubscribe from a show page runs on the app's scope through the same tracker, so pressing Back or turning the phone mid-call no longer leaves the show marked Subscribed, and a slow subscribe answer that lands after an unsubscribe is overruled by the next reload.
- **Audiobooks dashboard.** Continue listening, Recently added, then a row for each of the library's biggest series and authors (up to three of each, two books or more), with All books (the full grid and its sorts) one button away. Built from the existing routes: one `books?sort=added&limit=20` call gives Recently added and the library's series and authors with their counts, and each series or author row is one capped call (`author=` or `series=`, `limit=20`). No new server route.

**Web (built, web app and a small server change):**

- **Podcasts dashboard** (`server/web/static/js/views/podcasts.js`): the same order as the phone's. The search box on top and Popular at the end only with `podcasts.search` on; Continue listening cards resume with one click; the first five new episodes, then All new episodes; Your shows as a row; adding by feed URL and OPML at the foot. The category picker opens in the page on first open (Save or Skip, which saves a choice of none) and from Categories. Subscribe on a search result or Popular card reads Subscribed, a link to the show, from the server's own list of the person's shows (`GET /api/v1/podcasts`, matched by feed URL as the server marks search and charts), which reloads after every subscribe with Continue listening and New episodes. So the label is the server's word, a show unsubscribed on its page reads Subscribe again on return, and a subscribe never searches again. The phone tracker's leftovers in #181 do not arise: the web page keeps no marks of its own beyond the one subscribe answer it is waiting on.
- **Audiobooks dashboard** (`views/audiobooks.js`): `#/audiobooks/<id>` is the dashboard and `#/audiobooks/<id>/all` the full grid (an older address with filters still opens the grid). The same rows as the phone, built the same way, except that each series or author row asks with `facets=0`, a new option on the books list that leaves out the library's author and series lists, which the first request already brought (#180), and Continue listening asks the library's own books in progress (`state=in_progress&sort=recent`) rather than every library's.
- **Smoke test:** `scripts/web-smoke.mjs` now drives both dashboards against `scripts/dev-server.sh`, whose `vcrx dev-feeds` stands in for Apple's directory (search, charts and lookup) for three invented shows: picking a category, subscribing from Popular with a real click, search marks, no second search on subscribe, the label after an unsubscribe, resuming from Continue listening, the page with search off, and the audiobook rows and their requests.

**TV (built in #193):** Podcasts on the TV (`tv/.../ui/podcasts/PodcastScreens.kt`, rules in `PodcastDashboard.kt`) is the same dashboard in the same order: Search and Categories buttons on top and Popular at the end only with `podcasts.search` on, Continue listening cards (artwork, progress, time left; one press plays from the place the server has now), the first five New episodes then All new episodes, Your shows, then a "Popular in" row per pick; an empty row is not drawn. The picker opens on first open (Save, or Skip, which saves a choice of none) and from Categories. Search is its own page with the on-screen keyboard. Subscribed is the web's way: the person's own list of shows matched by feed URL, reloaded after every subscribe, no marks kept on the TV. No server change. The TV still has no Unsubscribe on a show page.

The phone's per-row audiobook calls pass `facets=0` too (#231). No more work on Android Auto is planned (Pete, 2026-12-24).

## Asked for (Pete, 2026-12-24)

Also asked the same day: item 1 above, changed to a splash animation, and items 2 and 4, widened to movies and TV shows on the web and Android apps. Items 3 and 7 were confirmed. Items 12 to 15 were suggestions from 2026-11-30 that Pete agreed to.

### 10. ~~Call the TV library "TV Shows"~~ (built in #267)

**Asked:** rename the "TV" entry in the navigation to "TV Shows".

**Today:** the web's top bar and tab bar (`server/web/static/js/app.js`), the TV app's rail (`BrowseScreen.kt`) and the phone's library list all show the library's own name, which is "TV" on Pete's server. Nothing renames a library. `SyncConfigLibraries` (`server/internal/admin/admin.go`) matches libraries in `vcrx.yaml` by name, so changing the name there adds a second library beside the old one and leaves the watch history on the old one. **Do not rename it by editing `vcrx.yaml` alone.**

**Shape of the work:** server and web. Let an admin rename a library in Settings > Libraries, keeping its id, items, grants and watch history, and make a library declared in `vcrx.yaml` keep its link after the rename, so the next restart does not add it again. Every app then shows the new name with no change of its own. Also change the library type's label from "TV" to "TV Shows" in `views/manage.js` and `views/dlna.js`. Test that a rename followed by a restart leaves one library with its watch history.

### 11. ~~A full IPTV guide~~ (the TV grid is built in #277, the web grid after it)

**Asked:** the guide grid left over from item 6.

**Today:** the IPTV screen shows what is on now and next for each channel. There was no view of the evening ahead in any app. The server already has the route for it, `GET /api/v1/live/guide`, so the work is in the clients.

**Shape of the work:** TV first, then the web. Channels down the side and time across the top, opening on now, with the same groups and favourites as the IPTV screen. Choosing what is on now plays the channel; choosing something later shows its details. Load only the channels and hours on screen, since a guide can hold tens of thousands of programmes.

### 12. ~~Continue Watching on Google TV's home screen~~ (built in #287)

**Asked:** VCRX's Continue Watching in Google TV's own row, so an episode resumes without opening the app first.

**Today:** the TV app does not use the Watch Next API.

**Shape of the work:** TV only. Publish what VCRX's Continue Watching holds, and remove an entry when it is finished or removed there. Google TV's home screen is shared by everyone in the room, so settle first which profile's row it shows. A kid's profile must never bring up an adult's titles, and a PIN-protected profile must still ask for its PIN.

### 13. ~~A screensaver from the library~~ (built in #289)

**Asked:** slow crossfades of the library's backdrops with the title in the corner, as a Google TV screensaver.

**Shape of the work:** TV only, a DreamService. It shows only titles the current profile may see, and nothing when signed out. The title moves around the screen so it does not burn in.

### ~~14. Picture-based subtitles on the TV~~ (built, #273 and #296)

**Built:** the server draws a chosen picture subtitle into a converted video, and the web, TV and phone apps can pick one. Friends' titles are not offered it: the relay does not say the friend's server can. After a drawn-in subtitle that never plays, the text track that was on before does not come back. After a drawn-in stream has failed, a seek can bring it back to life, and a refused replacement then stops the film that was working (clearing `dead` in `played()` is not the cure: it brings back the dropped replacement). On the TV, the subtitles key pressed while a drawn-in subtitle gives way to a picked text track turns another track on instead of turning subtitles off. Speed on a 4K HDR file is not measured.

**Asked:** image subtitles (PGS, the kind on most 4K discs) when the video has to be converted.

**Today:** they show on the TV only when the file plays directly, never on a converted stream. `docs/PLAN.md` lists burning them in as still to come.

**Shape of the work:** server first. Burning a picture into the video means converting the video too, which costs far more than copying it, so it runs only when the viewer picks such a subtitle and counts against `max_transcodes`. Measure a 4K HDR file on the real host before promising it.

### 15. ~~Friends' titles on the TV~~ (built in #288)

~~**Left:** a friend's title always starts from the beginning, on the web too, although its place is saved.~~ (fixed: each person's place is kept on their own server)

**Asked:** titles from linked servers in the TV app, as the web app has them.

**Shape of the work:** TV, using the routes the web app already uses.

### 16. Bugs from the 2026-12-24 scan (the five below are fixed)

The rest of the scan's findings are tracked outside this repository until they are fixed.

- A finished film came back when a paused device was closed: #251.
- Saved posters needed the NAS: #249.
- A failed nightly backup was only logged: #252, `/readyz` now names it.
- Artwork copies were never deleted: #253.
- A scan could stat a NAS file inside its database transaction: #255.

### 17. ~~Hardware transcoding on Intel graphics~~ (built in #262)

**Left:** measure how many streams the real host holds with and without it, and set the limit from that. HDR sources and split-screen IPTV still convert on the CPU; item 14's burned-in subtitles will need a choice of their own.

**Before:** every video conversion ran on the CPU with libx264. `docs/REFERENCE.md` holds the research.

**Shape of the work:** server and Docker. VA-API through Intel's iHD driver, with the graphics device passed into the container. Off unless the device is there and a test encode works at startup, and libx264 as the fallback when a hardware encode fails. Cover HDR to SDR and burned-in subtitles (item 14), which need it most. Measure how many streams the real host holds with and without it, and set the limit from that.

### 18. Playback tests with real files

**Today:** `docs/PLAYBACK-COMPATIBILITY.md` says Dolby Vision has no sample and needs a real profile 5 and profile 8 file.

**Shape of the work:** a short list of real files played on a real TV: Dolby Vision 5 and 8, HDR10 at 4K, and surround sound (AC-3, E-AC-3, DTS, TrueHD) through the TV or receiver. Write down for each what VCRX decided, what the screen and speakers did, and the TV's model. The files stay out of the repository.

### 19. ~~An ARM image and a Linux installer~~ (built in #266, #263, #264 with Synology, #265 with Mac)

**Untested:** publishing from a real tag; the ARM image and the Linux download on real hardware, and `amd64` Linux natively; anything on a real Synology; `brew services start`, the macOS permission prompts and the Linux-built Mac program.

**Today:** the released image is `linux/amd64` only, and Docker is the only documented way to run the server. The server builds for Linux, macOS and Windows on a developer's machine (checked 2026-12-24); only the Linux image is run.

**Shape of the work:** first, publish the image for `linux/arm64` too, and start it on ARM in CI, not only build it. Then a Linux download: the binary with its checksum, a systemd service with its own user, ffmpeg from the system's packages, and a documented update that backs up the database first. Both are tested on every release. Unraid, Synology, Homebrew and Windows wait until someone asks.

### 20. Friends install it themselves

**Shape of the work:** two or three people install a release on their own machines from the README alone, with no help. Everything that stops them becomes an issue, and fixing those comes before new features. Ask which devices they watch on; the answer picks the next app.

## Asked for (Pete, 2027-01-01)

### 21. The buttons Plex's TV app has

**Asked:** look at Plex on the TV with a movie open, list its buttons, and add them.

**The player.** Everything behind Plex's gear is in the TV player's Settings menu: quality, speed, picture (Plex: Display Mode), sleep timer, repeat and playback info, and the top bar shows the time and when the film ends. Subtitles and audio tracks were there before. Not built:

- **Find subtitles** from the player. A movie's page has it.
- **Audio sync:** move the sound earlier or later.
- **Boost dialog** and **normalize loudness.** Plex turns both off while sound passes through to a receiver, and so would VCRX.

**A movie's page.** Built on the TV, in Plex's layout: watchlist, your own rating, lists, sound track, subtitles and quality before playing, finding subtitles, and File Info. Not built:

- **Watch together:** the same film in step on two TVs. The largest of these.
- **Manage:** refresh, Fix Match and delete from the TV. Fix Match is in the web app.
- **The film's logo** in place of its title: the server would keep one more picture per title.
- **Written reviews,** and the watchlist, ratings and lists in the web and phone apps.

**A show's, season's and episode's pages.** Built on the TV the same way, with the season in the episode strip, Play All and Shuffle. What is missing on a movie's page is missing here too, and:

- **Language options for one show:** Plex can keep a sound language for a show. VCRX keeps the subtitles chosen on one of its episodes, and has one sound language for everything.
- **Playlists.** A list holds movies and shows, not episodes.

Left out on purpose: More Ways to Watch (other streaming services) and the friends' activity line, which are Plex's own online service.

## Small things left over from 2026-12-24

Found while building or reviewing the items above. None loses data; most need an unusual moment. Seen in code or in a test model unless it says otherwise, so reproduce one before fixing it.

**Players**

- ~~Web: the "Playback failed" box stays after a seek that then works.~~ (fixed)
- ~~Web: after leaving in the middle of a subtitle switch, its message can still show on the next page.~~ (fixed)
- ~~Phone: a seek while a converted film is paused starts it.~~ (fixed)
- ~~Phone: Home pressed while a converted stream loads closes the player instead of opening the small window.~~ (fixed)
- ~~Phone: after a failed seek the error shows while the old stream plays on.~~ (fixed)
- ~~Phone: a text subtitle picked before the first stream opens is replaced by the forced one.~~ (fixed)
- ~~Phone: a drag on the music slider is not reset when the song changes under it.~~ (fixed)
- A drawn-in picture subtitle on a narrow phone video is small; nobody has looked at one.
- TV: a music library or an audiobook library chosen again in the rail while it is open further down may keep its place, as Home and the film and show libraries did. Their first card is asked to take focus, but nothing scrolls it back on screen. Read in the code, not tried. `StartsOver` (`HomeSection.kt`) is the fix.
- ~~TV: the screen does not go black while a dialog is open, so one left open for hours of music is a still picture.~~ (fixed)
- ~~TV: the IPTV guide's cache should drop what was used longest ago.~~ (fixed)
- ~~TV: a season page draws every still on screen again after playback, not only the one that changed.~~ (fixed)

**Lists**

- Android Auto reads an audiobook or podcast list again for each page the car asks for. A kept list must not outlive a profile switch.
- ~~Music albums and artists are still asked for once, 500 at most.~~ (fixed)
- ~~Phone: a film or show library lists 500 titles at most. The rest is reached by search only.~~ (fixed)
- TV: the grid of all movies or shows is not read again when you come back to it, so watched marks stay old, and a library that was taken away stays on screen until its next page is asked for.
- Music, audiobook and podcast lists are read whole (`allPages`). A title removed between two pages of one read hides one other until the list is opened again. `PagedList` has the check for it.
- TV: when a later page of a library fails, nothing says so. The next move up or down in the grid asks for it again.

**Server**

- A sign-out cuts films, a friend's films, extras, music and audiobooks still being sent to that device. Podcasts, Live Music Archive tracks and files sent outside a playback (a phone's download) go on to the end of the file. Missing: each has to be put in the list of open answers (`streamRegistry`) with its sign-in while it is sent, and podcast and archive audio needs a way to be stopped at all (`passAudio`).
- ~~Automatic subtitles: two refused files in one pass pause it for a day even when a download between them worked. Count again from zero after one that works, and test that the second refusal pauses.~~ (fixed)
- ~~Automatic subtitles: a used-up quota is logged on every pass, not once.~~ (fixed)
- ~~A failed ffmpeg run keeps its size guess for ten minutes.~~ (fixed)
- A profile or an account cannot be deleted (checked 2026-12-29: no route in `server/internal/api/server.go`, no `vcrx user` command, and no statement in the server deletes a row of `users`). Deleting one must take everything kept about that person with it.

**Code**

- Copied helpers left inside the TV app: `capabilities`, `toggle` and `stopIfRunning` (music and audiobook players), `rect` (two icon files), `Progress` (two playing screens), `refreshIfStale` (three screens).
- `RewindLogic.fromStream` in the TV app is called only by its test.

## Asked for earlier (Pete, 2026-11-03)

### 7. ~~Invites per person, not per device~~ (built in #270)

**Asked:** "save this for later". An invite link should cover the person it was sent to, not only the first browser that opens it.

**Today:** an invite is single-use by design, because the link is the credential (`server/internal/invites/invites.go`, `ErrInvalid` "used already, revoked, or expired"). Redeeming it signs in one browser as its own device principal until the invite's expiry. That bites when a friend opens the link in an app's built-in browser (Messages, Gmail, Instagram) and then in Safari, in a private window, after clearing cookies, or on a second device: each needs a new invite from the owner.

**Shape of the work:** server and web. (1) One invite covers up to about three devices within its first 7 days, and each redemption is its own device principal that Settings > Devices lists and revokes on its own, so revoking one never signs out the others. Keep the race guard in `Redeem` so two devices opening the link at once cannot exceed the count. The allowance is for ordinary device invites (`Mint`) only: a tape loan (`server/internal/loans`, one borrower and one loan per copy, `docs/PLAN.md` milestone 9 "Lend a tape") and a friend's server link (`MintPeer`) stay single-use. (2) A spent link sends a browser that is already signed in to Home, and anyone else sees "ask the owner for a new link" rather than the bare error. (3) TVs keep using the pairing flow (code on the TV, approve on a phone) as the obvious path, and the invite page says so. The access walk (`server/internal/api/access_test.go`) and `server/internal/invites/invites_test.go` cover the count, the window, revoking one device of several, and a loan or server invite refusing a second redemption. When it ships, update milestone 9 item 1 in `docs/PLAN.md`, which says invites are single-use. Stopgap until then: send a fresh link and tell the friend to open it in Safari or Chrome directly and bookmark the server.
