import SwiftUI

struct FilmsScreen: View {
    let api: ServerAPI
    let signOut: () -> Void

    @State private var films: [Film]?
    @State private var problem = ""
    @State private var playing: Film?
    @State private var events: EventSender

    init(api: ServerAPI, signOut: @escaping () -> Void) {
        self.api = api
        self.signOut = signOut
        _events = State(initialValue: EventSender(api: api))
    }

    var body: some View {
        NavigationStack {
            List(films ?? []) { film in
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
                if !problem.isEmpty {
                    ContentUnavailableView {
                        Text("No films")
                    } description: {
                        Text(problem)
                    } actions: {
                        Button("Try again") { Task { await load() } }
                    }
                } else if films == nil {
                    BlinkingCursor()
                }
            }
            .scrollContentBackground(.hidden)
            .background(.black)
            .navigationTitle("Films")
            .toolbar { Button("Sign out", action: signOut) }
        }
        .task {
            await events.sendSavedStops()
            await load()
        }
        .fullScreenCover(item: $playing) { film in
            PlayerScreen(film: film, api: api, events: events)
        }
    }

    private func load() async {
        problem = ""
        do {
            films = try await api.films()
        } catch APIError.refused(401, _, _) {
            signOut()
        } catch {
            problem = error.localizedDescription
        }
    }
}
