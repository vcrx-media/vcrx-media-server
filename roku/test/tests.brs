' The app's rules, run by brs-node without a Roku (test/run.sh).
sub main()
    m.bad = 0
    m.good = 0
    addresses()
    words()
    tape()
    menu()
    capabilities()
    subtitles()
    playing()
    print "tests: "; m.good.toStr(); " right, "; m.bad.toStr(); " wrong"
end sub

sub same(what as string, got as dynamic, want as dynamic)
    if FormatJson([got]) = FormatJson([want])
        m.good = m.good + 1
    else
        m.bad = m.bad + 1
        print "WRONG "; what; ": "; FormatJson([got]); " and not "; FormatJson([want])
    end if
end sub

sub addresses()
    same("bare address", serverUrl(" 192.168.1.20 "), "http://192.168.1.20:3750")
    same("with a port", serverUrl("192.168.1.20:8080"), "http://192.168.1.20:8080")
    same("https keeps its port", serverUrl("https://Vcrx.Example.com/home"), "https://vcrx.example.com")
    same("http, path cut", serverUrl("HTTP://tapes/web"), "http://tapes:3750")
    same("nothing", serverUrl("  "), "")
    same("words", serverUrl("my server"), "")
    same("query", withQuery("/a?b=1", "c=2"), "/a?b=1&c=2")
    same("first query", withQuery("/a", "c=2"), "/a?c=2")
end sub

sub words()
    same("clock", clock(4500000), "1:15:00")
    same("short clock", clock(65999), "1:05")
    same("clock of nothing", clock(invalid), "0:00")
    same("runtime", runtime(6900000), "1 hr 55 min")
    same("whole hours", runtime(7200000), "2 hr")
    same("scores", [oneDecimal(7), oneDecimal(8.35), oneDecimal(6.3)], ["7.0", "8.4", "6.3"])
    same("no runtime", runtime(invalid), "")
    episode = ParseJson("{" + Chr(34) + "kind" + Chr(34) + ":" + Chr(34) + "episode" + Chr(34) + "}")
    episode.title = "Low Tide"
    same("no numbers", episodeCode(episode), "")
    episode.season_number = 1
    episode.episode_number = 3
    episode.episode_number_end = 4
    same("two in one file", episodeCode(episode), "S1 E3-4")
    same("card without a show", cardLines(episode), ["S1 E3-4  Low Tide", ""])
    episode.show_title = "Quiet Street"
    same("card", cardLines(episode), ["Quiet Street", "S1 E3-4  Low Tide"])
    same("film card", cardLines({ kind: "movie", title: "Paper Trail", year: 1998 }), ["Paper Trail", "1998"])
    same("part seen", watchedPart({ runtime_ms: 1000, watch: { position_ms: 250, duration_ms: invalid } }), 0.25)
    same("never over 1", watchedPart({ runtime_ms: 100, watch: { position_ms: 250 } }), 1)
    same("not started", watchedPart({ runtime_ms: 100 }), 0)
    same("poster", artworkPath({ id: 7, has_poster: true }, false), "/api/v1/items/7/artwork/poster?width=320")
    same("no poster", artworkPath({ id: 7, has_poster: false }, false), "")
    same("frame of an episode", artworkPath({ id: 7, kind: "episode" }, true), "/api/v1/items/7/artwork/thumb?width=480")
    same("language", languageName("ger"), "German")
    same("unknown language", languageName("xyz"), "XYZ")
end sub

sub tape()
    film = { kind: "movie", runtime_ms: 6000000, watch: { position_ms: 3480000 } }
    eight = 20 * 3600
    same("stopped", [stoppedAt(film), counter(2530000)], [3480000, "0:42:10"])
    same("left", timeLeft(film), "42 min left")
    same("hours left", timeLeft({ kind: "episode", runtime_ms: 14400000, watch: { position_ms: 60000 } }), "3 h 59 min left")
    same("whole hours left", timeLeft({ kind: "movie", runtime_ms: 7260000, watch: { position_ms: 60000 } }), "2 h left")
    same("nearly over", timeLeft({ kind: "movie", runtime_ms: 100000, watch: { position_ms: 90000 } }), "Ending")
    same("ends", [endsAt(film, eight, false), endsAt(film, eight, true)], ["Ends 8:42 PM", "Ends 20:42"])
    film.watch.played = true
    same("watched to the end: it starts over", [stoppedAt(film), timeLeft(film), endsAt(film, eight, false)], [0, "", "Ends 9:40 PM"])
    same("a show has no end", endsAt({ kind: "show", runtime_ms: 1000 }, eight, false), "")
    same("no length known", endsAt({ kind: "movie" }, eight, false), "")
    same("midnight and noon", [timeOfDay(0, false), timeOfDay(86400 + 300, true), timeOfDay(12 * 3600, false)], ["12:00 AM", "00:05", "12:00 PM"])
end sub

function placeNames(libraries as object) as string
    names = []
    for each place in menuPlaces(libraries)
        names.push(place.label)
    end for
    return names.join(" ")
end function

