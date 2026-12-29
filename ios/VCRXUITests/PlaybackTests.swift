import XCTest

/// Plays real films from a real VCRX server, through the gate in
/// ios/trial/gate.py, and reads the screen as a person would. The waits are long
/// because GitHub's machines can stand still for a minute; what is checked is the
/// place, the picture and the subtitle, not the speed.
@MainActor
final class PlaybackTests: XCTestCase {
    private let app = XCUIApplication()
    private let server = Server()

    private let direct = "Long Causeway", converted = "Salt Marsh Ferry"

    override func setUp() async throws {
        continueAfterFailure = false
        try await server.ask("slow?seconds=0")
        try await server.signIn()
    }

    override func tearDown() async throws {
        if app.state == .runningForeground {
            say("ends")
            shot("end of \(name)")
        }
        app.terminate()
    }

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

    /// Where the film is, in seconds, from the clock on the screen.
    private var place: Int {
        app.staticTexts["position"].label.split(separator: ":").reduce(0) { $0 * 60 + (Int($1) ?? 0) }
    }

    private var state: String { app.staticTexts["position"].value as? String ?? "" }
    private var decision: String { app.staticTexts["decision"].label }

    /// The place the server has once it is the one expected, or after 30 seconds:
    /// the app sends it after the film has left the screen.
    private func placeSaved(for title: String, isExpected: (Int) -> Bool) async throws -> Int {
        var saved = try await server.savedPlace(of: title)
        for _ in 0..<30 where !isExpected(saved) {
            pause(1)
            saved = try await server.savedPlace(of: title)
        }
        return saved
    }

    /// Waits until the film plays, at `start` or up to `within` seconds past it,
    /// and then moves on for two seconds more.
    private func plays(from start: Int, within: Int = 5, wait: TimeInterval = 90, and rule: () -> Bool = { true }) throws {
        let end = Date.now + wait
        while !(state == "playing" && rule()) {
            guard Date.now < end else { throw Failure("after \(Int(wait)) s it is \(state) at \(place)") }
            pause(0.5)
        }
        let first = place
        say("plays, expected from \(start)")
        XCTAssertGreaterThanOrEqual(first, start - 1)
        XCTAssertLessThanOrEqual(first, start + within)
        try reaches(first + 2, wait: 60)
    }

    /// In an async test a failed XCTAssert does not end the test, and what follows
    /// waits minutes for a screen that will not come. This does.
    private func must(_ held: Bool, _ otherwise: String) throws {
        if !held { throw Failure(otherwise) }
    }

    private struct Failure: Error, CustomStringConvertible {
        let description: String
        init(_ description: String) { self.description = description }
    }

    private func reaches(_ goal: Int, wait: TimeInterval) throws {
        let end = Date.now + wait
        while place < goal {
            guard Date.now < end else { throw Failure("after \(Int(wait)) s it is \(state) at \(place), not \(goal)") }
            pause(0.5)
        }
    }

    /// The trial's subtitles say the second they belong to, one for every two seconds.
    private func subtitleMatchesPlace() throws {
        let line = app.staticTexts["subtitle"]
        try must(line.waitForExistence(timeout: 30), "no subtitle")
        let second = try XCTUnwrap(line.label.split(separator: " ").last.flatMap { Int($0) }, line.label)
        XCTAssertEqual(Double(second), Double(place), accuracy: 3, "the subtitle is for another place")
    }

    /// The test pattern is on the screen and changes within five seconds. A black
    /// picture with sound fails, and so does a still one.
    private func showsPicture() throws {
        let first = try samples()
        XCTAssertGreaterThan(first.filter { $0 > 60 }.count, first.count / 4, "the picture is black")
        var changed = 0
        for _ in 0..<5 where changed <= first.count / 100 {
            pause(1)
            changed = zip(first, try samples()).filter { abs($0 - $1) > 12 }.count
        }
        XCTAssertGreaterThan(changed, first.count / 100, "the picture stands still")
    }

    /// The brightness of a grid of points in the middle of the picture.
    private func samples() throws -> [Int] {
        let image = try XCTUnwrap(app.screenshot().image.cgImage)
        let side = 60
        var grey = [UInt8](repeating: 0, count: side * side)
        // A film 16 wide and 9 high fills the width of an upright screen; its middle half
        // is clear of the controls.
        let width = Double(image.width), height = Double(image.height)
        let high = min(width * 9 / 16, height) / 2
        let middle = try XCTUnwrap(image.cropping(to: CGRect(x: width / 4, y: (height - high) / 2, width: width / 2, height: high)))
        let context = try XCTUnwrap(CGContext(data: &grey, width: side, height: side, bitsPerComponent: 8, bytesPerRow: side,
                                              space: CGColorSpaceCreateDeviceGray(), bitmapInfo: CGImageAlphaInfo.none.rawValue))
        context.draw(middle, in: CGRect(x: 0, y: 0, width: side, height: side))
        return grey.map(Int.init)
    }

    /// A line in the test's log: when, and what the screen says.
    private func say(_ what: String) { print("TRIAL", Date.now.ISO8601Format(), what, "|", decision, state, place) }

    private func shot(_ name: String) {
        let shot = XCTAttachment(screenshot: app.screenshot())
        shot.name = name
        shot.lifetime = .keepAlways
        add(shot)
    }

    private func pause(_ seconds: TimeInterval) { RunLoop.current.run(until: .now + seconds) }
}

/// What the test asks the server itself, and the gate, not through the app.
@MainActor
private final class Server {
    private let base = "http://127.0.0.1:3802/api/v1"
    private var token = ""

    func signIn() async throws {
        let device = ["id": "ios-playback-test", "name": "Playback test", "platform": "ios", "client": "test", "client_version": "0"]
        let answer = try await call("POST", "\(base)/auth/login", ["username": "dev", "password": "devpassword", "device": device])
        token = try XCTUnwrap(answer["token"] as? String)
    }

    /// The place the server has saved, in seconds.
    func savedPlace(of title: String) async throws -> Int {
        let film = try await call("GET", "\(base)/items/\(try await id(of: title))")
        return ((film["watch"] as? [String: Any])?["position_ms"] as? Int ?? 0) / 1000
    }

    func forgetPlace(of title: String) async throws {
        _ = try await call("DELETE", "\(base)/items/\(try await id(of: title))/progress")
    }

    func ask(_ what: String) async throws { _ = try await call("POST", "http://127.0.0.1:3804/\(what)") }

    private func id(of title: String) async throws -> Int {
        let query = try XCTUnwrap(title.addingPercentEncoding(withAllowedCharacters: .alphanumerics))
        let found = try await call("GET", "\(base)/search?q=\(query)")["items"] as? [[String: Any]]
        return try XCTUnwrap(found?.first { $0["title"] as? String == title }?["id"] as? Int, "the server has no \(title)")
    }

    private func call(_ method: String, _ url: String, _ body: [String: Any]? = nil) async throws -> [String: Any] {
        var request = URLRequest(url: try XCTUnwrap(URL(string: url)), timeoutInterval: 90)
        request.httpMethod = method
        if !token.isEmpty { request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization") }
        if let body {
            request.httpBody = try JSONSerialization.data(withJSONObject: body)
            request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        }
        let (data, response) = try await URLSession.shared.data(for: request)
        let status = (response as? HTTPURLResponse)?.statusCode ?? 0
        guard (200..<300).contains(status) else { throw NSError(domain: "\(method) \(url)", code: status) }
        return (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] ?? [:]
    }
}
