sub init()
    for each id in ["under", "over", "words", "tape", "counter", "above", "title", "facts", "overview", "cast", "tick", "fade"]
        m[id] = m.top.findNode(id)
    end for
    m.counter.font = heading(40)
    m.above.font = inter(28, true)
    m.title.font = heading(64)
    m.facts.font = inter(28, true)
    m.overview.font = inter(28)
    m.cast.font = inter(28)
    m.over.observeField("loadStatus", "onPicture")
    m.fade.observeField("state", "onFaded")
    m.tick.observeField("fire", "showFacts")
    m.tick.control = "start"
    m.words.visible = false
end sub

sub onItem()
    item = m.top.item
    if item = invalid then return
    m.words.visible = true
    stopped = stoppedAt(item)
    m.tape.visible = stopped > 0
    m.counter.text = counter(stopped)
    m.above.text = ""
    if item.kind = "episode" then m.above.text = joined([item.show_title, episodeCode(item)], "  ")
    m.title.text = item.title
    showFacts()
    m.overview.text = ""
    if has(item.overview)
        m.overview.text = item.overview
    else if has(item.tagline)
        m.overview.text = item.tagline
    end if
    names = []
    if item.cast <> invalid
        for each person in item.cast
            if names.count() < 3 then names.push(person.name)
        end for
    end if
    m.cast.text = names.join(", ")
    place()
    showBackdrop(item)
end sub

' One under another from the top, a line less of the plot after a name of two lines.
sub place()
    title = m.title.boundingRect().height
    m.overview.maxLines = 3
    if title > 100 then m.overview.maxLines = 2
    shown = []
    high = 0
    for each node in [m.tape, m.above, m.title, m.facts, m.overview, m.cast]
        there = node.visible
        if node.subtype() = "Label" then there = node.text <> ""
        if there
            tall = node.boundingRect().height
            shown.push({ node: node, tall: tall })
            high = high + tall + 10
        end if
    end for
    ' The middle of the room between the menu and the rows.
    y = 130 + Int((440 - high) / 2)
    if y < 130 then y = 130
    for each part in shown
        part.node.translation = [72, y]
        y = y + part.tall + 10
    end for
end sub

' The facts, with when it would end if played now, which moves on while the page sits open.
sub showFacts()
    item = m.top.item
    if item = invalid then return
    year = ""
    if item.year <> invalid then year = item.year.toStr()
    size = runtime(item.runtime_ms)
    if item.kind = "show"
        size = ""
        if num(item.child_count) > 0 then size = plural(item.child_count, "season")
    end if
    rating = ""
    if item.ratings <> invalid
        score = item.ratings.imdb
        if score = invalid then score = item.ratings.tmdb
        if score <> invalid then rating = "★ " + oneDecimal(score)
    end if
    m.facts.text = joined([year, item.content_rating, size, item.resolution, rating, endsAt(item, secondsToday(), clock24())], "   ")
end sub

' The new picture comes in over the old one, and only once it has loaded.
sub showBackdrop(item as object)
    id = item.id
    ' An episode borrows its show's.
    if item.kind = "episode" and item.show_id <> invalid then id = item.show_id
    address = ""
    if item.has_backdrop = true or item.kind = "episode" then address = m.global.server + "/api/v1/items/" + id.toStr() + "/artwork/backdrop?width=1280"
    if address = m.wanted then return
    m.wanted = address
    m.fade.control = "stop"
    m.over.opacity = 0
    if address = ""
        m.over.uri = ""
        m.under.uri = ""
    else
        showPicture(m.over, address)
    end if
end sub

sub onPicture()
    if m.wanted = "" or m.over.uri <> m.wanted then return
    if m.over.loadStatus = "ready"
        m.fade.control = "start"
    else if m.over.loadStatus = "failed"
        m.under.uri = ""
    end if
end sub

' It stays below the next one. The same address comes from what the Roku has just loaded.
sub onFaded()
    if m.fade.state = "stopped" and m.over.opacity = 1 and m.wanted <> "" then showPicture(m.under, m.wanted)
end sub
