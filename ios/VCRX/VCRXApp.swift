import AVFoundation
import SwiftUI
import VCRXCore

@main
struct VCRXApp: App {
    @State private var api = TokenStore.load()

    init() {
        // Films play with the ring switch off, as in any video app.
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
                    SignInScreen { api = $0 }
                }
            }
            .preferredColorScheme(.dark)
            .tint(.vcrxGreen)
        }
    }
}
