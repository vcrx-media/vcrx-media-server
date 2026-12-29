# What should we watch?

Say as much or as little as you like about tonight, and VCRX offers a few titles from your own libraries, each with why. It works from what the server already holds: genres, ratings, running times, directors, actors, film series and your own viewing. It asks nothing on the internet and uses no language model.

The server chooses, so every app gets the same answer. The routes are under `/api/v1/picks` in the [API contract](../server/api/openapi.yaml); the code is `server/internal/catalog/picks*.go`.

Open it from Home on the web, the TV app or the phone app. An app hides it when the server is too old to have it. **Find something** answers with whatever is chosen, and nothing needs to be. Each pick has Play, Details and **Not this**, which keeps the title out of your picks until you press Undo or take it back from Dismissed titles. **Show me others** never repeats a title until you start again. After a thousand titles it asks you to start again.

Coming back to the page finds the same picks. The server is asked about them first (`only` in `POST /picks`), by the rules as they are now: a title that somebody here may no longer see is gone, and Play goes on from where you stopped. If the server does not answer, no kept pick shows. If someone you included has stopped sharing, you choose again.

## What you can choose

Everything is optional. With nothing chosen, you get three titles.

| Choice | What it does |
|---|---|
| Mood | Funny, relaxing, exciting, emotional, suspenseful, thought-provoking: titles with a genre that suits it. Nostalgic: at least 20 years old. Surprise me: anything, shuffled much more. |
| Audience | Kids: only titles rated PG or milder, for every account, an admin's too. A title with no rating, or one such as NR or Unrated, is left out. An episode with no rating of its own goes by its show's. An episode with one of its own needs it to be PG or milder, so an NR episode of a TV-PG show is left out. Family: nothing rated above PG-13 or TV-14; one with no rating may appear. Two people and friends: a small push for a few genres. |
| Time | Under 30, 60, 90 or 120 minutes. Every pick is shorter than the limit. A title whose length is not known is left out. |
| Seen | Not watched by you, or finished by you before. |
| Movies or TV episodes | One or the other. |
| Genre, decade, lowest rating | From the titles you may see. |
| Hide recently watched | Leaves out what you watched in the last 30 days. |
| Continue something unfinished | The next film of a series you started, or the next episode of a show you started. |

For a show, the pick is your next episode: the one Play would start. If the library holds two copies of the show, it is the copy you watched last, among those everyone may open. An untouched copy is offered only when you have watched none of those. The time limit, the rating limit and "not watched" are held to that episode.

## How it chooses

1. **What may appear.** Your access comes first: libraries, rating ceiling, label lists, highest resolution, lent titles. Then the audience, the time limit and what you dismissed. None of these is ever dropped.
2. **What fits** the other choices.
3. **Points.** Each title gets points for facts only:

| Fact | Points |
|---|---|
| Rating (IMDb, or TMDb when IMDb has too few votes) | 8 for each point above 5, and less below 5 |
| Each genre that suits the mood | 20, or 8 for a genre close to it. A genre that works against it: minus 25 |
| Each genre the audience tends to like | 8 |
| Alike one of the last six titles you finished (the same score as Because You Watched) | 6 each, up to 36 |
| The next film of a series, or a show, you started | 20 |
| A later film of a series when you have not seen the ones before | minus 20 |
| A film you finished, unless you asked for those | minus 40 |
| Genres, rating or length not known | minus 6 each |
| Shuffle | 0 to 23, or 0 to 99 for Surprise me |

The shuffle comes from a seed. The same request with the same seed, library and history gives the same answer.

Copies of one title count as one. Two films of one series are not offered together while something else fits.

**Reasons** are the facts that counted most, at most three: "Comedy and Romance, for something relaxing", "Rated 8.1 on IMDb", "1 h 28 min, inside your limit". Nothing is said that the data does not show. A title with missing facts is still offered, with a lower confidence.

## When nothing fits everything

VCRX drops choices in this order until something fits: decade, lowest rating, recently watched, mood, genre, unfinished, seen, movies or episodes. A choice that turns out not to be in the way is put back. The answer says which were dropped.

Your access, the audience and the time limit are never dropped. If one of those leaves nothing, the answer says which.

**Show me others** never repeats a title. When everything that fits has been shown it says so, and you can start again.

**Dismiss** keeps a title out of your picks until you take it back. It is yours alone and changes nothing else.

## Watching together

Household profiles can be included in each other's picks. This is off until each person turns it on for themselves. An admin decides for a kid's profile, and cannot decide for anyone else. The setting goes back to off when a profile becomes a kid's, stops being one, or leaves the household.

With others included, every pick is open to every one of them, and so is the episode it would play.

**What stays private.** The server reads only the history and dismissed titles of the person asking. What anyone else watched, started or dismissed is never read, so the answer is the same whatever they did, and adding or removing them says nothing about it. A test compares whole answers byte for byte. The price is that "not watched" means not watched by you: somebody else in the group may have seen it.

**What does not.** Adding a person can show that a title is not open to them, because it disappears. That is their access, not their viewing. People who turn this on also appear by name to the rest of the household as someone to include. A title you watched is named in a reason only if everyone in the group may see it.

**Resolution.** Everyone included must have a version of the title they may play. The version that plays is chosen for the profile that is signed in.

Invited devices, linked servers and accounts outside the household get picks from what they may see, and nothing about the household: no names, no one to include, no sharing setting.

## What plays around a pick

A trailer before a film, and the next episode after one, go by the rules of the person signed in. A pick for kids, for a family or for several people may have stricter rules than that. So the server marks those answers `restricted`, and then nothing starts by itself: no trailer or pre-roll comes before the pick, and after an episode the web player says that the next one waits for you. You can still start it yourself.

The address of the player carries this (`just=1`), and so does the pick's own page, for the Play buttons on it. For a show that page also carries the episode that was picked (`episode=`), so Play there starts the episode that is open to everyone. The show's usual next episode goes by the rules of the person signed in alone. A title opened in another way, such as from Home, plays as usual.

The TV app keeps to the rule too, for the pick and for its Details page, which opens on the picked episode of a show. After such a pick the TV's player closes and you are back where you started it, with no next episode offered. The phone app plays no trailers, and its player always closes at the end. **Play on TV**, from the web or the phone app, takes the rule to the TV ([REMOTE-CONTROL.md](REMOTE-CONTROL.md)).

## Speed

Titles and their facts are read once and kept for two minutes, so a film added to the library, or a changed genre or score, can take that long to count. So can a film that has become short enough, or mild enough. Nothing that has become too long, or is now rated too high, gets through meanwhile: access, age ratings, running times, history and dismissed titles are checked against the database before a title is picked.

`VCRX_HOME_PERF=1 go test ./internal/catalog -run HomePerformance -v` measures it on a generated library of 5,000 films and 500 shows. On an Apple silicon Mac mini, with other work running (2026-12-29), the server's part took:

| Request | First press | Later presses, median | Database queries, later presses |
|---|---|---|---|
| Anything, as an admin | 77 ms | 25 ms | 18 |
| Not watched, not recent | 94 ms | 42 ms | 19 |
| Four choices that nothing fits | 93 ms | 39 ms | 21 |
| Under five minutes, which nothing fits, so every show is checked | 187 ms | 124 ms | 20 |
| A kid's profile where no title has a rating, so all are checked | 216 ms | 171 ms | 36 |

These are times inside the server's code. Network time, a small home server, phones and TVs were not measured.
