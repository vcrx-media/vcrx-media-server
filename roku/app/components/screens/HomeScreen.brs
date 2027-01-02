sub init()
    m.rows = m.top.findNode("rows")
    m.message = m.top.findNode("message")
    m.hero = m.top.findNode("hero")
    m.rest = m.top.findNode("rest")
    m.message.font = inter(30)
    setUpRows(m.rows)
    m.rows.numRows = 2
    m.rows.showRowCounter = [true]
    m.known = {}
    m.resting = ""
    m.old = true
    m.top.focusable = true
    m.rest.observeField("fire", "onRest")
    m.rows.observeField("rowItemFocused", "onRow")
    m.top.observeField("again", "load")
    m.rows.observeField("rowItemSelected", "onCard")
    m.top.observeField("active", "onActive")
    m.global.reports.observeField("saved", "onSaved")
end sub

sub onActive()
    if not m.top.active then return
    if m.rows.visible then m.rows.setFocus(true) else m.top.setFocus(true)
    if m.old then load()
end sub

' A film was watched: Continue Watching is not what it was.
sub onSaved()
    m.old = true
    if m.top.active then load()
end sub

sub load()
    m.old = false
    m.known = {}
    if not m.rows.visible then m.message.text = "Loading"
    ask("GET", "/api/v1/home", invalid, "onHome")
    ask("GET", "/api/v1/libraries", invalid, "onLibraries")
end sub

sub onLibraries(event as object)
    answer = event.getData()
    if not succeeded(answer) then return
    found = []
    for each library in answer.json.libraries
        ' Music and audiobooks wait for a later version of this app.
        if library.kind = "movie" or library.kind = "show" then found.push(library)
    end for
    if FormatJson(found) <> FormatJson(m.global.libraries) then m.global.libraries = found
end sub

sub onHome(event as object)
    answer = event.getData()
    if not succeeded(answer)
        if not m.rows.visible then m.message.text = answer.message
        m.old = true
        return
    end if
    rows = []
    for each row in answer.json.rows
        if row.items.count() > 0 then rows.push(row)
    end for
    if rows.count() = 0
        m.rows.visible = false
        m.hero.visible = false
        m.message.text = "Nothing here yet. Films and shows come up as the server finds them."
        return
    end if
    m.message.text = ""
    m.hero.visible = true
    at = m.rows.rowItemFocused
    first = not m.rows.visible
    showRows(m.rows, rows, false)
    m.rows.visible = true
    if first
        ' The remote may be in the menu by now.
        if m.top.isInFocusChain() then m.rows.setFocus(true)
    else if at <> invalid and at.count() = 2 and at[0] < rows.count() and at[1] < rows[at[0]].items.count()
        m.rows.jumpToRowItem = at
    end if
    onRow()
end sub

' The hero shows the card the remote rests on; a run along a row asks for nothing.
sub onRow()
    m.rest.control = "stop"
    m.rest.control = "start"
end sub

sub onRest()
    at = m.rows.rowItemFocused
    if at = invalid or at.count() <> 2 or m.rows.content = invalid then return
    row = m.rows.content.getChild(at[0])
    if row = invalid or row.getChild(at[1]) = invalid then return
    item = row.getChild(at[1]).item
    ' "See all" is no title: the one before stays.
    if item.kind = "more" then return
    m.resting = item.id.toStr()
    known = m.known[m.resting]
    if known <> invalid
        m.hero.item = known
    else
        ' The card knows the name and the year; the plot and the cast are on the title itself.
        ask("GET", "/api/v1/items/" + m.resting, invalid, "onDetails", item)
    end if
end sub

sub onDetails(event as object)
    answer = event.getData()
    item = answer.tag
    if succeeded(answer)
        item = answer.json
        m.known[item.id.toStr()] = item
    end if
    if item.id.toStr() = m.resting then m.hero.item = item
end sub

sub onCard()
    at = m.rows.rowItemSelected
    m.top.go = pageFor(m.rows.content.getChild(at[0]).getChild(at[1]).item)
end sub

function onKeyEvent(key as string, press as boolean) as boolean
    ' Up from the first row, and Back from any, lead to the menu; Back in the menu leaves the app.
    if press and (key = "up" or key = "back")
        m.top.toMenu = true
        return true
    end if
    return false
end function
