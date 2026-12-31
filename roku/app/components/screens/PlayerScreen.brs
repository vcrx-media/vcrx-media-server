' Plays a film, an episode or a trailer. The server says how: the file as it is
' (progressive), or converted (hls). A converted stream starts at its own zero, so the
' place in the film is always m.base + the player's time, and each jump asks for a new stream.
'
' OK pauses. Left and Right jump, and a held key goes on jumping. Down goes to the buttons.
sub init()
    for each id in ["video", "words", "bars", "title", "how", "done", "knob", "at", "status", "total", "buttons", "skip", "loading", "menu", "menuTitle", "choices", "after", "afterTitle", "afterWords", "afterButtons"]
        m[id] = m.top.findNode(id)
    end for
    m.title.font = heading(48)
    m.menuTitle.font = heading(48)
    m.afterTitle.font = heading(64)
    m.words.font = inter(48, true)
    m.loading.font = inter(32)
    m.afterWords.font = inter(30)
    for each label in [m.how, m.at, m.status, m.total]
        label.font = inter(28)
    end for
    m.choices.font = inter(28)
    m.choices.focusedFont = inter(28, true)
    m.choices.color = "0xFFFFFFFF"
    m.choices.focusedColor = "0xFFFFFFFF"
    ' The app draws subtitles itself, so the player's own never come on top of them.
    m.video.suppressCaptions = true
    m.top.focusable = true

    m.video.observeField("state", "onState")
    m.video.observeField("position", "onPosition")
    m.buttons.observeField("selected", "onButton")
    m.skip.observeField("selected", "onSkip")
    m.choices.observeField("itemSelected", "onChoice")
    m.afterButtons.observeField("selected", "onAfter")
    m.global.reports.observeField("ended", "onEnded")
    m.top.observeField("active", "onActive")

    m.hide = timer(4, "onHide", false)
    m.repeatKey = timer(0.35, "onRepeat", true)
    m.land = timer(0.7, "onLand", false)
    m.beat = timer(10, "onBeat", true)
    m.count = timer(1, "onCount", true)
    m.again = timer(3, "readWords", false)

    ' One number for each start: an answer or a state of an older one is not for this one.
    ' m.stream does the same for the jumps within one converted session.
    m.turn = 0
    m.stream = 0
    m.session = invalid
    m.language = stored("subtitles")
end sub

function timer(seconds as float, handler as string, repeats as boolean) as object
    node = CreateObject("roSGNode", "Timer")
    node.duration = seconds
    node.repeat = repeats
    node.observeField("fire", handler)
    return node
end function

sub onActive()
    if m.top.active
        m.id = m.top.args.id
        m.audio = invalid
        begin(m.top.args.from, invalid)
    else
        finish()
        for each node in [m.hide, m.repeatKey, m.land, m.beat, m.count, m.again]
            node.control = "stop"
        end for
    end if
end sub

' --- Starting ---

' [from] is a place in milliseconds, or invalid for where the viewer stopped. [text] is the
' subtitle track to show, when one was picked by hand. The audio picked stays: a new title clears it.
sub begin(from as dynamic, picture as dynamic, text = invalid as dynamic)
    finish()
    m.turn = m.turn + 1
    m.stream = m.stream + 1
    m.item = invalid
    m.nextEpisode = invalid
    m.base = 0
    m.ms = 0
    m.duration = 0
    m.target = invalid
    m.paused = false
    m.moving = false
    m.held = invalid
    m.pressed = invalid
    m.asking = false
    m.later = invalid
    m.text = text
    m.cues = []
    m.chosen = invalid
    m.skipped = {}
    m.words.text = ""
    m.title.text = ""
    m.after.visible = false
    m.skip.visible = false
    m.menu.visible = false
    m.loading.visible = true
    m.bars.visible = false
    m.top.setFocus(true)

    body = { item_id: m.id, capabilities: deviceCaps() }
    if m.top.args.extra <> invalid then body.extra_id = m.top.args.extra
    if from <> invalid then body.start_position_ms = from
    if picture <> invalid then body.subtitle_track_id = picture
    m.wanted = from
    m.picture = picture
    ask("POST", "/api/v1/playback/sessions", body, "onSession", m.turn)
    if m.top.args.extra = invalid
        ask("GET", "/api/v1/items/" + m.id.toStr(), invalid, "onItem", m.turn)
    else
        m.title.text = m.top.args.title
    end if
end sub

