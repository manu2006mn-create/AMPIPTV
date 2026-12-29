import AVFoundation
import SwiftUI

@main
struct AMPIPTVApp: App {
    @StateObject private var appState = AppState()

    init() {
        // Redare audio și în fundal / cu ecranul blocat (UIBackgroundModes: audio).
        try? AVAudioSession.sharedInstance().setCategory(.playback, mode: .moviePlayback)
        try? AVAudioSession.sharedInstance().setActive(true)
    }

    var body: some Scene {
        WindowGroup {
            ContentView()
                .environmentObject(appState)
                .onAppear { appState.start() }
        }
    }
}
