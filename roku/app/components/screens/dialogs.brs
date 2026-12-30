' Dialogs. A page that uses this has onDialogClosed(), which takes the focus back.

' A dialog with a keyboard, or a number pad. [handler] gets the pressed button; read the
' words with dialogText() and take it off with closeDialog().
sub askWords(kind as string, title as string, message as string, handler as string, secret = false as boolean, words = "" as string)
    dialog = CreateObject("roSGNode", kind)
    dialog.title = title
    if message <> "" then dialog.message = [message]
    dialog.buttons = ["OK", "Cancel"]
    if kind = "StandardKeyboardDialog"
        dialog.text = words
        dialog.textEditBox.cursorPosition = Len(words)
    end if
    if secret then dialog.textEditBox.secureMode = true
    ' A PIN has 4 to 8 digits; Roku's pad offers 4 unless told otherwise.
    if kind = "StandardPinPadDialog" then dialog.textEditBox.maxTextLength = 8
    showDialog(dialog, handler)
end sub

sub showDialog(dialog as object, handler as string)
    m.dialog = dialog
    dialog.observeField("buttonSelected", handler)
    dialog.observeField("wasClosed", "dialogGone")
    m.top.getScene().dialog = dialog
end sub

' A dialog that opened over this one is still there, so only the last one counts.
sub dialogGone(event as object)
    if m.dialog = invalid or not event.getRoSGNode().isSameNode(m.dialog) then return
    m.dialog = invalid
    onDialogClosed()
end sub

function dialogText() as string
    if m.dialog = invalid then return ""
    if m.dialog.isSubtype("StandardPinPadDialog") then return m.dialog.pin
    return m.dialog.text
end function

sub closeDialog()
    if m.dialog <> invalid then m.dialog.close = true
end sub
