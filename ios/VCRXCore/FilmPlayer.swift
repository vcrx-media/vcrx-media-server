@preconcurrency import AVFoundation
import Observation

/// Plays one film. The server decides how it comes:
///
/// - the file itself (progressive), which AVPlayer seeks by byte range;
/// - converted, as HLS. Each stream starts at a place in the film the server
///   names, so the place in the film is that start plus the player's own time,
///   and a seek asks for a new stream.
///
/// When the stream breaks (the network, a restarted server) it is opened again
/// where it stopped, with growing pauses, until `giveUpAfter`.
@MainActor @Observable
public final class FilmPlayer {
    public enum State: Equatable {
        case loading, playing, paused, reconnecting, ended, failed(String)

        /// Read out after the time, and by the playback tests.
        public var name: String {
            switch self {
            case .loading: "loading"
            case .playing: "playing"
            case .paused: "paused"
            case .reconnecting: "reconnecting"
            case .ended: "ended"
            case .failed: "failed"
            }
        }
    }

    public enum Subtitle: Hashable, Sendable {
        case text(Int)
        /// A picture subtitle, which the server draws into the film.
        case picture(Int)
    }

    public struct SubtitleChoice: Identifiable { public let id: Subtitle; public let name: String }
    public struct AudioChoice: Identifiable { public let id: Int; public let name: String }

    public private(set) var state = State.loading
    /// Where the film is. It changes once a second, so the screen is not drawn again for every tick.
    public private(set) var positionMs = 0
    public private(set) var durationMs: Int?
    /// How the server serves the film, such as "direct_play" or "remux", and why.
    public private(set) var decision = ""
    private(set) var reason = ""
    public private(set) var subtitles: [SubtitleChoice] = []
    public private(set) var subtitle: Subtitle?
    /// The film's audio tracks, and the one that plays, by their number in the file.
    public private(set) var audios: [AudioChoice] = []
    public private(set) var audio: Int?
    /// The subtitle line to draw now.
    public private(set) var line = ""
    public private(set) var subtitleProblem = ""

    public let player = AVPlayer()

    private let api: ServerAPI
    private let events: EventSender
    private let filmId: Int
    private var capabilities: Capabilities
    private var session: PlaybackSession?
    private var reporter = PlaybackReporter { _ in }
    private var cues: [Cue] = []
    @ObservationIgnored private var placeMs = 0 {
        didSet { if placeMs / 1000 != positionMs / 1000 { positionMs = placeMs } }
    }

    /// Where the current converted stream starts in the film; 0 for the file itself.
    private var streamStartMs = 0
    /// False from the start of an opening until the player is at the right place:
    /// its own time says nothing before that.
    private var settled = false
    /// True until an opened stream first plays.
    private var waitingForPicture = true
    /// The newest opening; an older one that answers late is dropped.
    private var opening = 0
    private var work: Task<Void, Never>?
    private var watching: [Task<Void, Never>] = []
    private var observers: [NSKeyValueObservation] = []
    private var ticks: Any?

    private var wantsToPlay = true
    private var pausedSince: ContinuousClock.Instant?
    /// When the picture last moved, or an opening last started.
    private var movedAt = ContinuousClock.now
    private var brokenSince: ContinuousClock.Instant?
    private var attempts = 0

    /// The server deletes a converted stream nobody has asked for in two minutes.
    private static let streamKept = Duration.seconds(90)
    /// Longer than a short gap the player rides out by itself.
    private static let stallLimit = Duration.seconds(8)
    /// The server may take 30 seconds to make the first pieces of a converted stream.
    private static let openLimit = Duration.seconds(45)
    /// What AVPlayer's log calls an HTTP 404.
    private static let notFound = -12938
    private static let giveUpAfter = Duration.seconds(120)

    public init(film: Film, api: ServerAPI, events: EventSender, capabilities: Capabilities = .ofThisDevice()) {
        filmId = film.id
        self.api = api
        self.events = events
        self.capabilities = capabilities
    }

    // MARK: What the viewer does

    public func start() {
        observe()
        begin { try await self.newSession(at: nil) }
    }

    public func togglePlay() {
        if wantsToPlay { pause() } else { play() }
    }

    public func seek(to ms: Int) {
        guard session != nil else { return }
        let end = durationMs.map { max(0, $0 - 1000) } ?? .max
        let target = min(max(0, ms), end)
        reporter.sought(from: placeMs, to: target, of: durationMs)
        forgetTrouble()
        open(at: target)
    }

    public func skip(by ms: Int) { seek(to: placeMs + ms) }

