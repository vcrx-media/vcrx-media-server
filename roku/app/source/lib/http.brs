' One request, for a task's thread. Waits for the answer.
function http(request as object) as object
    transfer = CreateObject("roUrlTransfer")
    port = CreateObject("roMessagePort")
    transfer.SetMessagePort(port)
    transfer.SetUrl(request.url)
    transfer.SetCertificatesFile("common:/certs/ca-bundle.crt")
    transfer.InitClientCertificates()
    transfer.RetainBodyOnError(true)
    transfer.EnableEncodings(true)
    transfer.AddHeader("X-VCRX-Client", "vcrx-roku")
    if has(request.token) then transfer.AddHeader("Authorization", "Bearer " + request.token)

    answer = { code: 0, json: invalid, text: "", retryAfter: 0, error: "unreachable", message: "The server does not answer." }
    if request.method = "GET"
        started = transfer.AsyncGetToString()
    else
        transfer.SetRequest(request.method)
        body = ""
        if request.body <> invalid
            transfer.AddHeader("Content-Type", "application/json")
            body = FormatJson(request.body)
        end if
        started = transfer.AsyncPostFromString(body)
    end if
    if not started then return answer
    event = wait(30000, port)
    if type(event) <> "roUrlEvent"
        transfer.AsyncCancel()
        return answer
    end if
    code = event.GetResponseCode()
    if code <= 0 then return answer
    answer.code = code
    answer.text = event.GetString()
    answer.error = ""
    answer.message = ""
    headers = event.GetResponseHeaders()
    if headers <> invalid and headers["retry-after"] <> invalid then answer.retryAfter = headers["retry-after"].toInt()
    if Left(answer.text, 1) = "{" then answer.json = ParseJson(answer.text)
    if code >= 400
        answer.message = "The server answered with error " + code.toStr() + "."
        if answer.json <> invalid
            if has(answer.json.error) then answer.error = answer.json.error
            if has(answer.json.message) then answer.message = answer.json.message
        end if
    end if
    return answer
end function
