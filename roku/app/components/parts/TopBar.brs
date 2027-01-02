sub init()
    for each id in ["pill", "menu", "clockGround", "clock", "tick"]
        m[id] = m.top.findNode(id)
    end for
    m.clock.font = inter(28, true)
    m.top.focusable = true
    m.top.observeField("focusedChild", "onFocus")
    m.menu.observeField("selected", "onSelected")
    m.tick.observeField("fire", "showTime")
    m.tick.control = "start"
    showTime()
end sub

sub draw()
    if m.top.places = invalid then return
    buttons = []
    for each place in m.top.places
        buttons.push({ id: place.id, label: place.label, icon: place.icon, on: place.id = m.top.here })
    end for
    ' A place the remote is on stays under it when the libraries come in.
    kept = m.top.here
    if m.menu.isInFocusChain() and m.menu.at <> "" then kept = m.menu.at
    m.menu.buttons = buttons
    m.menu.focusedId = kept
    left = Int((1920 - m.menu.span) / 2)
    m.menu.translation = [left, 36]
    m.pill.translation = [left - 8, 28]
    m.pill.width = m.menu.span + 16
end sub

' However the remote comes in, it starts on the page that is open.
sub onFocus()
    if not m.top.hasFocus() then return
    m.menu.focusedId = m.top.here
    m.menu.setFocus(true)
end sub

sub onSelected()
    m.top.chosen = m.menu.selected
end sub

sub showTime()
    time = timeOfDay(secondsToday(), clock24())
    if time = m.clock.text then return
    m.clock.text = time
    width = m.clock.boundingRect().width
    m.clock.translation = [1848 - 20 - width, 46]
    m.clockGround.translation = [1848 - 40 - width, 46]
    m.clockGround.width = width + 40
end sub