sub onItem(event as object)
    answer = event.getData()
    if answer.tag <> m.turn or not succeeded(answer) then return
    m.item = answer.json
    m.nextEpisode = invalid
    if m.item.kind = "episode"
        m.nextEpisode = m.item.next_episode
        m.title.text = joined([m.item.show_title, episodeCode(m.item), m.item.title], "  ")
    else
        m.title.text = m.item.title
    end if
end sub

sub onSession(event as object)
    answer = event.getData()
    if answer.tag <> m.turn
        ' The page moved on before the server answered: that playback is not left open.
        if succeeded(answer) then report(answer.json.session_id, "stop", num(answer.json.resume_position_ms))
        return
    end if
    if not succeeded(answer)
        fail("Cannot play this here", answer.message)
        return
    end if
    if not m.top.active
        report(answer.json.session_id, "stop", num(answer.json.resume_position_ms))
        return
    end if
    m.session = answer.json
    m.began = false
    ' The server may have picked another file this time, with other audio in it.
    if m.audio <> invalid
        there = false
        for each choice in audioChoices(m.session)
            if choice.index = m.audio then there = true
        end for
        if not there then m.audio = invalid
    end if
    m.duration = num(m.session.version.duration_ms)
    m.ms = num(m.session.resume_position_ms)
    if m.wanted <> invalid then m.ms = m.wanted
    m.how.text = ""
    if isConverted(m.session) then m.how.text = "Converted"
    beat = num(m.session.heartbeat_interval_ms) / 1000
    if beat < 5 then beat = 10
    m.beat.duration = beat
    m.beat.control = "start"
    showButtons()
    pickWords()
    startAt(m.ms)
end sub

' Plays the open session from [ms].
sub startAt(ms as dynamic)
    m.loading.visible = true
    m.skip.visible = false
    if isConverted(m.session)
        m.moving = true
        m.video.control = "stop"
        ' One at a time: a new stream ends the one before it on the server, whichever was asked for last.
        if m.asking
            m.later = ms
            return
        end if
        m.asking = true
        m.sought = ms
        m.stream = m.stream + 1
        path = withQuery(m.session.stream.seek_url, "position_ms=" + ms.toStr())
        if m.audio <> invalid then path = path + "&audio=" + m.audio.toStr()
        ask("GET", path, invalid, "onStream", m.stream)
    else if m.began
        m.video.seek = ms / 1000
        if m.video.state = "paused" then m.video.control = "resume"
    else
        load(m.session.stream.url, 0, ms)
    end if
end sub

sub onStream(event as object)
    answer = event.getData()
    if answer.tag <> m.stream or m.session = invalid then return
    m.asking = false
    if m.later <> invalid
        ms = m.later
        m.later = invalid
        startAt(ms)
        return
    end if
    m.moving = false
    if not succeeded(answer)
        fail("Playback stopped", answer.message)
        return
    end if
    ' A copied stream starts at a whole picture, up to some seconds before the place asked for.
    load(answer.json.url, answer.json.start_ms, m.sought)
end sub

sub load(url as string, base as dynamic, ms as dynamic)
    m.base = base
    m.ms = ms
    content = CreateObject("roSGNode", "ContentNode")
    content.url = m.global.server + url
    content.title = m.title.text
    content.streamFormat = streamFormat(m.session)
    content.httpHeaders = ["Authorization: Bearer " + m.global.token]
    ' Always said, also for 0: a converted stream still grows, and a player left to itself
    ' would join it at its end, as it does with live television.
    content.playStart = 0
    if ms > base then content.playStart = (ms - base) / 1000
    m.video.content = content
    m.video.control = "play"
end sub

' --- While it plays ---

sub onState()
    if m.session = invalid or m.moving = true then return
    state = m.video.state
    m.loading.visible = state = "buffering"
    if state = "playing"
        if not m.began
            m.began = true
            tell("start")
            if m.audio <> invalid and not isConverted(m.session) then playAudio()
        else if m.paused = true
            tell("resume")
        end if
        m.paused = false
        m.status.text = ""
        showBars(4)
        showButtons()
    else if state = "paused"
        m.paused = true
        m.pausedAt = CreateObject("roTimespan")
        tell("pause")
        m.status.text = "Paused"
        showBars(0)
        showButtons()
    else if state = "error"
        words = m.video.errorMsg
        if not has(words) then words = "The player gave no reason."
        tell("error", words)
        fail("Playback stopped", words)
    else if state = "finished"
        ' A stream that broke off is not a film that was seen.
        if m.duration > 0 and m.ms < m.duration - 30000
            fail("Playback stopped", "The stream ended before the film did.")
        else
            if m.duration > 0 then m.ms = m.duration
            over()
        end if
    end if
end sub

