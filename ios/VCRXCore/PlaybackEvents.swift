import Foundation

/// Turns what the player does into the server's events, by the Android apps'
/// rules (PlaybackReporter in shared/): one start, pauses and resumes in pairs,
/// one buffering per stall, progress only while playing, and one stop, after
/// which nothing is sent.
struct PlaybackReporter {
    let send: (PlaybackEvent) -> Void
    private var started = false, paused = false, buffering = false
    private(set) var stopped = false

    init(send: @escaping (PlaybackEvent) -> Void) { self.send = send }

    mutating func playing(at ms: Int, of duration: Int?) {
        guard !stopped else { return }
        buffering = false
        if !started {
            started = true
            emit("start", ms, duration)
        } else if paused {
            emit("resume", ms, duration)
        }
        paused = false
    }

    mutating func pausedByViewer(at ms: Int, of duration: Int?) {
        guard !stopped, started, !paused else { return }
        paused = true
        emit("pause", ms, duration)
    }

    mutating func stalled(at ms: Int, of duration: Int?) {
        guard !stopped, started, !paused, !buffering else { return }
        buffering = true
        emit("buffering", ms, duration)
    }

    func sought(from: Int, to ms: Int, of duration: Int?) {
        guard !stopped else { return }
        send(PlaybackEvent(type: "seek", positionMs: ms, fromPositionMs: from, durationMs: duration))
    }

    func heartbeat(at ms: Int, of duration: Int?) {
        guard !stopped, started, !paused, !buffering else { return }
        emit("progress", ms, duration)
    }

    func failed(_ message: String, at ms: Int, of duration: Int?) {
        guard !stopped else { return }
        send(PlaybackEvent(type: "error", positionMs: ms, durationMs: duration, message: message))
    }

    mutating func stop(at ms: Int, of duration: Int?) {
        guard !stopped else { return }
        stopped = true
        emit("stop", ms, duration)
    }

    private func emit(_ type: String, _ ms: Int, _ duration: Int?) {
        send(PlaybackEvent(type: type, positionMs: max(0, ms), durationMs: duration))
    }
}

/// Sends events in order. A stop holds the resume place, so it is saved first
/// and sent again until the server has it, also after the app was closed.
public actor EventSender {
    private struct Saved: Codable { let sessionId: String; let event: PlaybackEvent }
    private static let key = "unsent-stops"

    private let api: ServerAPI
    private let retryAfter: Duration
    private var last: Task<Void, Never>?
    private var retrying = false

    public init(api: ServerAPI, retryAfter: Duration = .seconds(15)) {
        self.api = api
        self.retryAfter = retryAfter
    }

    func send(_ event: PlaybackEvent, to sessionId: String) {
        if event.type == "stop" { Self.saved.append(Saved(sessionId: sessionId, event: event)) }
        let previous = last
        last = Task {
            await previous?.value
            if await !deliver(event, to: sessionId), event.type == "stop" { sendSavedStops() }
        }
    }

    /// Sends the stops the server has not had, now and then every `retryAfter`.
    public func sendSavedStops() {
        guard !retrying else { return }
        retrying = true
        Task {
            while !Self.saved.isEmpty {
                for stop in Self.saved { _ = await deliver(stop.event, to: stop.sessionId) }
                if !Self.saved.isEmpty { try? await Task.sleep(for: retryAfter) }
            }
            retrying = false
        }
    }

    /// False when the event is worth sending again.
    private func deliver(_ event: PlaybackEvent, to sessionId: String) async -> Bool {
        do {
            try await api.post(event, to: sessionId)
        } catch APIError.refused(let status, _, _) where (401..<500).contains(status) {
            // Signed out, or a session the server has closed: it will never take it.
        } catch {
            return false
        }
        if event.type == "stop" { Self.saved.removeAll { $0.sessionId == sessionId } }
        return true
    }

    private static var saved: [Saved] {
        get {
            guard let data = UserDefaults.standard.data(forKey: key) else { return [] }
            return (try? JSONDecoder().decode([Saved].self, from: data)) ?? []
        }
        set { UserDefaults.standard.set(try? JSONEncoder().encode(newValue), forKey: key) }
    }
}
