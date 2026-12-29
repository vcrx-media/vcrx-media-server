import SwiftUI
import VCRXCore

/// The remote: play/pause; left and right (a click or a swipe) move the place;
/// down opens the subtitle and audio choice; Back closes the choice, then the film.
struct PlayerScreen: View {
    let film: Film
    @State private var model: FilmPlayer
    @State private var choosing = false
    /// The place the viewer has clicked to but the film has not gone to yet.
    @State private var aim: Int?
    @State private var going: Task<Void, Never>?
    @FocusState private var focus: Focus?
    @Environment(\.dismiss) private var dismiss

    private enum Focus: Hashable { case picture, choice(String) }

    init(film: Film, api: ServerAPI, events: EventSender) {
        self.film = film
        _model = State(initialValue: FilmPlayer(film: film, api: api, events: events))
    }

    var body: some View {
        ZStack {
            FilmPicture(player: model.player).ignoresSafeArea()
                .focusable(!choosing && !hasFailed)
                .focused($focus, equals: .picture)
                .onMoveCommand(perform: move)
                .onTapGesture { model.togglePlay() }
            VStack(spacing: 20) {
                HStack {
                    Text(film.title)
                    Spacer()
                    Text(model.decision).font(.caption).foregroundStyle(.secondary).accessibilityIdentifier("decision")
                }
                Spacer()
                SubtitleLine(model: model, font: .title2)
                if choosing { choices } else { bar }
            }
            // Words stay readable over a bright picture.
            .background {
                VStack(spacing: 0) {
                    LinearGradient(colors: [.black.opacity(0.7), .clear], startPoint: .top, endPoint: .bottom).frame(height: 220)
                    Spacer()
                    LinearGradient(colors: [.clear, .black.opacity(0.8)], startPoint: .top, endPoint: .bottom).frame(height: 320)
                }
                .ignoresSafeArea()
            }
            middle
        }
        .background(.black)
        .onChange(of: choosing) {
            // tvOS leaves the focus nowhere when the picture stops taking it, and
            // the new buttons can take it only once they are on the screen.
            Task {
                try? await Task.sleep(for: .milliseconds(50))
                focus = choosing ? .choice(Self.off) : .picture
            }
        }
        .onPlayPauseCommand { model.togglePlay() }
        .onExitCommand {
            if choosing { choosing = false } else { dismiss() }
        }
        .onAppear {
            UIApplication.shared.isIdleTimerDisabled = true
            focus = .picture
            model.start()
        }
        .onDisappear {
            UIApplication.shared.isIdleTimerDisabled = false
            going?.cancel()
            model.stop()
        }
    }

    private var hasFailed: Bool {
        if case .failed = model.state { true } else { false }
    }

    private func move(_ direction: MoveCommandDirection) {
        switch direction {
        case .left: aim(by: -10_000)
        case .right: aim(by: 30_000)
        case .down: choosing = true
        default: break
        }
    }

    /// Clicks add up, and the film goes there when they stop: each move of a
    /// converted film is a new stream for the server to make.
    private func aim(by ms: Int) {
        let place = max(0, min((aim ?? model.positionMs) + ms, model.durationMs ?? .max))
        aim = place
        going?.cancel()
        going = Task {
            try? await Task.sleep(for: .milliseconds(600))
            guard !Task.isCancelled else { return }
            model.seek(to: place)
            aim = nil
        }
    }

    private var bar: some View {
        let place = aim ?? model.positionMs
        return HStack(spacing: 24) {
            Text(clock(place)).accessibilityIdentifier("position").accessibilityValue(model.state.name)
            ProgressView(value: Double(min(place, model.durationMs ?? place)), total: Double(max(1, model.durationMs ?? 1))).tint(.vcrxGreen)
            Text(clock(model.durationMs ?? 0)).accessibilityIdentifier("duration")
        }
        .font(.callout.monospacedDigit())
    }

    @ViewBuilder private var middle: some View {
        switch model.state {
        case .loading: BlinkingCursor()
        case .reconnecting: VStack { BlinkingCursor(); Text("Reconnecting") }
        case .failed(let why):
            VStack(spacing: 24) {
                Text(why).multilineTextAlignment(.center)
                Button("Try again") { model.tryAgain() }
            }
        case .paused: Image(systemName: "pause.fill").font(.system(size: 80)).accessibilityLabel("Paused")
        case .playing, .ended: EmptyView()
        }
    }

    private var choices: some View {
        ScrollView(.horizontal) {
            HStack(spacing: 24) {
                choice(Self.off, chosen: model.subtitle == nil) { model.choose(nil) }
                ForEach(model.subtitles) { one in
                    choice(one.name, chosen: one.id == model.subtitle) { model.choose(one.id) }
                }
                if model.audios.count > 1 {
                    Divider().frame(height: 60)
                    ForEach(model.audios) { one in
                        choice("Audio: \(one.name)", chosen: one.id == model.audio) { model.chooseAudio(one.id) }
                    }
                }
            }
            .padding(24)
        }
        .focusSection()
    }

    private func choice(_ name: String, chosen: Bool, pick: @escaping () -> Void) -> some View {
        Button { pick(); choosing = false } label: {
            if chosen { Label(name, systemImage: "checkmark") } else { Text(name) }
        }
        .buttonStyle(ChoiceStyle())
        .focused($focus, equals: .choice(name))
        .accessibilityAddTraits(chosen ? .isSelected : [])
    }

    private static let off = "Subtitles off"
}

/// tvOS draws its own button's name and shape in the app's green, one on the other.
private struct ChoiceStyle: ButtonStyle {
    @Environment(\.isFocused) private var isFocused

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .padding(.horizontal, 28).padding(.vertical, 14)
            .foregroundStyle(isFocused ? .black : .white)
            .background(isFocused ? .white : .black.opacity(0.6), in: .capsule)
            .opacity(configuration.isPressed ? 0.7 : 1)
    }
}
