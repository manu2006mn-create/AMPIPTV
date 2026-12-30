import Foundation

/// Configurare centrală, într-un singur loc.
/// Același server existent ca aplicația Android: activare prin e-mail,
/// aprobare și listă din panoul administratorului.
enum Config {
    static let serverBaseURL = "https://manu-iptv.manu2006mn-6e2.workers.dev"
    static let activationPollSeconds: UInt64 = 8
    static let httpTimeoutSeconds: TimeInterval = 15
    static var userAgent: String {
        let version = Bundle.main.object(
            forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "?"
        return "AMPIPTV/\(version) (iOS)"
    }
}
