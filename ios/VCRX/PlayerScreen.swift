import AVFoundation
import SwiftUI

struct PlayerScreen: View {
    let film: Film
    @State private var model: FilmPlayer
    @Environment(\.dismiss) private var dismiss

    init(film: Film, api: ServerAPI, events: EventSender) {
        self.film = film
        _model = State(initialValue: FilmPlayer(film: film, api: api, events: events))
    }

    var body: some View {
        ZStack {
            Picture(player: model.player).ignoresSafeArea().accessibilityIdentifier("picture")
            VStack(spacing: 12) {
                TopBar(film: film, model: model) { dismiss() }
                Spacer()
                SubtitleLine(model: model)
                Controls(model: model)
            }
            .padding()
            middle
        }
        .background(.black)
        .onAppear {
            // Only the picture would go to another screen, without the subtitles.
            model.player.allowsExternalPlayback = false
            UIApplication.shared.isIdleTimerDisabled = true
            model.start()
        }
        .onDisappear {
            UIApplication.shared.isIdleTimerDisabled = false
            model.stop()
        }
    }

    @ViewBuilder private var middle: some View {
        switch model.state {
        case .loading: BlinkingCursor()
        case .reconnecting:
            VStack { BlinkingCursor(); Text("Reconnecting") }
        case .failed(let why):
            VStack(spacing: 12) {
                Text(why).multilineTextAlignment(.center)
                Button("Try again") { model.tryAgain() }.buttonStyle(.borderedProminent).foregroundStyle(.black)
            }
            .padding()
        case .playing, .paused, .ended: EmptyView()
        }
    }
}

/// The title and the choices. Apart from `Controls`, which change every second:
/// a menu must not be drawn again while it is open.
private struct TopBar: View {
    let film: Film
    let model: FilmPlayer
    let close: () -> Void

    var body: some View {
        HStack {
            Button(action: close) { Sign("xmark") }.accessibilityLabel("Close").accessibilityIdentifier("close")
            Text(film.title).lineLimit(1)
            Spacer()
            // How the server sends it, which is what this trial is about.
            Text(model.decision).font(.caption).foregroundStyle(.secondary).accessibilityIdentifier("decision")
            Menu {
                Button("Off") { model.choose(nil) }
                ForEach(model.subtitles) { choice in
                    Button(choice.name, systemImage: choice.id == model.subtitle ? "checkmark" : "") { model.choose(choice.id) }
                }
            } label: {
                Sign("captions.bubble")
            }
            .accessibilityLabel("Subtitles")
            .accessibilityIdentifier("subtitles")
        }
        .font(.title3)
    }
}

/// A sign to tap. Its whole square takes the touch. Without that only the drawn
/// lines do: a tap between the two bars of the pause sign did nothing, and on an
/// iPad neither did a tap on the thin X that closes the player.
private struct Sign: View {
    let name: String
    let width, height: CGFloat

    init(_ name: String, width: CGFloat = 44, height: CGFloat = 44) {
        self.name = name
        self.width = width
        self.height = height
    }

    var body: some View {
        Image(systemName: name).frame(width: width, height: height).contentShape(.rect)
    }
}

private struct SubtitleLine: View {
    let model: FilmPlayer

    var body: some View {
        if !model.line.isEmpty {
            Text(model.line)
                .font(.title3).multilineTextAlignment(.center)
                .padding(.horizontal, 8).padding(.vertical, 2)
                .background(.black.opacity(0.7))
                .accessibilityIdentifier("subtitle")
        }
        if !model.subtitleProblem.isEmpty { Text(model.subtitleProblem).font(.caption) }
    }
}

private struct Controls: View {
    let model: FilmPlayer
    @State private var dragged: Double?

    var body: some View {
        VStack(spacing: 8) {
            HStack(spacing: 8) {
                button("Back 10 seconds", "gobackward.10", id: "back") { model.skip(by: -10_000) }
                button(isPaused ? "Play" : "Pause", isPaused ? "play.fill" : "pause.fill", id: "play-pause") { model.togglePlay() }
                button("Forward 30 seconds", "goforward.30", id: "forward") { model.skip(by: 30_000) }
            }
            .font(.title)
            HStack {
                Text(Self.clock(shown)).accessibilityIdentifier("position").accessibilityValue(stateName)
                Slider(value: Binding { Double(shown) } set: { dragged = $0 }, in: 0...Double(max(1, model.durationMs ?? 1))) { editing in
                    guard !editing, let place = dragged else { return }
                    model.seek(to: Int(place))
                    dragged = nil
                }
                .accessibilityIdentifier("place")
                Text(Self.clock(model.durationMs ?? 0)).accessibilityIdentifier("duration")
            }
            .font(.callout.monospacedDigit())
        }
        .foregroundStyle(.white)
    }

    private func button(_ name: String, _ sign: String, id: String, action: @escaping () -> Void) -> some View {
        Button(action: action) { Sign(sign, width: 64, height: 56) }
            .accessibilityLabel(name)
            .accessibilityIdentifier(id)
    }

    private var shown: Int { dragged.map(Int.init) ?? model.positionMs }
    private var isPaused: Bool { model.state == .paused || model.state == .ended }

    /// Read out after the time, and by the playback test.
    private var stateName: String {
        switch model.state {
        case .loading: "loading"
        case .playing: "playing"
        case .paused: "paused"
        case .reconnecting: "reconnecting"
        case .ended: "ended"
        case .failed: "failed"
        }
    }

    private static func clock(_ ms: Int) -> String {
        let seconds = ms / 1000
        return String(format: "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
    }
}

/// The film's picture alone: VCRX draws its own controls, because a converted
/// stream knows only its own piece of the film.
private struct Picture: UIViewRepresentable {
    let player: AVPlayer

    final class LayerView: UIView {
        override class var layerClass: AnyClass { AVPlayerLayer.self }
    }

    func makeUIView(context: Context) -> LayerView {
        let view = LayerView()
        view.isAccessibilityElement = true
        view.accessibilityLabel = "Film"
        (view.layer as? AVPlayerLayer)?.player = player
        return view
    }

    func updateUIView(_ view: LayerView, context: Context) {}
}
