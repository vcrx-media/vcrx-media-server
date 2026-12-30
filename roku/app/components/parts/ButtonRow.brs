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
    x = 0
    for each button in m.top.buttons
        node = m.strip.createChild("Group")
        node.translation = [x, 0]
        fill = node.createChild("Poster")
        fill.uri = "pkg:/images/button.9.png"
        ring = node.createChild("Poster")
        ring.uri = "pkg:/images/ring.9.png"
        label = node.createChild("Label")
        label.font = m.font
        label.text = button.label
        label.height = 72
        label.vertAlign = "center"
        width = Int(label.boundingRect().width) + 64
        label.translation = [32, 0]
        for each shape in [fill, ring]
            shape.width = width
            shape.height = 72
        end for
        under = node.createChild("Rectangle")
        under.translation = [32, 64]
        under.width = width - 64
        under.height = 4
        under.color = "0x008F11FF"
        m.nodes.push({ fill: fill, ring: ring, label: label, under: under, x: x, width: width })
        x = x + width + 20
    end for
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
    m.top.clippingRect = [0, 0, m.top.room, 72]
    shift = -m.strip.translation[0]
    here = m.nodes[m.at]
    if here.x < shift then shift = here.x
    if here.x + here.width > shift + m.top.room then shift = here.x + here.width - m.top.room
    m.strip.translation = [-shift, 0]
end sub

sub draw()
    roll()
    focused = m.top.isInFocusChain()
    for i = 0 to m.nodes.count() - 1
        button = m.top.buttons[i]
        node = m.nodes[i]
        here = focused and i = m.at
        node.ring.visible = here
        node.under.visible = m.top.look = "menu" and button.on = true and not here
        node.fill.visible = here or m.top.look <> "menu"
        node.fill.blendColor = "0x292929FF"
        node.label.color = "0xFFFFFFFF"
        if here
            node.fill.blendColor = "0x002B05FF"
        else if button.primary = true
            node.label.color = "0x008F11FF"
        else if m.top.look = "menu" and button.on <> true
            node.label.color = "0xA3A3A3FF"
        end if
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
