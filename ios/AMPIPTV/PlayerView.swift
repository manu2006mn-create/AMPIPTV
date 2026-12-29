import AVFoundation
import AVKit
import MediaPlayer
import SwiftUI
import UIKit

extension Notification.Name {
    /// PiP cere revenirea în interfața aplicației (butonul de extindere
    /// din fereastra plutitoare): MainTabView redeschide ecranul canalului.
    static let ampRestorePictureInPicture =
        Notification.Name("ampRestorePictureInPicture")
}

/// Playerul partajat al aplicației. Ține un singur AVPlayer, folosit atât
/// în ecranul de redare, cât și în mini-playerul de jos: la revenirea în
/// listă redarea continuă, iar atingerea mini-playerului redeschide ecranul.
/// Același player merge în fullscreen, Picture in Picture și fundal
/// (ecran stins / altă aplicație în față), fără restart de stream.
/// Antetele User-Agent/Referer din playlist (#EXTVLCOPT) se trimit ca în Android.
@MainActor
final class PlaybackController: NSObject, ObservableObject {
    @Published private(set) var channel: Channel?
    @Published private(set) var player: AVPlayer?
    @Published private(set) var isPlaying = false
    @Published private(set) var isPictureInPictureActive = false
    @Published private(set) var isPictureInPicturePossible = false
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

    /// Straturile video vii (inline, fullscreen, mini-player), în ordinea
    /// apariției. PiP se leagă de ultimul strat vizibil.
    private struct WeakLayer { weak var layer: AVPlayerLayer? }
    private var layers: [WeakLayer] = []
    private var pipController: AVPictureInPictureController?
    private weak var pipLayer: AVPlayerLayer?
    private var pipPossibleObservation: NSKeyValueObservation?
    private var layerReadyObservation: NSKeyValueObservation?
    private var playerStatusObservation: NSKeyValueObservation?
    private var notificationTokens: [NSObjectProtocol] = []
    private var backgroundFallbackTask: Task<Void, Never>?
    /// În fundal fără PiP, straturile video se detașează de player ca
    /// iOS să nu pună pauză: sunetul continuă, imaginea revine în față.
    private var detachedForBackground = false
    private var wasPlayingBeforeInterruption = false
    private var nowPlayingProgramme: String?
    private var artworkImage: UIImage?
    private var artworkChannelKey: String?

    override init() {
        super.init()
        configureAudioSession(activate: false)
        setUpRemoteCommands()
        setUpNotifications()
    }

