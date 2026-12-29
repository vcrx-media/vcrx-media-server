import Foundation

/// Turns what someone typed into a server's base URL. The same rules as the
/// Android apps' ServerAddress, cut to what the trial needs.
public enum ServerAddress {
    static let defaultPort = 3750

    /// "192.168.1.20", "media.local:3750" or "https://media.example.com/vcrx"
    /// as a base URL without a trailing slash. A bare host gets http and port
    /// 3750; https without a port keeps 443. Nil when it cannot be an address.
    public static func normalize(_ input: String) -> URL? {
        let text = input.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty, !text.contains(where: \.isWhitespace) else { return nil }
        guard var parts = URLComponents(string: text.contains("://") ? text : "http://" + text),
              let scheme = parts.scheme?.lowercased(), scheme == "http" || scheme == "https",
              let host = parts.host, !host.isEmpty else { return nil }
        parts.scheme = scheme
        parts.user = nil
        parts.password = nil
        parts.query = nil
        parts.fragment = nil
        if parts.port == nil, scheme == "http" { parts.port = defaultPort }
        while parts.path.hasSuffix("/") { parts.path.removeLast() }
        return parts.url
    }

    /// A path the server answered with, such as a stream's URL, on `base`.
    /// Nil for anything but a path: a whole address could send the token elsewhere.
    static func resolve(_ path: String, on base: URL) -> URL? {
        guard path.hasPrefix("/"), !path.hasPrefix("//") else { return nil }
        let url = URL(string: base.absoluteString + path)
        return url?.host == base.host && url?.port == base.port ? url : nil
    }
}
