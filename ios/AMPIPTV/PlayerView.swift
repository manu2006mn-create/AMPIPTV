import AVKit
import SwiftUI

/// Player fullscreen AVPlayer pentru HLS (și fișiere VOD mp4/mov).
/// Antetele User-Agent/Referer din playlist (#EXTVLCOPT) se trimit ca în Android.
struct PlayerView: View {
    let channel: Channel
    @State private var player: AVPlayer?

    var body: some View {
        Group {
            if let player {
                VideoPlayer(player: player)
                    .ignoresSafeArea(edges: .bottom)
            } else {
                VStack(spacing: 16) {
                    ProgressView().controlSize(.large)
                    Text("Se încarcă \(channel.name)…")
                        .foregroundStyle(.secondary)
                }
            }
        }
        .navigationTitle(channel.name)
        .navigationBarTitleDisplayMode(.inline)
        .onAppear { start() }
        .onDisappear {
            player?.pause()
            player = nil
        }
    }

    private func start() {
        guard player == nil, let url = URL(string: channel.url) else { return }
        var headers: [String: String] = [:]
        if let userAgent = channel.userAgent, !userAgent.isEmpty {
            headers["User-Agent"] = userAgent
        }
        if let referer = channel.referer, !referer.isEmpty {
            headers["Referer"] = referer
        }
        let asset = AVURLAsset(
            url: url,
            options: headers.isEmpty
                ? nil
                : ["AVURLAssetHTTPHeaderFieldsKey": headers])
        let item = AVPlayerItem(asset: asset)
        let avPlayer = AVPlayer(playerItem: item)
        player = avPlayer
        avPlayer.play()
    }
}
