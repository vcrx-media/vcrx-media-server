# Performance

What is measured, how, and what the numbers were. A number here always comes with the machine and the date. Where nothing was measured, it says so.

Three kinds of check:

- **Held by CI.** Counts that are the same on every machine: statements, tables read from end to end, memory allocations, requests. A change that makes one of them worse fails its build.
- **Run by hand.** Times. They depend on the machine and what else it is doing, so CI does not judge them.
- **Not measured.** Listed at the end, so nobody takes silence for a good result.

## Held by CI

### Server

`TestPagesStayCheap` (`server/internal/catalog/pages_perf_test.go`) opens each page the clients ask for on a generated library: Home, a library page in several orders and filters, the filter counts, search, a film, a show, an episode and Related. The caller is an account with limits, which has the slowest queries. For each page the test holds:

- how many statements it runs. A question asked again for every card shows up here.
- that no table is read from end to end, from SQLite's own query plan. The few that may be are listed in the test with the reason.
- how many memory allocations it makes, with room to spare.
- that a page with a limit is full. A page with a few titles hides what each title costs.

`TestIdleScanCostsTheSameForMoreFiles` (`server/internal/library/idle_scan_test.go`) holds that a scan that finds nothing new opens no file, and asks the database the same number of questions for 160 files as for 40.

`TestNowNextReadsNoMoreOfALongGuide` (`server/internal/live/nownext_test.go`) holds that the channel list finds what is on now and next with one statement, and reads the programmes that have ended and are still kept, never the two weeks ahead.

`TestPosterIsCachedAndRevalidated` (`server/internal/api/artwork_cache_test.go`) holds that a client may keep a picture for a day, that asking again costs a 304 with no picture in it, and that a caller with no access gets a 404 even then.

When one of these fails after a change that is right, raise its number in the same pull request and say why there.

### Web

`scripts/web-smoke.mjs` opens Home with an empty browser cache, then again. It prints requests and bytes. It fails when Home asks the API more than 14 questions, or when the second visit fetches a picture again. The second visit must draw Home and load every picture the first one did, so a Home that failed does not pass.

## Run by hand

### Server times

```bash
cd server
go test ./internal/catalog -run '^$' -bench LargeLibrary -benchtime 20x
go test ./internal/library -run '^$' -bench IdleScan
VCRX_HOME_PERF=1 go test ./internal/catalog -run HomePerformance -v
```

The library is generated: 5,000 films, 500 shows with 10,000 episodes, and 20,000 plays. Measured 2026-12-29 on a Mac with an M4 Pro, with other builds running on it at the same time, so read them as an upper bound. Each is the mean of 20 calls, for the account with limits.

| Page | Time | Before the change below |
|---|---|---|
| Home | 270 ms | 306 ms |
| Library, 100 films by title | 28 ms | 33 ms |
| Library, 100 films by date added | 16 ms | 20 ms |
| Library, 100 unwatched films of a genre | 41 ms | 54 ms |
| Library, 10 shows | 13 ms | 16 ms |
| Library, 50 shows | 16 ms | 28 ms |
| Filter counts of a library | 47 ms | 48 ms |
| Search | 12 ms | 13 ms |
| Film page | 0.3 ms | 0.4 ms |
| Show page | 5 ms | 5 ms |
| Episode page | 0.8 ms | 0.8 ms |
| Related titles | 7 ms | 7 ms |

A scan of the 5,000 films that finds nothing new took 219 ms, with the files on the Mac's own disk. A network share is slower, and was not measured.

**The change:** a page of shows asked for the number of seasons and unwatched episodes of each show by itself. It now asks once for the whole page.

| | Before | After |
|---|---|---|
| Statements for a page of 500 shows | 983 | 9 |
| Time for that page | 164 ms | 61 ms |
| Statements for Home | 407 | 237 |

The statement counts are exact. The film pages do not use what changed: the differences in their times are the machine's.

### What is on now and next

`GET /live/channels` numbered every programme of the guide to find two for each channel. It now asks channel by channel, through an index that was there already. Measured 2026-12-29 on the same Mac, quieter (load average 12), with a generated guide of 700 channels and 190,347 programmes: two weeks ahead. The time is the median of 15 calls of the query with nothing else around it.

| | Before | After |
|---|---|---|
| Programmes read | 379,089 | 4,097 |
| Time | 481 ms | 4.3 ms |

The programmes read are counted when their end time is asked for, so the old way counted most of them twice. Once a guide has run for a day, about a day of ended programmes is read as well: near 50 for each channel with half-hour programmes. This guide had few of those.

### Web Home

Measured 2026-12-29 on the same Mac, headless Chrome against the dev server's sample library, which is small and has little artwork:

| | Requests | Size | To the API |
|---|---|---|---|
| Empty cache | 65 | 1,010 KB | 8 |
| Again | 64 | 64 KB | 8 |

## Known costs, not changed

- Home asks about six questions for each next episode in Continue Watching. The row stops at 40 titles, so the cost has a ceiling.
- `collection_items` has no index by title, so a film, show or episode page reads all of its key. That is a few thousand rows at most. An index needs a migration.
- The jobs that keep franchises (every 30 minutes) and smart collections (every 15 minutes) up to date write their members again even when nothing changed. This was read in the code, not measured.

## Not measured

- The server on a NAS or another slow machine, or with its database on a network share.
- Slow networks between a client and the server.
