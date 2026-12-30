sub init()
    m.top.functionName = "work"
end sub

sub work()
    request = m.top.request
    answer = http(request)
    answer.tag = request.tag
    ' The sign-in ended (signed out elsewhere, or expired): the scene shows the sign-in page.
    if answer.code = 401 and has(request.token) then m.global.refused = { token: request.token, message: answer.message }
    m.top.response = answer
end sub
