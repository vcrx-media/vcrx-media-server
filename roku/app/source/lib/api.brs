' Requests from a component. Each one is a task of its own; its answer goes to
' [handler] as an event whose getData() is { code, json, text, retryAfter, error, message, tag }.
' code is 0 when the server did not answer.
function ask(method as string, path as string, body as dynamic, handler as string, tag = "" as dynamic) as object
    return send({ method: method, url: m.global.server + path, token: m.global.token, body: body, tag: tag }, handler)
end function

function send(request as object, handler as string) as object
    if m.asked = invalid then m.asked = []
    ' Answered tasks are let go; one still running is kept, or it would end.
    running = []
    for each task in m.asked
        if task.state <> "stop" then running.push(task)
    end for
    task = CreateObject("roSGNode", "ApiTask")
    task.request = request
    task.observeField("response", handler)
    task.control = "RUN"
    running.push(task)
    m.asked = running
    return task
end function

function succeeded(answer as object) as boolean
    return answer.code >= 200 and answer.code < 300 and answer.json <> invalid
end function
