sub init()
    m.length = 3600
    m.clock = CreateObject("roSGNode", "Timer")
    m.clock.duration = 0.25
    m.clock.repeat = true
    m.clock.observeField("fire", "onTick")
end sub

sub onContent()
    c = m.top.content
    if c = invalid then return
    print "VIDEO content "; c.streamFormat; " from "; c.playStart; " headers "; c.httpHeaders.count(); " "; c.url
    m.top.availableAudioTracks = [{ Track: "1" }, { Track: "2" }]
end sub

sub onControl()
    print "VIDEO "; m.top.control
    if m.top.control = "play"
        m.top.position = m.top.content.playStart
        m.top.state = "buffering"
        m.clock.control = "start"
    else if m.top.control = "pause"
        m.top.state = "paused"
    else if m.top.control = "resume"
        m.top.state = "playing"
    else if m.top.control = "stop"
        m.clock.control = "stop"
        m.top.state = "stopped"
    end if
end sub

sub onSeek()
    print "VIDEO seek "; m.top.seek
    m.top.position = m.top.seek
    m.top.state = "buffering"
end sub

sub onAudio()
    print "VIDEO audio "; m.top.audioTrack
end sub

sub onTick()
    if m.top.state = "buffering"
        m.top.state = "playing"
    else if m.top.state = "playing"
        m.top.position = m.top.position + 0.25
        if m.top.position >= m.length
            m.clock.control = "stop"
            m.top.state = "finished"
        end if
    end if
end sub
