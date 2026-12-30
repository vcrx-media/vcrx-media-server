' Words and addresses: nothing here touches a node, so test/ runs it as is.

' True for a value that is there and not empty.
function has(value as dynamic) as boolean
    if value = invalid then return false
    if GetInterface(value, "ifString") <> invalid then return value <> ""
    return true
end function

' A number from JSON that may be missing or null.
function num(value as dynamic) as dynamic
    if value = invalid then return 0
    return value
end function

' The server's base address from what a person types: "192.168.1.20" becomes
' "http://192.168.1.20:3750". An https address, or one with a port, keeps what it has.
' "" when there is no host in it.
function serverUrl(typed as string) as string
    text = typed.trim()
    scheme = "http://"
    lower = LCase(text)
    if Left(lower, 8) = "https://"
        scheme = "https://"
        text = Mid(text, 9)
    else if Left(lower, 7) = "http://"
        text = Mid(text, 8)
    end if
    slash = Instr(1, text, "/")
    if slash > 0 then text = Left(text, slash - 1)
    if text = "" or Instr(1, text, " ") > 0 then return ""
    if scheme = "http://" and Instr(1, text, ":") = 0 then text = text + ":3750"
    return scheme + LCase(text)
end function

function withQuery(url as string, query as string) as string
    if Instr(1, url, "?") > 0 then return url + "&" + query
    return url + "?" + query
end function

function twoDigits(n as integer) as string
    if n < 10 then return "0" + n.toStr()
    return n.toStr()
end function

' 4500000 as "1:15:00".
function clock(ms as dynamic) as string
    s = Int(num(ms) / 1000)
    if s < 0 then s = 0
    h = Int(s / 3600)
    m = Int(s / 60) mod 60
    if h > 0 then return h.toStr() + ":" + twoDigits(m) + ":" + twoDigits(s mod 60)
    return m.toStr() + ":" + twoDigits(s mod 60)
end function

' 6900000 as "1 hr 55 min".
function runtime(ms as dynamic) as string
    minutes = Int(num(ms) / 60000 + 0.5)
    if minutes < 1 then return ""
    h = Int(minutes / 60)
    if h = 0 then return minutes.toStr() + " min"
    if minutes mod 60 = 0 then return h.toStr() + " hr"
    return h.toStr() + " hr " + (minutes mod 60).toStr() + " min"
end function

' "S1 E3", or "S1 E3-4" for a file with two episodes.
function episodeCode(item as object) as string
    if item.season_number = invalid or item.episode_number = invalid then return ""
    code = "S" + item.season_number.toStr() + " E" + item.episode_number.toStr()
    if item.episode_number_end <> invalid and item.episode_number_end > item.episode_number then code = code + "-" + item.episode_number_end.toStr()
    return code
end function

' The two lines under a card.
function cardLines(item as object) as object
    if item.kind = "episode"
        line = joined([episodeCode(item), item.title], "  ")
        if has(item.show_title) then return [item.show_title, line]
        return [line, ""]
    end if
    second = ""
    if has(item.note)
        second = item.note
    else if item.year <> invalid
        second = item.year.toStr()
    else if item.kind = "season" and num(item.child_count) > 0
        second = plural(item.child_count, "episode")
    end if
    return [item.title, second]
end function

function plural(n as integer, word as string) as string
    if n = 1 then return "1 " + word
    return n.toStr() + " " + word + "s"
end function

' The parts that are there, with [sep] between them.
function joined(parts as object, sep as string) as string
    out = ""
    for each part in parts
        if has(part)
            if out <> "" then out = out + sep
            out = out + part
        end if
    end for
    return out
end function

' How much of an item was seen, 0 to 1; 0 for one that is finished or not started.
function watchedPart(item as object) as float
    w = item.watch
    if w = invalid or num(w.position_ms) <= 0 then return 0
    total = num(w.duration_ms)
    if total <= 0 then total = num(item.runtime_ms)
    if total <= 0 then return 0
    part = w.position_ms / total
    if part > 1 then return 1
    return part
end function

function isPlayed(item as object) as boolean
    return item.watch <> invalid and item.watch.played = true
end function

' The picture for a card: [path, isWide].
function artworkPath(item as object, wide as boolean) as string
    kind = ""
    if wide
        if item.has_thumb = true
            kind = "thumb"
        else if item.has_backdrop = true
            kind = "backdrop"
        else if item.kind = "episode"
            kind = "thumb" ' the server cuts a frame from the file
        end if
        width = "480"
    else
        if item.has_poster = true then kind = "poster"
        width = "320"
    end if
    if kind = "" then return ""
    return "/api/v1/items/" + item.id.toStr() + "/artwork/" + kind + "?width=" + width
end function

' English names of the languages files are most often tagged with; the code itself otherwise.
function languageName(code as dynamic) as string
    if not has(code) or code = "und" then return ""
    names = {
        eng: "English", en: "English", spa: "Spanish", es: "Spanish", fre: "French", fra: "French", fr: "French"
        ger: "German", deu: "German", de: "German", ita: "Italian", it: "Italian", por: "Portuguese", pt: "Portuguese"
        jpn: "Japanese", ja: "Japanese", kor: "Korean", ko: "Korean", chi: "Chinese", zho: "Chinese", zh: "Chinese"
        rus: "Russian", ru: "Russian", dut: "Dutch", nld: "Dutch", nl: "Dutch", swe: "Swedish", nor: "Norwegian"
        dan: "Danish", fin: "Finnish", pol: "Polish", ara: "Arabic", heb: "Hebrew", hin: "Hindi", tur: "Turkish"
    }
    name = names[LCase(code)]
    if name <> invalid then return name
    return UCase(code)
end function
