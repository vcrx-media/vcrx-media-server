import AVFoundation
import SwiftUI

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

extension Color {
    /// VCRX green, #008F11 (brand/colors.json). Black text on it, never white.
    static let vcrxGreen = Color(red: 0, green: 143 / 255, blue: 17 / 255)
}

/// The blinking block that means "loading" everywhere in VCRX.
struct BlinkingCursor: View {
    var body: some View {
        TimelineView(.periodic(from: .now, by: 0.5)) { time in
            Rectangle()
                .fill(Color.vcrxGreen)
                .frame(width: 14, height: 26)
                .opacity(Int(time.date.timeIntervalSinceReferenceDate * 2).isMultiple(of: 2) ? 1 : 0)
        }
        .accessibilityLabel("Loading")
    }
}
