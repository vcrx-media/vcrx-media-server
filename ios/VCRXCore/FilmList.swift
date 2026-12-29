import Observation

/// The server's films, and the sender of watch events for all of them.
@MainActor @Observable
public final class FilmList {
    public private(set) var films: [Film]?
    public private(set) var problem = ""
    public let api: ServerAPI
    public let events: EventSender

    public init(api: ServerAPI) {
        self.api = api
        events = EventSender(api: api)
    }

    /// `refused` runs when the server no longer takes the sign-in.
    public func load(refused: () -> Void) async {
        problem = ""
        await events.sendSavedStops()
        do {
            films = try await api.films()
        } catch APIError.refused(401, _, _) {
            refused()
        } catch {
            problem = error.localizedDescription
        }
    }
}
