' Fonts and dialogs the pages share. Colours: brand/colors.json.
function inter(size as integer, medium = false as boolean) as object
    font = CreateObject("roSGNode", "Font")
    font.uri = "pkg:/fonts/inter_regular.ttf"
    if medium then font.uri = "pkg:/fonts/inter_medium.ttf"
    font.size = size
    return font
end function

function heading(size as integer) as object
    font = CreateObject("roSGNode", "Font")
    font.uri = "pkg:/fonts/rajdhani_bold.ttf"
    font.size = size
    return font
end function

' Shows a picture of the server. Each picture carries the sign-in itself, and only to that
' server: an address of anything else is loaded without it.
sub showPicture(poster as object, address as string)
    if address <> "" and m.global.token <> "" and Left(address, Len(m.global.server) + 1) = m.global.server + "/"
        agent = CreateObject("roHttpAgent")
        agent.SetCertificatesFile("common:/certs/ca-bundle.crt")
        agent.AddHeader("Authorization", "Bearer " + m.global.token)
        poster.setHttpAgent(agent)
    end if
    poster.uri = address
end sub

' The Roku's own time, as the seconds since midnight.
function secondsToday() as integer
    now = CreateObject("roDateTime")
    now.toLocalTime()
    return now.getHours() * 3600 + now.getMinutes() * 60 + now.getSeconds()
end function

function clock24() as boolean
    return CreateObject("roDeviceInfo").getClockFormat() = "24h"
end function
