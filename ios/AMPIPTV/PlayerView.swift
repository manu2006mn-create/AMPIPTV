import AVKit
import SwiftUI

/// Playerul partajat al aplicației. Ține un singur AVPlayer, folosit atât
/// în ecranul de redare, cât și în mini-playerul de jos: la revenirea în
/// listă redarea continuă, iar atingerea mini-playerului redeschide ecranul.
/// Antetele User-Agent/Referer din playlist (#EXTVLCOPT) se trimit ca în Android.
@MainActor
final class PlaybackController: ObservableObject {
    @Published private(set) var channel: Channel?
    @Published private(set) var player: AVPlayer?
    @Published private(set) var isPlaying = false

    /// Pornește canalul. Întoarce true doar dacă e o pornire nouă
    /// (pentru istoricul „Cele mai vizionate”); reluarea aceluiași canal
    /// din mini-player întoarce false.
    @discardableResult
    func play(_ newChannel: Channel) -> Bool {
        if channel?.favoriteKey == newChannel.favoriteKey, let player {
            player.play()
            isPlaying = true
            return false
        }
        guard let url = URL(string: newChannel.url) else { return false }
        var headers: [String: String] = [:]
        if let userAgent = newChannel.userAgent, !userAgent.isEmpty {
            headers["User-Agent"] = userAgent
        }
        if let referer = newChannel.referer, !referer.isEmpty {
            headers["Referer"] = referer
        }
        let asset = AVURLAsset(
            url: url,
            options: headers.isEmpty
                ? nil
                : ["AVURLAssetHTTPHeaderFieldsKey": headers])
        let avPlayer = AVPlayer(playerItem: AVPlayerItem(asset: asset))
        player?.pause()
        channel = newChannel
        player = avPlayer
        isPlaying = true
        avPlayer.play()
        return true
    }

    func togglePlayPause() {
        guard let player else { return }
        if isPlaying {
            player.pause()
            isPlaying = false
        } else {
            player.play()
            isPlaying = true
        }
    }

    func stop() {
        player?.pause()
        player = nil
        channel = nil
        isPlaying = false
    }
}

/// Ecranul de redare: video sus, grup + logo + nume, buton de favorit și
/// secțiunea „Program” (fără EPG deocamdată, spus onest).
/// La revenirea în listă redarea NU se oprește: continuă în mini-player.
struct PlayerView: View {
    @EnvironmentObject var app: AppState
    @ObservedObject var playback: PlaybackController
    let channel: Channel

    /// Overlay-ul cu numele canalului/programului peste video: se arată la
    /// pornire și la atingere, apoi dispare automat după ~4 secunde.
    @State private var showOverlay = true
    @State private var hideOverlayTask: Task<Void, Never>?