    public func choose(_ choice: Subtitle?) {
        guard let session, choice != subtitle else { return }
        let drawn = session.burnedSubtitleId
        subtitle = choice
        subtitleProblem = ""
        show([])
        if case .picture(let id) = choice {
            return begin {
                do {
                    try await self.newSession(at: self.placeMs, drawing: id)
                } catch APIError.refused(_, _, let message) where self.session?.sessionId == session.sessionId {
                    // The film plays on without it.
                    (self.subtitle, self.subtitleProblem) = (nil, message)
                }
            }
        }
        if drawn != nil {
            begin { try await self.newSession(at: self.placeMs) }
        }
        guard case .text(let id) = choice, let source = session.webvttSubtitles?.first(where: { $0.trackId == id }) else { return }
        Task {
            do {
                let cues = Cue.parse(try await api.subtitle(source.url))
                if subtitle == choice { show(cues) }
            } catch {
                if subtitle == choice { (subtitle, subtitleProblem) = (nil, error.localizedDescription) }
            }
        }
    }

    /// A converted stream holds one audio track, so another one is a new stream.
    public func chooseAudio(_ track: Int) {
        guard session != nil, track != audio else { return }
        audio = track
        if isConverted { open(at: placeMs) } else if let item = player.currentItem { Task { await selectAudio(in: item) } }
    }

    /// After `failed`.
    public func tryAgain() {
        wantsToPlay = true
        forgetTrouble()
        let at = decision.isEmpty ? nil : placeMs
        if session == nil { begin { try await self.newSession(at: at) } } else { open(at: placeMs) }
    }

    public func stop() {
        opening += 1
        work?.cancel()
        watching.forEach { $0.cancel() }
        observers = []
        if let ticks { player.removeTimeObserver(ticks) }
        ticks = nil
        player.replaceCurrentItem(with: nil)
        reporter.stop(at: placeMs, of: durationMs)
    }

    private func pause() {
        wantsToPlay = false
        pausedSince = .now
        player.pause()
        if state == .playing || state == .reconnecting || state == .loading { state = .paused }
        reporter.pausedByViewer(at: placeMs, of: durationMs)
    }

    private func play() {
        wantsToPlay = true
        movedAt = .now
        let away = pausedSince.map { ContinuousClock.now - $0 } ?? .zero
        pausedSince = nil
        if state == .ended { return begin { try await self.newSession(at: 0) } }
        if isConverted, away > Self.streamKept { return open(at: placeMs) }
        state = .loading
        player.play()
    }

    // MARK: Opening

    private var isConverted: Bool { session?.stream.protocol == "hls" }

    /// Runs one opening, in place of any that has not finished.
    private func begin(_ step: @escaping () async throws -> Void) {
        opening += 1
        movedAt = .now
        if state != .reconnecting { state = .loading }
        work?.cancel()
        let mine = opening
        work = Task {
            do {
                try await step()
            } catch {
                if mine == opening, !Task.isCancelled { broke(error) }
            }
        }
    }

    /// Asks the server for the film. `ms` nil is the place it has saved.
    private func newSession(at ms: Int?, drawing pictureSubtitle: Int? = nil) async throws {
        let mine = opening
        let request = PlaybackRequest(itemId: filmId, versionId: session?.version.id, startPositionMs: ms,
                                      subtitleTrackId: pictureSubtitle, capabilities: capabilities)
        let new = try await api.startPlayback(request)
        let send = { [events] (event: PlaybackEvent) in _ = Task { await events.send(event, to: new.sessionId) } }
        guard mine == opening else {
            // Nobody will play it. A stop at the place it started changes nothing.
            return send(PlaybackEvent(type: "stop", positionMs: new.resumePositionMs, durationMs: new.version.durationMs))
        }
        reporter.stop(at: placeMs, of: durationMs)
        reporter = PlaybackReporter(send: send)
        session = new
        decision = new.decision
        reason = new.reason
        durationMs = new.version.durationMs
        listSubtitles(of: new)
        listAudio(of: new)
        try await openStream(at: ms ?? new.resumePositionMs)
    }

    private func open(at ms: Int) {
        begin { try await self.openStream(at: ms) }
    }

