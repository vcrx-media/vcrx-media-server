sub init()
    m.pages = m.top.findNode("pages")
    m.bar = m.top.findNode("bar")
    m.bar.observeField("chosen", "onPlace")
    m.top.backgroundColor = "0x000000FF"
    m.top.backgroundUri = ""
    palette = CreateObject("roSGNode", "RSGPalette")
    palette.colors = {
        DialogBackgroundColor: "0x1A1A1AFF", DialogItemColor: "0x008F11FF", DialogTextColor: "0xFFFFFFFF"
        DialogFocusColor: "0x008F11FF", DialogFocusItemColor: "0x000000FF", DialogSecondaryTextColor: "0xA3A3A3FF"
        DialogSecondaryItemColor: "0x008F114D", DialogInputFieldColor: "0x000000FF", DialogKeyboardColor: "0x000000FF", DialogFootprintColor: "0x002B05FF"
    }
    m.top.palette = palette

    m.global.addFields({ server: stored("server"), token: stored("token"), userName: stored("user"), libraries: [] })
    m.global.observeField("libraries", "onLibraries")
    onLibraries()
    m.global.addField("refused", "assocarray", true)
    m.reports = CreateObject("roSGNode", "ReportTask")
    m.reports.control = "RUN"
    m.global.addField("reports", "node", false)
    m.global.reports = m.reports
    m.global.observeField("refused", "onRefused")
    openFirst("")
end sub

' The page to start from, given what is known.
sub openFirst(message as string)
    while m.pages.getChildCount() > 0
        m.pages.removeChildIndex(m.pages.getChildCount() - 1)
    end while
    if m.global.server = ""
        push("ConnectScreen", { message: message })
    else if m.global.token = ""
        push("SignInScreen", { message: message })
    else
        push("HomeScreen", {})
    end if
end sub

sub push(name as string, args as object)
    count = m.pages.getChildCount()
    if count > 0
        under = m.pages.getChild(count - 1)
        under.active = false
        under.visible = false
    end if
    page = m.pages.createChild(name)
    page.observeField("go", "onGo")
    page.observeField("toMenu", "onToMenu")
    page.args = args
    if name = "HomeScreen"
        page.place = "home"
    else if args.place <> invalid
        page.place = args.place
    end if
    showBar(page)
    page.active = true
end sub

' The menu lies over the pages that are places in it.
sub showBar(page as object)
    m.bar.visible = page.place <> ""
    if page.place <> "" then m.bar.here = page.place
end sub

sub onLibraries()
    m.bar.places = menuPlaces(m.global.libraries)
end sub

sub onToMenu()
    if m.bar.visible then m.bar.setFocus(true)
end sub

' A place chosen in the menu. Every place lies right on top of Home, so Back leads there.
sub onPlace()
    chosen = m.bar.chosen
    page = m.pages.getChild(m.pages.getChildCount() - 1)
    if page.place = chosen
        page.active = true
        page.again = true
        return
    end if
    if chosen = "home"
        pop()
        return
    end if
    if m.pages.getChildCount() > 1
        page.active = false
        m.pages.removeChild(page)
    end if
    if chosen = "settings"
        push("SettingsScreen", { place: chosen })
    else if chosen = "search"
        push("GridScreen", { place: chosen, title: "Search", search: true })
    else
        for each place in m.bar.places
            if place.id = chosen then push("GridScreen", { place: chosen, title: place.label, library: chosen })
        end for
    end if
end sub

sub pop()
    count = m.pages.getChildCount()
    page = m.pages.getChild(count - 1)
    page.active = false
    m.pages.removeChild(page)
    under = m.pages.getChild(count - 2)
    under.visible = true
    showBar(under)
    under.active = true
end sub

' What a page asks for: { page, args }, { page, args, replace }, or one of the words below.
sub onGo(event as object)
    go = event.getData()
    if go.page <> invalid
        args = {}
        if go.args <> invalid then args = go.args
        if go.replace = true
            old = m.pages.getChild(m.pages.getChildCount() - 1)
            old.active = false
            m.pages.removeChild(old)
        end if
        push(go.page, args)
    else if go.action = "back"
        if m.pages.getChildCount() > 1 then pop()
    else if go.action = "server"
        store("server", go.server)
        m.global.server = go.server
        signOut()
        openFirst("")
    else if go.action = "signedIn"
        store("token", go.token)
        store("user", go.userName)
        m.global.userName = go.userName
        m.global.token = go.token
        ' Another profile may have other libraries.
        m.global.libraries = []
        openFirst("")
    else if go.action = "signOut"
        signOut()
        openFirst("You are signed out.")
    else if go.action = "changeServer"
        store("server", "")
        m.global.server = ""
        signOut()
        openFirst("")
    end if
end sub

sub signOut()
    store("token", "")
    store("user", "")
    m.global.token = ""
    m.global.userName = ""
    m.global.libraries = []
end sub

' An answer to a request made before a new sign-in does not end the new one.
sub onRefused(event as object)
    refused = event.getData()
    if refused.token = invalid or refused.token <> m.global.token or m.global.token = "" then return
    signOut()
    openFirst(refused.message)
end sub

function onKeyEvent(key as string, press as boolean) as boolean
    if key = "down" and press and m.bar.isInFocusChain()
        m.pages.getChild(m.pages.getChildCount() - 1).active = true
        return true
    end if
    if key = "back" and press and m.pages.getChildCount() > 1
        pop()
        return true
    end if
    ' On the first page Back leaves the app: the system does it.
    return false
end function
