' Items from the server as the nodes that lists show. The item itself rides along in "item".
function cardNode(item as object, wide as boolean, words = true as boolean) as object
    node = CreateObject("roSGNode", "ContentNode")
    lines = cardLines(item)
    art = artworkPath(item, wide)
    if art <> "" then art = m.global.server + art
    node.addFields({ item: item, first: lines[0], second: lines[1], art: art, part: watchedPart(item), played: isPlayed(item), words: words, left: "" })
    if wide then node.left = timeLeft(item)
    return node
end function

' A row is wide when it holds episodes: a frame says more than the show's poster again and again.
function isWide(row as object) as boolean
    if row.id = "continue_watching" then return true
    return row.items.count() > 0 and row.items[0].kind = "episode"
end function

' The picture, and the 76 of words under it where a card has them.
function cardSize(wide as boolean, words = true as boolean) as object
    size = [220, 330]
    if wide then size = [400, 225]
    if words then size[1] = size[1] + 76
    return size
end function

' Fills a RowList from [{ id, title, items, see_all }]. The last card of a row with more is "See all".
sub showRows(list as object, rows as object, words = true as boolean)
    root = CreateObject("roSGNode", "ContentNode")
    sizes = []
    heights = []
    for each row in rows
        wide = isWide(row)
        node = root.createChild("ContentNode")
        node.title = row.title
        for each item in row.items
            node.appendChild(cardNode(item, wide, words))
        end for
        if row.see_all = true
            seeAll = node.createChild("ContentNode")
            seeAll.addFields({ item: { kind: "more", row: row.id, title: row.title }, first: "See all", second: "", art: "", part: 0, played: false, words: words, left: "" })
        end if
        size = cardSize(wide, words)
        sizes.push(size)
        heights.push(size[1] + 56)
    end for
    list.rowItemSize = sizes
    list.rowHeights = heights
    list.content = root
end sub

sub setUpRows(list as object)
    list.itemComponentName = "Card"
    list.itemSize = [1776, 462]
    list.rowItemSpacing = [[28, 0]]
    list.itemSpacing = [0, 30]
    list.focusXOffset = [0]
    list.rowLabelOffset = [[0, 18]]
    list.showRowLabel = [true]
    list.showRowCounter = [false]
    list.rowLabelFont = heading(38)
    list.rowLabelColor = "0xFFFFFFFF"
    list.drawFocusFeedback = false
    list.rowFocusAnimationStyle = "floatingFocus"
    list.vertFocusAnimationStyle = "fixedFocus"
    list.numRows = 3
end sub

' Where a pressed card leads.
function pageFor(item as object) as object
    if item.kind = "more" then return { page: "GridScreen", args: { title: item.title, row: item.row } }
    return { page: "DetailsScreen", args: { id: item.id } }
end function
