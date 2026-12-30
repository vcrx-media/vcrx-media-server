' What the app remembers between launches: the server, the sign-in and two choices.
function stored(key as string) as string
    section = CreateObject("roRegistrySection", "vcrx")
    if section.Exists(key) then return section.Read(key)
    return ""
end function

sub store(key as string, value as string)
    section = CreateObject("roRegistrySection", "vcrx")
    if value = ""
        section.Delete(key)
    else
        section.Write(key, value)
    end if
    section.Flush()
end sub

' This Roku, as every sign-in names it. The id is Roku's own for this app: it stays the same, and another app gets another.
function thisDevice() as object
    di = CreateObject("roDeviceInfo")
    name = di.GetFriendlyName()
    if not has(name) then name = di.GetModelDisplayName()
    return {
        id: "roku-" + di.GetChannelClientId()
        name: name
        model: di.GetModelDisplayName()
        platform: "roku"
        client: "vcrx-roku"
        client_version: CreateObject("roAppInfo").GetVersion()
    }
end function
