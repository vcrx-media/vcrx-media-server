import XCTest
@testable import VCRXCore

final class ServerAddressTests: XCTestCase {
    func testWhatPeopleType() {
        let cases = [
            "192.168.1.20": "http://192.168.1.20:3750",
            " media.local:8080/ ": "http://media.local:8080",
            "HTTPS://media.example.com/vcrx/": "https://media.example.com/vcrx",
            "http://user:secret@192.168.1.20:3750/?a=b#c": "http://192.168.1.20:3750",
        ]
        for (typed, expected) in cases {
            XCTAssertEqual(ServerAddress.normalize(typed)?.absoluteString, expected, typed)
        }
        for typed in ["", "two words", "ftp://192.168.1.20", "http://"] {
            XCTAssertNil(ServerAddress.normalize(typed), typed)
        }
    }

    /// The token goes with these requests, so only a path on the same server is followed.
    func testNoPathLeavesTheServer() throws {
        let base = try XCTUnwrap(URL(string: "http://192.168.1.20:3750"))
        XCTAssertEqual(ServerAddress.resolve("/api/v1/me?a=1", on: base)?.absoluteString, "http://192.168.1.20:3750/api/v1/me?a=1")
        for path in ["http://example.com/x", "//example.com/x", "@example.com/x", ".example.com/x", ""] {
            XCTAssertNil(ServerAddress.resolve(path, on: base), path)
        }
    }

    func testTheSignInCookieIsForTheServerAlone() throws {
        let base = try XCTUnwrap(URL(string: "https://media.example.com"))
        let cookie = try XCTUnwrap(ServerAPI(base: base, token: "abc").mediaCookies().first)
        XCTAssertEqual(cookie.name, "vcrx_session")
        XCTAssertEqual(cookie.value, "abc")
        XCTAssertEqual(cookie.domain, "media.example.com")
        XCTAssertTrue(cookie.isSecure)
        XCTAssertTrue(ServerAPI(base: base, token: nil).mediaCookies().isEmpty)
    }
}

final class CapabilitiesTests: XCTestCase {
    private func capabilities(refusing refused: [String], hdr: Bool = false, av1: Bool = false) -> Capabilities {
        Capabilities(hdr: hdr, av1: av1) { type in !refused.contains { type.contains($0) } }
    }

    func testClaimsNothingTheDeviceRefuses() {
        let none = Capabilities(hdr: false, av1: false) { _ in false }
        XCTAssertEqual(none.containers, [])
        XCTAssertEqual(none.videoCodecs, [])
        XCTAssertEqual(none.audioCodecs, [])
        XCTAssertEqual(none.hdrTypes, [])

        XCTAssertFalse(capabilities(refusing: ["hvc1"]).videoCodecs.contains { $0.codec == "hevc" })
        XCTAssertFalse(capabilities(refusing: ["ac-3"]).audioCodecs.contains { $0.codec == "ac3" })
        XCTAssertFalse(capabilities(refusing: [], av1: false).videoCodecs.contains { $0.codec == "av1" }, "AV1 in software")
        XCTAssertTrue(capabilities(refusing: [], av1: true).videoCodecs.contains { $0.codec == "av1" })
    }

    func testTenBitAndSizeFollowTheDevice() throws {
        let eightBit = try XCTUnwrap(capabilities(refusing: ["hvc1.2"]).videoCodecs.first { $0.codec == "hevc" })
        XCTAssertEqual(eightBit.profiles, ["main"])
        XCTAssertEqual(eightBit.maxBitDepth, 8)
        let small = try XCTUnwrap(capabilities(refusing: ["avc1.640033"]).videoCodecs.first { $0.codec == "h264" })
        XCTAssertEqual(small.maxWidth, 1920)
    }

    func testNeverClaimsWhatAVPlayerCannotRead() {
        let all = capabilities(refusing: [], hdr: true, av1: true)
        XCTAssertEqual(all.containers, ["mp4", "mov"])
        XCTAssertTrue(Set(all.audioCodecs.map(\.codec)).isDisjoint(with: ["dts", "truehd", "vorbis"]))
        XCTAssertFalse(all.hdrTypes.contains("dolby_vision"), "not tried on a device")
    }

    /// The server refuses a body with a name it does not know.
    func testNamesAreTheServers() throws {
        let encoder = JSONEncoder()
        encoder.keyEncodingStrategy = .convertToSnakeCase
        let body = try JSONSerialization.jsonObject(with: encoder.encode(capabilities(refusing: []))) as? [String: Any]
        XCTAssertEqual(Set(try XCTUnwrap(body).keys), ["containers", "video_codecs", "audio_codecs", "hdr_types", "subtitle_codecs",
                                                      "hls_stream", "default_audio_only"])
    }

    /// Not a rule: writes what this simulator claims into the test's log.
    func testPrintWhatThisDeviceClaims() throws {
        print("CLAIMS", String(decoding: try JSONEncoder().encode(Capabilities.ofThisDevice()), as: UTF8.self))
    }
}

final class CueTests: XCTestCase {
    func testReadsTimesAndDropsMarkup() {
        let vtt = "WEBVTT\r\n\r\n1\r\n00:01.500 --> 00:04.000 line:10%\r\n<i>Hello</i> &amp;\r\nyou\r\n\r\nNOTE a --\r\n\r\n01:00:00.000 --> 01:00:01.000\r\nLate\r\n"
        XCTAssertEqual(Cue.parse(vtt), [
            Cue(startMs: 1500, endMs: 4000, text: "Hello &\nyou"),
            Cue(startMs: 3_600_000, endMs: 3_601_000, text: "Late"),
        ])
    }

    func testABrokenFileHasNoCues() {
        XCTAssertEqual(Cue.parse("not a time --> at all\nText"), [])
        XCTAssertEqual(Cue.parse(""), [])
    }
}

final class PlaybackReporterTests: XCTestCase {
    func testOneOfEachInOrder() {
        var sent: [String] = []
        var reporter = PlaybackReporter { sent.append("\($0.type) \($0.positionMs)") }
        reporter.heartbeat(at: 0, of: nil)
        reporter.pausedByViewer(at: 0, of: nil)
        reporter.playing(at: 1, of: nil)
        reporter.playing(at: 2, of: nil)
        reporter.heartbeat(at: 3, of: nil)
        reporter.stalled(at: 4, of: nil)
        reporter.stalled(at: 4, of: nil)
        reporter.heartbeat(at: 4, of: nil)
        reporter.playing(at: 5, of: nil)
        reporter.pausedByViewer(at: 6, of: nil)
        reporter.pausedByViewer(at: 6, of: nil)
        reporter.heartbeat(at: 6, of: nil)
        reporter.playing(at: 7, of: nil)
        reporter.stop(at: 8, of: nil)
        reporter.stop(at: 9, of: nil)
        reporter.playing(at: 10, of: nil)
        reporter.heartbeat(at: 10, of: nil)
        XCTAssertEqual(sent, ["start 1", "progress 3", "buffering 4", "pause 6", "resume 7", "stop 8"])
    }
}
