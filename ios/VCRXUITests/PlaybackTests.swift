import XCTest

/// Plays real films from a real VCRX server, through the gate in
/// ios/trial/gate.py, and reads the screen as a person would. The waits are long
/// because GitHub's machines can stand still for a minute; what is checked is the
/// place, the picture and the subtitle, not the speed.
@MainActor
final class PlaybackTests: PlaybackTestCase {
    private let direct = "Long Causeway", converted = "Salt Marsh Ferry"

    // MARK: 1 to 4: play, subtitles, seek, pause, resume, stop

    func testFilmAsItIs() async throws { try await watch(direct, sentAs: ["direct_play"]) }

    func testConvertedFilm() async throws { try await watch(converted, sentAs: ["remux", "audio_transcode"]) }

    private func watch(_ title: String, sentAs decisions: Set<String>) async throws {
        try await open(title)
        try plays(from: 0)
        XCTAssertTrue(decisions.contains(decision), "sent as \(decision)")
        try showsPicture()

        try choose(subtitle: "English")
        for _ in 0..<4 {
            try subtitleMatchesPlace()
            pause(1.3)
        }
        shot("\(title), subtitle on")
        try choose(subtitle: "Off")
        pause(1)
        XCTAssertFalse(app.staticTexts["subtitle"].exists, "the subtitle stays after Off")

        let before = place
        app.buttons["forward"].tap()
        try plays(from: before + 30, within: 8)
        try choose(subtitle: "English")
        pause(1)
        try subtitleMatchesPlace()
        let after = place
        app.buttons["back"].tap()
        try plays(from: after - 10, within: 8)
        XCTAssertLessThan(place, after + 5)
        try subtitleMatchesPlace()

        let still = try pauseFilm()
        pause(4)
        XCTAssertEqual(place, still, "the film moves while it is paused")
        app.buttons["play-pause"].tap()
        try plays(from: still, within: 3)
        try showsPicture()

        // The server hears of it while it plays, not only at the end.
        pause(12)
        let playing = try await server.savedPlace(of: title)
        XCTAssertEqual(Double(playing), Double(place), accuracy: 13)

        let last = place
        app.buttons["close"].tap()
        try must(app.staticTexts["position"].waitForNonExistence(timeout: 20), "the player does not close")
        let saved = try await placeSaved(for: title) { abs($0 - last) <= 3 }
        XCTAssertEqual(Double(saved), Double(last), accuracy: 3)

        // The app was closed: it is still signed in, and starts the film there.
        app.terminate()
        app.launch()
        try tapFilm(title)
        try plays(from: saved, within: 4)
        shot("\(title), resumed")
    }

    // MARK: Films AVPlayer cannot take as they are

    /// Moving pictures no Apple device decodes: the server makes H.264 of them.
    func testOldFilmIsTranscoded() async throws {
        try await open("Tin Kettle Road")
        try plays(from: 0)
        XCTAssertEqual(decision, "transcode")
        try showsPicture()
        app.buttons["forward"].tap()
        try plays(from: 30, within: 12)
        try showsPicture()
    }

    func testTenBitHevcInHLS() async throws {
        try await open("Ten Stars")
        try plays(from: 0)
        shot("Ten Stars, sent as \(decision)")
        XCTAssertTrue(["remux", "transcode"].contains(decision), "sent as \(decision)")
        try showsPicture()
    }

    /// AVPlayer plays the sound of HEVC marked hev1 over a black picture. The app
    /// has to see that and ask the server to repackage it.
    func testHevcMarkedHev1ShowsAPicture() async throws {
        try await open("Blue Cinder")
        try plays(from: 0)
        shot("Blue Cinder, sent as \(decision)")
        XCTAssertNotEqual(decision, "direct_play")
        try showsPicture()
        try choose(subtitle: "English")
        try must(app.staticTexts["subtitle"].waitForExistence(timeout: 20), "no subtitle")
        XCTAssertEqual(app.staticTexts["subtitle"].label, "Styled line at the top")
        shot("Blue Cinder, a styled subtitle")
    }

    func testPictureSubtitleIsDrawnByTheServer() async throws {
        try await open("Copper Valley")
        try plays(from: 0)
        XCTAssertNotEqual(decision, "transcode")
        let before = place
        try choose(subtitle: "French (picture)")
        try plays(from: before, within: 8) { self.decision == "transcode" }
        try choose(subtitle: "Off")
        try plays(from: before, within: 20) { self.decision != "transcode" }
    }

