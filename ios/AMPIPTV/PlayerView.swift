import AVFoundation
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
    /// Pistele din stream: subtitrări (legible) și audio (audible).
    @Published private(set) var subtitleTracks: [TrackInfo] = []
    @Published private(set) var audioTracks: [TrackInfo] = []
    @Published private(set) var selectedSubtitleIndex: Int?
    @Published private(set) var selectedAudioIndex: Int?

    struct TrackInfo: Identifiable, Equatable {
        let id: Int
        let label: String
    }

    private var legibleGroup: AVMediaSelectionGroup?
    private var audibleGroup: AVMediaSelectionGroup?
    private var legibleOptions: [AVMediaSelectionOption] = []
    private var audibleOptions: [AVMediaSelectionOption] = []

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
        subtitleTracks = []
        audioTracks = []
        selectedSubtitleIndex = nil
        selectedAudioIndex = nil
        legibleGroup = nil
        audibleGroup = nil
        legibleOptions = []
        audibleOptions = []
        avPlayer.play()
        Task { await refreshTracks() }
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
        subtitleTracks = []
        audioTracks = []
        selectedSubtitleIndex = nil
        selectedAudioIndex = nil
        legibleGroup = nil
        audibleGroup = nil
        legibleOptions = []
        audibleOptions = []
    }

    /// Citește pistele de subtitrare/audio din streamul curent.
    func refreshTracks() async {
        guard let item = player?.currentItem else { return }
        let asset = item.asset
        if let group = try? await asset.loadMediaSelectionGroup(for: .legible) {
            legibleGroup = group
            legibleOptions = group.options
            subtitleTracks = group.options.enumerated().map { index, option in
                TrackInfo(id: index, label: Self.trackLabel(option, fallback: "Subtitrare \(index + 1)"))
            }
            if let selected = item.currentMediaSelection.selectedMediaOption(in: group),
               let index = group.options.firstIndex(of: selected) {
                selectedSubtitleIndex = index
            } else {
                selectedSubtitleIndex = nil
            }
        } else {
            legibleGroup = nil
            legibleOptions = []
            subtitleTracks = []
            selectedSubtitleIndex = nil
        }
        if let group = try? await asset.loadMediaSelectionGroup(for: .audible) {
            audibleGroup = group
            audibleOptions = group.options
            audioTracks = group.options.enumerated().map { index, option in
                TrackInfo(id: index, label: Self.trackLabel(option, fallback: "Audio \(index + 1)"))
            }
            if let selected = item.currentMediaSelection.selectedMediaOption(in: group),
               let index = group.options.firstIndex(of: selected) {
                selectedAudioIndex = index
            }
        } else {
            audibleGroup = nil
            audibleOptions = []
            audioTracks = []
            selectedAudioIndex = nil
        }
    }

    /// Alege subtitrarea; nil = „Fără subtitrare”. Aplicare imediată.
    func selectSubtitle(_ index: Int?) {
        guard let item = player?.currentItem, let group = legibleGroup else { return }
        if let index, legibleOptions.indices.contains(index) {
            item.select(legibleOptions[index], in: group)
            selectedSubtitleIndex = index
        } else {
            item.select(nil, in: group)
            selectedSubtitleIndex = nil
        }
    }

    func selectAudio(_ index: Int) {
        guard let item = player?.currentItem, let group = audibleGroup,
              audibleOptions.indices.contains(index) else { return }
        item.select(audibleOptions[index], in: group)
        selectedAudioIndex = index
    }

    private static func trackLabel(_ option: AVMediaSelectionOption,
                                   fallback: String) -> String {
        let name = option.displayName.trimmingCharacters(in: .whitespaces)
        if !name.isEmpty { return name }
        if let language = option.locale?.languageCode {
            return Locale(identifier: "ro")
                .localizedString(forLanguageCode: language) ?? language
        }
        return fallback
    }
}

/// Strat video propriu (AVPlayerLayer), fără controalele native ale
/// VideoPlayer din SwiftUI: gesturile (tap / dublu-tap fullscreen) sunt
/// ale noastre. Primește aceeași instanță AVPlayer din PlaybackController,
/// deci trecerea inline <-> fullscreen nu repornește streamul.
struct PlayerLayerView: UIViewRepresentable {
    let player: AVPlayer

    final class LayerView: UIView {
        override class var layerClass: AnyClass { AVPlayerLayer.self }
        var playerLayer: AVPlayerLayer { layer as! AVPlayerLayer }
    }

