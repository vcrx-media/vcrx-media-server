import AVKit
import SwiftUI
import VCRXCore

/// Apple's own player over the same `FilmPlayer`, to see what it shows and what
/// it cannot: its bar knows only the stream, not the film (docs/APPLE-TV.md).
struct ApplePlayerScreen: View {
    @State private var model: FilmPlayer

    init(film: Film, api: ServerAPI, events: EventSender) {
        _model = State(initialValue: FilmPlayer(film: film, api: api, events: events))
    }

    var body: some View {
        ZStack(alignment: .bottom) {
            ApplePlayer(player: model.player).ignoresSafeArea()
            HStack {
                Text(clock(model.positionMs)).accessibilityIdentifier("position").accessibilityValue(model.state.name)
                Text(model.decision).accessibilityIdentifier("decision")
            }
            .font(.caption)
        }
        .onAppear { model.start() }
        .onDisappear { model.stop() }
    }
}

private struct ApplePlayer: UIViewControllerRepresentable {
    let player: AVPlayer

    func makeUIViewController(context: Context) -> AVPlayerViewController {
        let screen = AVPlayerViewController()
        screen.player = player
        return screen
    }

    func updateUIViewController(_ screen: AVPlayerViewController, context: Context) {}
}
