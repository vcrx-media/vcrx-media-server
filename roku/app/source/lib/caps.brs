' What this Roku plays, in the server's words (ffprobe's names), so the server
' sends a file as it is when it can and converts it when it must.

' Asks the device. The rules are in buildCaps, which test/ runs with invented answers.
function deviceCaps() as object
    di = CreateObject("roDeviceInfo")
    video = {}
    for each question in videoQuestions()
        video[question.key] = decodes(di.CanDecodeVideo(question.format))
    end for
    audio = {}
    for each question in audioQuestions()
        audio[question.key] = decodes(di.CanDecodeAudio(question.format))
    end for
    return buildCaps(video, audio, di.GetVideoMode(), di.GetDisplayProperties())
end function

function decodes(answer as dynamic) as boolean
    return answer <> invalid and answer.Result = true
end function

' Keys within double quotes are lower case: older Roku versions read them by case.
function videoQuestions() as object
    return [
        { key: "hevc", format: { "codec": "hevc", "profile": "main", "container": "mp4" } }
        { key: "hevc10", format: { "codec": "hevc", "profile": "main 10", "container": "mp4" } }
        { key: "vp9", format: { "codec": "vp9", "profile": "profile 0" } }
        { key: "av1", format: { "codec": "av1", "profile": "main 10" } }
    ]
end function

function audioQuestions() as object
    return [
        { key: "aac6", format: { "codec": "aac", "chcnt": 6 } }
        { key: "ac3", format: { "codec": "ac3", "chcnt": 6 } }
        { key: "eac3", format: { "codec": "eac3", "chcnt": 6 } }
        { key: "eac38", format: { "codec": "eac3", "chcnt": 8 } }
        { key: "dts", format: { "codec": "dts", "chcnt": 6 } }
    ]
end function

function buildCaps(video as object, audio as object, mode as string, display as dynamic) as object
    wide = 1920
    high = 1080
    if Left(mode, 4) = "2160" or Left(mode, 4) = "4320"
        wide = 3840
        high = 2160
    end if

    ' Every Roku decodes H.264 up to 1080p.
    codecs = [{ codec: "h264", profiles: ["constrained baseline", "baseline", "main", "high"], max_bit_depth: 8, max_width: 1920, max_height: 1080, max_fps: 60 }]
    if video.hevc10 = true
        codecs.push({ codec: "hevc", profiles: ["main", "main 10"], max_bit_depth: 10, max_width: wide, max_height: high, max_fps: 60 })
    else if video.hevc = true
        codecs.push({ codec: "hevc", profiles: ["main"], max_bit_depth: 8, max_width: wide, max_height: high, max_fps: 60 })
    end if
    if video.vp9 = true then codecs.push({ codec: "vp9", profiles: ["profile 0"], max_bit_depth: 8, max_width: wide, max_height: high, max_fps: 60 })
    if video.av1 = true then codecs.push({ codec: "av1", profiles: ["main"], max_bit_depth: 10, max_width: wide, max_height: high, max_fps: 60 })

    aacChannels = 2
    if audio.aac6 = true then aacChannels = 6
    sound = [{ codec: "aac", max_channels: aacChannels, decoder: "hardware" }, { codec: "mp3", max_channels: 2, decoder: "hardware" }]
    if audio.ac3 = true then sound.push({ codec: "ac3", max_channels: 6, decoder: "passthrough" })
    if audio.eac38 = true
        sound.push({ codec: "eac3", max_channels: 8, decoder: "passthrough" })
    else if audio.eac3 = true
        sound.push({ codec: "eac3", max_channels: 6, decoder: "passthrough" })
    end if
    if audio.dts = true then sound.push({ codec: "dts", max_channels: 6, decoder: "passthrough" })

    hdr = []
    if display <> invalid
        if display.Hdr10 = true then hdr.push("hdr10")
        if display.Hdr10Plus = true then hdr.push("hdr10plus")
        if display.HLG = true then hdr.push("hlg")
        if display.DolbyVision = true then hdr.push("dolby_vision")
    end if

    return {
        containers: ["mp4", "mov", "mkv"]
        video_codecs: codecs
        audio_codecs: sound
        hdr_types: hdr
        subtitle_codecs: ["webvtt"]
        max_width: wide
        max_height: high
        max_bitrate: 0
        fmp4_stream: false
        hls_stream: true
        ' Roku picks the audio itself when a file starts, so the default track has to be one it plays.
        default_audio_only: true
    }
end function