    var body: some View {
        ZStack {
            AppBackground()
            ScrollView {
                VStack(alignment: .leading, spacing: 18) {
                    videoArea

                    HStack(spacing: 12) {
                        ChannelLogo(channel: channel, size: 52)
                        VStack(alignment: .leading, spacing: 3) {
                            Text(channel.name)
                                .font(.title3.bold())
                                .foregroundStyle(Theme.textPrimary)
                                .lineLimit(2)
                            Text(channel.group)
                                .font(.subheadline)
                                .foregroundStyle(Theme.silver)
                                .lineLimit(1)
                        }
                        Spacer(minLength: 0)
                        Button {
                            app.toggleFavorite(channel)
                        } label: {
                            Image(systemName: app.isFavorite(channel)
                                  ? "star.fill" : "star")
                                .font(.title2)
                                .foregroundStyle(app.isFavorite(channel)
                                                 ? Theme.accent : Theme.silverDim)
                                .frame(width: 48, height: 48)
                                .background(Circle().fill(Theme.surfaceMuted))
                                .overlay(Circle().stroke(Theme.silverBorder, lineWidth: 1))
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel(app.isFavorite(channel)
                            ? "Scoate de la favorite" : "Adaugă la favorite")
                    }

                    HStack(spacing: 12) {
                        Button {
                            playback.togglePlayPause()
                        } label: {
                            Label(playback.isPlaying ? "Pauză" : "Redă",
                                  systemImage: playback.isPlaying
                                      ? "pause.fill" : "play.fill")
                        }
                        .buttonStyle(PrimaryButtonStyle())

                        Button {
                            playback.stop()
                        } label: {
                            Image(systemName: "stop.fill")
                                .font(.headline)
                                .foregroundStyle(Theme.silver)
                                .frame(width: 52, height: 52)
                                .background(
                                    RoundedRectangle(cornerRadius: 16, style: .continuous)
                                        .fill(Theme.surfaceMuted))
                                .overlay(
                                    RoundedRectangle(cornerRadius: 16, style: .continuous)
                                        .stroke(Theme.silverBorder, lineWidth: 1))
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("Oprește redarea")
                    }

                    programSection
                }
                .padding(.horizontal, 16)
                .padding(.top, 12)
                .padding(.bottom, 120)
            }
        }
        .navigationTitle(channel.name)
        .navigationBarTitleDisplayMode(.inline)
        .toolbarBackground(Theme.background, for: .navigationBar)
        .toolbarBackground(.visible, for: .navigationBar)
        .toolbarColorScheme(.dark, for: .navigationBar)
        .onAppear {
            app.play(channel)
            showOverlayTemporarily()
        }
        .onChange(of: playback.channel?.favoriteKey) { _ in
            // Canal nou (schimbare din listă/mini-player): arată overlay-ul.
            showOverlayTemporarily()
        }
        .onDisappear {
            hideOverlayTask?.cancel()
            hideOverlayTask = nil
        }
    }

    /// Arată overlay-ul și programează ascunderea lui după ~4 secunde.
    private func showOverlayTemporarily() {
        hideOverlayTask?.cancel()
        withAnimation(.easeInOut(duration: 0.25)) { showOverlay = true }
        hideOverlayTask = Task { @MainActor in
            try? await Task.sleep(nanoseconds: 4_000_000_000)
            guard !Task.isCancelled else { return }
            withAnimation(.easeInOut(duration: 0.3)) { showOverlay = false }
        }
    }

    @ViewBuilder
    private var videoArea: some View {
        ZStack {
            RoundedRectangle(cornerRadius: 16, style: .continuous)
                .fill(Color.black)
            if let player = playback.player,
               playback.channel?.favoriteKey == channel.favoriteKey {
                VideoPlayer(player: player)
                    .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
            } else if playback.channel == nil {
                // Redare oprită (sau URL invalid): buton de repornire,
                // nu spinner infinit.
                VStack(spacing: 14) {
                    Button {
                        app.play(channel)
                    } label: {
                        Image(systemName: "play.circle.fill")
                            .font(.system(size: 56))
                            .foregroundStyle(Theme.accentGradient)
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Redă \(channel.name)")
                    Text("Apasă pentru redare")
                        .font(.subheadline)
                        .foregroundStyle(Theme.silver)
                }
            } else {
                VStack(spacing: 14) {
                    ProgressView()
                        .controlSize(.large)
                        .tint(Theme.accent)
                    Text("Se încarcă \(channel.name)…")
                        .font(.subheadline)
                        .foregroundStyle(Theme.silver)
                        .lineLimit(2)
                        .multilineTextAlignment(.center)
                        .padding(.horizontal, 16)
                }
            }
        }
        .aspectRatio(16 / 9, contentMode: .fit)
        .overlay(alignment: .topLeading) {
            if showOverlay {
                VStack(alignment: .leading, spacing: 2) {
                    Text(channel.name)
                        .font(.headline)
                        .foregroundStyle(Theme.textPrimary)
                        .lineLimit(1)
                    Text("Program indisponibil")
                        .font(.caption)
                        .foregroundStyle(Theme.silver)
                }
                .padding(.horizontal, 12)
                .padding(.vertical, 8)
                .background(
                    RoundedRectangle(cornerRadius: 10, style: .continuous)
                        .fill(Theme.background.opacity(0.72)))
                .padding(10)
                .allowsHitTesting(false)
                .transition(.opacity)
            }
        }
        .overlay(
            RoundedRectangle(cornerRadius: 16, style: .continuous)
                .stroke(Theme.silverBorder, lineWidth: 1))
        .simultaneousGesture(
            TapGesture().onEnded { showOverlayTemporarily() })
    }

    private var programSection: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("Program")
                .font(.title3.bold())
                .foregroundStyle(Theme.textPrimary)
            HStack(spacing: 12) {
                Image(systemName: "calendar.badge.clock")
                    .font(.title2)
                    .foregroundStyle(Theme.accentGradient)
                VStack(alignment: .leading, spacing: 3) {
                    Text("Program indisponibil")
                        .font(.body.weight(.semibold))
                        .foregroundStyle(Theme.textPrimary)
                    Text("Ghidul TV (EPG) nu este disponibil încă pentru acest canal.")
                        .font(.caption)
                        .foregroundStyle(Theme.silver)
                }
                Spacer(minLength: 0)
            }
            .padding(14)
            .background(
                RoundedRectangle(cornerRadius: 16, style: .continuous)
                    .fill(Theme.surfaceMuted))
            .overlay(
                RoundedRectangle(cornerRadius: 16, style: .continuous)
                    .stroke(Theme.silverBorder.opacity(0.5), lineWidth: 1))
        }
    }
}

/// Mini-playerul de jos: apare după revenirea din ecranul de redare,
/// redarea continuă; atingerea lui redeschide playerul.
struct MiniPlayerView: View {
    @ObservedObject var playback: PlaybackController
    let onOpen: (Channel) -> Void

    var body: some View {
        if let channel = playback.channel, playback.player != nil {
            HStack(spacing: 12) {
                Button {
                    onOpen(channel)
                } label: {
                    HStack(spacing: 12) {
                        ChannelLogo(channel: channel, size: 44)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(channel.name)
                                .font(.subheadline.weight(.semibold))
                                .foregroundStyle(Theme.textPrimary)
                                .lineLimit(1)
                            Text(channel.group)
                                .font(.caption)
                                .foregroundStyle(Theme.silverDim)
                                .lineLimit(1)
                        }
                        Spacer(minLength: 0)
                    }
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)

                Button {
                    playback.togglePlayPause()
                } label: {
                    Image(systemName: playback.isPlaying
                          ? "pause.circle.fill" : "play.circle.fill")
                        .font(.system(size: 34))
                        .foregroundStyle(Theme.accent)
                }
                .buttonStyle(.plain)
                .accessibilityLabel(playback.isPlaying ? "Pauză" : "Redă")

                Button {
                    playback.stop()
                } label: {
                    Image(systemName: "xmark")
                        .font(.footnote.weight(.bold))
                        .foregroundStyle(Theme.silver)
                        .frame(width: 32, height: 32)
                        .background(Circle().fill(Theme.surfaceDeep))
                        .overlay(Circle().stroke(Theme.silverBorder, lineWidth: 1))
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Închide mini-playerul")
            }
            .padding(.horizontal, 12)
            .padding(.vertical, 8)
            .background(
                RoundedRectangle(cornerRadius: 18, style: .continuous)
                    .fill(Theme.surface))
            .overlay(
                RoundedRectangle(cornerRadius: 18, style: .continuous)
                    .stroke(Theme.silverBorder, lineWidth: 1))
            .shadow(color: Color.black.opacity(0.35), radius: 12, y: 4)
        }
    }
}
