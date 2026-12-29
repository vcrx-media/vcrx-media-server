import AVFoundation
import VideoToolbox

/// What this device plays, in the server's words (ffprobe's names). It claims a
/// format only when AVFoundation says yes for it. `isPlayable` is that question,
/// so a test can answer it.
public struct Capabilities: Encodable, Equatable, Sendable {
    struct Video: Encodable, Equatable {
        let codec: String
        let profiles: [String]
        let maxBitDepth, maxWidth, maxHeight, maxFps: Int
    }

    struct Audio: Encodable, Equatable {
        let codec: String
        let maxChannels: Int
    }

    var containers: [String]
    let videoCodecs: [Video]
    let audioCodecs: [Audio]
    let hdrTypes: [String]
    /// AVPlayer cannot add a subtitle file to a film, so the app draws WebVTT itself.
    let subtitleCodecs = ["webvtt"]
    let hlsStream = true
    /// The app has no choice of audio track, so the default one has to decode.
    let defaultAudioOnly = true

    public static func ofThisDevice() -> Capabilities {
        Capabilities(hdr: AVPlayer.eligibleForHDRPlayback, av1: VTIsHardwareDecodeSupported(kCMVideoCodecType_AV1)) {
            AVURLAsset.isPlayableExtendedMIMEType($0)
        }
    }

    init(hdr: Bool, av1: Bool, isPlayable: (String) -> Bool) {
        func video(_ codec: String) -> Bool { isPlayable("video/mp4; codecs=\"\(codec)\"") }
        func audio(_ codec: String) -> Bool { isPlayable("audio/mp4; codecs=\"\(codec)\"") }

        containers = isPlayable("video/mp4") ? ["mp4", "mov"] : []

        var videos: [Video] = []
        if video("avc1.640028") {
            // Level 5.1 is 4K at 30 frames a second, 5.2 is 60.
            let is4K = video("avc1.640033")
            videos.append(Video(codec: "h264", profiles: ["constrained baseline", "baseline", "main", "high"], maxBitDepth: 8,
                                maxWidth: is4K ? 3840 : 1920, maxHeight: is4K ? 2160 : 1080, maxFps: !is4K || video("avc1.640034") ? 60 : 30))
        }
        if video("hvc1.1.6.L120.B0") {
            let is4K = video("hvc1.1.6.L153.B0"), is10Bit = video("hvc1.2.4.L153.B0")
            videos.append(Video(codec: "hevc", profiles: is10Bit ? ["main", "main 10"] : ["main"], maxBitDepth: is10Bit ? 10 : 8,
                                maxWidth: is4K ? 3840 : 1920, maxHeight: is4K ? 2160 : 1080, maxFps: 60))
        }
        // AVFoundation also says yes to AV1 it decodes in software, which costs battery.
        if av1, video("av01.0.13M.10") {
            videos.append(Video(codec: "av1", profiles: ["main"], maxBitDepth: 10, maxWidth: 3840, maxHeight: 2160, maxFps: 60))
        }
        videoCodecs = videos

        // AVFoundation does not say how many channels it takes, so these are each format's usual limit.
        let audios: [(String, String, Int)] = [
            ("aac", "mp4a.40.2", 6), ("ac3", "ac-3", 6), ("eac3", "ec-3", 8), ("alac", "alac", 8), ("flac", "fLaC", 8), ("opus", "Opus", 8),
        ]
        audioCodecs = audios.filter { audio($0.1) }.map { Audio(codec: $0.0, maxChannels: $0.2) }
        hdrTypes = hdr ? ["hdr10", "hlg"] : []
    }
}
