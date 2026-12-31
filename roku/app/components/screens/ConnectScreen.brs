sub init()
    m.top.findNode("title").font = heading(56)
    m.message = m.top.findNode("message")
    m.message.font = inter(28)
    m.buttons = m.top.findNode("buttons")
    m.buttons.buttons = [{ id: "address", label: "Enter the address", primary: true }]
    m.buttons.translation = [(1920 - m.buttons.boundingRect().width) / 2, 680]
    m.buttons.observeField("selected", "onEnter")
    m.top.observeField("active", "onActive")
    m.typed = ""
end sub

sub onActive()
    if not m.top.active then return
    m.message.text = "The address of the computer that runs VCRX, as you open it in a browser. For example 192.168.1.20"
    if has(m.top.args.message) then m.message.text = m.top.args.message
    m.buttons.setFocus(true)
end sub

sub onEnter()
    askWords("StandardKeyboardDialog", "Server address", "For example 192.168.1.20", "onTyped", false, m.typed)
end sub

sub onTyped(event as object)
    text = dialogText()
    pressed = event.getData()
    closeDialog()
    if pressed <> 0 then return
    m.typed = text
    m.trying = serverUrl(text)
    if m.trying = ""
        m.message.text = "That is not an address. Type it like 192.168.1.20"
        return
    end if
    m.message.text = "Looking for VCRX at " + m.trying
    send({ method: "GET", url: m.trying + "/api/v1/server", tag: m.trying }, "onServer")
end sub

sub onDialogClosed()
    m.buttons.setFocus(true)
end sub

sub onServer(event as object)
    answer = event.getData()
    if answer.tag <> m.trying then return
    if succeeded(answer) and answer.json.product = "vcrx-media-server"
        m.top.go = { action: "server", server: m.trying }
    else if answer.code = 0
        m.message.text = "Nothing answers at " + m.trying + ". Is the server on, and on the same network as this Roku?"
    else
        m.message.text = m.trying + " answers, but it is not a VCRX server."
    end if
end sub
