import AVFoundation
import SwiftUI
import VCRXCore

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
            FilmPicture(player: model.player).ignoresSafeArea().accessibilityIdentifier("picture")
            VStack(spacing: 12) {
                TopBar(film: film, model: model) { dismiss() }
                Spacer()
                SubtitleLine(model: model, font: .title3)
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
            if model.audios.count > 1 {
                Menu("Audio", systemImage: "waveform") {
                    ForEach(model.audios) { choice in
                        Button(choice.name, systemImage: choice.id == model.audio ? "checkmark" : "") { model.chooseAudio(choice.id) }
                    }
                }
                .accessibilityIdentifier("audio")
            }
        }
        .font(.title3)
    }
}

<<<<<<< HEAD
=======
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

>>>>>>> 222b8a6b294a39de88b4a0e03b098b706d9a3eaa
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
                Text(clock(shown)).accessibilityIdentifier("position").accessibilityValue(model.state.name)
                Slider(value: Binding { Double(shown) } set: { dragged = $0 }, in: 0...Double(max(1, model.durationMs ?? 1))) { editing in
                    guard !editing, let place = dragged else { return }
                    model.seek(to: Int(place))
                    dragged = nil
                }
                .accessibilityIdentifier("place")
                Text(clock(model.durationMs ?? 0)).accessibilityIdentifier("duration")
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
}