    private func openStream(at ms: Int) async throws {
        guard let session else { return }
        let mine = opening
        placeMs = ms
        settled = false
        waitingForPicture = true
        drawLine()
        if session.stream.protocol == "progressive", player.currentItem?.status == .readyToPlay, brokenSince == nil {
            await player.seek(to: Self.time(ms), toleranceBefore: .zero, toleranceAfter: .zero)
            guard mine == opening else { return }
            return settle()
        }
        // The server ends the old stream, so it must not play on.
        player.pause()
        var path = session.stream.url
        switch session.stream.protocol {
        case "progressive":
            streamStartMs = 0
        case "hls":
            let stream = try await api.startStream(session, at: ms, audio: audio)
            guard mine == opening else { return }
            streamStartMs = stream.startMs
            path = stream.url
            movedAt = .now
            try await api.waitForStream(path)
            guard mine == opening else { return }
        default:
            throw APIError.unreadable
        }
        guard let url = api.url(path) else { throw APIError.unreadable }
        let asset = AVURLAsset(url: url, options: [AVURLAssetHTTPCookiesKey: api.mediaCookies()])
        if session.stream.protocol == "progressive", session.version.videoCodec != nil {
            let decodes = try await Self.decodesPicture(of: asset)
            guard mine == opening else { return }
            if !decodes { return try await repackage(at: ms) }
        }
        let item = AVPlayerItem(asset: asset)
        if ms > streamStartMs {
            // A copied picture starts at the keyframe before the place asked for, which
            // can be ten seconds early, so the player goes the rest of the way. Nothing
            // waits for this to finish, as it may not until the film plays: tick()
            // ignores the time before the place.
            item.seek(to: Self.time(ms - streamStartMs), toleranceBefore: .zero, toleranceAfter: .zero, completionHandler: nil)
        }
        if session.stream.protocol == "progressive", audio != nil { await selectAudio(in: item) }
        guard mine == opening else { return }
        player.replaceCurrentItem(with: item)
        movedAt = .now
        settle()
    }

    private func settle() {
        settled = true
        if wantsToPlay { player.play() } else { state = .paused }
    }

    /// A file can hold a format the device plays in a form it does not, such as HEVC
    /// marked hev1: AVPlayer then plays the sound over a black picture.
    private nonisolated static func decodesPicture(of asset: AVURLAsset) async throws -> Bool {
        for picture in try await asset.loadTracks(withMediaType: .video) where try await picture.load(.isDecodable) { return true }
        return false
    }

    /// Asks for the same film again, saying the device reads no files, so the
    /// server puts it into HLS.
    private func repackage(at ms: Int) async throws {
        capabilities.containers = []
        try await newSession(at: ms)
    }

    // MARK: Trouble

    /// Opens the stream again after a pause that grows, until `giveUpAfter`.
    private func broke(_ error: Error?) {
        if case APIError.refused(let status, let code, let message) = error ?? APIError.unreadable, code != "busy", status < 500 {
            if session != nil, status == 404 || status == 409 {
                // The server closed or forgot this session: ask for a new one.
                session = nil
            } else {
                return fail(message)
            }
        }
        if session?.stream.protocol == "progressive", !capabilities.containers.isEmpty, Self.isAboutTheFile(error) {
            let at = placeMs
            return begin { try await self.repackage(at: at) }
        }
        let since = brokenSince ?? .now
        brokenSince = since
        guard ContinuousClock.now - since < Self.giveUpAfter else {
            return fail(error?.localizedDescription ?? "The film stopped and could not be started again.")
        }
        if wantsToPlay { state = .reconnecting }
        let at = placeMs, wait = min(8, 1 << attempts), hadSession = session != nil, isFirst = decision.isEmpty
        attempts += 1
        begin {
            try await Task.sleep(for: .seconds(wait))
            if hadSession { try await self.openStream(at: at) } else { try await self.newSession(at: isFirst ? nil : at) }
        }
    }

    /// Whether AVPlayer cannot read or decode the file, however often it is asked.
    private static func isAboutTheFile(_ error: Error?) -> Bool {
        guard let error = error as? AVError else { return false }
        return [.fileFormatNotRecognized, .fileFailedToParse, .decodeFailed, .decoderNotFound, .undecodableMediaData].contains(error.code)
    }

    private func fail(_ message: String) {
        opening += 1
        player.replaceCurrentItem(with: nil)
        reporter.failed("ios: \(message)", at: placeMs, of: durationMs)
        state = .failed(message)
    }

    private func forgetTrouble() {
        brokenSince = nil
        attempts = 0
    }

    // MARK: Watching the player

