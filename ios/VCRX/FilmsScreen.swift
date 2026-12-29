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
        NavigationStack {
            List(films.films ?? []) { film in
                Button { playing = film } label: {
                    HStack {
                        Text(film.title)
                        Spacer()
                        if let year = film.year { Text(String(year)).foregroundStyle(.secondary) }
                    }
                }
                .foregroundStyle(.primary)
            }
            .overlay {
                if !films.problem.isEmpty {
                    ContentUnavailableView {
                        Text("No films")
                    } description: {
                        Text(films.problem)
                    } actions: {
                        Button("Try again") { Task { await films.load(refused: signOut) } }
                    }
                } else if films.films == nil {
                    BlinkingCursor()
                }
            }
            .scrollContentBackground(.hidden)
            .background(.black)
            .navigationTitle("Films")
            .toolbar { Button("Sign out", action: signOut) }
        }
        .task { await films.load(refused: signOut) }
        .fullScreenCover(item: $playing) { film in
            PlayerScreen(film: film, api: films.api, events: films.events)
        }
    }
}