sub onPosition()
    if m.session = invalid or m.moving = true or not m.began then return
    m.ms = m.base + Int(m.video.position * 1000)
    if m.duration = 0 and not isConverted(m.session) then m.duration = Int(m.video.duration * 1000)
    m.words.text = cueText(m.cues, m.ms)
    drawBars()
    watchMarkers()
end sub

sub onBeat()
    if m.session <> invalid and m.began and m.paused <> true and m.moving <> true then tell("progress")
end sub

sub tell(kind as string, words = "" as string)
    report(m.session.session_id, kind, m.ms, words)
end sub

sub report(session as string, kind as string, ms as dynamic, words = "" as string)
    event = { type: kind, position_ms: ms }
    if m.duration > 0 then event.duration_ms = m.duration
    if words <> "" then event.message = words
    m.global.reports.report = { session: session, event: event }
end sub

' Ends the session that is open, if there is one.
sub finish()
    m.beat.control = "stop"
    m.again.control = "stop"
    m.land.control = "stop"
    if m.session <> invalid then tell("stop")
    m.session = invalid
    m.video.control = "stop"
end sub

sub onEnded(event as object)
    ended = event.getData()
    if m.session = invalid or ended.session <> m.session.session_id then return
    fail("Playback stopped", ended.message)
end sub

' --- Jumping ---

sub jump(by as integer)
    if m.session = invalid or not m.began then return
    if m.target = invalid then m.target = m.ms
    m.target = within(m.target + by, m.duration)
    showBars(0)
    drawBars()
    m.land.control = "stop"
    m.land.control = "start"
end sub

sub onRepeat()
    if m.held <> invalid then jump(m.held)
end sub

' No key for a moment: go there.
sub onLand()
    if m.target = invalid or m.session = invalid then return
    moveTo(m.target)
end sub

sub moveTo(ms as dynamic)
    if pausedFor() > 540
        begin(ms, m.picture, m.chosen)
        return
    end if
    from = m.ms
    m.target = invalid
    m.ms = ms
    m.words.text = ""
    m.global.reports.report = { session: m.session.session_id, event: { type: "seek", position_ms: ms, from_position_ms: from } }
    startAt(ms)
    drawBars()
    showBars(4)
end sub

' --- Skip intro, Skip credits ---

sub watchMarkers()
    marker = markerAt(m.session, m.ms)
    if marker = invalid
        if m.skip.visible then hideSkip()
        return
    end if
    if marker.auto_skip = true and not m.skipped.doesExist(marker.kind)
        m.skipped[marker.kind] = true
        skipPast(marker)
        return
    end if
    if m.skip.visible then return
    label = "Skip intro"
    if marker.kind = "credits" then label = "Skip credits"
    m.skip.buttons = [{ id: "skip", label: label, primary: true }]
    m.skip.translation = [1848 - m.skip.boundingRect().width, 730]
    m.skip.visible = true
    if not m.menu.visible and not m.buttons.isInFocusChain() then m.skip.setFocus(true)
end sub

sub hideSkip()
    focused = m.skip.isInFocusChain()
    m.skip.visible = false
    if focused then m.top.setFocus(true)
end sub

sub onSkip()
    if m.session = invalid then return
    marker = markerAt(m.session, m.ms)
    hideSkip()
    if marker <> invalid then skipPast(marker)
end sub

sub skipPast(marker as object)
    if endsFile(marker, m.duration)
        m.ms = m.duration
        over()
    else
        moveTo(marker.end_ms)
    end if
end sub

' --- The bars and their buttons ---

' Shown for [seconds], or until something hides them with 0.
sub showBars(seconds as integer)
    drawBars()
    m.bars.visible = true
    m.hide.control = "stop"
    if seconds > 0
        m.hide.duration = seconds
        m.hide.control = "start"
    end if
    placeWords()
end sub

sub onHide()
    if m.paused = true or m.target <> invalid then return
    if m.buttons.isInFocusChain() then m.top.setFocus(true)
    m.bars.visible = false
    placeWords()
end sub

sub drawBars()
    ms = m.ms
    if m.target <> invalid then ms = m.target
    part = 0
    if m.duration > 0 then part = ms / m.duration
    if part > 1 then part = 1
    m.done.width = 1776 * part
    m.knob.translation = [54 + 1776 * part, 862]
    m.at.text = clock(ms)
    m.total.text = ""
    if m.duration > 0 then m.total.text = clock(m.duration)
end sub

' Subtitles stand above the bars when those are up.
sub placeWords()
    bottom = 1010
    if m.bars.visible then bottom = 810
    m.words.height = 400
    m.words.translation = [160, bottom - 400]
