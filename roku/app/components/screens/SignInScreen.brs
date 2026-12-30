' Three ways in: a profile of the household (when the server shows them to this network),
' a code that an admin approves on a phone, or a name and password.
sub init()
    for each id in ["title", "message", "pairing", "qr", "code", "people", "buttons"]
        m[id] = m.top.findNode(id)
    end for
    m.title.font = heading(56)
    m.message.font = inter(28)
    m.code.font = heading(72)
    m.buttons.observeField("selected", "onButton")
    m.people.observeField("itemSelected", "onPerson")
    m.top.observeField("active", "onActive")
    m.poll = CreateObject("roSGNode", "Timer")
    m.poll.observeField("fire", "onPoll")
    m.busy = false
    m.auto = false
    m.wantsCode = false
    m.profiles = []
    m.device = thisDevice()
end sub

sub onActive()
    if not m.top.active
        m.poll.control = "stop"
        return
    end if
    m.title.text = "Sign in"
    say("")
    if m.top.args.switching = true
        m.buttons.visible = false
        m.top.setFocus(true)
        ask("GET", "/api/v1/profiles", invalid, "onProfiles")
        return
    end if
    if has(m.top.args.message) then say(m.top.args.message)
    showButtons()
    m.buttons.setFocus(true)
    ask("GET", "/api/v1/server", invalid, "onServer")
end sub

sub say(words as string)
    m.message.text = words
end sub

sub showButtons()
    buttons = [
        { id: "pair", label: "Use a phone", primary: true }
        { id: "password", label: "Name and password" }
        { id: "server", label: "Another server" }
    ]
    if m.auto then buttons.unshift({ id: "auto", label: "Continue on this network" })
    m.buttons.buttons = buttons
    m.buttons.translation = [(1920 - m.buttons.boundingRect().width) / 2, 900]
end sub

sub onServer(event as object)
    answer = event.getData()
    if not succeeded(answer)
        say(answer.message)
        return
    end if
    if answer.json.setup_needed = true
        say("This server is new. Open " + m.global.server + " in a browser to set it up, then come back.")
    else if answer.json.profile_picker = true
        ask("GET", "/api/v1/profiles", invalid, "onProfiles")
    else if answer.json.auto_sign_in = true
        ' Without a question on a first visit, but not straight after signing out.
        ' While a phone code is up the button for it only waits for the way back.
        m.auto = true
        if m.wantsCode then return
        if has(m.top.args.message)
            showButtons()
        else
            signIn("/api/v1/auth/auto", { device: m.device })
        end if
    end if
end sub

sub onProfiles(event as object)
    answer = event.getData()
    if not succeeded(answer)
        if m.top.args.switching = true then say(answer.message)
        return
    end if
    if answer.json.profiles.count() = 0 then return
    m.profiles = answer.json.profiles
    root = CreateObject("roSGNode", "ContentNode")
    first = 0
    for i = 0 to m.profiles.count() - 1
        profile = m.profiles[i]
        node = root.createChild("ContentNode")
        picture = ""
        if has(profile.avatar_url) then picture = m.global.server + profile.avatar_url
        node.addFields({ name: profile.name, tint: profile.color, picture: picture, locked: profile.needs <> "none" })
        if profile.id = answer.json.focus_id then first = i
    end for
    shown = m.profiles.count()
    if shown > 6 then shown = 6
    m.people.numColumns = shown
    m.people.translation = [(1920 - (shown * 280 - 40)) / 2, 420]
    m.people.numRows = 1
    if m.profiles.count() > shown then m.people.numRows = 2
    m.people.content = root
    m.people.jumpToItem = first
    ' The answer can come while the page shows a phone code, or a keyboard: the people wait for it to go.
    if m.wantsCode then return
    m.title.text = "Who's watching?"
    m.people.visible = true
    if m.dialog = invalid then m.people.setFocus(true)
end sub

sub onPerson()
    m.person = m.profiles[m.people.itemSelected]
    if m.person.needs = "pin"
        askWords("StandardPinPadDialog", m.person.name, "Enter the PIN", "onSecret", true)
    else if m.person.needs = "password"
        askWords("StandardKeyboardDialog", m.person.name, "Enter the password", "onSecret", true)
    else
        signIn("/api/v1/auth/switch", { user_id: m.person.id, device: m.device })
    end if
end sub

sub onSecret(event as object)
    secret = dialogText()
    pressed = event.getData()
    closeDialog()
    if pressed <> 0 or secret = "" then return
    body = { user_id: m.person.id, device: m.device }
    if m.person.needs = "pin"
        body.pin = secret
    else
        body.password = secret
    end if
    signIn("/api/v1/auth/switch", body)
