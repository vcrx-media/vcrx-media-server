import Foundation

struct Cue: Equatable {
    let startMs, endMs: Int
    let text: String

    /// The cues of a WebVTT file, in order. Markup and position settings are
    /// dropped, so styling is lost.
    static func parse(_ vtt: String) -> [Cue] {
        let text = vtt.replacingOccurrences(of: "\r\n", with: "\n").replacingOccurrences(of: "\r", with: "\n")
        return text.components(separatedBy: "\n\n").compactMap { block in
            let lines = block.split(separator: "\n")
            guard let timing = lines.firstIndex(where: { $0.contains("-->") }) else { return nil }
            let ends = lines[timing].components(separatedBy: "-->")
            guard ends.count == 2, let start = time(ends[0]),
                  let end = time(ends[1].trimmingCharacters(in: .whitespaces).prefix { $0 != " " && $0 != "\t" }) else { return nil }
            let body = lines[(timing + 1)...].joined(separator: "\n")
                .replacingOccurrences(of: "<[^>]*>", with: "", options: .regularExpression)
                .replacingOccurrences(of: "&nbsp;", with: " ").replacingOccurrences(of: "&lt;", with: "<")
                .replacingOccurrences(of: "&gt;", with: ">").replacingOccurrences(of: "&amp;", with: "&")
            return body.isEmpty ? nil : Cue(startMs: start, endMs: end, text: body)
        }
    }

    /// "01:02:03.456" or "02:03.456" in milliseconds.
    private static func time(_ text: some StringProtocol) -> Int? {
        let parts = text.trimmingCharacters(in: .whitespaces).split(separator: ":")
        guard parts.count == 2 || parts.count == 3, let seconds = Double(parts.last!) else { return nil }
        var minutes = 0
        for part in parts.dropLast() {
            guard let value = Int(part) else { return nil }
            minutes = minutes * 60 + value
        }
        return minutes * 60_000 + Int((seconds * 1000).rounded())
    }
}