    private func observe() {
        ticks = player.addPeriodicTimeObserver(forInterval: CMTime(value: 1, timescale: 10), queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.tick() }
        }
        observers = [player.observe(\.timeControlStatus) { [weak self] _, _ in
            Task { @MainActor in self?.statusChanged() }
        }]
        for name in [AVPlayerItem.didPlayToEndTimeNotification, AVPlayerItem.failedToPlayToEndTimeNotification] {
            watching.append(Task { [weak self] in
                for await note in NotificationCenter.default.notifications(named: name) {
                    guard let self, settled, let item = note.object as? AVPlayerItem, item === player.currentItem else { continue }
                    if name == AVPlayerItem.didPlayToEndTimeNotification { reachedEnd() } else { broke(item.error) }
                }
            })
        }
        watching.append(Task { [weak self] in
            for await note in NotificationCenter.default.notifications(named: AVPlayerItem.newErrorLogEntryNotification) {
                guard let self, let item = note.object as? AVPlayerItem, item === player.currentItem else { continue }
                if settled, isConverted, item.errorLog()?.events.last?.errorStatusCode == Self.notFound { streamIsGone() }
            }
        })
        watching.append(Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(for: .seconds(1))
                self?.check()
            }
        })
        watching.append(Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(for: .milliseconds(max(5000, self?.session?.heartbeatIntervalMs ?? 10_000)))
                guard let self, state == .playing else { continue }
                reporter.heartbeat(at: placeMs, of: durationMs)
            }
        })
    }

    private func tick() {
        guard settled, player.timeControlStatus == .playing, let item = player.currentItem, item.status == .readyToPlay else { return }
        let now = streamStartMs + max(0, Int(player.currentTime().seconds * 1000))
        guard waitingForPicture ? now >= placeMs - 500 : now > placeMs else { return }
        waitingForPicture = false
        placeMs = now
        movedAt = .now
        forgetTrouble()
        if state != .playing {
            state = .playing
            reporter.playing(at: now, of: durationMs)
        }
        drawLine()
    }

    private func statusChanged() {
        guard wantsToPlay, player.timeControlStatus == .waitingToPlayAtSpecifiedRate, state == .playing else { return }
        state = .loading
        reporter.stalled(at: placeMs, of: durationMs)
    }

    /// Once a second: a player that has failed, or has stood still too long.
    private func check() {
        guard wantsToPlay, state == .playing || state == .loading || state == .reconnecting else { return }
        if settled, let item = player.currentItem, item.status == .failed {
            player.replaceCurrentItem(with: nil)
            return broke(item.error)
        }
        let limit = waitingForPicture ? Self.openLimit : Self.stallLimit
        if ContinuousClock.now - movedAt > limit { broke(nil) }
    }

    /// The server no longer has the stream, as after a restart. AVPlayer skips
    /// what is missing and can run its clock on over a still picture.
    private func streamIsGone() {
        player.replaceCurrentItem(with: nil)
        broke(nil)
    }

    private func reachedEnd() {
        // The server's converted stream can end a few seconds short. Far from the
        // end, it was cut off.
        if isConverted, let durationMs, placeMs < durationMs - 15_000 { return broke(nil) }
        placeMs = durationMs ?? placeMs
        wantsToPlay = false
        state = .ended
        line = ""
        reporter.stop(at: placeMs, of: durationMs)
    }

    // MARK: Subtitles

    private func listSubtitles(of session: PlaybackSession) {
        subtitles = (session.webvttSubtitles ?? []).map { SubtitleChoice(id: .text($0.trackId), name: name($0.language, $0.title)) }
        if session.subtitleBurn == true || session.burnedSubtitleId != nil {
            subtitles += (session.version.subtitleTracks ?? []).filter(\.isImageBased).map {
                SubtitleChoice(id: .picture($0.id), name: name($0.language, $0.title) + " (picture)")
            }
        }
    }

    private func name(_ language: String?, _ title: String?) -> String {
        let named = language.flatMap { Locale.current.localizedString(forLanguageCode: $0) } ?? "Unknown language"
        return title.map { "\(named), \($0)" } ?? named
    }

    // MARK: Audio

    private func listAudio(of session: PlaybackSession) {
        let tracks = (session.version.audioTracks ?? []).filter { $0.index != nil }
        audios = tracks.map { AudioChoice(id: $0.index!, name: name($0.language, $0.title)) }
        if !audios.contains(where: { $0.id == audio }) { audio = (tracks.first(where: \.isDefault) ?? tracks.first)?.index }
    }

    /// In a file AVPlayer reads itself, the tracks are its audio options, in the same order.
    private func selectAudio(in item: AVPlayerItem) async {
        guard let place = audios.firstIndex(where: { $0.id == audio }), audios.count > 1,
              let group = try? await item.asset.loadMediaSelectionGroup(for: .audible), group.options.count == audios.count else { return }
        item.select(group.options[place], in: group)
    }

    private func show(_ cues: [Cue]) {
        self.cues = cues
        drawLine()
    }

    private func drawLine() {
        let now = cues.filter { $0.startMs <= placeMs && placeMs < $0.endMs }.map(\.text).joined(separator: "\n")
        if now != line { line = now }
    }

    private static func time(_ ms: Int) -> CMTime { CMTime(value: CMTimeValue(ms), timescale: 1000) }
}
