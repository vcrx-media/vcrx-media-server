import Foundation

struct ServerInfo: Decodable { let name, product: String }
struct LoginAnswer: Decodable { let token: String }
struct Library: Decodable { let id: Int; let name, kind: String }
struct LibraryList: Decodable { let libraries: [Library] }

struct Film: Decodable, Identifiable, Hashable {
    let id: Int
    let title: String
    let year: Int?
}

struct FilmPage: Decodable { let items: [Film]; let total: Int }

struct Track: Decodable {
    let id: Int
    let codec, language, title: String?
    let isImageBased: Bool
}

struct Version: Decodable {
    let id: Int
    let durationMs: Int?
    let videoCodec: String?
    let subtitleTracks: [Track]?
}

struct SubtitleSource: Decodable {
    let trackId: Int
    let url: String
    let language, title: String?
}

struct PlaybackSession: Decodable {
    struct Stream: Decodable { let url, `protocol`: String; let seekUrl: String? }
    let sessionId, decision, reason: String
    let version: Version
    let stream: Stream
    let webvttSubtitles: [SubtitleSource]?
    let subtitleBurn: Bool?
    let burnedSubtitleId: Int?
    let resumePositionMs, heartbeatIntervalMs: Int
}

struct StreamStart: Decodable { let startMs: Int; let url: String }

struct PlaybackRequest: Encodable {
    let itemId: Int
    var versionId: Int?
    var startPositionMs: Int?
    var subtitleTrackId: Int?
    var capabilities: Capabilities
}

struct PlaybackEvent: Codable, Equatable {
    let type: String
    let positionMs: Int
    var fromPositionMs: Int?
    var durationMs: Int?
    var message: String?
}

enum APIError: LocalizedError {
    /// The server did not answer.
    case unreachable(String)
    /// The server answered with a refusal, and its own words for it.
    case refused(status: Int, code: String, message: String)
    case unreadable

    var errorDescription: String? {
        switch self {
        case .unreachable(let why): "The server does not answer. \(why)"
        case .refused(_, _, let message): message
        case .unreadable: "The server sent an answer this app cannot read."
        }
    }
}

/// The few server calls the trial needs. The token travels only in the
/// Authorization header, to `base` alone, and is never logged.
final class ServerAPI: Sendable {
    let base: URL
    let token: String?
    private let session: URLSession

    init(base: URL, token: String?) {
        self.base = base
        self.token = token
        let config = URLSessionConfiguration.ephemeral
        config.httpCookieStorage = nil
        config.urlCache = nil
        config.timeoutIntervalForRequest = 15
        session = URLSession(configuration: config, delegate: NoRedirects(), delegateQueue: nil)
    }

    func info() async throws -> ServerInfo { try await call("/api/v1/server") }

    func login(username: String, password: String, device: Device) async throws -> LoginAnswer {
        struct Body: Encodable { let username, password: String; let device: Device }
        return try await call("/api/v1/auth/login", body: Body(username: username, password: password, device: device))
    }

    /// Ends the sign-in on the server too, so a copy of the token is worthless.
    func logout() async { _ = try? await send("/api/v1/auth/logout", body: [String: String]()) }

    func films() async throws -> [Film] {
        let list: LibraryList = try await call("/api/v1/libraries")
        var films: [Film] = []
        for library in list.libraries where library.kind == "movie" {
            var page: FilmPage
            var offset = 0
            repeat {
                page = try await call("/api/v1/libraries/\(library.id)/items?limit=500&offset=\(offset)")
                films += page.items
                offset += page.items.count
            } while !page.items.isEmpty && offset < page.total
        }
        return films
    }

    func startPlayback(_ request: PlaybackRequest) async throws -> PlaybackSession {
        try await call("/api/v1/playback/sessions", body: request)
    }

    /// Where a converted stream asked for at `ms` starts. The server makes it now,
    /// so this can take longer than other calls.
    func startStream(_ session: PlaybackSession, at ms: Int) async throws -> StreamStart {
        let path = session.stream.seekUrl ?? "/api/v1/playback/sessions/\(session.sessionId)/seek"
        return try await call("\(path)?position_ms=\(ms)", timeout: 40)
    }

    /// Answers once the server has the first piece of a converted stream. AVPlayer
    /// must not be the one that waits: when the list takes more than about four
    /// seconds it asks for it again, and then never for a piece, without an error.
    func waitForStream(_ list: String) async throws { _ = try await send(list, timeout: 40) }

    func post(_ event: PlaybackEvent, to sessionId: String) async throws {
        _ = try await send("/api/v1/playback/sessions/\(sessionId)/events", body: event)
    }

    /// A subtitle as WebVTT. The server answers 202 while it reads the track out
    /// of the film's file, which can take minutes on a large one.
    func subtitle(_ path: String) async throws -> String {
        while true {
            let (data, response) = try await send(path)
            if response.statusCode != 202 { return String(decoding: data, as: UTF8.self) }
            let wait = response.value(forHTTPHeaderField: "Retry-After").flatMap(Int.init) ?? 5
            try await Task.sleep(for: .seconds(max(1, wait)))
        }
    }

    func url(_ path: String) -> URL? { ServerAddress.resolve(path, on: base) }

    /// The sign-in as the cookie the web app uses. AVPlayer has no public way to
    /// send an Authorization header, but it takes cookies for one asset.
    func mediaCookies() -> [HTTPCookie] {
        guard let token, let host = base.host else { return [] }
        var properties: [HTTPCookiePropertyKey: Any] = [
            .name: "vcrx_session", .value: token, .domain: host, .path: "/",
        ]
        if base.scheme == "https" { properties[.secure] = "TRUE" }
        return HTTPCookie(properties: properties).map { [$0] } ?? []
    }

    private func call<Answer: Decodable>(_ path: String, body: (any Encodable)? = nil, timeout: TimeInterval = 15) async throws -> Answer {
        let (data, _) = try await send(path, body: body, timeout: timeout)
        let decoder = JSONDecoder()
        decoder.keyDecodingStrategy = .convertFromSnakeCase
        guard let answer = try? decoder.decode(Answer.self, from: data) else { throw APIError.unreadable }
        return answer
    }

    private func send(_ path: String, body: (any Encodable)? = nil, timeout: TimeInterval = 15) async throws -> (Data, HTTPURLResponse) {
        guard let url = url(path) else { throw APIError.unreadable }
        var request = URLRequest(url: url, timeoutInterval: timeout)
        if let token { request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization") }
        if let body {
            let encoder = JSONEncoder()
            encoder.keyEncodingStrategy = .convertToSnakeCase
            request.httpMethod = "POST"
            request.httpBody = try encoder.encode(body)
            request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        }
        let data: Data, response: URLResponse
        do {
            (data, response) = try await session.data(for: request)
        } catch let error as URLError where error.code != .cancelled {
            throw APIError.unreachable(error.localizedDescription)
        }
        guard let http = response as? HTTPURLResponse else { throw APIError.unreadable }
        guard (200..<300).contains(http.statusCode) else {
            struct Refusal: Decodable { let error, message: String }
            let refusal = try? JSONDecoder().decode(Refusal.self, from: data)
            throw APIError.refused(status: http.statusCode, code: refusal?.error ?? "",
                                   message: refusal?.message ?? "The server answered \(http.statusCode).")
        }
        return (data, http)
    }
}

/// The server never redirects. Following one could take the token elsewhere.
private final class NoRedirects: NSObject, URLSessionTaskDelegate {
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest) async -> URLRequest? { nil }
}

struct Device: Encodable {
    let id, name, model, platform, client, clientVersion: String
}
