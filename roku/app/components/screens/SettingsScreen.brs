sub init()
    m.top.findNode("title").font = heading(56)
    facts = m.top.findNode("facts")
    facts.font = inter(30)
    lines = ["Server: " + m.global.server, "This app: VCRX for Roku " + thisDevice().client_version]
    if m.global.userName <> "" then lines.unshift("Signed in as " + m.global.userName)
    facts.text = lines.join(Chr(10))
    m.buttons = m.top.findNode("buttons")
    m.note = m.top.findNode("note")
    m.note.font = inter(26)
    m.known = false
    m.top.focusable = true
    m.buttons.observeField("selected", "onButton")
    m.top.observeField("active", "onActive")
end sub

sub showButtons(household as boolean)
    buttons = [{ id: "signOut", label: "Sign out", primary: not household }, { id: "server", label: "Another server" }]
    if household then buttons.unshift({ id: "profile", label: "Switch profile", primary: true })
    m.buttons.buttons = buttons
end sub

sub onActive()
    if not m.top.active then return
    if m.known then m.buttons.setFocus(true) else m.top.setFocus(true)
    ask("GET", "/api/v1/me", invalid, "onMe")
end sub

sub onMe(event as object)
    answer = event.getData()
    ' The buttons come with what they cost: before this answer that is not known.
    if not m.known
        m.known = true
        showButtons(false)
        ' The remote may be in the menu by now.
        if m.top.isInFocusChain() then m.buttons.setFocus(true)
    end if
    warning = "If it signs out, or goes to another server, an admin has to approve it again."
    if not succeeded(answer)
        m.note.text = "Was this Roku let in by an admin? " + warning
    else if answer.json.kind = "token"
        m.note.text = "This Roku was let in by an admin. " + warning
    else
        m.note.text = ""
        ask("GET", "/api/v1/profiles", invalid, "onProfiles")
    end if
end sub

sub onProfiles(event as object)
    answer = event.getData()
    if succeeded(answer) and answer.json.profiles.count() > 1 then showButtons(true)
end sub

sub onButton()
    m.next = m.buttons.selected
    if m.next = "profile"
        ' Still signed in: the server swaps this sign-in for the other profile's.
        m.top.go = { page: "SignInScreen", args: { switching: true } }
        return
    end if
    ' The server forgets this sign-in too. No answer needed: the app forgets it either way.
    ask("POST", "/api/v1/auth/logout", invalid, "onSignedOut")
end sub

sub onSignedOut()
    if m.next = "server"
        m.top.go = { action: "changeServer" }
    else
        m.top.go = { action: "signOut" }
    end if
end sub

function onKeyEvent(key as string, press as boolean) as boolean
    if press and (key = "up" or key = "back")
        m.top.toMenu = true
        return true
    end if
    return false
end function
