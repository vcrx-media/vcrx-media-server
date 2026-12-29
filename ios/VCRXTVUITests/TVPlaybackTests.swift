import XCTest

/// Drives the Apple TV app with the remote alone, against the same server and
/// films as the iPhone tests. The TV is its own user, so its place in a film is
/// checked by opening the film again. Each test has a film of its own.
@MainActor
final class TVPlaybackTests: PlaybackTestCase {
    private let remote = XCUIRemote.shared

    func testFilmAsItIs() async throws { try await watch("Long Causeway", sentAs: ["direct_play"]) }

    func testConvertedFilm() async throws { try await watch("Salt Marsh Ferry", sentAs: ["remux", "audio_transcode"]) }

    private func watch(_ title: String, sentAs decisions: Set<String>) async throws {
        try await open(title)
        try plays(from: 0)
        XCTAssertTrue(decisions.contains(decision), "sent as \(decision)")
        try showsPicture()

        try choose("English")
        for _ in 0..<3 {
            try subtitleMatchesPlace()
            pause(1.3)
        }
        shot("\(title), subtitle on")
        try choose("Subtitles off")
        pause(1)
        XCTAssertFalse(app.staticTexts["subtitle"].exists, "the subtitle stays after off")

        // Two clicks add up to one move.
        let before = place
        remote.press(.right)
        remote.press(.right)
        pause(1)
        try plays(from: before + 60, within: 8)
        let after = place
        remote.press(.left)
        pause(1)
        try plays(from: after - 10, within: 8)

        remote.press(.playPause)
        pause(1)
        let still = place
        pause(4)
        XCTAssertEqual(place, still, "the film moves while it is paused")
        remote.press(.playPause)
        try plays(from: still, within: 3)
        try showsPicture()

        // Back closes the choice first, then the film.
        remote.press(.down)
        try must(app.buttons["Subtitles off"].waitForExistence(timeout: 5), "the choice did not open")
        remote.press(.menu)
        pause(1)
        XCTAssertTrue(app.staticTexts["position"].exists, "Back left the film instead of closing the choice")
        let last = place
        remote.press(.menu)
        pause(2)
        XCTAssertFalse(app.staticTexts["position"].exists, "Back does not leave the film")

        app.terminate()
        try await open(title)
        try plays(from: last, within: 4)
        shot("\(title), resumed")
    }

    func testHevcMarkedHev1ShowsAPicture() async throws {
        try await open("Blue Cinder")
        try plays(from: 0)
        shot("Blue Cinder, sent as \(decision)")
        XCTAssertNotEqual(decision, "direct_play")
        try showsPicture()
    }

    func testAnotherAudioTrack() async throws {
        try await open("Twin Rivers")
        try plays(from: 0)
        let before = place
        try choose("Audio: German")
        try plays(from: before, within: 8)
        remote.press(.down)
        try must(app.buttons["Audio: German"].waitForExistence(timeout: 5), "the choice did not open")
        pause(1)
        XCTAssertTrue(app.buttons["Audio: German"].isSelected, "the audio did not change")
        shot("Twin Rivers, German audio chosen")
        remote.press(.menu)
        pause(1)
    }

    func testNetworkGoneAndServerRestarted() async throws {
        try await open("River Line")
        try plays(from: 0)
        try await server.ask("cut?seconds=10")
        pause(10)
        let after = place
        XCTAssertNotEqual(state, "failed")
        try plays(from: after, within: 6, wait: 40)
        try await server.ask("restart")
        let restarted = place
        try reaches(restarted + 25, wait: 100)
        try showsPicture()
    }

    /// Not a rule of the app: shows what Apple's own player makes of both kinds
    /// of stream, for a person to look at.
    func testAppleOwnPlayer() async throws {
        app.launchArguments = ["-apple-player", "YES"]
        for title in ["Harbor Lights", "Copper Valley"] {
            try await open(title)
            try plays(from: 0)
            remote.press(.select)
            pause(1)
            shot("Apple's player, \(title), bar")
            remote.press(.up)
            pause(1)
            remote.press(.select)
            pause(2)
            shot("Apple's player, \(title), its choices")
            print("APPLE PLAYER", title, app.buttons.allElementsBoundByIndex.map(\.label))
            app.terminate()
        }
    }

    // MARK: The remote

    private func open(_ title: String) async throws {
        app.launch()
        if app.textFields["address"].waitForExistence(timeout: 5) { try await pair() }
        let film = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", title)).firstMatch
        for _ in 0..<60 where !(film.exists && film.hasFocus) {
            remote.press(.down)
            pause(0.3)
        }
        try must(film.exists && film.hasFocus, "cannot reach \(title)")
        remote.press(.select)
        try must(app.staticTexts["position"].waitForExistence(timeout: 10), "the player did not open")
    }

    private func pair() async throws {
        remote.press(.select)
        pause(2)
        shot("the keyboard")
        app.typeText("127.0.0.1:3803\n")
        let code = app.staticTexts["code"]
        try must(code.waitForExistence(timeout: 15), "no code")
        shot("the code")
        try await server.approve(code: code.label)
        try must(app.staticTexts["Films"].waitForExistence(timeout: 20), "not signed in after the approval")
    }

    private func choose(_ name: String) throws {
        remote.press(.down)
        let choice = app.buttons[name].firstMatch
        try must(choice.waitForExistence(timeout: 5), "no choice \(name)")
        for _ in 0..<10 where !choice.hasFocus {
            remote.press(.right)
            pause(0.4)
        }
        try must(choice.hasFocus, "cannot reach \(name)")
        remote.press(.select)
    }
}