end sub

sub showButtons()
    label = "Pause"
    if m.paused = true then label = "Play"
    buttons = [{ id: "pause", label: label, primary: true }]
    if subtitleChoices(m.session).count() > 1 then buttons.push({ id: "subtitles", label: "Subtitles" })
    if audioChoices(m.session).count() > 1 then buttons.push({ id: "audio", label: "Audio" })
    buttons.push({ id: "startOver", label: "Start over" })
    kept = "pause"
    if m.pressed <> invalid then kept = m.pressed
    m.buttons.buttons = buttons
    m.buttons.focusedId = ""
    m.buttons.focusedId = kept
end sub

sub onButton()
    m.pressed = m.buttons.selected
    if m.pressed = "pause"
        playPause()
    else if m.pressed = "startOver"
        m.top.setFocus(true)
        moveTo(0)
    else
        openMenu(m.pressed)
    end if
end sub

sub playPause()
    if m.session = invalid or not m.began or m.moving = true then return
    if m.video.state = "paused"
        ' The server closes a session it hears nothing from for ten minutes, and a converted
        ' stream nobody reads for two: after such a pause the film is opened again at its place.
        if pausedFor() > 540
            begin(m.ms, m.picture, m.chosen)
        else if pausedFor() > 90 and isConverted(m.session)
            startAt(m.ms)
        else
            m.video.control = "resume"
        end if
    else
        m.video.control = "pause"
    end if
end sub

function pausedFor() as integer
    if m.paused <> true then return 0
    return m.pausedAt.TotalSeconds()
end function

' --- Subtitles and audio ---

sub openMenu(kind as string)
    if m.session = invalid then return
    m.menuKind = kind
    m.offered = subtitleChoices(m.session)
    m.menuTitle.text = "Subtitles"
    if kind = "audio"
        m.offered = audioChoices(m.session)
        m.menuTitle.text = "Audio"
    end if
    root = CreateObject("roSGNode", "ContentNode")
    now = 0
    for i = 0 to m.offered.count() - 1
        choice = m.offered[i]
        root.createChild("ContentNode").title = choice.label
        if kind = "audio"
            if choice.index = m.audio or (m.audio = invalid and choice.isDefault) then now = i
        else if m.picture <> invalid
            if choice.kind = "picture" and choice.id = m.picture then now = i
        else if m.chosen <> invalid and choice.id = m.chosen.id
            now = i
        end if
    end for
    m.choices.content = root
    m.choices.checkedItem = now
    m.choices.jumpToItem = now
    m.hide.control = "stop"
    m.menu.visible = true
    m.choices.setFocus(true)
end sub

sub closeMenu()
    m.menu.visible = false
    m.top.setFocus(true)
    showBars(4)
end sub

sub onChoice()
    choice = m.offered[m.choices.itemSelected]
    closeMenu()
    if m.session = invalid then return
    if m.menuKind = "audio"
        chooseAudio(choice)
        return
    end if
    if choice.kind = "picture"
        ' The server draws it into the film, which takes a session of its own.
        if m.picture = invalid or m.picture <> choice.id then begin(m.ms, choice.id)
        return
    end if
    m.language = ""
    if choice.kind = "text"
        m.language = "any"
        if has(choice.language) then m.language = choice.language
    end if
    store("subtitles", m.language)
    if m.picture <> invalid
        if choice.kind <> "text" then choice = invalid
        begin(m.ms, invalid, choice)
        return
    end if
    m.words.text = ""
    m.cues = []
    m.chosen = invalid
    if choice.kind = "text"
        m.chosen = choice
        readWords()
    end if
end sub

' As a session opens: the language that was on last time, forced tracks last.
sub pickWords()
    m.chosen = invalid
    if m.text <> invalid
        for each choice in subtitleChoices(m.session)
            if choice.kind = "text" and choice.id = m.text.id then m.chosen = choice
        end for
        m.text = invalid
        readWords()
        if m.chosen <> invalid then return
    end if
    if m.language = "" or m.picture <> invalid then return
    forced = invalid
    for each choice in subtitleChoices(m.session)
        if choice.kind = "text" and m.chosen = invalid and (m.language = "any" or choice.language = m.language)
            if Right(choice.label, 8) = "(forced)"
                if forced = invalid then forced = choice
            else
                m.chosen = choice
            end if
        end if
    end for
    if m.chosen = invalid then m.chosen = forced
    if m.chosen <> invalid then readWords()
end sub

sub readWords()
    if m.chosen = invalid or m.session = invalid then return
    ask("GET", m.chosen.url, invalid, "onWords", m.chosen.id)
