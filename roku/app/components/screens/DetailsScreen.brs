' A film, a show, a season or an episode: what it is, what to press, and what is in it.
sub init()
    for each id in ["backdrop", "above", "title", "facts", "overview", "buttons", "rows", "message"]
        m[id] = m.top.findNode(id)
    end for
    m.above.font = inter(28, true)
    m.title.font = heading(76)
    m.facts.font = inter(28)
    m.overview.font = inter(28)
    m.message.font = inter(30)
    setUpRows(m.rows)
    m.rows.numRows = 1
    m.rows.vertFocusAnimationStyle = "floatingFocus"
    m.buttons.observeField("selected", "onButton")
    m.rows.observeField("rowItemSelected", "onCard")
    m.top.observeField("active", "onActive")
    m.global.reports.observeField("saved", "onSaved")
    m.top.focusable = true
    m.old = true
    m.item = invalid
end sub

sub onActive()
    if not m.top.active then return
    if m.item = invalid
        m.top.setFocus(true)
        m.message.text = "Loading"
    else if m.rowsHadFocus = true
        m.rows.setFocus(true)
    else
        m.buttons.setFocus(true)
    end if
    if m.old then load()
end sub

sub onSaved()
    m.old = true
    if m.top.active then load()
end sub

sub load()
    m.old = false
    ask("GET", "/api/v1/items/" + m.top.args.id.toStr(), invalid, "onItem")
end sub

sub onItem(event as object)
    answer = event.getData()
    if not succeeded(answer)
        m.old = true
        if m.item = invalid then m.message.text = answer.message
        return
    end if
    first = m.item = invalid
    item = answer.json
    m.item = item
    m.message.text = ""
    m.title.text = item.title
    m.above.text = ""
    if item.kind = "season" or item.kind = "episode"
        code = ""
        if item.kind = "episode" then code = episodeCode(item)
        m.above.text = joined([item.show_title, code], "  ·  ")
    end if
    m.facts.text = factLine(item)
    m.overview.text = ""
    ' Without a description the buttons and the row move up into its place.
    top = 290
    if has(item.overview)
        m.overview.text = item.overview
        top = 500
    end if
    m.buttons.translation = [72, top]
    m.rows.translation = [72, top + 110]
    if item.has_backdrop = true
        showPicture(m.backdrop, m.global.server + "/api/v1/items/" + item.id.toStr() + "/artwork/backdrop?width=1920")
    end if
    showButtons()
    if first and m.top.active then m.buttons.setFocus(true)
    if item.kind = "show" or item.kind = "season"
        ask("GET", "/api/v1/items/" + item.id.toStr() + "/children", invalid, "onChildren")
    else if first and item.kind = "movie"
        ask("GET", "/api/v1/items/" + item.id.toStr() + "/related", invalid, "onRelated")
    end if
end sub

function factLine(item as object) as string
    year = ""
    if item.year <> invalid then year = item.year.toStr()
    count = ""
    if item.kind = "show" then count = plural(num(item.child_count), "season")
    if item.kind = "season" then count = plural(num(item.child_count), "episode")
    rating = ""
    if item.ratings <> invalid and item.ratings.imdb <> invalid then rating = "IMDb " + Str(Int(item.ratings.imdb * 10 + 0.5) / 10).trim()
    genres = ""
    if item.genres <> invalid
        for i = 0 to item.genres.count() - 1
            if i < 3 then genres = joined([genres, item.genres[i]], ", ")
        end for
    end if
    return joined([year, count, runtime(item.runtime_ms), item.content_rating, rating, item.resolution, genres], "  ·  ")
end function

' What Play starts: the title itself, or for a show or season the episode the viewer is at.
function playable() as dynamic
    if m.item = invalid then return invalid
    if m.item.kind = "show" or m.item.kind = "season" then return m.item.next_episode
    return m.item
end function

