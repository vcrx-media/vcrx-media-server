import XCTest

/// Reads the player's screen as a person would. The iPhone, iPad and Apple TV
/// screens name their parts alike, so one reader serves all.
@MainActor
class PlaybackTestCase: XCTestCase {
    let app = XCUIApplication()
    let server = Server()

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

    /// Where the film is, in seconds, from the clock on the screen.
    var place: Int {
        app.staticTexts["position"].label.split(separator: ":").reduce(0) { $0 * 60 + (Int($1) ?? 0) }
    }

    var state: String { app.staticTexts["position"].value as? String ?? "" }
    var decision: String { app.staticTexts["decision"].label }

    /// The place the server has once it is the one expected, or after 30 seconds:
    /// the app sends it after the film has left the screen.
    // XCTest's classes give every method to Objective-C, which cannot take this closure.
    @nonobjc func placeSaved(for title: String, isExpected: (Int) -> Bool) async throws -> Int {
        var saved = try await server.savedPlace(of: title)
        for _ in 0..<30 where !isExpected(saved) {
            pause(1)
            saved = try await server.savedPlace(of: title)
        }
        return saved
    }

    /// Waits until the film plays, at `start` or up to `within` seconds past it,
    /// and then moves on for two seconds more.
    func plays(from start: Int, within: Int = 5, wait: TimeInterval = 90, and rule: () -> Bool = { true }) throws {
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
    func must(_ held: Bool, _ otherwise: String) throws {
        if !held { throw Failure(otherwise) }
    }

    struct Failure: Error, CustomStringConvertible {
        let description: String
        init(_ description: String) { self.description = description }
    }

    func reaches(_ goal: Int, wait: TimeInterval) throws {
        let end = Date.now + wait
        while place < goal {
            guard Date.now < end else { throw Failure("after \(Int(wait)) s it is \(state) at \(place), not \(goal)") }
            pause(0.5)
        }
    }

    /// The trial's subtitles say the second they belong to, one for every two seconds.
    func subtitleMatchesPlace() throws {
        let line = app.staticTexts["subtitle"]
        try must(line.waitForExistence(timeout: 30), "no subtitle")
        let second = try XCTUnwrap(line.label.split(separator: " ").last.flatMap { Int($0) }, line.label)
        XCTAssertEqual(Double(second), Double(place), accuracy: 3, "the subtitle is for another place")
    }

    /// The test pattern is on the screen and changes within five seconds. A black
    /// picture with sound fails, and so does a still one.
    func showsPicture() throws {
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
    func samples() throws -> [Int] {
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
    func say(_ what: String) { print("TRIAL", Date.now.ISO8601Format(), what, "|", decision, state, place) }

    func shot(_ name: String) {
        let shot = XCTAttachment(screenshot: app.screenshot())
        shot.name = name
        shot.lifetime = .keepAlways
        add(shot)
    }

    func pause(_ seconds: TimeInterval) { RunLoop.current.run(until: .now + seconds) }
}
