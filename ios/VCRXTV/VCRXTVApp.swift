import AVFoundation
import SwiftUI
import VCRXCore

@main
struct VCRXTVApp: App {
    @State private var api = TokenStore.load()

    init() {
        try? AVAudioSession.sharedInstance().setCategory(.playback, mode: .moviePlayback)
    }

    var body: some Scene {
        WindowGroup {
            Group {
                if let api {
                    FilmsScreen(api: api) {
                        TokenStore.clear()
                        Task { await api.logout() }
                        self.api = nil
                    }
                } else {
                    PairScreen { api = $0 }
                }
            }
            // No green tint: tvOS draws a button's name and its shape in the tint, one on the other.
            .preferredColorScheme(.dark)
        }
    }
}