sub showButtons()
    kept = ""
    if m.buttons.buttons <> invalid and m.buttons.isInFocusChain() then kept = m.pressed
    buttons = []
    target = playable()
    if target <> invalid
        code = ""
        if m.item.kind = "show" or m.item.kind = "season" then code = " " + episodeCode(target)
        at = 0
        if watchedPart(target) > 0 then at = target.watch.position_ms
        if at > 0
            buttons.push({ id: "play", label: "Resume" + code + "  " + clock(at), primary: true })
            buttons.push({ id: "startOver", label: "Start over" })
        else
            buttons.push({ id: "play", label: "Play" + code, primary: true })
        end if
    end if
    if m.item.trailer <> invalid and m.item.trailer.source = "local" and m.item.trailer.extra_id <> invalid
        buttons.push({ id: "trailer", label: "Trailer" })
    end if
    if isPlayed(m.item)
        buttons.push({ id: "unwatched", label: "Mark as not watched" })
    else
        buttons.push({ id: "watched", label: "Mark as watched" })
    end if
    m.buttons.buttons = buttons
    if has(kept) then m.buttons.focusedId = kept
end sub

sub onChildren(event as object)
    answer = event.getData()
    if not succeeded(answer) or answer.json.items.count() = 0 then return
    title = "Seasons"
    if m.item.kind = "season" then title = "Episodes"
    ' The page has the show's name already: a card says which episode it is.
    for each item in answer.json.items
        item.show_title = invalid
    end for
    fill({ id: "children", title: title, items: answer.json.items })
end sub

sub onRelated(event as object)
    answer = event.getData()
    if not succeeded(answer) or answer.json.items = invalid or answer.json.items.count() = 0 then return
    fill({ id: "related", title: "More like this", items: answer.json.items })
end sub

sub fill(row as object)
    at = m.rows.rowItemFocused
    was = m.rows.visible
    showRows(m.rows, [row])
    m.rows.visible = true
    if was and at <> invalid and at.count() = 2 and at[1] < row.items.count()
        m.rows.jumpToRowItem = [0, at[1]]
    else if m.item.kind = "season" and m.item.next_episode <> invalid
        for i = 0 to row.items.count() - 1
            if row.items[i].id = m.item.next_episode.id then m.rows.jumpToRowItem = [0, i]
        end for
    end if
end sub

sub onCard()
    m.rowsHadFocus = true
    at = m.rows.rowItemSelected
    m.top.go = pageFor(m.rows.content.getChild(at[0]).getChild(at[1]).item)
end sub

sub onButton()
    m.pressed = m.buttons.selected
    m.rowsHadFocus = false
    target = playable()
    if m.pressed = "play" and target <> invalid
        m.top.go = { page: "PlayerScreen", args: { id: target.id } }
    else if m.pressed = "startOver" and target <> invalid
        m.top.go = { page: "PlayerScreen", args: { id: target.id, from: 0 } }
    else if m.pressed = "trailer"
        m.top.go = { page: "PlayerScreen", args: { id: m.item.id, extra: m.item.trailer.extra_id, title: m.item.trailer.title } }
    else if m.pressed = "watched" or m.pressed = "unwatched"
        ask("PUT", "/api/v1/items/" + m.item.id.toStr() + "/watched", { played: m.pressed = "watched" }, "onWatched")
    end if
end sub

sub onWatched(event as object)
    answer = event.getData()
    if answer.code < 200 or answer.code >= 300
        m.facts.text = answer.message
        return
    end if
    ' Every page with a watch place on it reads it again, this one too.
    m.global.reports.saved = m.global.reports.saved + 1
end sub

function onKeyEvent(key as string, press as boolean) as boolean
    if not press then return false
    if key = "down" and m.buttons.isInFocusChain() and m.rows.visible
        m.rows.setFocus(true)
        return true
    else if key = "up" and m.rows.isInFocusChain()
        m.buttons.setFocus(true)
        return true
    else if key = "play" and playable() <> invalid
        m.top.go = { page: "PlayerScreen", args: { id: playable().id } }
        return true
    end if
    return false
end function
