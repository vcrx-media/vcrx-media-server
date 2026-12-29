import SwiftUI
import VCRXCore

struct FilmsScreen: View {
    let signOut: () -> Void
    @State private var films: FilmList
    @State private var playing: Film?

    init(api: ServerAPI, signOut: @escaping () -> Void) {
        self.signOut = signOut
        _films = State(initialValue: FilmList(api: api))
    }

    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 20) {
                HStack {
                    Text("Films").font(.title2)
                    Spacer()
                    Button("Sign out", action: signOut)
                }
                .focusSection()
                ForEach(films.films ?? []) { film in
                    Button { playing = film } label: {
                        HStack {
                            Text(film.title)
                            Spacer()
                            if let year = film.year { Text(String(year)).foregroundStyle(.secondary) }
                        }
                    }
                }
                if !films.problem.isEmpty {
                    Text(films.problem)
                    Button("Try again") { Task { await films.load(refused: signOut) } }
                } else if films.films == nil {
                    BlinkingCursor()
                }
            }
            .padding(80)
        }
        .background(.black)
        .task { await films.load(refused: signOut) }
        .fullScreenCover(item: $playing) { film in
            // The trial also shows what Apple's own player makes of the same stream.
            if UserDefaults.standard.bool(forKey: "apple-player") {
                ApplePlayerScreen(film: film, api: films.api, events: films.events)
            } else {
                PlayerScreen(film: film, api: films.api, events: films.events)
            }
        }
    }
}
