sub init()
    m.port = CreateObject("roMessagePort")
    m.top.observeField("report", m.port)
    m.top.functionName = "work"
end sub

sub work()
    while true
        msg = wait(0, m.port)
        if type(msg) = "roSGNodeEvent"
            report = msg.getData()
            answer = http({
                method: "POST"
                url: m.global.server + "/api/v1/playback/sessions/" + report.session + "/events"
                token: m.global.token
                body: report.event
            })
            if report.event.type = "stop" then m.top.saved = m.top.saved + 1
            ' 410: ended from Activity. 409 and 404: it is closed already. Lost progress is only a gap, the next one fills it.
            if answer.code = 410 or answer.code = 409 or answer.code = 404 then m.top.ended = { session: report.session, message: answer.message }
        end if
    end while
end sub