    func makeUIView(context: Context) -> LayerView {
        let view = LayerView()
        view.backgroundColor = .black
        view.playerLayer.videoGravity = .resizeAspect
        view.playerLayer.player = player
        return view
    }

    func updateUIView(_ uiView: LayerView, context: Context) {
        if uiView.playerLayer.player !== player {
            uiView.playerLayer.player = player
        }
    }
}

/// Ecranul de redare: video sus, grup + logo + nume, buton de favorit și
/// secțiunea „Program” cu EPG real (acum/urmează + ziua), subtitrări/audio.
/// La revenirea în listă redarea NU se oprește: continuă în mini-player.
struct PlayerView: View {
    @EnvironmentObject var app: AppState
    @ObservedObject var playback: PlaybackController
    let channel: Channel

    /// Overlay-ul cu numele canalului/programului peste video: se arată la
    /// pornire și la atingere, apoi dispare automat după ~4 secunde.
    @State private var showOverlay = true
    @State private var hideOverlayTask: Task<Void, Never>?
    @State private var showSubtitlePicker = false
    @State private var showAudioPicker = false
    @State private var isFullscreen = false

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

                    HStack(spacing: 12) {
                        Button {
                            Task {
                                await playback.refreshTracks()
                                showSubtitlePicker = true
                            }
                        } label: {
                            Label(playback.subtitleTracks.isEmpty
                                  ? "Fără subtitrări disponibile" : "Subtitrări",
                                  systemImage: "captions.bubble")
                                .frame(maxWidth: .infinity)
                        }
                        .buttonStyle(PrimaryButtonStyle(
                            enabled: !playback.subtitleTracks.isEmpty))

                        Button {
                            Task {
                                await playback.refreshTracks()
                                showAudioPicker = true
                            }
                        } label: {
                            Label(playback.audioTracks.count > 1
                                  ? "Audio" : "Audio (o singură pistă)",
                                  systemImage: "speaker.wave.2")
                                .frame(maxWidth: .infinity)
                        }
                        .buttonStyle(PrimaryButtonStyle(
                            enabled: playback.audioTracks.count > 1))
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
        .fullScreenCover(isPresented: $isFullscreen,
                         onDismiss: { OrientationController.request(.portrait) }) {
            FullscreenPlayerView(playback: playback, channel: channel,
                                 programmeText: overlayProgrammeText) {
                isFullscreen = false
            }
            .environmentObject(app)
        }
        .confirmationDialog("Subtitrări", isPresented: $showSubtitlePicker,
                            titleVisibility: .visible) {
            Button("Fără subtitrare") { playback.selectSubtitle(nil) }
            ForEach(playback.subtitleTracks) { track in
                Button(playback.selectedSubtitleIndex == track.id
                       ? "✓ \(track.label)" : track.label) {
                    playback.selectSubtitle(track.id)
                }
            }
            Button("Anulează", role: .cancel) {}
        } message: {
            Text(playback.subtitleTracks.isEmpty
                 ? "Fără subtitrări disponibile pentru acest canal."
                 : "Alege pista de subtitrare.")
        }
        .confirmationDialog("Audio", isPresented: $showAudioPicker,
                            titleVisibility: .visible) {
            ForEach(playback.audioTracks) { track in
                Button(playback.selectedAudioIndex == track.id
                       ? "✓ \(track.label)" : track.label) {
                    playback.selectAudio(track.id)
                }
            }
            Button("Anulează", role: .cancel) {}
        } message: {
            Text(playback.audioTracks.count > 1
                 ? "Alege pista audio."
                 : "Nu există piste audio alternative pentru acest canal.")
        }
    }

    private var overlayProgrammeText: String {
        guard let current = app.epg?.nowProgramme(for: channel) else {
            return "Program indisponibil"
        }
        return "▶ \(current.title) · \(EpgTime.format(current.start))–\(EpgTime.format(current.stop))"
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
                PlayerLayerView(player: player)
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
                    Text(overlayProgrammeText)
                        .font(.caption)
                        .foregroundStyle(Theme.silver)
                        .lineLimit(2)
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
        .overlay(alignment: .bottomTrailing) {
            if playback.player != nil,
               playback.channel?.favoriteKey == channel.favoriteKey {
                Button {
                    enterFullscreen()
                } label: {
                    Image(systemName: "arrow.up.left.and.arrow.down.right")
                        .font(.headline)
                        .foregroundStyle(Theme.textPrimary)
                        .frame(width: 44, height: 44)
                        .background(Circle().fill(Theme.background.opacity(0.72)))
                        .overlay(Circle().stroke(Theme.silverBorder, lineWidth: 1))
                }
                .buttonStyle(.plain)
                .padding(10)
                .accessibilityLabel("Ecran complet")
            }
        }
        .contentShape(Rectangle())
        .gesture(
            TapGesture(count: 2).onEnded { enterFullscreen() }
                .exclusively(before: TapGesture(count: 1)
                    .onEnded { showOverlayTemporarily() }))
    }

