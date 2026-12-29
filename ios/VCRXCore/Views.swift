import AVFoundation
import SwiftUI

// What the iPhone, iPad and Apple TV screens draw alike.

extension Color {
    /// VCRX green, #008F11 (brand/colors.json). Black text on it, never white.
    public static let vcrxGreen = Color(red: 0, green: 143 / 255, blue: 17 / 255)
}

/// The blinking block that means "loading" everywhere in VCRX.
public struct BlinkingCursor: View {
    public init() {}

    public var body: some View {
        TimelineView(.periodic(from: .now, by: 0.5)) { time in
            Rectangle()
                .fill(Color.vcrxGreen)
                .frame(width: 14, height: 26)
                .opacity(Int(time.date.timeIntervalSinceReferenceDate * 2).isMultiple(of: 2) ? 1 : 0)
        }
        .accessibilityLabel("Loading")
    }
}

/// The subtitle now, or why there is none.
public struct SubtitleLine: View {
    let model: FilmPlayer
    let font: Font

    public init(model: FilmPlayer, font: Font) {
        self.model = model
        self.font = font
    }

    public var body: some View {
        if !model.line.isEmpty {
            Text(model.line)
                .font(font).multilineTextAlignment(.center)
                .padding(.horizontal, 8).padding(.vertical, 2)
                .background(.black.opacity(0.7))
                .accessibilityIdentifier("subtitle")
        }
        if !model.subtitleProblem.isEmpty { Text(model.subtitleProblem).font(.caption) }
    }
}

/// The film's picture alone: VCRX draws its own controls, because a converted
/// stream knows only its own piece of the film.
public struct FilmPicture: UIViewRepresentable {
    let player: AVPlayer

    public final class LayerView: UIView {
        override public class var layerClass: AnyClass { AVPlayerLayer.self }
    }

    public init(player: AVPlayer) { self.player = player }

    public func makeUIView(context: Context) -> LayerView {
        let view = LayerView()
        view.isAccessibilityElement = true
        view.accessibilityLabel = "Film"
        (view.layer as? AVPlayerLayer)?.player = player
        return view
    }

    public func updateUIView(_ view: LayerView, context: Context) {}
}

/// "1:02:03"
public func clock(_ ms: Int) -> String {
    let seconds = ms / 1000
    return String(format: "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
}
