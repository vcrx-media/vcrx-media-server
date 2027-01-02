sub init()
    m.strip = m.top.findNode("strip")
    m.at = 0
    m.nodes = []
    m.font = inter(28, true)
    m.top.focusable = true
    m.top.observeField("focusedChild", "draw")
end sub

sub onButtons()
    kept = m.top.focusedId
    m.strip.removeChildrenIndex(m.strip.getChildCount(), 0)
    m.nodes = []
    menu = m.top.look = "menu"
    high = 72
    shape = "button"
    edge = "ring"
    side = 32
    gap = 20
    if menu
        high = 68
        shape = "capsule"
        edge = "capsule_ring"
        side = 30
        gap = 4
    end if
    m.high = high
    x = 0
    for each button in m.top.buttons
        node = m.strip.createChild("Group")
        node.translation = [x, 0]
        fill = node.createChild("Poster")
        fill.uri = "pkg:/images/" + shape + ".9.png"
        ring = node.createChild("Poster")
        ring.uri = "pkg:/images/" + edge + ".9.png"
        if has(button.icon)
            label = node.createChild("Poster")
            label.uri = button.icon
            label.width = 40
            label.height = 40
            label.translation = [20, (high - 40) / 2]
            width = 80
        else
            label = node.createChild("Label")
            label.font = m.font
            label.text = button.label
            label.height = high
            label.vertAlign = "center"
            width = Int(label.boundingRect().width) + 2 * side
            label.translation = [side, 0]
        end if
        for each part in [fill, ring]
            part.width = width
            part.height = high
        end for
        m.nodes.push({ fill: fill, ring: ring, label: label, x: x, width: width })
        x = x + width + gap
    end for
    m.top.span = x - gap
    if m.top.span > m.top.room then m.top.span = m.top.room
    m.at = 0
    focusOn(kept)
    draw()
end sub

sub onWanted()
    focusOn(m.top.focusedId)
    draw()
end sub

sub focusOn(id as string)
    if m.top.buttons = invalid then return
    for i = 0 to m.top.buttons.count() - 1
        if m.top.buttons[i].id = id then m.at = i
    end for
end sub

' Moves the strip as little as it takes to have the focused button whole.
sub roll()
    if m.nodes.count() = 0 then return
    last = m.nodes[m.nodes.count() - 1]
    if last.x + last.width <= m.top.room
        m.strip.translation = [0, 0]
        m.top.clippingRect = [0, 0, 0, 0]
        return
    end if
    m.top.clippingRect = [0, 0, m.top.room, m.high]
    shift = -m.strip.translation[0]
    here = m.nodes[m.at]
    if here.x < shift then shift = here.x
    if here.x + here.width > shift + m.top.room then shift = here.x + here.width - m.top.room
    m.strip.translation = [-shift, 0]
end sub

sub draw()
    roll()
    focused = m.top.isInFocusChain()
    if m.nodes.count() > 0 then m.top.at = m.top.buttons[m.at].id
    for i = 0 to m.nodes.count() - 1
        button = m.top.buttons[i]
        node = m.nodes[i]
        here = focused and i = m.at
        menu = m.top.look = "menu"
        node.ring.visible = here
        node.fill.visible = here or not menu or button.on = true
        fill = "0x292929FF"
        ink = "0xFFFFFFFF"
        if here
            fill = "0x002B05FF"
        else if menu and button.on = true
            fill = "0xFFFFFF33"
        else if menu
            ink = "0xA3A3A3FF"
        else if button.primary = true
            ink = "0x008F11FF"
        end if
        node.fill.blendColor = fill
        if has(button.icon) then node.label.blendColor = ink else node.label.color = ink
    end for
end sub

function onKeyEvent(key as string, press as boolean) as boolean
    if not press or m.nodes.count() = 0 then return false
    if key = "left" and m.at > 0
        m.at = m.at - 1
    else if key = "right" and m.at < m.nodes.count() - 1
        m.at = m.at + 1
    else if key = "OK"
        m.top.selected = m.top.buttons[m.at].id
        return true
    else
        ' The ends hold a sideways press; up and down belong to the page.
        return m.top.hold and (key = "left" or key = "right")
    end if
    draw()
    return true
end function