end sub

sub onWords(event as object)
    answer = event.getData()
    if m.chosen = invalid or m.session = invalid or answer.tag <> m.chosen.id then return
    if answer.code = 202
        ' The server is still reading them out of the file.
        m.status.text = "Preparing subtitles"
        m.again.duration = 3
        if answer.retryAfter > 0 then m.again.duration = answer.retryAfter
        m.again.control = "start"
    else if answer.code = 200
        m.status.text = ""
        m.cues = parseVtt(answer.text)
    else
        m.chosen = invalid
        m.status.text = "These subtitles could not be read"
        showBars(4)
    end if
end sub

sub chooseAudio(choice as object)
    m.audio = choice.index
    if isConverted(m.session)
        startAt(m.ms)
    else
        playAudio()
    end if
end sub

sub playAudio()
    ' The file itself is playing: the player's own list is in the file's order, as the server's is.
    tracks = m.video.availableAudioTracks
    at = -1
    offered = audioChoices(m.session)
    for i = 0 to offered.count() - 1
        if offered[i].index = m.audio then at = i
    end for
    if tracks <> invalid and at >= 0 and at < tracks.count()
        m.video.audioTrack = tracks[at].Track
    else
        m.audio = invalid
        m.status.text = "This Roku does not offer that track"
        showBars(4)
    end if
end sub

' --- After it ---

sub over()
    finish()
    m.skip.visible = false
    m.bars.visible = false
    m.words.text = ""
    m.loading.visible = false
    if m.nextEpisode = invalid
        m.top.go = { action: "back" }
        return
    end if
    m.left = 10
    m.afterTitle.text = "Up next"
    showAfter([{ id: "next", label: "Play now", primary: true }, { id: "back", label: "Back" }])
    onCount()
    m.count.control = "start"
end sub

sub onCount()
    if m.left <= 0
        playNext()
        return
    end if
    m.afterWords.text = joined([episodeCode(m.nextEpisode), m.nextEpisode.title], "  ") + Chr(10) + "Starts in " + plural(m.left, "second")
    m.left = m.left - 1
end sub

sub playNext()
    m.count.control = "stop"
    m.id = m.nextEpisode.id
    m.audio = invalid
    begin(invalid, invalid)
end sub

sub fail(title as string, words as string)
    finish()
    m.moving = false
    m.loading.visible = false
    m.skip.visible = false
    m.menu.visible = false
    m.bars.visible = false
    m.words.text = ""
    m.afterTitle.text = title
    m.afterWords.text = words
    showAfter([{ id: "retry", label: "Try again", primary: true }, { id: "back", label: "Back" }])
end sub

sub showAfter(buttons as object)
    m.afterButtons.buttons = buttons
    m.afterButtons.translation = [(1920 - m.afterButtons.boundingRect().width) / 2, 640]
    m.after.visible = true
    m.afterButtons.setFocus(true)
end sub

sub onAfter()
    pressed = m.afterButtons.selected
    m.count.control = "stop"
    if pressed = "next"
        playNext()
    else if pressed = "retry"
        ' Where it stopped, or before it began the place that was asked for.
        from = m.wanted
        if m.ms > 0 then from = m.ms
        ' m.text is a track that was asked for and has had no session yet.
        text = m.chosen
        if m.text <> invalid then text = m.text
        begin(from, m.picture, text)
    else
        m.top.go = { action: "back" }
    end if
end sub

' --- The remote ---

function onKeyEvent(key as string, press as boolean) as boolean
    if not press
        m.held = invalid
        m.repeatKey.control = "stop"
        return false
    end if
    if m.after.visible then return false
    if m.menu.visible
        if key = "back" or key = "left" then closeMenu()
        return true
    end if
    if key = "back"
        if m.buttons.isInFocusChain()
            m.top.setFocus(true)
            return true
        end if
        return false
    else if key = "OK" or key = "play"
        playPause()
        return true
    else if key = "options"
        openMenu("subtitles")
        return true
    else if key = "down"
        if m.session <> invalid
            showBars(8)
            m.buttons.setFocus(true)
        end if
        return true
    else if key = "up"
        if m.skip.visible then m.skip.setFocus(true) else m.top.setFocus(true)
        if m.bars.visible then showBars(4)
        return true
    end if
    steps = { left: -10000, right: 30000, rewind: -60000, fastforward: 60000, replay: -10000 }
    if steps[key] = invalid then return false
    m.held = steps[key]
    jump(m.held)
    m.repeatKey.control = "start"
    return true
end function
