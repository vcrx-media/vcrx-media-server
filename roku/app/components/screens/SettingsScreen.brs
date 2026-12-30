sub init()
    m.top.findNode("title").font = heading(56)
    facts = m.top.findNode("facts")
    facts.font = inter(30)
    lines = ["Server: " + m.global.server, "This app: VCRX for Roku " + thisDevice().client_version]
    if m.global.userName <> "" then lines.unshift("Signed in as " + m.global.userName)
    facts.text = lines.join(Chr(10))
    m.buttons = m.top.findNode("buttons")
    m.buttons.buttons = [{ id: "signOut", label: "Switch profile or sign out", primary: true }, { id: "server", label: "Another server" }]
    m.buttons.observeField("selected", "onButton")
    m.top.observeField("active", "onActive")
end sub

sub onActive()
    if m.top.active then m.buttons.setFocus(true)
end sub

sub onButton()
    m.next = m.buttons.selected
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