    /// Dublu-tap sau butonul de fullscreen: rotire în landscape și
    /// prezentarea playerului pe tot ecranul, cu același AVPlayer.
    private func enterFullscreen() {
        guard playback.player != nil,
              playback.channel?.favoriteKey == channel.favoriteKey else { return }
        OrientationController.request(.landscape)
        isFullscreen = true
    }

    private var programSection: some View {
        let now = Date()
        let current = app.epg?.nowProgramme(for: channel, now: now)
        let next = app.epg?.nextProgramme(for: channel, now: now)
        let dayStart = Calendar.current.startOfDay(for: now)
        let dayProgrammes = app.epg?.programmes(
            for: channel, between: dayStart,
            and: dayStart.addingTimeInterval(24 * 3600)) ?? []
        return VStack(alignment: .leading, spacing: 10) {
            Text("Program")
                .font(.title3.bold())
                .foregroundStyle(Theme.textPrimary)
            if current == nil && next == nil {
                HStack(spacing: 12) {
                    Image(systemName: "calendar.badge.clock")
                        .font(.title2)
                        .foregroundStyle(Theme.accentGradient)
                    VStack(alignment: .leading, spacing: 3) {
                        Text("Program indisponibil")
                            .font(.body.weight(.semibold))
                            .foregroundStyle(Theme.textPrimary)
                        Text("Ghidul TV nu are date pentru acest canal. \(app.epgStatus)")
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
            } else {
                if let current {
                    programmeCard(
                        heading: "ACUM",
                        programme: current,
                        showProgress: true,
                        now: now)
                }
                if let next {
                    programmeCard(
                        heading: "URMEAZĂ",
                        programme: next,
                        showProgress: false,
                        now: now)
                }
                if !dayProgrammes.isEmpty {
                    Text("Astăzi")
                        .font(.headline)
                        .foregroundStyle(Theme.silver)
                        .padding(.top, 6)
                    LazyVStack(alignment: .leading, spacing: 6) {
                        ForEach(dayProgrammes) { programme in
                            HStack(alignment: .firstTextBaseline, spacing: 10) {
                                Text(EpgTime.format(programme.start))
                                    .font(.subheadline.monospacedDigit())
                                    .foregroundStyle(programme.isNow(now)
                                                     ? Theme.accent : Theme.silverDim)
                                    .frame(width: 52, alignment: .leading)
                                Text(programme.isNow(now)
                                     ? "▶ \(programme.title)" : programme.title)
                                    .font(.subheadline.weight(
                                        programme.isNow(now) ? .semibold : .regular))
                                    .foregroundStyle(programme.isNow(now)
                                                     ? Theme.textPrimary : Theme.silver)
                                    .lineLimit(2)
                                Spacer(minLength: 0)
                            }
                        }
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
    }

    private func programmeCard(heading: String, programme: EpgProgramme,
                               showProgress: Bool, now: Date) -> some View {
        VStack(alignment: .leading, spacing: 5) {
            Text(heading)
                .font(.caption.weight(.bold))
                .foregroundStyle(Theme.accent)
            Text(programme.title)
                .font(.body.weight(.semibold))
                .foregroundStyle(Theme.textPrimary)
            Text("\(EpgTime.format(programme.start))–\(EpgTime.format(programme.stop))")
                .font(.caption)
                .foregroundStyle(Theme.silver)
            if showProgress {
                ProgressView(value: programme.progress(now))
                    .tint(Theme.accent)
            }
            if let description = programme.description, !description.isEmpty {
                Text(description)
                    .font(.caption)
                    .foregroundStyle(Theme.silver)
                    .lineLimit(4)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(14)
        .background(
            RoundedRectangle(cornerRadius: 16, style: .continuous)
                .fill(Theme.surfaceMuted))
        .overlay(
            RoundedRectangle(cornerRadius: 16, style: .continuous)
                .stroke(Theme.silverBorder.opacity(0.5), lineWidth: 1))
    }
}

/// Playerul pe tot ecranul (landscape): același AVPlayer, deci redarea
/// continuă fără întrerupere. Dublu-tap sau butonul de ieșire revine la
/// pagina canalului. Controalele minime dispar singure după ~4 secunde;
/// un tap le arată din nou.
struct FullscreenPlayerView: View {
    @EnvironmentObject var app: AppState
    @ObservedObject var playback: PlaybackController
    let channel: Channel
    let programmeText: String
    let onExit: () -> Void

    @State private var showControls = true
    @State private var hideTask: Task<Void, Never>?
    @State private var showSubtitlePicker = false

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            if let player = playback.player {
                PlayerLayerView(player: player)
                    .ignoresSafeArea()
            }
            if showControls {
                controls
                    .transition(.opacity)
            }
        }
        .contentShape(Rectangle())
        .gesture(
            TapGesture(count: 2).onEnded { onExit() }
                .exclusively(before: TapGesture(count: 1)
                    .onEnded { showControlsTemporarily() }))
        .statusBarHidden(true)
        .persistentSystemOverlays(.hidden)
        .onAppear { showControlsTemporarily() }
        .onDisappear {
            hideTask?.cancel()
            hideTask = nil
        }
        .confirmationDialog("Subtitrări", isPresented: $showSubtitlePicker,
                            titleVisibility: .visible) {
            Button("Fără subtitrare") { playback.selectSubtitle(nil) }
            ForEach(playback.subtitleTracks) { track in
                Button(playback.selectedSubtitleIndex == track.id
                       ? "✓ \(track.label)" : track.label) {
                    playback.selectSubtitle(track.id)
                }
            }
            Button("Anulează", role: .cancel) {}
        } message: {
            Text(playback.subtitleTracks.isEmpty
                 ? "Fără subtitrări disponibile pentru acest canal."
                 : "Alege pista de subtitrare.")
        }
    }

    private var controls: some View {
        VStack {
            HStack(alignment: .top, spacing: 12) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(channel.name)
                        .font(.headline)
                        .foregroundStyle(Theme.textPrimary)
                        .lineLimit(1)
                    Text(programmeText)
                        .font(.caption)
                        .foregroundStyle(Theme.silver)
                        .lineLimit(1)
                }
                .padding(.horizontal, 12)
                .padding(.vertical, 8)
                .background(
                    RoundedRectangle(cornerRadius: 10, style: .continuous)
                        .fill(Theme.background.opacity(0.72)))
                Spacer(minLength: 0)
                controlButton("arrow.down.right.and.arrow.up.left",
                              label: "Ieși din ecran complet") { onExit() }
            }
            Spacer(minLength: 0)
            HStack(spacing: 16) {
                controlButton(playback.isPlaying ? "pause.fill" : "play.fill",
                              label: playback.isPlaying ? "Pauză" : "Redă") {
                    playback.togglePlayPause()
                    showControlsTemporarily()
                }
                controlButton("captions.bubble", label: "Subtitrări") {
                    Task {
                        await playback.refreshTracks()
                        showSubtitlePicker = true
                    }
                }
                Spacer(minLength: 0)
            }
        }
        .padding(.horizontal, 20)
        .padding(.vertical, 16)
    }

    private func controlButton(_ systemImage: String, label: String,
                               action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: systemImage)
                .font(.title3)
                .foregroundStyle(Theme.textPrimary)
                .frame(width: 52, height: 52)
                .background(Circle().fill(Theme.background.opacity(0.72)))
                .overlay(Circle().stroke(Theme.silverBorder, lineWidth: 1))
        }
        .buttonStyle(.plain)
        .accessibilityLabel(label)
    }

    private func showControlsTemporarily() {
        hideTask?.cancel()
        withAnimation(.easeInOut(duration: 0.25)) { showControls = true }
        hideTask = Task { @MainActor in
            try? await Task.sleep(nanoseconds: 4_000_000_000)
            guard !Task.isCancelled else { return }
            withAnimation(.easeInOut(duration: 0.3)) { showControls = false }
        }
    }
}

/// Mini-playerul de jos: apare după revenirea din ecranul de redare,
/// redarea continuă; atingerea lui redeschide playerul.
struct MiniPlayerView: View {
    @EnvironmentObject var app: AppState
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
                            Text(app.nowProgramme(for: channel).map {
                                    "▶ \($0.title)"
                                 } ?? channel.group)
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
