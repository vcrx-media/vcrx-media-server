sub init()
    m.top.findNode("letter").font = heading(96)
    m.top.findNode("name").font = inter(28, true)
    m.top.findNode("lock").font = inter(20)
end sub

sub onContent()
    content = m.top.itemContent
    m.top.findNode("name").text = content.name
    m.top.findNode("letter").text = UCase(Left(content.name, 1))
    m.top.findNode("ground").color = "0x" + Mid(content.tint, 2) + "FF"
    showPicture(m.top.findNode("picture"), content.picture)
    lock = m.top.findNode("lock")
    lock.text = ""
    if content.locked then lock.text = "Locked"
end sub

sub onFocus()
    m.top.findNode("ring").visible = m.top.itemHasFocus and m.top.gridHasFocus
end sub
