' Many titles: a library (200 at a time as the remote goes down), a Home row's "See all", or a search.
sub init()
    m.grid = m.top.findNode("grid")
    m.title = m.top.findNode("title")
    m.total = m.top.findNode("total")
    m.message = m.top.findNode("message")
    m.title.font = heading(56)
    m.total.font = inter(26)
    m.message.font = inter(30)
    m.grid.observeField("itemSelected", "onCard")
    m.grid.observeField("itemFocused", "onFocused")
    m.top.observeField("active", "onActive")
    m.count = 0
    m.all = 0
    m.asking = false
    m.words = ""
    m.started = false
    m.top.focusable = true
end sub

sub onActive()
    if not m.top.active then return
    if m.grid.visible then m.grid.setFocus(true) else m.top.setFocus(true)
    if m.started then return
    m.started = true
    m.title.text = m.top.args.title
    if m.top.args.search = true then askSearch() else more()
end sub

sub askSearch()
    askWords("StandardKeyboardDialog", "Search", "A film, a show or an episode", "onSearch", false, m.words)
end sub

sub onSearch(event as object)
    words = dialogText().trim()
    pressed = event.getData()
    m.searching = pressed = 0 and words <> ""
    if m.searching
        m.words = words
        m.title.text = "Search: " + words
        m.count = 0
        m.grid.visible = false
        m.message.text = "Searching"
        ask("GET", "/api/v1/search?limit=100&q=" + words.EncodeUriComponent(), invalid, "onItems", words)
    end if
    closeDialog()
end sub

sub onDialogClosed()
    if m.grid.visible then m.grid.setFocus(true) else m.top.setFocus(true)
    ' Back from the first search leaves the page, which has nothing on it.
    if m.words = "" then m.top.go = { action: "back" }
end sub

sub more()
    if m.asking then return
    m.asking = true
    if m.count = 0 then m.message.text = "Loading"
    if m.top.args.library <> invalid
        ask("GET", "/api/v1/libraries/" + m.top.args.library.toStr() + "/items?limit=200&offset=" + m.count.toStr(), invalid, "onItems")
    else
        ask("GET", "/api/v1/rows/" + m.top.args.row.EncodeUriComponent(), invalid, "onItems")
    end if
end sub

sub onItems(event as object)
    m.asking = false
    answer = event.getData()
    if m.top.args.search = true and answer.tag <> m.words then return
    if not succeeded(answer)
        if m.count = 0 then m.message.text = answer.message
        return
    end if
    items = answer.json.items
    if m.count = 0
        if items.count() = 0
            m.message.text = "Nothing here."
            if m.top.args.search = true then m.message.text = "Nothing found. Press up to search again."
            return
        end if
        m.grid.content = CreateObject("roSGNode", "ContentNode")
    end if
    nodes = []
    for each item in items
        nodes.push(cardNode(item, false))
    end for
    m.grid.content.appendChildren(nodes)
    m.first = m.count = 0
    m.count = m.count + items.count()
    m.all = m.count
    if answer.json.total <> invalid and items.count() > 0 then m.all = answer.json.total
    m.total.text = plural(m.all, "title")
    m.message.text = ""
    if m.first
        m.grid.visible = true
        m.grid.jumpToItem = 0
        if m.top.active and m.dialog = invalid then m.grid.setFocus(true)
    end if
end sub

sub onFocused()
    if m.count < m.all and m.grid.itemFocused > m.count - 40 then more()
end sub

sub onCard()
    m.top.go = pageFor(m.grid.content.getChild(m.grid.itemSelected).item)
end sub

function onKeyEvent(key as string, press as boolean) as boolean
    ' Up from the first row searches again. Not OK: the press that closes the keyboard comes here too.
    if press and m.top.args.search = true and (key = "up" or key = "options")
        askSearch()
        return true
    end if
    return false
end function
