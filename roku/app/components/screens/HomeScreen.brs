sub init()
    m.menu = m.top.findNode("menu")
    m.rows = m.top.findNode("rows")
    m.message = m.top.findNode("message")
    m.message.font = inter(30)
    setUpRows(m.rows)
    m.libraries = []
    m.old = true
    showMenu()
    m.menu.observeField("selected", "onMenu")
    m.rows.observeField("rowItemSelected", "onCard")
    m.top.observeField("active", "onActive")
    m.global.reports.observeField("saved", "onSaved")
end sub

sub showMenu()
    buttons = [{ id: "home", label: "Home", on: true }]
    for each library in m.libraries
        buttons.push({ id: library.id.toStr(), label: library.name })
    end for
    buttons.push({ id: "search", label: "Search" })
    buttons.push({ id: "settings", label: "Settings" })
    m.menu.buttons = buttons
end sub

sub onActive()
    if not m.top.active then return
    if m.rows.visible then m.rows.setFocus(true) else m.menu.setFocus(true)
    if m.old then load()
end sub

' A film was watched: Continue Watching is not what it was.
sub onSaved()
    m.old = true
    if m.top.active then load()
end sub

sub load()
    m.old = false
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
    if FormatJson(found) = FormatJson(m.libraries) then return
    m.libraries = found
    showMenu()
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
        m.message.text = "Nothing here yet. Films and shows come up as the server finds them."
        return
    end if
    m.message.text = ""
    at = m.rows.rowItemFocused
    first = not m.rows.visible
    showRows(m.rows, rows)
    m.rows.visible = true
    if first
        if m.top.active then m.rows.setFocus(true)
    else if at <> invalid and at.count() = 2 and at[0] < rows.count() and at[1] < rows[at[0]].items.count()
        m.rows.jumpToRowItem = at
    end if
end sub

sub onMenu()
    pressed = m.menu.selected
    if pressed = "home"
        load()
    else if pressed = "search"
        m.top.go = { page: "GridScreen", args: { title: "Search", search: true } }
    else if pressed = "settings"
        m.top.go = { page: "SettingsScreen" }
    else
        for each library in m.libraries
            if library.id.toStr() = pressed then m.top.go = { page: "GridScreen", args: { title: library.name, library: library.id } }
        end for
    end if
end sub

sub onCard()
    at = m.rows.rowItemSelected
    m.top.go = pageFor(m.rows.content.getChild(at[0]).getChild(at[1]).item)
end sub

function onKeyEvent(key as string, press as boolean) as boolean
    if not press then return false
    if key = "up" and m.rows.isInFocusChain()
        m.menu.setFocus(true)
        return true
    else if key = "down" and m.menu.isInFocusChain() and m.rows.visible
        m.rows.setFocus(true)
        return true
    else if key = "back" and m.rows.isInFocusChain()
        m.menu.setFocus(true)
        return true
    end if
    return false
end function