end sub

sub signIn(path as string, body as object)
    if m.busy then return
    m.busy = true
    say("Signing in")
    ask("POST", path, body, "onSignedIn")
end sub

sub onSignedIn(event as object)
    m.busy = false
    answer = event.getData()
    if succeeded(answer) and has(answer.json.token)
        finish(answer.json)
    else
        say(answer.message)
    end if
end sub

sub finish(session as object)
    name = ""
    if session.user <> invalid
        name = session.user.username
        if has(session.user.display_name) then name = session.user.display_name
    end if
    m.top.go = { action: "signedIn", token: session.token, userName: name }
end sub

sub onButton()
    pressed = m.buttons.selected
    if pressed = "pair"
        m.wantsCode = true
        m.buttons.buttons = [{ id: "stopPairing", label: "Back" }]
        m.buttons.translation = [(1920 - m.buttons.boundingRect().width) / 2, 900]
        m.people.visible = false
        m.title.text = "Use a phone"
        say("Asking for a code")
        ask("POST", "/api/v1/pair", { device: m.device }, "onPair")
    else if pressed = "stopPairing"
        stopPairing("")
    else if pressed = "password"
        askWords("StandardKeyboardDialog", "Name", "", "onName")
    else if pressed = "auto"
        signIn("/api/v1/auth/auto", { device: m.device })
    else if pressed = "server"
        m.top.go = { action: "changeServer" }
    end if
end sub

sub onName(event as object)
    m.name = dialogText()
    pressed = event.getData()
    closeDialog()
    ' The next dialog opens once this one is gone.
    m.askPassword = pressed = 0 and m.name <> ""
end sub

sub onPassword(event as object)
    password = dialogText()
    pressed = event.getData()
    closeDialog()
    if pressed = 0 and password <> "" then signIn("/api/v1/auth/login", { username: m.name, password: password, device: m.device })
end sub

sub onDialogClosed()
    if m.askPassword = true
        m.askPassword = false
        askWords("StandardKeyboardDialog", "Password", "For " + m.name, "onPassword", true)
    else if m.people.visible
        m.people.setFocus(true)
    else
        m.buttons.setFocus(true)
    end if
end sub

sub onPair(event as object)
    answer = event.getData()
    if not m.wantsCode then return
    if not succeeded(answer)
        stopPairing(answer.message)
        return
    end if
    m.pair = answer.json
    say("An admin of this server scans this with a phone on the home network, or opens " + m.global.server + "/pair, and approves this Roku.")
    if has(m.pair.verification_url) then say("An admin of this server scans this with a phone on the home network and approves this Roku.")
    m.code.text = m.pair.user_code
    ' A new name for each code: a picture with an old name is not read again.
    path = "tmp:/pair-" + CreateObject("roDateTime").AsSeconds().toStr() + ".png"
    bytes = CreateObject("roByteArray")
    bytes.FromBase64String(m.pair.qr_png)
    bytes.WriteFile(path)
    m.qr.uri = path
    m.pairing.visible = true
    m.poll.duration = m.pair.interval
    m.poll.control = "start"
end sub

sub onPoll()
    ask("POST", "/api/v1/pair/poll", { device_code: m.pair.device_code }, "onPolled", m.pair.device_code)
end sub

sub onPolled(event as object)
    answer = event.getData()
    if not m.pairing.visible or m.pair = invalid or answer.tag <> m.pair.device_code then return
    if succeeded(answer)
        if answer.json.status = "approved"
            finish(answer.json)
            return
        end if
    else if answer.code >= 400
        stopPairing("The code ran out or was refused. Ask for a new one.")
        return
    end if
    m.poll.control = "start"
end sub

sub stopPairing(words as string)
    m.poll.control = "stop"
    m.wantsCode = false
    m.pair = invalid
    m.pairing.visible = false
    m.title.text = "Sign in"
    if m.profiles.count() > 0
        m.title.text = "Who's watching?"
        m.people.visible = true
    end if
    showButtons()
    say(words)
    m.buttons.setFocus(true)
end sub

function onKeyEvent(key as string, press as boolean) as boolean
    if not press then return false
    if key = "down" and m.people.isInFocusChain() and m.buttons.visible
        m.buttons.setFocus(true)
        return true
    else if key = "up" and m.people.visible and m.buttons.isInFocusChain()
        m.people.setFocus(true)
        return true
    else if key = "back" and m.wantsCode
        stopPairing("")
        return true
    end if
    return false
end function
