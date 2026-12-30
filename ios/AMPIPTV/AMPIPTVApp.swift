import AVFoundation
import SwiftUI
import UIKit

/// Masca de orientare controlată din cod: aplicația stă în portrait,
/// iar playerul fullscreen cere landscape. Fără delegate, iOS nu poate
/// fi forțat să rotească la dublu-tap.
final class AppDelegate: NSObject, UIApplicationDelegate {
    static var orientationMask: UIInterfaceOrientationMask = .portrait

    func application(_ application: UIApplication,
                     supportedInterfaceOrientationsFor window: UIWindow?)
        -> UIInterfaceOrientationMask {
        Self.orientationMask
    }
}

/// Cere rotirea ecranului (iOS 16+): întâi masca din delegate, apoi
/// cererea de geometrie către scena activă.
@MainActor
enum OrientationController {
    static func request(_ mask: UIInterfaceOrientationMask) {
        AppDelegate.orientationMask = mask
        guard let scene = UIApplication.shared.connectedScenes
            .compactMap({ $0 as? UIWindowScene })
            .first(where: { $0.activationState == .foregroundActive })
            ?? UIApplication.shared.connectedScenes
                .compactMap({ $0 as? UIWindowScene }).first
        else { return }
        for window in scene.windows {
            window.rootViewController?
                .setNeedsUpdateOfSupportedInterfaceOrientations()
            window.rootViewController?.presentedViewController?
                .setNeedsUpdateOfSupportedInterfaceOrientations()
        }
        scene.requestGeometryUpdate(.iOS(interfaceOrientations: mask))
    }
}

@main
struct AMPIPTVApp: App {
    @UIApplicationDelegateAdaptor(AppDelegate.self) private var appDelegate
    @StateObject private var appState = AppState()

    init() {
        // Categorie de redare pentru fundal / ecran blocat
        // (UIBackgroundModes: audio). Activarea se face la pornirea
        // redării, în PlaybackController, ca să nu oprim altă muzică
        // doar deschizând aplicația.
        try? AVAudioSession.sharedInstance().setCategory(.playback, mode: .moviePlayback)
    }

    var body: some Scene {
        WindowGroup {
            ContentView()
                .environmentObject(appState)
                .onAppear { appState.start() }
        }
    }
}