    /// The server needs eight seconds for the first piece of each converted stream.
    /// AVPlayer left to wait for this film's list never asks for a piece.
    func testSlowServer() async throws {
        try await server.ask("slow?seconds=8")
        try await open("Tin Kettle Road")
        try plays(from: 0)
        XCTAssertEqual(decision, "transcode")
        app.buttons["forward"].tap()
        try plays(from: 30, within: 12)
        try showsPicture()
    }

    // MARK: 5: trouble in mid film

    func testNetworkGoneForTenSeconds() async throws {
        for title in [direct, converted] {
            try await open(title)
            try plays(from: 0)
            pause(3)
            try await server.ask("cut?seconds=10")
            pause(10)
            let after = place
            // It shows that it waits, or has enough of the film to go on; it never gives up.
            XCTAssertNotEqual(state, "failed")
            try plays(from: after, within: 6)
            pause(12)
            XCTAssertGreaterThan(place, after + 8, "it plays, but not steadily")
            try showsPicture()
            app.terminate()
        }
    }

    func testServerRestarted() async throws {
        for title in [direct, converted] {
            try await open(title)
            try plays(from: 0)
            // By now the server has listed all of the converted film. AVPlayer does not ask
            // for the list again, and has to notice that the pieces are gone.
            try reaches(20, wait: 120)
            // Answers once the server is up again.
            try await server.ask("restart")
            let after = place
            XCTAssertNotEqual(state, "failed")
            // Long enough to use up what the player held from before.
            try reaches(after + 40, wait: 100)
            try showsPicture()
            app.buttons["close"].tap()
            let saved = try await placeSaved(for: title) { $0 > after }
            XCTAssertGreaterThan(saved, after, "the place was not saved after the restart")
            app.terminate()
        }
    }

    /// The server deletes a converted stream that nobody asks for in two minutes.
    func testLongPause() async throws {
        try await open(converted)
        try plays(from: 0)
        let still = try pauseFilm()
        pause(150)
        XCTAssertEqual(place, still, "the film moves while it is paused")
        app.buttons["play-pause"].tap()
        try plays(from: still, within: 6)
        try reaches(still + 30, wait: 120)
        try showsPicture()
    }

    // MARK: Reading the screen

    /// Forgets where the film was, starts the app, signs in if it has to, and opens the film.
    private func open(_ title: String) async throws {
        try await server.forgetPlace(of: title)
        app.launch()
        if app.textFields["address"].waitForExistence(timeout: 5) { signIn() }
        try tapFilm(title)
    }

    private func signIn() {
        for (field, text) in [(app.textFields["address"], "127.0.0.1:3803"), (app.textFields["username"], "dev"),
                              (app.secureTextFields["password"], "devpassword")] {
            field.tap()
            field.typeText(text)
        }
        app.buttons["sign-in"].tap()
    }

    private func tapFilm(_ title: String) throws {
        let film = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", title)).firstMatch
        try must(app.navigationBars["Films"].waitForExistence(timeout: 60), "no list")
        // A phone shows part of the list, and the rest does not exist until it is scrolled to.
        for _ in 0..<8 where !film.waitForExistence(timeout: 5) { app.swipeUp() }
        try must(film.exists, "\(title) is not in the list")
        // A row at the bottom edge lies under the system's own gesture, which can take the tap.
        for _ in 0..<8 where !film.isHittable || film.frame.maxY > app.frame.maxY - 60 { app.swipeUp() }
        film.tap()
        try must(app.staticTexts["position"].waitForExistence(timeout: 30), "the player did not open")
    }

    /// Taps pause and answers where the film stands.
    private func pauseFilm() throws -> Int {
        app.buttons["play-pause"].tap()
        for _ in 0..<60 where state != "paused" { pause(0.5) }
        try must(state == "paused", "it is \(state) after a tap on pause")
        return place
    }

    private func choose(subtitle: String) throws {
        say("subtitle \(subtitle)")
        app.buttons["subtitles"].firstMatch.tap()
        let choice = app.buttons[subtitle].firstMatch
        try must(choice.waitForExistence(timeout: 20), "no subtitle \(subtitle)")
        choice.tap()
    }
}
