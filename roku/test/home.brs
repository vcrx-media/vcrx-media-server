' Home's hero as the remote moves and the server answers late. The screen's own code, with
' plain objects for its nodes; ask() keeps the questions, and the test answers them.
sub main()
    m.bad = 0
    m.good = 0
    m.questions = []
    m.known = {}
    m.loads = 0
    m.resting = ""
    m.top = {}
    m.message = {}
    m.hero = { item: { title: "The one before" } }
    cards = [{ id: 1, kind: "show", title: "Low Tide", note: "3 new episodes" }, { id: 2, kind: "movie", title: "Paper Trail", watch: { position_ms: 5000 } }]
    row = { cards: cards, getChild: function(i as integer) as object
        return { item: m.cards[i] }
    end function }
    m.rows = { visible: true, rowItemFocused: [0, 0], content: { row: row, getChild: function(i as integer) as object
        return m.row
    end function } }

    onRest()
    same("the card's own words come first", m.hero.item.title, "Low Tide")
    same("with the row's note", heroAbove(m.hero.item), "3 new episodes")
    answer(0, { id: 1, kind: "show", title: "Low Tide", overview: "A harbour." })
    same("then the details", m.hero.item.overview, "A harbour.")
    same("and the note stays", heroAbove(m.hero.item), "3 new episodes")

    ' The same show in two rows, and the first answer comes last.
    m.known = {}
    first = m.questions.count()
    onRest()
    cards[0] = { id: 1, kind: "show", title: "Low Tide", note: "Season 2 added" }
    onRest()
    answer(first + 1, { id: 1, kind: "show", title: "Low Tide" })
    answer(first, { id: 1, kind: "show", title: "Low Tide" })
    same("the note is the row's own", heroAbove(m.hero.item), "Season 2 added")

    film = m.questions.count()
    m.rows.rowItemFocused = [0, 1]
    onRest()
    load() ' the film was watched on
    asked = m.questions.count()
    cards[1].watch.position_ms = 9000
    onRest()
    answer(film, { id: 2, kind: "movie", title: "Paper Trail", watch: { position_ms: 5000 } })
    same("an answer from before is dropped", m.hero.item.watch.position_ms, 9000)
    same("and not kept", m.known.doesExist("2"), false)
    answer(asked, { id: 2, kind: "movie", title: "Paper Trail", watch: { position_ms: 9000 }, overview: "A clerk." })
    same("the new one is shown", m.hero.item.overview, "A clerk.")
    same("an episode's line", heroAbove({ kind: "episode", show_title: "Quiet Street", season_number: 1, episode_number: 3 }), "Quiet Street  S1 E3")
    print "home: "; m.good.toStr(); " right, "; m.bad.toStr(); " wrong"
end sub

sub answer(which as integer, json as object)
    got = { json: json, tag: m.questions[which] }
    onDetails({ got: got, getData: function() as object
        return m.got
    end function })
end sub

function ask(method as string, path as string, body as dynamic, handler as string, tag = "" as dynamic) as object
    m.questions.push(tag)
    return invalid
end function

function succeeded(answer as object) as boolean
    return answer.json <> invalid
end function

sub same(what as string, got as dynamic, want as dynamic)
    if FormatJson([got]) = FormatJson([want])
        m.good = m.good + 1
    else
        m.bad = m.bad + 1
        print "WRONG "; what; ": "; FormatJson([got]); " and not "; FormatJson([want])
    end if
end sub
