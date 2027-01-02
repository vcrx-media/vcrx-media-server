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
    m.top.observeField("again", "onAgain")
    m.global.reports.observeField("saved", "onSaved")
    m.stale = {}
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
    refresh()
    if m.started then return
    m.started = true
    m.title.text = m.top.args.title
    if m.top.place <> ""
        ' The menu is over this page: what is on it starts lower.
        m.grid.translation = [72, 250]
        m.top.findNode("cover").height = 230
        m.title.translation = [72, 140]
        m.total.translation = [1148, 158]
    end if
    if m.top.args.search = true then askSearch() else more()
end sub

' Something was watched, or marked: the bars and badges here are read again.
sub onSaved()
    for offset = 0 to m.count - 1 step 200
        m.stale[offset.toStr()] = true
    end for
    if m.top.active then refresh()
end sub

' Only the parts of the list that are on the screen; the rest as the remote comes to them.
sub refresh()
    if m.count = 0 then return
    at = m.grid.itemFocused
    if at < 0 then at = 0
    last = at + 18
    if last > m.count - 1 then last = m.count - 1
    for each near in [at, last, at - 6]
        if near >= 0
            offset = 0
            if m.top.args.library <> invalid then offset = Int(near / 200) * 200
            if m.stale.doesExist(offset.toStr())
                m.stale.delete(offset.toStr())
                ask("GET", listAddress(offset), invalid, "onRefreshed", { offset: offset, words: m.words })
            end if
        end if
    end for
end sub

' Only cards that still stand where they stood: a list that changed is read whole when it is opened again.
sub onRefreshed(event as object)
    answer = event.getData()
    if not succeeded(answer) or answer.tag.words <> m.words then return
    items = answer.json.items
    for i = 0 to items.count() - 1
        card = m.grid.content.getChild(answer.tag.offset + i)
        if card <> invalid and card.item.id = items[i].id and FormatJson(card.item.watch) <> FormatJson(items[i].watch)
            m.grid.content.replaceChild(cardNode(items[i], false), answer.tag.offset + i)
        end if
    end for
end sub

' Where the titles from [offset] on are.
function listAddress(offset as integer) as string
    if m.top.args.search = true then return "/api/v1/search?limit=100&q=" + m.words.EncodeUriComponent()
    if m.top.args.library <> invalid then return "/api/v1/libraries/" + m.top.args.library.toStr() + "/items?limit=200&offset=" + offset.toStr()
    return "/api/v1/rows/" + m.top.args.row.EncodeUriComponent()
end function

sub onAgain()
    if m.top.args.search = true then askSearch()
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
        ask("GET", listAddress(0), invalid, "onItems", words)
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
    ask("GET", listAddress(m.count), invalid, "onItems")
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
            if m.top.args.search = true then m.message.text = "Nothing found. Press * to search again."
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
        ' The remote may be in the menu, or a dialog, by now.
        if m.top.isInFocusChain() then m.grid.setFocus(true)
    end if
end sub

sub onFocused()
    refresh()
    if m.count < m.all and m.grid.itemFocused > m.count - 40 then more()
end sub

sub onCard()
    m.top.go = pageFor(m.grid.content.getChild(m.grid.itemSelected).item)
end sub

function onKeyEvent(key as string, press as boolean) as boolean
    if not press then return false
    ' Not OK: the press that closes the keyboard comes here too.
    if key = "options" and m.top.args.search = true
        askSearch()
        return true
    else if m.top.place <> "" and (key = "up" or key = "back")
        m.top.toMenu = true
        return true
    end if
    return false
end function