sub menu()
    tv = { id: 1, kind: "show", name: "TV" }
    films = { id: 2, kind: "movie", name: "Movies" }
    same("films before shows", placeNames([tv, films]), "Home Movies Shows Settings Search")
    same("two show libraries keep their names", placeNames([tv, { id: 3, kind: "show", name: "Kids" }]), "Home TV Kids Settings Search")
    same("before the libraries are known", placeNames([]), "Home Settings Search")
end sub

function codecNames(list as object) as string
    names = []
    for each entry in list
        names.push(entry.codec)
    end for
    return names.join(" ")
end function

sub capabilities()
    plain = buildCaps({}, {}, "1080p", invalid)
    same("the least a Roku plays", codecNames(plain.video_codecs) + " / " + codecNames(plain.audio_codecs), "h264 / aac mp3")
    same("no HDR", plain.hdr_types, [])
    same("stereo AAC", plain.audio_codecs[0].max_channels, 2)
    same("asks for HLS", [plain.hls_stream, plain.fmp4_stream], [true, false])
    same("1080p", [plain.max_width, plain.max_height], [1920, 1080])
    full = buildCaps({ hevc: true, hevc10: true, vp9: true, av1: true }, { aac6: true, ac3: true, eac3: true, eac38: true, dts: true }, "2160p60b10", { Hdr10: true, DolbyVision: true })
    same("a 4K Roku", codecNames(full.video_codecs) + " / " + codecNames(full.audio_codecs), "h264 hevc vp9 av1 / aac mp3 ac3 eac3 dts")
    same("4K HEVC", [full.video_codecs[1].max_width, full.video_codecs[1].max_bit_depth], [3840, 10])
    same("H.264 stays 1080p", full.video_codecs[0].max_width, 1920)
    same("HDR", full.hdr_types, ["hdr10", "dolby_vision"])
    same("8-bit HEVC only", buildCaps({ hevc: true }, {}, "1080p", {}).video_codecs[1].profiles, ["main"])
    same("no answer", decodes(invalid), false)
end sub

sub subtitles()
    nl = Chr(10)
    body = "WEBVTT" + nl + nl + "1" + nl + "00:01.000 --> 00:04.000 align:start" + Chr(13) + nl + "<i>Low</i> tide" + Chr(13) + nl + "&amp; high" + nl + nl
    body = body + "01:00:03.500 --> 01:00:05.250" + nl + "Later" + nl + nl + "NOTE nothing" + nl + nl + "00:09.000 --> 00:08.000" + nl + "Backwards"
    cues = parseVtt(body)
    same("cues", cues.count(), 2)
    same("first", cues[0], { from: 1000, till: 4000, text: "Low tide" + nl + "& high" })
    same("hours", [cues[1].from, cues[1].till], [3603500, 3605250])
    same("before", cueText(cues, 999), "")
    same("in", cueText(cues, 1000), "Low tide" + nl + "& high")
    same("after", cueText(cues, 4000), "")
    same("a lone <", vttPlain("3 < 4"), "3 < 4")
    same("escaped twice", vttPlain("&amp;lt;"), "&lt;")
    same("two at once", cueText([{ from: 0, till: 9, text: "a" }, { from: 1, till: 9, text: "b" }], 2), "a" + nl + "b")
end sub

sub playing()
    direct = { stream: { protocol: "progressive" }, version: { container: "matroska,webm" } }
    same("unknown container", streamFormat(direct), "")
    direct.version.container = "mkv"
    same("mkv", streamFormat(direct), "mkv")
    direct.version.container = "mov,mp4,m4a,3gp,3g2,mj2"
    same("ffprobe's mp4", streamFormat(direct), "mp4")
    same("converted", streamFormat({ stream: { protocol: "hls" }, version: { container: "mkv" } }), "hls")
    same("before the start", within(-5, 100000), 0)
    same("past the end", within(200000, 100000), 99000)
    same("length unknown", within(200000, 0), 200000)
    intro = { kind: "intro", start_ms: 1000, end_ms: 20000 }
    credits = { kind: "credits", start_ms: 90000, end_ms: 100000 }
    session = { markers: [intro, credits], skip_markers: "button" }
    same("in the intro", markerAt(session, 1000).kind, "intro")
    same("its last second", markerAt(session, 19500), invalid)
    same("the film ends", [endsFile(credits, 100500), endsFile(credits, 200000), endsFile(intro, 20000)], [true, false, false])
    session.skip_markers = "off"
    same("turned off", markerAt(session, 1000), invalid)
    text = { url: "/s/1", track_id: 1, language: "eng", is_forced: true }
    picture = { id: 9, is_image_based: true, language: "fre" }
    session = { webvtt_subtitles: [text], version: { subtitle_tracks: [picture, { id: 1, is_image_based: false }], audio_tracks: [{ index: 1, language: "eng", channels: 6, is_default: true }] } }
    same("no picture tracks unless the server draws them", subtitleChoices(session).count(), 2)
    session.subtitle_burn = true
    choices = subtitleChoices(session)
    same("choices", [choices[0].label, choices[1].label, choices[2].label], ["Off", "English (forced)", "French (picture)"])
    same("audio", audioChoices(session)[0].label, "English  5.1")
end sub
