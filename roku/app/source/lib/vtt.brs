' WebVTT, as the server sends every text subtitle. The app draws the lines itself:
' a converted stream carries none, and starts at its own zero.

' [{ from, till, text }] in milliseconds, in the file's order.
function parseVtt(body as string) as object
    cues = []
    lines = body.split(Chr(10))
    i = 0
    while i < lines.count()
        times = vttTimes(lines[i])
        i = i + 1
        if times <> invalid
            text = ""
            while i < lines.count()
                line = vttLine(lines[i])
                if line = "" then exit while
                if text <> "" then text = text + Chr(10)
                text = text + vttPlain(line)
                i = i + 1
            end while
            if text <> "" then cues.push({ from: times[0], till: times[1], text: text })
        end if
    end while
    return cues
end function

function vttLine(line as string) as string
    if Right(line, 1) = Chr(13) then return Left(line, Len(line) - 1)
    return line
end function

' "00:01.000 --> 00:04.000 align:start" as [1000, 4000]; invalid for any other line.
function vttTimes(line as string) as dynamic
    arrow = Instr(1, line, "-->")
    if arrow = 0 then return invalid
    from = vttMs(Left(line, arrow - 1).trim())
    rest = vttLine(Mid(line, arrow + 3)).trim()
    space = Instr(1, rest, " ")
    if space > 0 then rest = Left(rest, space - 1)
    till = vttMs(rest)
    if from < 0 or till <= from then return invalid
    return [from, till]
end function

' "01:02:03.456" or "02:03.456" in milliseconds; -1 when it is neither.
function vttMs(stamp as string) as integer
    parts = stamp.split(":")
    if parts.count() < 2 or parts.count() > 3 then return -1
    ms = 0
    for i = 0 to parts.count() - 2
        ms = ms * 60 + parts[i].toInt()
    end for
    seconds = parts[parts.count() - 1].split(".")
    ms = (ms * 60 + seconds[0].toInt()) * 1000
    if seconds.count() > 1 then ms = ms + Left(seconds[1] + "000", 3).toInt()
    return ms
end function

' The words without <i>, <c.yellow> and the like, and with the five named characters.
function vttPlain(line as string) as string
    out = ""
    rest = line
    while true
        open = Instr(1, rest, "<")
        if open = 0 then exit while
        shut = Instr(open, rest, ">")
        if shut = 0 then exit while
        out = out + Left(rest, open - 1)
        rest = Mid(rest, shut + 1)
    end while
    out = out + rest
    for each pair in [["&lt;", "<"], ["&gt;", ">"], ["&nbsp;", " "], ["&lrm;", ""], ["&rlm;", ""], ["&amp;", "&"]]
        out = out.replace(pair[0], pair[1])
    end for
    return out
end function

' What to show at [ms]; two lines that overlap are both shown.
function cueText(cues as object, ms as dynamic) as string
    text = ""
    for each cue in cues
        if cue.from > ms then exit for
        if cue.till > ms
            if text <> "" then text = text + Chr(10)
            text = text + cue.text
        end if
    end for
    return text
end function
