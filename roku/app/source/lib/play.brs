' The rules of playback, without a player.

' How a session's file is named to Roku's player; "" lets it find out.
function streamFormat(session as object) as string
    if session.stream.protocol = "hls" then return "hls"
    container = ""
    if session.version <> invalid and session.version.container <> invalid then container = LCase(session.version.container)
    if container = "matroska" or container = "mkv" then return "mkv"
    if container = "mov" or container = "mp4" or container = "m4v" or Instr(1, container, "mp4") > 0 then return "mp4"
    return ""
end function

function isConverted(session as object) as boolean
    return session.stream.protocol <> "progressive"
end function

' Where a skip lands: never before the start, never on the very end.
function within(ms as dynamic, duration as dynamic) as dynamic
    if duration > 0 and ms > duration - 1000 then ms = duration - 1000
    if ms < 0 then return 0
    return ms
end function

' The Skip button for this moment, or invalid.
function markerAt(session as object, ms as dynamic) as dynamic
    if session.markers = invalid or session.skip_markers = "off" then return invalid
    for each marker in session.markers
        if ms >= marker.start_ms and ms < marker.end_ms - 1000 then return marker
    end for
    return invalid
end function

' Skipping credits that run to the end of the file ends the file.
function endsFile(marker as object, duration as dynamic) as boolean
    return marker.kind = "credits" and duration > 0 and marker.end_ms >= duration - 2000
end function

' What the subtitle menu offers: Off, each text track, then the picture tracks the
' server would draw into the film.
function subtitleChoices(session as object) as object
    choices = [{ label: "Off", kind: "off" }]
    if session.webvtt_subtitles <> invalid
        for each source in session.webvtt_subtitles
            choices.push({ label: trackLabel(source, source.is_forced = true, "Subtitles"), kind: "text", url: source.url, id: source.track_id, language: source.language })
        end for
    end if
    if (session.subtitle_burn = true or session.burned_subtitle_id <> invalid) and session.version.subtitle_tracks <> invalid
        for each track in session.version.subtitle_tracks
            if track.is_image_based = true then choices.push({ label: trackLabel(track, track.is_forced = true, "Subtitles") + " (picture)", kind: "picture", id: track.id, language: track.language })
        end for
    end if
    return choices
end function

function audioChoices(session as object) as object
    choices = []
    if session.version = invalid or session.version.audio_tracks = invalid then return choices
    for each track in session.version.audio_tracks
        label = trackLabel(track, false, "Audio")
        channels = num(track.channels)
        if channels = 6
            label = label + "  5.1"
        else if channels = 8
            label = label + "  7.1"
        else if channels = 1
            label = label + "  Mono"
        end if
        choices.push({ label: label, index: track.index, language: track.language, isDefault: track.is_default = true })
    end for
    return choices
end function

function trackLabel(track as object, forced as boolean, unnamed as string) as string
    label = joined([languageName(track.language), track.title], ", ")
    if label = "" then label = unnamed
    if forced then label = label + " (forced)"
    return label
end function