    /// Pornește canalul. Întoarce true doar dacă e o pornire nouă
    /// (pentru istoricul „Cele mai vizionate”); reluarea aceluiași canal
    /// din mini-player întoarce false.
    @discardableResult
    func play(_ newChannel: Channel) -> Bool {
        configureAudioSession(activate: true)
        if channel?.favoriteKey == newChannel.favoriteKey, player != nil {
            resume()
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
        let item = AVPlayerItem(asset: asset)
        channel = newChannel
        nowPlayingProgramme = nil
        artworkImage = nil
        artworkChannelKey = nil
        subtitleTracks = []
        audioTracks = []
        selectedSubtitleIndex = nil
        selectedAudioIndex = nil
        legibleGroup = nil
        audibleGroup = nil
        legibleOptions = []
        audibleOptions = []
        if let player {
            // Aceeași instanță: PiP/fullscreen/mini rămân legate de ea,
            // se schimbă doar streamul.
            player.replaceCurrentItem(with: item)
        } else {
            let avPlayer = AVPlayer(playerItem: item)
            avPlayer.automaticallyWaitsToMinimizeStalling = true
            player = avPlayer
            observePlayerStatus(avPlayer)
        }
        attachLayers()
        resume()
        refreshPictureInPicture()
        loadArtwork(for: newChannel)
        Task { await refreshTracks() }
        return true
    }

    func resume() {
        guard let player, channel != nil else { return }
        configureAudioSession(activate: true)
        isPlaying = true
        player.play()
        updateNowPlaying()
    }

    func pause() {
        player?.pause()
        isPlaying = false
        updateNowPlaying()
    }

    func togglePlayPause() {
        if isPlaying { pause() } else { resume() }
    }

    func stop() {
        backgroundFallbackTask?.cancel()
        backgroundFallbackTask = nil
        if pipController?.isPictureInPictureActive == true {
            pipController?.stopPictureInPicture()
        }
        pipController = nil
        pipLayer = nil
        isPictureInPictureActive = false
        isPictureInPicturePossible = false
        player?.pause()
        playerStatusObservation?.invalidate()
        playerStatusObservation = nil
        player = nil
        channel = nil
        isPlaying = false
        nowPlayingProgramme = nil
        artworkImage = nil
        artworkChannelKey = nil
        detachedForBackground = false
        for entry in layers { entry.layer?.player = nil }
        MPNowPlayingInfoCenter.default().nowPlayingInfo = nil
        MPNowPlayingInfoCenter.default().playbackState = .stopped
        try? AVAudioSession.sharedInstance()
            .setActive(false, options: .notifyOthersOnDeactivation)
        subtitleTracks = []
        audioTracks = []
        selectedSubtitleIndex = nil
        selectedAudioIndex = nil
        legibleGroup = nil
        audibleGroup = nil
        legibleOptions = []
        audibleOptions = []
    }

    /// Programul curent din EPG, pentru ecranul de blocare.
    func setNowPlayingProgramme(_ title: String?) {
        let cleaned = title?.trimmingCharacters(in: .whitespacesAndNewlines)
        let value = (cleaned?.isEmpty == false) ? cleaned : nil
        guard value != nowPlayingProgramme else { return }
        nowPlayingProgramme = value
        updateNowPlaying()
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

    // MARK: - Picture in Picture

    /// Înregistrează un strat video viu (inline/fullscreen/mini-player).
    func registerPlayerLayer(_ layer: AVPlayerLayer) {
        layers.removeAll { $0.layer == nil || $0.layer === layer }
        layers.append(WeakLayer(layer: layer))
        layer.player = detachedForBackground ? nil : player
        layerReadyObservation?.invalidate()
        layerReadyObservation = layer.observe(\.isReadyForDisplay,
                                              options: [.new]) { [weak self] _, _ in
            Task { @MainActor in self?.refreshPictureInPicture() }
        }
        refreshPictureInPicture()
    }

    func unregisterPlayerLayer(_ layer: AVPlayerLayer) {
        layers.removeAll { $0.layer == nil || $0.layer === layer }
        if pipLayer === layer, !isPictureInPictureActive {
            pipController = nil
            pipLayer = nil
            isPictureInPicturePossible = false
        }
        refreshPictureInPicture()
    }

    /// (Re)leagă PiP de stratul vizibil curent. Pornirea automată la
    /// ieșirea din aplicație e activată, ca la YouTube.
    func refreshPictureInPicture() {
        guard AVPictureInPictureController.isPictureInPictureSupported(),
              player != nil, channel != nil else {
            if !isPictureInPictureActive {
                pipController = nil
                pipLayer = nil
                isPictureInPicturePossible = false
            }
            return
        }
        guard let layer = activePlayerLayer() else {
            if !isPictureInPictureActive {
                pipController = nil
                pipLayer = nil
                isPictureInPicturePossible = false
            }
            return
        }
        if let pipController, pipLayer === layer {
            pipController.canStartPictureInPictureAutomaticallyFromInline = true
            pipController.requiresLinearPlayback = channel?.section == .live
            if isPictureInPicturePossible
                != pipController.isPictureInPicturePossible {
                isPictureInPicturePossible =
                    pipController.isPictureInPicturePossible
            }
            return
        }
        // Nu înlocuim controllerul cât PiP rulează: fereastra plutitoare
        // ține stratul ei; la închidere se reatașează fără restart.
        guard !isPictureInPictureActive else { return }
        guard let controller =
            AVPictureInPictureController(playerLayer: layer) else {
            isPictureInPicturePossible = false
            return
        }
        controller.delegate = self
        controller.canStartPictureInPictureAutomaticallyFromInline = true
        controller.requiresLinearPlayback = channel?.section == .live
        pipController = controller
        pipLayer = layer
        pipPossibleObservation?.invalidate()
        pipPossibleObservation = controller.observe(
            \.isPictureInPicturePossible, options: [.initial, .new]
        ) { [weak self] controller, _ in
            let possible = controller.isPictureInPicturePossible
            Task { @MainActor in
                if self?.isPictureInPicturePossible != possible {
                    self?.isPictureInPicturePossible = possible
                }
            }
        }
    }

    func startPictureInPicture() {
        refreshPictureInPicture()
        guard let pipController,
              pipController.isPictureInPicturePossible,
              !pipController.isPictureInPictureActive else { return }
        pipController.startPictureInPicture()
    }

    func stopPictureInPicture() {
        pipController?.stopPictureInPicture()
    }

    private func activePlayerLayer() -> AVPlayerLayer? {
        layers.removeAll { $0.layer == nil }
        return layers.reversed().compactMap(\.layer).first {
            $0.player === player && $0.superlayer != nil
                && $0.bounds.width > 1 && $0.bounds.height > 1
        }
    }

    private func attachLayers() {
        detachedForBackground = false
        for entry in layers { entry.layer?.player = player }
    }

    /// Fundal fără PiP: detașăm imaginea, sunetul continuă.
    private func detachLayersForBackgroundAudio() {
        guard player != nil else { return }
        detachedForBackground = true
        for entry in layers { entry.layer?.player = nil }
        if isPlaying {
            configureAudioSession(activate: true)
            player?.play()
        }
    }

    // MARK: - Sesiune audio, fundal, întreruperi

    private func configureAudioSession(activate: Bool) {
        let session = AVAudioSession.sharedInstance()
        try? session.setCategory(.playback, mode: .moviePlayback)
        if activate { try? session.setActive(true) }
    }

    private func observePlayerStatus(_ avPlayer: AVPlayer) {
        playerStatusObservation?.invalidate()
        playerStatusObservation = avPlayer.observe(
            \.timeControlStatus, options: [.new]
        ) { [weak self] player, _ in
            let playing = player.timeControlStatus != .paused
            Task { @MainActor in
                guard let self, self.player === player,
                      self.channel != nil else { return }
                if self.isPlaying != playing {
                    self.isPlaying = playing
                    self.updateNowPlaying()
                }
            }
        }
    }

    private func setUpNotifications() {
        let center = NotificationCenter.default
        notificationTokens.append(center.addObserver(
            forName: AVAudioSession.interruptionNotification,
            object: nil, queue: .main) { [weak self] note in
            let info = note.userInfo
            Task { @MainActor in self?.handleInterruption(info) }
        })
        notificationTokens.append(center.addObserver(
            forName: AVAudioSession.routeChangeNotification,
            object: nil, queue: .main) { [weak self] note in
            let reason = (note.userInfo?[AVAudioSessionRouteChangeReasonKey]
                as? UInt).flatMap(AVAudioSession.RouteChangeReason.init(rawValue:))
            Task { @MainActor in
                // Căști scoase: pauză, ca aplicațiile de muzică.
                if reason == .oldDeviceUnavailable { self?.pause() }
            }
        })
        notificationTokens.append(center.addObserver(
            forName: AVAudioSession.mediaServicesWereResetNotification,
            object: nil, queue: .main) { [weak self] _ in
            Task { @MainActor in
                guard let self else { return }
                self.configureAudioSession(activate: self.isPlaying)
                if self.isPlaying { self.player?.play() }
                self.updateNowPlaying()
            }
        })
        notificationTokens.append(center.addObserver(
            forName: UIApplication.didEnterBackgroundNotification,
            object: nil, queue: .main) { [weak self] _ in
            Task { @MainActor in self?.appDidEnterBackground() }
        })
        notificationTokens.append(center.addObserver(
            forName: UIApplication.willEnterForegroundNotification,
            object: nil, queue: .main) { [weak self] _ in
            Task { @MainActor in self?.appWillEnterForeground() }
        })
    }

    private func handleInterruption(_ info: [AnyHashable: Any]?) {
        guard let raw = info?[AVAudioSessionInterruptionTypeKey] as? UInt,
              let type = AVAudioSession.InterruptionType(rawValue: raw)
        else { return }
        switch type {
        case .began:
            // Apel telefonic & co.: sistemul pune pauză, reținem starea.
            wasPlayingBeforeInterruption = isPlaying
            isPlaying = false
            updateNowPlaying()
        case .ended:
            let options = (info?[AVAudioSessionInterruptionOptionKey] as? UInt)
                .map(AVAudioSession.InterruptionOptions.init(rawValue:)) ?? []
            if wasPlayingBeforeInterruption, options.contains(.shouldResume) {
                resume()
            }
            wasPlayingBeforeInterruption = false
        @unknown default:
            break
        }
    }

    private func appDidEnterBackground() {
        guard channel != nil, isPlaying else { return }
        // PiP automat pornește singur dacă e posibil. Dacă după o
        // secundă nu rulează (PiP oprit din Setările iOS sau strat
        // nevizibil, ex. mini-player fără video), trecem pe sunet în
        // fundal: detașăm imaginea și reluăm redarea audio.
        backgroundFallbackTask?.cancel()
        backgroundFallbackTask = Task { @MainActor [weak self] in
            try? await Task.sleep(nanoseconds: 1_000_000_000)
            guard let self, !Task.isCancelled,
                  UIApplication.shared.applicationState == .background,
                  self.isPlaying,
                  !self.isPictureInPictureActive else { return }
            self.detachLayersForBackgroundAudio()
            self.updateNowPlaying()
        }
    }

    private func appWillEnterForeground() {
        backgroundFallbackTask?.cancel()
        backgroundFallbackTask = nil
        guard channel != nil else { return }
        if !isPictureInPictureActive {
            attachLayers()
            refreshPictureInPicture()
        }
        updateNowPlaying()
    }

    // MARK: - Ecran de blocare / centru de control

    private func setUpRemoteCommands() {
        let commands = MPRemoteCommandCenter.shared()
        commands.playCommand.isEnabled = true
        commands.pauseCommand.isEnabled = true
        commands.togglePlayPauseCommand.isEnabled = true
        commands.stopCommand.isEnabled = true
        commands.nextTrackCommand.isEnabled = false
        commands.previousTrackCommand.isEnabled = false
        commands.seekForwardCommand.isEnabled = false
        commands.seekBackwardCommand.isEnabled = false
        commands.changePlaybackPositionCommand.isEnabled = false
        commands.playCommand.addTarget { [weak self] _ in
            Task { @MainActor in self?.resume() }
            return .success
        }
        commands.pauseCommand.addTarget { [weak self] _ in
            Task { @MainActor in self?.pause() }
            return .success
        }
        commands.togglePlayPauseCommand.addTarget { [weak self] _ in
            Task { @MainActor in self?.togglePlayPause() }
            return .success
        }
        commands.stopCommand.addTarget { [weak self] _ in
            Task { @MainActor in self?.stop() }
            return .success
        }
    }

    private func updateNowPlaying() {
        guard let channel else {
            MPNowPlayingInfoCenter.default().nowPlayingInfo = nil
            return
        }
        var info: [String: Any] = [
            MPMediaItemPropertyTitle: channel.name,
            MPMediaItemPropertyArtist: nowPlayingProgramme ?? channel.group,
            MPMediaItemPropertyAlbumTitle: "AMPIPTV",
            MPNowPlayingInfoPropertyPlaybackRate: isPlaying ? 1.0 : 0.0,
            MPNowPlayingInfoPropertyIsLiveStream: channel.section == .live,
        ]
        if let artworkImage {
            let image = artworkImage
            info[MPMediaItemPropertyArtwork] = MPMediaItemArtwork(
                boundsSize: CGSize(width: 300, height: 300)) { _ in image }
        }
        MPNowPlayingInfoCenter.default().nowPlayingInfo = info
        MPNowPlayingInfoCenter.default().playbackState =
            isPlaying ? .playing : .paused
    }

    private func loadArtwork(for channel: Channel) {
        guard let logo = channel.logo, let url = URL(string: logo) else {
            return
        }
        let key = channel.favoriteKey
        Task { [weak self] in
            guard let (data, _) = try? await URLSession.shared.data(from: url),
                  let image = UIImage(data: data) else { return }
            await MainActor.run {
                guard let self, self.channel?.favoriteKey == key else { return }
                self.artworkImage = image
                self.artworkChannelKey = key
                self.updateNowPlaying()
            }
        }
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

extension PlaybackController: AVPictureInPictureControllerDelegate {
    nonisolated func pictureInPictureControllerWillStartPictureInPicture(
        _ pictureInPictureController: AVPictureInPictureController) {
        Task { @MainActor in self.isPictureInPictureActive = true }
    }

    nonisolated func pictureInPictureControllerDidStartPictureInPicture(
        _ pictureInPictureController: AVPictureInPictureController) {
        Task { @MainActor in
            self.isPictureInPictureActive = true
            self.updateNowPlaying()
        }
    }

    nonisolated func pictureInPictureController(
        _ pictureInPictureController: AVPictureInPictureController,
        failedToStartPictureInPictureWithError error: Error) {
        Task { @MainActor in
            self.isPictureInPictureActive = false
            // PiP nu a pornit, dar sunetul trebuie să continue în fundal.
            if UIApplication.shared.applicationState == .background,
               self.isPlaying {
                self.detachLayersForBackgroundAudio()
            }
            self.updateNowPlaying()
        }
    }

    nonisolated func pictureInPictureControllerDidStopPictureInPicture(
        _ pictureInPictureController: AVPictureInPictureController) {
        Task { @MainActor in
            self.isPictureInPictureActive = false
            if UIApplication.shared.applicationState == .background {
                // Ecran stins cu PiP deschis: rămâne sunetul.
                if self.isPlaying { self.detachLayersForBackgroundAudio() }
            } else {
                self.attachLayers()
                self.refreshPictureInPicture()
            }
            self.updateNowPlaying()
        }
    }

    nonisolated func pictureInPictureController(
        _ pictureInPictureController: AVPictureInPictureController,
        restoreUserInterfaceForPictureInPictureStopWithCompletionHandler
            completionHandler: @escaping (Bool) -> Void) {
        Task { @MainActor in
            NotificationCenter.default.post(
                name: .ampRestorePictureInPicture, object: nil)
            completionHandler(true)
        }
    }
}

/// Strat video propriu (AVPlayerLayer), fără controalele native ale
/// VideoPlayer din SwiftUI: gesturile (tap / dublu-tap fullscreen) sunt
/// ale noastre. Primește aceeași instanță AVPlayer din PlaybackController,
/// deci trecerea inline <-> fullscreen nu repornește streamul.
struct PlayerLayerView: UIViewRepresentable {
    let player: AVPlayer
    let playback: PlaybackController

    final class LayerView: UIView {
        override class var layerClass: AnyClass { AVPlayerLayer.self }
        var playerLayer: AVPlayerLayer { layer as! AVPlayerLayer }
    }

    final class Coordinator {
        weak var playback: PlaybackController?
    }

    func makeCoordinator() -> Coordinator {
        let coordinator = Coordinator()
        coordinator.playback = playback
        return coordinator
    }

    func makeUIView(context: Context) -> LayerView {
        let view = LayerView()
        view.backgroundColor = .black
        view.playerLayer.videoGravity = .resizeAspect
        view.playerLayer.player = player
        playback.registerPlayerLayer(view.playerLayer)
        return view
    }

    func updateUIView(_ uiView: LayerView, context: Context) {
        context.coordinator.playback = playback
        if uiView.playerLayer.player !== player,
           !playback.isPictureInPictureActive {
            uiView.playerLayer.player = player
        }
        // După layout stratul are dimensiuni: PiP devine posibil.
        playback.refreshPictureInPicture()
    }

    static func dismantleUIView(_ uiView: LayerView,
                                coordinator: Coordinator) {
        coordinator.playback?.unregisterPlayerLayer(uiView.playerLayer)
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
            playback.setNowPlayingProgramme(
                app.epg?.nowProgramme(for: channel)?.title)
            showOverlayTemporarily()
        }
        .onChange(of: overlayProgrammeText) { _ in
            playback.setNowPlayingProgramme(
                app.epg?.nowProgramme(for: channel)?.title)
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
                PlayerLayerView(player: player, playback: playback)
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
        .overlay(alignment: .bottomLeading) {
            if playback.player != nil,
               playback.channel?.favoriteKey == channel.favoriteKey,
               playback.isPictureInPicturePossible {
                Button {
                    playback.startPictureInPicture()
                } label: {
                    Image(systemName: "pip.enter")
                        .font(.headline)
                        .foregroundStyle(Theme.textPrimary)
                        .frame(width: 44, height: 44)
                        .background(Circle().fill(Theme.background.opacity(0.72)))
                        .overlay(Circle().stroke(Theme.silverBorder, lineWidth: 1))
                }
                .buttonStyle(.plain)
                .padding(10)
                .accessibilityLabel("Fereastră mică (Picture in Picture)")
            }
        }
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
                PlayerLayerView(player: player, playback: playback)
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
                if playback.isPictureInPicturePossible {
                    controlButton("pip.enter",
                                  label: "Fereastră mică (Picture in Picture)") {
                        playback.startPictureInPicture()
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
                        if let player = playback.player {
                            PlayerLayerView(player: player,
                                            playback: playback)
                                .frame(width: 76, height: 46)
                                .clipShape(RoundedRectangle(
                                    cornerRadius: 10, style: .continuous))
                                .overlay(
                                    RoundedRectangle(
                                        cornerRadius: 10, style: .continuous)
                                        .stroke(Theme.silverBorder, lineWidth: 1))
                        } else {
                            ChannelLogo(channel: channel, size: 44)
                        }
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

                if playback.isPictureInPicturePossible {
                    Button {
                        playback.startPictureInPicture()
                    } label: {
                        Image(systemName: "pip.enter")
                            .font(.title3)
                            .foregroundStyle(Theme.silver)
                            .frame(width: 36, height: 36)
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Fereastră mică (Picture in Picture)")
                }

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
