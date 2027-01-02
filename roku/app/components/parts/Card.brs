sub init()
    for each id in ["ground", "missing", "art", "track", "seen", "leftGround", "left", "badge", "badgeText", "ring", "first", "second"]
        m[id] = m.top.findNode(id)
    end for
    m.first.font = inter(24, true)
    m.second.font = inter(22)
    m.missing.font = inter(26, true)
    m.left.font = inter(20, true)
    m.badgeText.font = inter(20)
end sub

sub onContent()
    content = m.top.itemContent
    if content = invalid then return
    m.first.text = content.first
    m.second.text = content.second
    m.missing.text = content.first
    showPicture(m.art, content.art)
    m.badge.visible = content.played
    m.badgeText.visible = content.played
    onSize()
end sub

' The two lines of words take the last 76 of the height; the picture has the rest. On Home the
' hero says them, and the picture has all of it.
sub onSize()
    w = m.top.width
    content = m.top.itemContent
    if content = invalid then return
    h = m.top.height
    if content.words then h = h - 76
    m.first.visible = content.words
    m.second.visible = content.words
    if w <= 0 or h <= 0 then return
    for each node in [m.ground, m.art]
        node.width = w
        node.height = h
    end for
    m.art.loadWidth = w
    m.art.loadHeight = h
    m.missing.width = w - 24
    m.missing.height = h
    m.missing.translation = [12, 0]
    ' On the picture and not round it: rows and grids cut off what stands outside a card.
    m.ring.width = w
    m.ring.height = h
    m.first.width = w
    m.second.width = w
    m.first.translation = [0, h + 14]
    m.second.translation = [0, h + 44]
    m.badge.translation = [w - 112, 0]
    m.badgeText.translation = [w - 112, 0]
    part = content.part
    m.left.text = content.left
    m.leftGround.visible = content.left <> ""
    m.left.translation = [22, h - 54]
    m.leftGround.translation = [12, h - 54]
    m.leftGround.width = m.left.boundingRect().width + 20
    m.track.visible = part > 0
    m.seen.visible = part > 0
    m.track.width = w
    m.seen.width = w * part
    m.track.translation = [0, h - 8]
    m.seen.translation = [0, h - 8]
end sub

sub onFocus()
    m.ring.visible = m.top.itemHasFocus and (m.top.rowListHasFocus or m.top.gridHasFocus)
end sub
