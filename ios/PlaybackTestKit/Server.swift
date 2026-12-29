import XCTest

/// What the test asks the server itself, and the gate, not through the app.
@MainActor
final class Server {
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

    /// Lets a waiting TV in, as an admin's phone does, to every film library.
    func approve(code: String) async throws {
        let libraries = try await call("GET", "\(base)/libraries")["libraries"] as? [[String: Any]] ?? []
        let films = libraries.filter { $0["kind"] as? String == "movie" }.compactMap { $0["id"] as? Int }
        _ = try await call("POST", "\(base)/admin/pairings/\(code)/approve",
                           ["name": "Test TV", "library_ids": films, "allow_transcode": true, "expires_in_days": 1])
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
