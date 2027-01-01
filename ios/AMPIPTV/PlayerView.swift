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
    /// Subtitrare externă română din playlist (filmele din catalog):
    /// AVPlayer nu o încarcă singur la MP4, o afișăm noi ca overlay.
    @Published private(set) var hasExternalSubtitle = false
    @Published private(set) var externalSubtitleEnabled = false
    @Published private(set) var currentSubtitleText: String?
    /// Decalaj de sincronizare a traducerii externe, memorat per titlu.
    /// Pozitiv = traducerea apare mai devreme; negativ = mai târziu.
    @Published private(set) var subtitleOffsetSeconds: Double = 0
    /// Timp curent și durată (secunde), pentru bara de progres și
    /// seek -10/+10 la filme/VOD. La live durata e nil (stream infinit).
    @Published private(set) var currentTimeSeconds: Double = 0
    @Published private(set) var durationSeconds: Double?
    /// Starea pornirii streamului: încărcare vizibilă, gata sau eroare
    /// cu reîncercare — filmul trebuie să pornească din prima, fără
    /// ieșire/reintrare în aplicație.
    @Published private(set) var isLoadingStream = false
    @Published private(set) var playbackErrorMessage: String?
    /// Volumul integrat al playerului (0...1), separat de volumul
    /// fizic al iPhone-ului: sliderul din player îl ridică/coboară,
    /// butonul de difuzor pune mute. Memorate între porniri.
    @Published private(set) var volume: Float = 1
    @Published private(set) var isMuted = false

    /// Există vreo subtitrare de ales (externă sau din stream)?
    var hasSubtitleOptions: Bool {
        hasExternalSubtitle || !subtitleTracks.isEmpty
    }

    struct TrackInfo: Identifiable, Equatable {
        let id: Int
        let label: String
    }

    private var legibleGroup: AVMediaSelectionGroup?
    private var audibleGroup: AVMediaSelectionGroup?
    private var legibleOptions: [AVMediaSelectionOption] = []
    private var audibleOptions: [AVMediaSelectionOption] = []
    private var subtitleCues: [SubtitleCue] = []
    private var subtitleTask: Task<Void, Never>?
    /// Crește la fiecare pornire/oprire: răspunsurile vechi de
    /// descărcare nu mai pot suprascrie subtitrarea canalului nou.
    private var subtitleGeneration = 0
    private var subtitleTimeObserver: Any?

    /// Straturile video vii (inline, fullscreen, mini-player), în ordinea
    /// apariției. PiP se leagă de ultimul strat vizibil.
    private struct WeakLayer { weak var layer: AVPlayerLayer? }
    private var layers: [WeakLayer] = []
    private var pipController: AVPictureInPictureController?
    private weak var pipLayer: AVPlayerLayer?
    private var pipPossibleObservation: NSKeyValueObservation?
    private var layerReadyObservation: NSKeyValueObservation?
    private var playerStatusObservation: NSKeyValueObservation?
    private var itemStatusObservation: NSKeyValueObservation?
    private var itemBufferObservation: NSKeyValueObservation?
    private var wantsPlay = false
    private var playGeneration = 0
    private var automaticRetryCount = 0
    /// Finaluri suspect de rapide consecutive la canalul virtual curent.
    private var virtualQuickEndCount = 0
    /// Secunda din episodul virtual la care trecem la următorul,
    /// înainte de genericul de final; nil = fără sărit final.
    private var virtualPlaybackEndSeconds: Double?
    private var virtualAdvanceInFlight = false
    /// Sfârșitul programat al episodului virtual curent (din JSON):
    /// la avans cerem episodul de după acest moment.
    private var virtualEpisodeEndDate: Date?
    /// Când a pornit item-ul curent: finalurile rapide se măsoară
    /// în timp real de redare, nu în poziția din fișier (la canalul
    /// virtual poziția e mare chiar și la o reîncărcare eșuată
    /// imediat, deci protecția anti-buclă nu prindea nimic).
    private var itemStartedAt: Date?
    private var pendingSeekTarget: Double?
    private var seekInFlightTarget: Double?
    private var loadingTimeoutTask: Task<Void, Never>?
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
        let defaults = UserDefaults.standard
        if defaults.object(forKey: "playerVolume") != nil {
            volume = Self.clampedVolume(
                defaults.float(forKey: "playerVolume"))
        }
        isMuted = defaults.bool(forKey: "playerMuted")
        configureAudioSession(activate: false)
        setUpRemoteCommands()
        setUpNotifications()
    }

    /// Pornește canalul. Întoarce true doar dacă e o pornire nouă
    /// (pentru istoricul „Cele mai vizionate”); reluarea aceluiași canal
    /// din mini-player întoarce false.
    @discardableResult
    func play(_ newChannel: Channel, forceRestart: Bool = false,
              virtualAdvance: Bool = false) -> Bool {
        configureAudioSession(activate: true)
        // Același film deja pregătit: reluăm. Dacă item-ul vechi e
        // picat/nepregătit/blocat, NU reluăm orb — recreăm item-ul,
        // altfel filmul pornea doar după ieșire/reintrare în aplicație.
        if !forceRestart,
           channel?.favoriteKey == newChannel.favoriteKey,
           channel?.url == newChannel.url,
           let item = player?.currentItem,
           item.status == .readyToPlay,
           playbackErrorMessage == nil {
            wantsPlay = true
            resume()
            return false
        }
        if channel?.favoriteKey != newChannel.favoriteKey {
            virtualQuickEndCount = 0
        }
        // La trecerea automată la episodul următor cerem serverului
        // episodul de după sfârșitul programat al celui curent
        // (parametrul `la`): cu genericul sărit, „acum” ar da tot
        // episodul vechi și redarea s-ar bloca în reîncărcări.
        let advanceDate: Date? = (virtualAdvance
            && newChannel.isVirtualChannel)
            ? virtualEpisodeEndDate?.addingTimeInterval(1)
            : nil
        let effectiveURL = advanceDate.map {
            VirtualChannelLogic.channelURL(newChannel.url, at: $0)
        } ?? newChannel.url
        guard let url = URL(string: effectiveURL) else { return false }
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
        // Pornire mai rapidă (1.2.7): buffer înainte mic la live (2s,
        // înainte 8s pentru tot), 5s la filme/VOD pentru stabilitate.
        // Pornirea imediată (playImmediately în resume()) rămâne.
        item.preferredForwardBufferDuration =
            VirtualChannelLogic.forwardBufferSeconds(
                isVirtualChannel: newChannel.isVirtualChannel,
                section: newChannel.section)
        playGeneration += 1
        let generation = playGeneration
        itemStartedAt = Date()
        wantsPlay = true
        isLoadingStream = true
        playbackErrorMessage = nil
        pendingSeekTarget = nil
        seekInFlightTarget = nil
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
        resetExternalSubtitle(for: newChannel)
        currentTimeSeconds = 0
        durationSeconds = nil
        if let player {
            // Aceeași instanță: PiP/fullscreen/mini rămân legate de ea,
            // se schimbă doar streamul.
            player.replaceCurrentItem(with: item)
        } else {
            let avPlayer = AVPlayer(playerItem: item)
            avPlayer.automaticallyWaitsToMinimizeStalling = true
            avPlayer.volume = volume
            avPlayer.isMuted = isMuted
            player = avPlayer
            observePlayerStatus(avPlayer)
            installSubtitleTimeObserver(on: avPlayer)
        }
        observeItem(item, generation: generation)
        virtualPlaybackEndSeconds = nil
        virtualAdvanceInFlight = false
        if newChannel.isVirtualChannel {
            fetchVirtualStartOffset(for: newChannel,
                                    generation: generation,
                                    advance: virtualAdvance,
                                    advanceDate: advanceDate)
        }
        attachLayers()
        resume()
        scheduleLoadingTimeout(generation: generation)
        refreshPictureInPicture()
        loadArtwork(for: newChannel)
        Task { await refreshTracks() }
        return true
    }

    func resume() {
        guard let player, channel != nil else { return }
        configureAudioSession(activate: true)
        wantsPlay = true
        isPlaying = true
        player.playImmediately(atRate: 1)
        updateNowPlaying()
    }

    func pause() {
        wantsPlay = false
        player?.pause()
        isPlaying = false
        updateNowPlaying()
    }

    /// Reîncercare manuală din ecranul de eroare: item proaspăt,
    /// același film, fără ieșire din aplicație.
    func retryCurrent() {
        guard let channel else { return }
        automaticRetryCount = 0
        virtualQuickEndCount = 0
        _ = play(channel, forceRestart: true)
    }

    func togglePlayPause() {
        if playbackErrorMessage != nil || isPlayerDead {
            retryCurrent()
        } else if isPlaying {
            pause()
        } else {
            resume()
        }
    }

    /// Volum valid pentru AVPlayer: mereu între 0 și 1.
    nonisolated static func clampedVolume(_ value: Float) -> Float {
        min(1, max(0, value))
    }

    /// Sliderul de volum din player. Mișcarea lui scoate mute-ul,
    /// ca la aplicațiile de video cunoscute.
    func setVolume(_ newVolume: Float) {
        volume = Self.clampedVolume(newVolume)
        if volume > 0 { isMuted = false }
        applyVolume()
        UserDefaults.standard.set(volume, forKey: "playerVolume")
        UserDefaults.standard.set(isMuted, forKey: "playerMuted")
    }

    /// Butonul de difuzor: mute / revenire la volumul anterior.
    /// Dacă volumul era 0, revenirea îl pune la jumătate, altfel
    /// apăsarea n-ar produce niciun sunet.
    func toggleMute() {
        if isMuted || volume == 0 {
            isMuted = false
            if volume == 0 { volume = 0.5 }
        } else {
            isMuted = true
        }
        applyVolume()
        UserDefaults.standard.set(volume, forKey: "playerVolume")
        UserDefaults.standard.set(isMuted, forKey: "playerMuted")
    }

    private func applyVolume() {
        player?.volume = volume
        player?.isMuted = isMuted
    }

    /// Player într-o stare moartă: fără item, item picat sau eroare
    /// afișată — reluarea simplă nu-l mai trezește, trebuie item nou.
    var isPlayerDead: Bool {
        guard channel != nil else { return false }
        guard let item = player?.currentItem else { return true }
        return item.status == .failed || playbackErrorMessage != nil
    }

    /// Recuperare la revenirea în prim-plan / PiP / mini-player:
    /// reatașează imaginea, reactivează sesiunea audio și, dacă
    /// playerul e mort sau blocat, reîncarcă item-ul păstrând timpul.
    func recoverIfNeeded() {
        guard let channel else { return }
        configureAudioSession(activate: wantsPlay || isPlaying)
        if !isPictureInPictureActive { attachLayers() }
        refreshPictureInPicture()
        if isPlayerDead {
            let resumeAt = currentTimeSeconds
            automaticRetryCount = 0
            _ = play(channel, forceRestart: true)
            if channel.section != .live, resumeAt > 1 {
                pendingSeekTarget = resumeAt
            }
            return
        }
        if wantsPlay || isPlaying {
            wantsPlay = true
            if player?.timeControlStatus == .paused {
                resume()
            }
            // Dacă rămâne în așteptare fără progres, reîncărcăm o dată.
            let generation = playGeneration
            let startTime = player?.currentTime().seconds ?? 0
            // Canalul virtual e fișier MP4: la o blocare de rețea
            // așteptăm bufferul (10s) înainte de reîncărcare, altfel
            // reîncărcarea + seek-ul la offset repetă blocarea.
            let stallWait: UInt64 = channel.isVirtualChannel
                ? 12_000_000_000 : 4_000_000_000
            Task { @MainActor [weak self] in
                try? await Task.sleep(nanoseconds: stallWait)
                guard let self, generation == self.playGeneration,
                      self.wantsPlay,
                      UIApplication.shared.applicationState == .active,
                      let player = self.player else { return }
                let now = player.currentTime().seconds
                let stalled = player.timeControlStatus
                    == .waitingToPlayAtSpecifiedRate
                    && abs(now - startTime) < 0.25
                if stalled || self.isPlayerDead {
                    let resumeAt = self.currentTimeSeconds
                    self.automaticRetryCount = 0
                    _ = self.play(channel, forceRestart: true)
                    if channel.section != .live, resumeAt > 1 {
                        self.pendingSeekTarget = resumeAt
                    }
                }
            }
        }
        updateNowPlaying()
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
        subtitleGeneration += 1
        subtitleTask?.cancel()
        subtitleTask = nil
        subtitleCues = []
        currentSubtitleText = nil
        hasExternalSubtitle = false
        externalSubtitleEnabled = false
        subtitleOffsetSeconds = 0
        currentTimeSeconds = 0
        durationSeconds = nil
        if let player, let subtitleTimeObserver {
            player.removeTimeObserver(subtitleTimeObserver)
        }
        subtitleTimeObserver = nil
        player?.pause()
        loadingTimeoutTask?.cancel()
        loadingTimeoutTask = nil
        itemStatusObservation?.invalidate()
        itemStatusObservation = nil
        itemBufferObservation?.invalidate()
        itemBufferObservation = nil
        wantsPlay = false
        isLoadingStream = false
        playbackErrorMessage = nil
        pendingSeekTarget = nil
        seekInFlightTarget = nil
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
            if externalSubtitleEnabled, hasExternalSubtitle {
                // Traducerea externă e afișată de noi; pista din stream
                // rămâne oprită, ca să nu apară două subtitrări.
                item.select(nil, in: group)
                selectedSubtitleIndex = nil
            } else if let selected = item.currentMediaSelection
                .selectedMediaOption(in: group),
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

    /// Alege subtitrarea din stream; nil = „Fără subtitrare” (oprește
    /// și subtitrarea externă). Aplicare imediată.
    func selectSubtitle(_ index: Int?) {
        if let index, legibleOptions.indices.contains(index) {
            externalSubtitleEnabled = false
            currentSubtitleText = nil
            if let item = player?.currentItem, let group = legibleGroup {
                item.select(legibleOptions[index], in: group)
            }
            selectedSubtitleIndex = index
        } else {
            externalSubtitleEnabled = false
            currentSubtitleText = nil
            if let item = player?.currentItem, let group = legibleGroup {
                item.select(nil, in: group)
            }
            selectedSubtitleIndex = nil
        }
    }

    /// Pornește subtitrarea externă română („Română” în meniu) și
    /// oprește pista încorporată, ca să nu se suprapună.
    func selectExternalSubtitle() {
        guard hasExternalSubtitle else { return }
        externalSubtitleEnabled = true
        if let item = player?.currentItem, let group = legibleGroup {
            item.select(nil, in: group)
        }
        selectedSubtitleIndex = nil
        updateCurrentSubtitleText()
    }

    /// Eticheta reglajului, cu direcția clară pentru utilizator.
    var subtitleOffsetLabel: String {
        SubtitleSync.label(for: subtitleOffsetSeconds)
    }

    /// Reglează sincronizarea traducerii în pași de 0,5s
    /// (interval −10s…+10s), memorat per titlu, aplicat imediat.
    func adjustSubtitleEarlier() {
        adjustSubtitleOffset(to: SubtitleSync.earlier(
            from: subtitleOffsetSeconds))
    }

    func adjustSubtitleLater() {
        adjustSubtitleOffset(to: SubtitleSync.later(
            from: subtitleOffsetSeconds))
    }

    private func adjustSubtitleOffset(to newValue: Double) {
        guard hasExternalSubtitle, let channel else { return }
        subtitleOffsetSeconds = SubtitleSync.clamped(newValue)
        Store.shared.setSubtitleOffsetSeconds(subtitleOffsetSeconds,
                                              title: channel.name)
        if !externalSubtitleEnabled { selectExternalSubtitle() }
        updateCurrentSubtitleText()
    }

    func resetSubtitleOffset() {
        adjustSubtitleOffset(to: 0)
    }

    /// Pregătește subtitrarea externă a canalului nou: pornește
    /// implicit, cue-urile vechi sunt șterse imediat, descărcarea
    /// WebVTT de la adresa protejată rulează în fundal.
    private func resetExternalSubtitle(for newChannel: Channel) {
        subtitleGeneration += 1
        let generation = subtitleGeneration
        subtitleTask?.cancel()
        subtitleTask = nil
        subtitleCues = []
        currentSubtitleText = nil
        let subtitleUrl = newChannel.subtitleUrl
            .flatMap { URL(string: $0) }
        hasExternalSubtitle = subtitleUrl != nil
        subtitleOffsetSeconds = Store.shared.subtitleOffsetSeconds(
            title: newChannel.name)
        // Comutatorul „Subtitrări automate” din Setări: oprit = traducerea
        // română nu mai pornește singură, dar rămâne în meniul Subtitrări.
        externalSubtitleEnabled = subtitleUrl != nil
            && SettingsKeys.boolDefaultTrue(SettingsKeys.autoSubtitles)
        guard let subtitleUrl else { return }
        subtitleTask = Task { [weak self] in
            var request = URLRequest(url: subtitleUrl)
            request.timeoutInterval = 30
            guard let (data, response) = try? await URLSession.shared
                    .data(for: request),
                  (response as? HTTPURLResponse)?.statusCode == 200,
                  let text = String(data: data, encoding: .utf8)
            else { return }
            let cues = WebVttParser.parse(text)
            await MainActor.run {
                guard let self,
                      self.subtitleGeneration == generation,
                      self.channel?.favoriteKey == newChannel.favoriteKey
                else { return }
                self.subtitleCues = cues
                self.updateCurrentSubtitleText()
            }
        }
    }

    /// Sincronizează overlay-ul cu timpul playerului (inclusiv după
    /// seek sau revenirea din fundal/PiP: timpul curent decide).
    private func installSubtitleTimeObserver(on avPlayer: AVPlayer) {
        if let subtitleTimeObserver {
            avPlayer.removeTimeObserver(subtitleTimeObserver)
        }
        subtitleTimeObserver = avPlayer.addPeriodicTimeObserver(
            forInterval: CMTime(seconds: 0.25, preferredTimescale: 600),
            queue: .main
        ) { [weak self] _ in
            Task { @MainActor in
                self?.updateCurrentSubtitleText()
                self?.updatePlaybackTimes()
            }
        }
    }

    private func updateCurrentSubtitleText() {
        guard externalSubtitleEnabled, hasExternalSubtitle,
              let player else {
            if currentSubtitleText != nil { currentSubtitleText = nil }
            return
        }
        let seconds = player.currentTime().seconds
        // Offset pozitiv = mai devreme: căutăm replica de la
        // timpul curent + decalaj.
        let text = seconds.isFinite
            ? WebVttParser.text(at: seconds,
                                offsetSeconds: subtitleOffsetSeconds,
                                in: subtitleCues)
            : nil
        if text != currentSubtitleText {
            currentSubtitleText = text
        }
    }

    func selectAudio(_ index: Int) {
        guard let item = player?.currentItem, let group = audibleGroup,
              audibleOptions.indices.contains(index) else { return }
        item.select(audibleOptions[index], in: group)
        selectedAudioIndex = index
    }

    // MARK: - Seek și timp (filme/VOD)

    /// Salt relativ real (-10s/+10s la filme): ținta e limitată la
    /// [0, durată]. La live nu e folosit (acolo anterior/următor =
    /// canalul anterior/următor din aceeași listă).
    /// Ținta unui salt relativ, limitată la [0, durată]. Pură, testată.
    nonisolated static func seekTarget(current: Double, by seconds: Double,
                           duration: Double?) -> Double {
        var target = max(0, current + seconds)
        if let duration, duration.isFinite, duration > 0 {
            target = min(target, max(0, duration - 0.5))
        }
        return target
    }

    func seek(by seconds: Double) {
        guard let player else { return }
        // Baza e ținta în curs dacă apăsările vin rapid una după alta
        // (+10 de câteva ori trebuie să adune, nu să sară o singură dată),
        // altfel timpul afișat/curent.
        let base = seekInFlightTarget ?? pendingSeekTarget
            ?? (currentTimeSeconds > 0
                ? currentTimeSeconds
                : player.currentTime().seconds)
        guard base.isFinite else { return }
        let target = Self.seekTarget(current: base, by: seconds,
                                     duration: durationSeconds)
        currentTimeSeconds = target
        updateCurrentSubtitleText()
        guard player.currentItem?.status == .readyToPlay else {
            // Item încă nepregătit: reținem saltul și îl aplicăm
            // imediat ce streamul e gata, nu îl pierdem.
            pendingSeekTarget = target
            return
        }
        performSeek(to: target)
    }

    private func performSeek(to target: Double,
                             toleranceBeforeSeconds: Double = 0) {
        guard let player else { return }
        seekInFlightTarget = target
        let wasPlaying = wantsPlay
        player.seek(to: CMTime(seconds: target, preferredTimescale: 600),
                    toleranceBefore: CMTime(
                        seconds: toleranceBeforeSeconds,
                        preferredTimescale: 600),
                    toleranceAfter: CMTime(seconds: 0.5,
                                           preferredTimescale: 600)) {
            [weak self] finished in
            Task { @MainActor in
                guard let self else { return }
                if self.seekInFlightTarget == target {
                    self.seekInFlightTarget = nil
                }
                let now = player.currentTime().seconds
                if finished, now.isFinite {
                    self.currentTimeSeconds = now
                }
                self.updateCurrentSubtitleText()
                if wasPlaying, self.wantsPlay {
                    player.playImmediately(atRate: 1)
                }
            }
        }
    }

    /// Publică timpul curent (throttle ~0,5s) și durata, dacă există.
    private func updatePlaybackTimes() {
        guard let player else { return }
        let duration = player.currentItem?.duration.seconds
        let newDuration: Double? =
            (duration?.isFinite == true && (duration ?? 0) > 0) ? duration : nil
        if newDuration != durationSeconds {
            durationSeconds = newDuration
        }
        // La live (fără durată) nu publicăm timpul: bara de progres
        // vine din EPG, iar interfața nu se redesenează degeaba.
        guard newDuration != nil else { return }
        let time = player.currentTime().seconds
        if time.isFinite, abs(time - currentTimeSeconds) >= 0.5 {
            currentTimeSeconds = time
        }
        // Finalul efectiv al episodului virtual (genericul de final
        // sărit): trecem automat la episodul următor.
        if time.isFinite, wantsPlay, !virtualAdvanceInFlight,
           channel?.isVirtualChannel == true,
           VirtualChannelLogic.shouldAdvance(
               positionSeconds: time,
               endSeconds: virtualPlaybackEndSeconds) {
            virtualAdvanceInFlight = true
            virtualPlaybackEndSeconds = nil
            handlePlaybackEnded()
        }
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

    private func observeItem(_ item: AVPlayerItem, generation: Int) {
        itemStatusObservation?.invalidate()
        itemBufferObservation?.invalidate()
        itemStatusObservation = item.observe(\.status, options: [.new]) {
            [weak self] item, _ in
            Task { @MainActor in
                guard let self, generation == self.playGeneration,
                      self.player?.currentItem === item else { return }
                switch item.status {
                case .readyToPlay:
                    self.isLoadingStream = false
                    self.playbackErrorMessage = nil
                    self.automaticRetryCount = 0
                    self.loadingTimeoutTask?.cancel()
                    self.updatePlaybackTimes()
                    if let pending = self.pendingSeekTarget {
                        self.pendingSeekTarget = nil
                        self.performSeek(
                            to: pending,
                            toleranceBeforeSeconds:
                                self.channel?.isVirtualChannel == true
                                ? 5 : 0)
                    }
                    if self.wantsPlay { self.resume() }
                case .failed:
                    self.handleStreamFailure(generation: generation)
                default:
                    break
                }
            }
        }
        itemBufferObservation = item.observe(
            \.isPlaybackLikelyToKeepUp, options: [.new]
        ) { [weak self] item, _ in
            Task { @MainActor in
                guard let self, generation == self.playGeneration,
                      self.player?.currentItem === item,
                      item.isPlaybackLikelyToKeepUp else { return }
                self.isLoadingStream = false
                if self.wantsPlay, self.player?.timeControlStatus == .paused {
                    self.resume()
                }
            }
        }
    }

    private func scheduleLoadingTimeout(generation: Int) {
        loadingTimeoutTask?.cancel()
        loadingTimeoutTask = Task { @MainActor [weak self] in
            try? await Task.sleep(nanoseconds: 15_000_000_000)
            guard let self, !Task.isCancelled,
                  generation == self.playGeneration,
                  self.isLoadingStream else { return }
            self.handleStreamFailure(generation: generation)
        }
    }

    /// Canal virtual 24/7 la pornire/reîncărcare: cerem serverului
    /// secunda curentă din episod (intro sărit inclus, ex. Simsala
    /// Grimm începe episodul următor la 0:46) și facem seek acolo.
    /// Fragmentul #t din redirect nu e respectat de AVPlayer.
    private func fetchVirtualStartOffset(for channel: Channel,
                                         generation: Int,
                                         advance: Bool = false,
                                         advanceDate: Date? = nil) {
        let separator = channel.url.contains("?") ? "&" : "?"
        // La trecerea automată cerem programul de după sfârșitul
        // programat al episodului curent (același moment ca la
        // redirectul fișierului), ca serverul să dea episodul
        // următor, nu tot episodul care tocmai se termină.
        let la: String
        if advance {
            let moment = advanceDate
                ?? Date().addingTimeInterval(2)
            let stamp = ISO8601DateFormatter().string(from: moment)
            la = "&la=" + (stamp.addingPercentEncoding(
                withAllowedCharacters: .urlQueryAllowed) ?? stamp)
        } else {
            la = ""
        }
        guard let url = URL(string: channel.url + separator
                + "format=json" + la) else { return }
        Task { @MainActor [weak self] in
            var request = URLRequest(url: url)
            request.timeoutInterval = 5
            guard let (data, _) = try? await URLSession.shared
                    .data(for: request),
                  let self, generation == self.playGeneration,
                  self.channel?.favoriteKey == channel.favoriteKey
            else { return }
            self.virtualPlaybackEndSeconds = VirtualChannelLogic
                .playbackEndSeconds(fromJSON: data)
            self.virtualEpisodeEndDate = VirtualChannelLogic
                .episodeEndDate(fromJSON: data)
            guard let offset = VirtualChannelLogic
                    .startOffsetSeconds(fromJSON: data),
                  offset > 0
            else { return }
            if self.player?.currentItem?.status == .readyToPlay {
                // Item deja gata: seek doar dacă suntem mult în urmă
                // (altfel am deranja redarea deja ajunsă la offset).
                if self.currentTimeSeconds < offset - 2 {
                    // Toleranță înainte: seek-ul exact (toleranță 0)
                    // în MP4 vechi cu keyframe-uri rare bloca
                    // pornirea episodului.
                    self.performSeek(to: offset,
                                     toleranceBeforeSeconds: 5)
                }
            } else {
                self.pendingSeekTarget = offset
            }
        }
    }

    /// Final de redare. La canalele virtuale 24/7 (Simsala Grimm
    /// & co.) reîncărcăm automat același URL de canal: serverul
    /// redirecționează la episodul care rulează acum, deci trece
    /// singur la episodul următor, inclusiv în PiP/fundal. Filmele
    /// din catalog și canalele obișnuite se opresc la final, ca
    /// înainte. Protecție anti-buclă în VirtualChannelLogic.
    private func handlePlaybackEnded() {
        guard let channel, wantsPlay else { return }
        // Timp real de la pornirea item-ului, nu poziția din fișier:
        // la canalul virtual poziția e mare și la o reîncărcare care
        // se termină imediat, deci bucla nu era detectată.
        let played = itemStartedAt.map { Date().timeIntervalSince($0) }
            ?? (player?.currentTime().seconds ?? currentTimeSeconds)
        let (action, nextCount) = VirtualChannelLogic.endAction(
            isVirtualChannel: channel.isVirtualChannel,
            playedSeconds: played.isFinite ? played : 0,
            quickEndCount: virtualQuickEndCount)
        virtualQuickEndCount = nextCount
        switch action {
        case .stop:
            isPlaying = false
            updateNowPlaying()
        case .reloadNextEpisode:
            automaticRetryCount = 0
            _ = play(channel, forceRestart: true, virtualAdvance: true)
        case .showError:
            // Reîncărcările au eșuat repetat: eroare clară cu
            // Reîncearcă, fără buclă infinită.
            virtualQuickEndCount = 0
            isLoadingStream = false
            isPlaying = false
            playbackErrorMessage =
                "Canalul nu a trecut la episodul următor. " +
                "Verifică internetul și apasă Reîncearcă."
            updateNowPlaying()
        }
    }

    /// Eșec/timeout la pornire: o reîncercare automată cu item
    /// proaspăt, apoi eroare clară cu buton de reîncercare.
    private func handleStreamFailure(generation: Int) {
        guard generation == playGeneration, let channel else { return }
        loadingTimeoutTask?.cancel()
        if automaticRetryCount < 1 {
            automaticRetryCount += 1
            _ = play(channel, forceRestart: true)
        } else {
            isLoadingStream = false
            isPlaying = false
            playbackErrorMessage =
                "Filmul nu a pornit. Verifică internetul și apasă Reîncearcă."
        }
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
        notificationTokens.append(center.addObserver(
            forName: UIApplication.didBecomeActiveNotification,
            object: nil, queue: .main) { [weak self] _ in
            Task { @MainActor in self?.recoverIfNeeded() }
        })
        notificationTokens.append(center.addObserver(
            forName: AVPlayerItem.playbackStalledNotification,
            object: nil, queue: .main) { [weak self] note in
            let item = note.object as? AVPlayerItem
            Task { @MainActor in
                guard let self, item === self.player?.currentItem
                else { return }
                self.isLoadingStream = true
                self.recoverIfNeeded()
            }
        })
        notificationTokens.append(center.addObserver(
            forName: AVPlayerItem.didPlayToEndTimeNotification,
            object: nil, queue: .main) { [weak self] note in
            let item = note.object as? AVPlayerItem
            Task { @MainActor in
                guard let self, item === self.player?.currentItem
                else { return }
                self.handlePlaybackEnded()
            }
        })
        notificationTokens.append(center.addObserver(
            forName: AVPlayerItem.failedToPlayToEndTimeNotification,
            object: nil, queue: .main) { [weak self] note in
            let item = note.object as? AVPlayerItem
            Task { @MainActor in
                guard let self, item === self.player?.currentItem
                else { return }
                self.handleStreamFailure(generation: self.playGeneration)
            }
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
        recoverIfNeeded()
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

/// Textul subtitrării externe peste video: alb, mare, pe fundal
/// negru semi-transparent, centrat jos. Nu apare în fereastra PiP
/// (acolo iOS arată doar imaginea playerului), dar redarea și
/// sunetul continuă normal.
struct ExternalSubtitleOverlay: View {
    let text: String
    var fontSize: CGFloat = 17

    var body: some View {
        Text(text)
            .font(.system(size: fontSize, weight: .semibold))
            .foregroundStyle(Color.white)
            .multilineTextAlignment(.center)
            .lineLimit(3)
            .padding(.horizontal, 12)
            .padding(.vertical, 6)
            .background(
                RoundedRectangle(cornerRadius: 8, style: .continuous)
                    .fill(Color.black.opacity(0.68)))
            .padding(.horizontal, 18)
            .allowsHitTesting(false)
            .accessibilityLabel(text)
    }
}

/// Ecranul de redare, ca în poze dar albastru-argintiu: video sus pe
/// toată lățimea (margini 0), controale suprapuse reale (minimizare
/// înapoi la listă cu mini-player, canal anterior/următor din aceeași
/// listă/grup la live, -10s/+10s la filme/VOD, pauză/redare central,
/// PiP + fullscreen, bară de progres cu ore, etichetă „ÎN DIRECT”),
/// sub video etichetă grup + logo/nume + program curent, bară de
/// acțiuni (favorite, subtitrări, audio), apoi „Program” EPG pe zile
/// cu carduri pe ore. Canalul curent e stare locală: anterior/următor
/// îl schimbă în același ecran prin app.play (subtitrarea externă se
/// resetează, istoricul se notează). La minimizare redarea NU se
/// oprește: continuă în mini-player; PiP + audio fundal + dublu-tap
/// fullscreen rămân ca înainte.
/// Controlul de volum integrat: buton difuzor (mute) + slider.
/// Același în ecranul canalului și în fullscreen; volumul e al
/// playerului, tastele fizice ale iPhone-ului rămân separate.
struct VolumeControlView: View {
    @ObservedObject var playback: PlaybackController
    /// Pe video (fullscreen) fundalul e închis translucid; sub video
    /// folosește suprafața temei.
    var onVideo = false

    private var speakerIcon: String {
        if playback.isMuted || playback.volume == 0 {
            return "speaker.slash.fill"
        }
        return playback.volume < 0.5
            ? "speaker.wave.1.fill" : "speaker.wave.2.fill"
    }

    var body: some View {
        HStack(spacing: 12) {
            Button {
                playback.toggleMute()
            } label: {
                Image(systemName: speakerIcon)
                    .font(.title3)
                    .foregroundStyle(Theme.silver)
                    .frame(width: 44, height: 44)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel(playback.isMuted
                                ? "Pornește sunetul" : "Oprește sunetul")
            Slider(
                value: Binding(
                    get: { Double(playback.isMuted ? 0 : playback.volume) },
                    set: { playback.setVolume(Float($0)) }),
                in: 0...1)
                .tint(Theme.accent)
                .accessibilityLabel("Volum")
            Text("Volum \(Int(((playback.isMuted ? 0 : playback.volume) * 100).rounded()))%")
                .font(.caption.monospacedDigit())
                .foregroundStyle(Theme.silver)
                .frame(width: 74, alignment: .trailing)
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 4)
        .background(
            RoundedRectangle(cornerRadius: 18, style: .continuous)
                .fill(onVideo ? Color.black.opacity(0.55) : Theme.pill))
        .overlay(
            RoundedRectangle(cornerRadius: 18, style: .continuous)
                .stroke(Theme.silverBorder, lineWidth: 1))
    }
}

struct PlayerView: View {
    @EnvironmentObject var app: AppState
    @Environment(\.dismiss) private var dismiss
    @ObservedObject var playback: PlaybackController
    /// Canalul cu care s-a deschis ecranul (din rută).
    let initialChannel: Channel
    /// Canalul redat acum; se schimbă cu anterior/următor.
    @State private var channel: Channel

    /// Controalele suprapuse: se arată la pornire și la atingere,
    /// apoi dispar automat după ~4 secunde.
    @State private var showOverlay = true
    @State private var hideOverlayTask: Task<Void, Never>?
    @State private var showSubtitlePicker = false
    @State private var showAudioPicker = false
    @State private var showSubtitleSync = false
    @State private var isFullscreen = false
    /// Ziua aleasă în secțiunea Program (0 = azi).
    @State private var selectedDayOffset = 0

    init(playback: PlaybackController, channel: Channel) {
        self._playback = ObservedObject(wrappedValue: playback)
        self.initialChannel = channel
        self._channel = State(initialValue: channel)
    }

    private var isLive: Bool { channel.section == .live }

    /// Playerul redă chiar canalul afișat (nu altul, din mini-player).
    private var isCurrentPlayback: Bool {
        playback.player != nil
            && playback.channel?.favoriteKey == channel.favoriteKey
    }

    private var currentProgramme: EpgProgramme? {
        app.epg?.nowProgramme(for: channel)
    }

    var body: some View {
        ZStack {
            AppBackground()
            ScrollView {
                VStack(alignment: .leading, spacing: 18) {
                    videoArea

                    VStack(alignment: .leading, spacing: 16) {
                        groupChip
                        channelHeader
                        programmeLine
                        actionBar
                        VolumeControlView(playback: playback)
                        // Filmele din catalog nu au ghid TV: fără
                        // secțiune Program/„Program indisponibil”.
                        if isLive {
                            programSection
                        }
                    }
                    .padding(.horizontal, 16)
                }
                .padding(.bottom, 120)
            }
        }
        .navigationBarHidden(true)
        .onAppear {
            app.play(channel)
            playback.setNowPlayingProgramme(currentProgramme?.title)
            showOverlayTemporarily()
        }
        .onChange(of: overlayProgrammeText) { _ in
            playback.setNowPlayingProgramme(currentProgramme?.title)
        }
        .onDisappear {
            hideOverlayTask?.cancel()
            hideOverlayTask = nil
        }
        .fullScreenCover(isPresented: $isFullscreen) {
            FullscreenPlayerView(playback: playback, channel: channel,
                                 programmeText: overlayProgrammeText) {
                isFullscreen = false
            }
            .environmentObject(app)
        }
        .confirmationDialog("Subtitrări", isPresented: $showSubtitlePicker,
                            titleVisibility: .visible) {
            Button("Fără subtitrare") { playback.selectSubtitle(nil) }
            if playback.hasExternalSubtitle {
                Button(playback.externalSubtitleEnabled
                       ? "✓ Română" : "Română") {
                    playback.selectExternalSubtitle()
                }
            }
            ForEach(playback.subtitleTracks) { track in
                Button(playback.selectedSubtitleIndex == track.id
                       ? "✓ \(track.label)" : track.label) {
                    playback.selectSubtitle(track.id)
                }
            }
            Button("Anulează", role: .cancel) {}
        } message: {
            Text(playback.hasSubtitleOptions
                 ? "Alege pista de subtitrare."
                 : "Fără subtitrări disponibile pentru acest canal.")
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
        .sheet(isPresented: $showSubtitleSync) {
            SubtitleSyncSheet(playback: playback)
        }
    }

    private var overlayProgrammeText: String {
        guard let current = currentProgramme else {
            return isLive ? "Program indisponibil" : channel.section.title
        }
        return "▶ \(current.title) · \(EpgTime.format(current.start))–\(EpgTime.format(current.stop))"
    }

    // MARK: - Sub video: grup, nume, program, acțiuni

    private var groupChip: some View {
        Text(channel.group)
            .font(.caption.weight(.semibold))
            .foregroundStyle(Theme.silver)
            .lineLimit(1)
            .padding(.horizontal, 12)
            .padding(.vertical, 6)
            .background(Capsule().fill(Theme.surface))
            .overlay(Capsule().stroke(Theme.silverBorder, lineWidth: 1))
    }

    private var channelHeader: some View {
        HStack(spacing: 14) {
            ChannelLogo(channel: channel, size: 56)
            Text(channel.name)
                .font(.title2.bold())
                .foregroundStyle(Theme.textPrimary)
                .lineLimit(2)
            Spacer(minLength: 0)
        }
    }

    private var programmeLine: some View {
        Group {
            if let programme = currentProgramme {
                Text("\(EpgTime.format(programme.start))  \(programme.title)")
                    .foregroundStyle(Theme.silver)
            } else if isLive {
                Text("Program indisponibil")
                    .foregroundStyle(Theme.silverDim)
            } else {
                Text(channel.section.title)
                    .foregroundStyle(Theme.silverDim)
            }
        }
        .font(.subheadline)
        .lineLimit(2)
    }

    /// Bară de acțiuni rotunjită închisă: favorite, subtitrări, audio.
    /// Fără lacăt, fără cast fals; fiecare buton deschide meniul real.
    private var actionBar: some View {
        HStack(spacing: 0) {
            actionButton(
                icon: app.isFavorite(channel) ? "star.fill" : "star",
                label: "Favorite",
                tint: app.isFavorite(channel) ? Theme.accent : Theme.silver) {
                app.toggleFavorite(channel)
            }
            actionDivider
            actionButton(icon: "captions.bubble.fill", label: "CC Subtitrări",
                         tint: Theme.silver) {
                Task {
                    await playback.refreshTracks()
                    showSubtitlePicker = true
                }
            }
            actionDivider
            actionButton(icon: "speaker.wave.2", label: "Audio",
                         tint: Theme.silver) {
                Task {
                    await playback.refreshTracks()
                    showAudioPicker = true
                }
            }
            if playback.hasExternalSubtitle {
                actionDivider
                actionButton(icon: "timer", label: "Sincronizare",
                             tint: Theme.silver,
                             accessibilityLabel: "Sincronizare traducere") {
                    showSubtitleSync = true
                }
            }
        }
        .padding(.vertical, 6)
        .background(
            RoundedRectangle(cornerRadius: 18, style: .continuous)
                .fill(Theme.pill))
        .overlay(
            RoundedRectangle(cornerRadius: 18, style: .continuous)
                .stroke(Theme.silverBorder, lineWidth: 1))
    }

    private var actionDivider: some View {
        Rectangle()
            .fill(Theme.hairline)
            .frame(width: 0.5, height: 30)
    }

    private func actionButton(icon: String, label: String, tint: Color,
                              accessibilityLabel: String? = nil,
                              action: @escaping () -> Void) -> some View {
        Button(action: action) {
            VStack(spacing: 4) {
                Image(systemName: icon)
                    .font(.title3)
                    .foregroundStyle(tint)
                Text(label)
                    .font(.caption)
                    .foregroundStyle(Theme.silver)
            }
            .frame(maxWidth: .infinity)
            .padding(.vertical, 6)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(accessibilityLabel ?? label)
    }

    // MARK: - Video + controale suprapuse

    @ViewBuilder
    private var videoArea: some View {
        ZStack {
            Rectangle().fill(Color.black)
            if let player = playback.player, isCurrentPlayback {
                PlayerLayerView(player: player, playback: playback)
            } else if playback.channel == nil {
                // Redare oprită (sau URL invalid): buton de repornire,
                // nu spinner infinit.
                VStack(spacing: 14) {
                    Button {
                        app.play(channel)
                        showOverlayTemporarily()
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
        .overlay(alignment: .bottom) {
            if let subtitleText = playback.currentSubtitleText,
               isCurrentPlayback {
                ExternalSubtitleOverlay(text: subtitleText)
                    .padding(.bottom, showOverlay ? 84 : 14)
            }
        }
        .overlay {
            // Strat de atingere DOAR în fundal: gestul de pe tot
            // containerul concura cu butoanele și le făcea greu de
            // apăsat. Butoanele din overlay sunt deasupra lui.
            Color.clear
                .contentShape(Rectangle())
                .gesture(
                    TapGesture(count: 2).onEnded { enterFullscreen() }
                        .exclusively(before: TapGesture(count: 1)
                            .onEnded { showOverlayTemporarily() }))
        }
        .overlay {
            if isCurrentPlayback, playback.isLoadingStream,
               playback.playbackErrorMessage == nil {
                VStack(spacing: 10) {
                    ProgressView()
                        .controlSize(.large)
                        .tint(Theme.accent)
                    Text("Se încarcă…")
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(Theme.textPrimary)
                }
                .padding(16)
                .background(RoundedRectangle(cornerRadius: 16)
                    .fill(Color.black.opacity(0.55)))
                .allowsHitTesting(false)
            }
        }
        .overlay {
            if isCurrentPlayback,
               let message = playback.playbackErrorMessage {
                VStack(spacing: 12) {
                    Image(systemName: "exclamationmark.triangle.fill")
                        .font(.title)
                        .foregroundStyle(Theme.accent)
                    Text(message)
                        .font(.subheadline)
                        .foregroundStyle(Theme.textPrimary)
                        .multilineTextAlignment(.center)
                    HStack(spacing: 12) {
                        Button {
                            playback.retryCurrent()
                            showOverlayTemporarily()
                        } label: {
                            Text("Reîncearcă")
                                .font(.headline)
                                .foregroundStyle(Theme.onAccent)
                                .padding(.horizontal, 28)
                                .frame(height: 52)
                                .background(Capsule()
                                    .fill(Theme.accentGradient))
                        }
                        .buttonStyle(.plain)
                        Button {
                            dismiss()
                        } label: {
                            Text("Înapoi")
                                .font(.headline)
                                .foregroundStyle(Theme.textPrimary)
                                .padding(.horizontal, 20)
                                .frame(height: 52)
                                .background(Capsule()
                                    .fill(Color.white.opacity(0.16)))
                        }
                        .buttonStyle(.plain)
                    }
                }
                .padding(18)
                .background(RoundedRectangle(cornerRadius: 18)
                    .fill(Color.black.opacity(0.72)))
                .padding(.horizontal, 24)
            }
        }
        .overlay {
            if showOverlay && isCurrentPlayback,
               playback.playbackErrorMessage == nil {
                controlsOverlay
                    .transition(.opacity)
            }
        }
    }

    /// Controalele suprapuse peste video, toate legate la acțiuni reale.
    private var controlsOverlay: some View {
        ZStack {
            LinearGradient(
                colors: [Color.black.opacity(0.55), Color.clear,
                         Color.black.opacity(0.55)],
                startPoint: .top, endPoint: .bottom)
                .allowsHitTesting(false)

            VStack(spacing: 0) {
                HStack(alignment: .top, spacing: 12) {
                    // Minimizare: înapoi la listă, mini-playerul continuă.
                    overlayCircleButton(
                        "chevron.down",
                        label: "Minimizează, înapoi la listă") {
                        dismiss()
                    }
                    Spacer(minLength: 0)
                    if isLive {
                        liveChip
                    }
                }

                Spacer(minLength: 0)

                HStack(spacing: 34) {
                    if isLive {
                        overlayCircleButton(
                            "backward.end.fill", size: 64,
                            label: "Canalul anterior",
                            enabled: siblingChannels.count > 1) {
                            switchChannel(offset: -1)
                        }
                    } else {
                        overlayCircleButton(
                            "gobackward.10", size: 64,
                            label: "Înapoi 10 secunde") {
                            playback.seek(by: -10)
                            showOverlayTemporarily()
                        }
                    }

                    Button {
                        playback.togglePlayPause()
                        showOverlayTemporarily()
                    } label: {
                        Image(systemName: playback.isPlaying
                              ? "pause.fill" : "play.fill")
                            .font(.system(size: 30, weight: .bold))
                            .foregroundStyle(Theme.onAccent)
                            .offset(x: playback.isPlaying ? 0 : 3)
                            .frame(width: 92, height: 92)
                            .background(Circle().fill(Theme.accentGradient))
                            .overlay(Circle().stroke(Theme.silver, lineWidth: 1.5))
                            .shadow(color: Theme.accent.opacity(0.65),
                                    radius: 18, y: 4)
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel(playback.isPlaying ? "Pauză" : "Redă")

                    if isLive {
                        overlayCircleButton(
                            "forward.end.fill", size: 64,
                            label: "Canalul următor",
                            enabled: siblingChannels.count > 1) {
                            switchChannel(offset: 1)
                        }
                    } else {
                        overlayCircleButton(
                            "goforward.10", size: 64,
                            label: "Înainte 10 secunde") {
                            playback.seek(by: 10)
                            showOverlayTemporarily()
                        }
                    }
                }

                Spacer(minLength: 0)

                HStack(alignment: .center, spacing: 12) {
                    progressArea
                        .frame(maxWidth: .infinity)
                    if playback.isPictureInPicturePossible {
                        overlayCircleButton(
                            "pip.enter", size: 52,
                            label: "Fereastră mică (Picture in Picture)") {
                            playback.startPictureInPicture()
                        }
                    }
                    overlayCircleButton(
                        "arrow.up.left.and.arrow.down.right", size: 52,
                        label: "Ecran complet") {
                        enterFullscreen()
                    }
                }
            }
            .padding(12)
        }
    }

    private var liveChip: some View {
        HStack(spacing: 6) {
            Circle()
                .fill(Theme.accent)
                .frame(width: 8, height: 8)
            Text("ACUM SE REDĂ")
                .font(.caption.weight(.bold))
                .foregroundStyle(Theme.textPrimary)
        }
        .padding(.horizontal, 10)
        .padding(.vertical, 6)
        .background(Capsule().fill(Color.black.opacity(0.55)))
        .overlay(Capsule().stroke(Theme.accent.opacity(0.7), lineWidth: 1))
        .accessibilityLabel("În direct")
    }

    /// Bară de progres cu ore: la live programul curent EPG
    /// (început–sfârșit), la filme timpul scurs / durata totală.
    @ViewBuilder
    private var progressArea: some View {
        if isLive, let programme = currentProgramme {
            HStack(spacing: 8) {
                Text(EpgTime.format(programme.start))
                    .font(.caption2.monospacedDigit())
                    .foregroundStyle(Theme.silver)
                ThinProgressBar(value: programme.progress(Date()), height: 4)
                Text(EpgTime.format(programme.stop))
                    .font(.caption2.monospacedDigit())
                    .foregroundStyle(Theme.silver)
            }
        } else if !isLive, let duration = playback.durationSeconds,
                  duration > 0 {
            HStack(spacing: 8) {
                Text(Self.formatDuration(playback.currentTimeSeconds))
                    .font(.caption2.monospacedDigit())
                    .foregroundStyle(Theme.silver)
                ThinProgressBar(
                    value: playback.currentTimeSeconds / duration, height: 4)
                Text(Self.formatDuration(duration))
                    .font(.caption2.monospacedDigit())
                    .foregroundStyle(Theme.silver)
            }
        } else {
            // Fără date oneste de progres (live fără EPG / film care
            // încă se încarcă): spațiu gol, nu bară decorativă.
            Color.clear.frame(height: 4)
        }
    }

    private func overlayCircleButton(
        _ systemImage: String, size: CGFloat = 44, label: String,
        enabled: Bool = true, action: @escaping () -> Void
    ) -> some View {
        Button(action: action) {
            Image(systemName: systemImage)
                .font(.system(size: size * 0.42, weight: .semibold))
                .foregroundStyle(Theme.textPrimary)
                .frame(width: size, height: size)
                .background(Circle().fill(Color.black.opacity(0.55)))
                .overlay(Circle().stroke(Theme.silverBorder, lineWidth: 1))
                .contentShape(Circle())
                .padding(6)
        }
        .buttonStyle(.plain)
        .disabled(!enabled)
        .opacity(enabled ? 1 : 0.4)
        .accessibilityLabel(label)
    }

    /// Canalele din același grup și secțiune, în ordinea din listă,
    /// fără duplicate: lista pentru anterior/următor la live.
    private var siblingChannels: [Channel] {
        var seen = Set<String>()
        return app.channels.filter {
            $0.group == channel.group && $0.section == channel.section
                && seen.insert($0.favoriteKey).inserted
        }
    }

    /// Schimbă canalul în același ecran (cu revenire circulară la
    /// capete). app.play resetează subtitrarea externă a canalului nou
    /// și notează istoricul; PiP/mini-player rămân pe același AVPlayer.
    private func switchChannel(offset: Int) {
        let siblings = siblingChannels
        guard siblings.count > 1,
              let index = siblings.firstIndex(
                  where: { $0.favoriteKey == channel.favoriteKey })
        else { return }
        let target = siblings[(index + offset + siblings.count) % siblings.count]
        channel = target
        selectedDayOffset = 0
        app.play(target)
        playback.setNowPlayingProgramme(app.epg?.nowProgramme(for: target)?.title)
        showOverlayTemporarily()
    }

    /// Arată controalele și programează ascunderea lor după ~4 secunde.
    private func showOverlayTemporarily() {
        hideOverlayTask?.cancel()
        withAnimation(.easeInOut(duration: 0.25)) { showOverlay = true }
        hideOverlayTask = Task { @MainActor in
            try? await Task.sleep(nanoseconds: 4_000_000_000)
            guard !Task.isCancelled else { return }
            withAnimation(.easeInOut(duration: 0.3)) { showOverlay = false }
        }
    }

    /// Dublu-tap sau butonul de fullscreen: rotire în landscape și
    /// prezentarea playerului pe tot ecranul, cu același AVPlayer.
    private func enterFullscreen() {
        guard isCurrentPlayback, !isFullscreen else { return }
        // Întâi prezentăm cover-ul, rotația o cere ecranul fullscreen
        // în onAppear — invers, rotația în timpul prezentării făcea
        // controalele să apară lateral și să revină instabil.
        isFullscreen = true
    }

    /// Durată film ca m:ss sau h:mm:ss.
    private static func formatDuration(_ seconds: Double) -> String {
        let total = max(0, Int(seconds.rounded()))
        let hours = total / 3600
        let minutes = (total % 3600) / 60
        let secs = total % 60
        if hours > 0 {
            return String(format: "%d:%02d:%02d", hours, minutes, secs)
        }
        return String(format: "%d:%02d", minutes, secs)
    }

    // MARK: - Program EPG pe zile

    private var programSection: some View {
        VStack(alignment: .leading, spacing: 14) {
            Text("Program")
                .font(.title2.bold())
                .foregroundStyle(Theme.textPrimary)

            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 10) {
                    ForEach([-1, 0, 1, 2], id: \.self) { offset in
                        dayPill(offset: offset)
                    }
                }
                .padding(.vertical, 2)
            }

            let programmes = programmesForSelectedDay()
            if programmes.isEmpty {
                HStack(spacing: 12) {
                    Image(systemName: "calendar.badge.clock")
                        .font(.title2)
                        .foregroundStyle(Theme.accentGradient)
                    VStack(alignment: .leading, spacing: 3) {
                        Text("Program indisponibil")
                            .font(.body.weight(.semibold))
                            .foregroundStyle(Theme.textPrimary)
                        Text(selectedDayOffset == 0
                             ? "Ghidul TV nu are date pentru acest canal. \(app.epgStatus)"
                             : "Ghidul TV nu are date pentru ziua aleasă.")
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
                        .stroke(Theme.silverBorder, lineWidth: 1))
            } else {
                LazyVStack(spacing: 10) {
                    ForEach(programmes) { programme in
                        programmeCard(programme)
                    }
                }
            }
        }
    }

    /// Pastilă pătrată rotunjită pentru o zi; azi e evidențiat, ziua
    /// aleasă are gradient albastru-argintiu cu text închis.
    private func dayPill(offset: Int) -> some View {
        let date = Calendar.current.date(
            byAdding: .day, value: offset, to: Date()) ?? Date()
        let selected = selectedDayOffset == offset
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "ro")
        formatter.dateFormat = "EEE"
        let weekday = formatter.string(from: date).capitalized
        let dayNumber = Calendar.current.component(.day, from: date)
        return Button {
            selectedDayOffset = offset
        } label: {
            VStack(spacing: 2) {
                Text(offset == 0 ? "Azi" : weekday)
                    .font(.caption.weight(.semibold))
                Text("\(dayNumber)")
                    .font(.title3.bold())
            }
            .foregroundStyle(selected
                             ? Theme.onAccent
                             : (offset == 0 ? Theme.accent : Theme.silver))
            .frame(width: 58, height: 66)
            .background(
                RoundedRectangle(cornerRadius: 16, style: .continuous)
                    .fill(selected
                          ? AnyShapeStyle(Theme.accentGradient)
                          : AnyShapeStyle(Theme.surfaceMuted)))
            .overlay(
                RoundedRectangle(cornerRadius: 16, style: .continuous)
                    .stroke(selected || offset == 0
                            ? Theme.accent.opacity(0.7) : Theme.silverBorder,
                            lineWidth: 1))
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(offset == 0 ? "Astăzi" : "\(weekday) \(dayNumber)")
        .accessibilityAddTraits(selected ? [.isSelected] : [])
    }

    private func programmesForSelectedDay() -> [EpgProgramme] {
        let calendar = Calendar.current
        let day = calendar.date(byAdding: .day, value: selectedDayOffset,
                                to: Date()) ?? Date()
        let dayStart = calendar.startOfDay(for: day)
        return app.epg?.programmes(
            for: channel, between: dayStart,
            and: dayStart.addingTimeInterval(24 * 3600)) ?? []
    }

    /// Card EPG închis pe ore: oră început–sfârșit + titlu (+ descriere).
    private func programmeCard(_ programme: EpgProgramme) -> some View {
        let now = Date()
        let isNow = programme.isNow(now)
        return HStack(alignment: .top, spacing: 14) {
            VStack(alignment: .leading, spacing: 2) {
                Text(EpgTime.format(programme.start))
                    .font(.subheadline.weight(.semibold).monospacedDigit())
                    .foregroundStyle(isNow ? Theme.accent : Theme.textPrimary)
                Text(EpgTime.format(programme.stop))
                    .font(.caption.monospacedDigit())
                    .foregroundStyle(Theme.silverDim)
            }
            .frame(width: 58, alignment: .leading)

            VStack(alignment: .leading, spacing: 4) {
                HStack(spacing: 8) {
                    Text(programme.title)
                        .font(.body.weight(.semibold))
                        .foregroundStyle(Theme.textPrimary)
                        .lineLimit(2)
                    if isNow {
                        Text("ACUM")
                            .font(.caption2.weight(.bold))
                            .foregroundStyle(Theme.onAccent)
                            .padding(.horizontal, 7)
                            .padding(.vertical, 3)
                            .background(Capsule().fill(Theme.accentGradient))
                    }
                }
                if isNow {
                    ThinProgressBar(value: programme.progress(now), height: 3)
                }
                if let description = programme.description, !description.isEmpty {
                    Text(description)
                        .font(.caption)
                        .foregroundStyle(Theme.silver)
                        .lineLimit(3)
                }
            }
            Spacer(minLength: 0)
        }
        .padding(14)
        .background(
            RoundedRectangle(cornerRadius: 16, style: .continuous)
                .fill(Theme.surfaceMuted))
        .overlay(
            RoundedRectangle(cornerRadius: 16, style: .continuous)
                .stroke(isNow ? Theme.accent.opacity(0.7) : Theme.silverBorder,
                        lineWidth: 1))
    }
}

/// Reglaj de sincronizare a traducerii: pași de 0,5s, etichete clare
/// „mai devreme / mai târziu”, memorat per titlu. Foaia rămâne deschisă
/// la fiecare apăsare, ca reglajul să ajungă ușor la +2,5s.
struct SubtitleSyncSheet: View {
    @ObservedObject var playback: PlaybackController
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        ScrollView {
        VStack(spacing: 16) {
            Text("Sincronizare traducere")
                .font(.title3.bold())
                .foregroundStyle(Theme.textPrimary)
            Text("Dacă traducerea vine după dialog, apasă „mai devreme” "
                 + "până se potrivește. Reglajul se memorează pentru "
                 + "filmul acesta.")
                .font(.subheadline)
                .foregroundStyle(Theme.silver)
                .multilineTextAlignment(.center)
            Text("Traducerea acum: \(playback.subtitleOffsetLabel)")
                .font(.headline)
                .foregroundStyle(Theme.textPrimary)
            // Replica de acum, ca reglajul să se vadă și când foaia
            // acoperă subtitrarea de pe video (mai ales în fullscreen).
            VStack(spacing: 4) {
                Text("Replica de acum")
                    .font(.caption)
                    .foregroundStyle(Theme.silver)
                Text(playback.currentSubtitleText ?? "—")
                    .font(.body.weight(.semibold))
                    .foregroundStyle(Theme.textPrimary)
                    .multilineTextAlignment(.center)
                    .lineLimit(2)
            }
            .frame(maxWidth: .infinity)
            .padding(.vertical, 10)
            .padding(.horizontal, 12)
            .background(
                RoundedRectangle(cornerRadius: 12, style: .continuous)
                    .fill(Theme.surfaceMuted))
            .overlay(
                RoundedRectangle(cornerRadius: 12, style: .continuous)
                    .stroke(Theme.silverBorder, lineWidth: 1))
            Button {
                playback.adjustSubtitleEarlier()
            } label: {
                Text("◀ Traducere mai devreme (+0,5s)")
                    .font(.body.weight(.semibold))
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 14)
            }
            .buttonStyle(.borderedProminent)
            .disabled(playback.subtitleOffsetSeconds
                      >= SubtitleSync.maximumSeconds)
            Button {
                playback.adjustSubtitleLater()
            } label: {
                Text("Traducere mai târziu (−0,5s) ▶")
                    .font(.body.weight(.semibold))
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 14)
            }
            .buttonStyle(.bordered)
            .disabled(playback.subtitleOffsetSeconds
                      <= SubtitleSync.minimumSeconds)
            Button("Resetare la 0") {
                playback.resetSubtitleOffset()
            }
            .buttonStyle(.bordered)
            .disabled(playback.subtitleOffsetSeconds == 0)
            Button("Închide") { dismiss() }
                .buttonStyle(.borderless)
        }
        .padding(24)
        }
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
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
    @State private var showSubtitleSync = false

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            if let player = playback.player {
                PlayerLayerView(player: player, playback: playback)
                    .ignoresSafeArea()
            }
            if let subtitleText = playback.currentSubtitleText {
                VStack {
                    Spacer(minLength: 0)
                    ExternalSubtitleOverlay(text: subtitleText, fontSize: 22)
                        .padding(.bottom, showControls ? 120 : 36)
                }
                .allowsHitTesting(false)
            }
            Color.clear
                .contentShape(Rectangle())
                .gesture(
                    TapGesture(count: 2).onEnded { onExit() }
                        .exclusively(before: TapGesture(count: 1)
                            .onEnded { showControlsTemporarily() }))
            if playback.isLoadingStream,
               playback.playbackErrorMessage == nil {
                ProgressView()
                    .controlSize(.large)
                    .tint(Theme.accent)
                    .allowsHitTesting(false)
            }
            if let message = playback.playbackErrorMessage {
                VStack(spacing: 12) {
                    Text(message)
                        .font(.headline)
                        .foregroundStyle(Theme.textPrimary)
                        .multilineTextAlignment(.center)
                    Button {
                        playback.retryCurrent()
                        showControlsTemporarily()
                    } label: {
                        Text("Reîncearcă")
                            .font(.headline)
                            .foregroundStyle(Theme.onAccent)
                            .padding(.horizontal, 28)
                            .frame(height: 52)
                            .background(Capsule()
                                .fill(Theme.accentGradient))
                    }
                    .buttonStyle(.plain)
                }
                .padding(18)
                .background(RoundedRectangle(cornerRadius: 18)
                    .fill(Color.black.opacity(0.72)))
            }
            if showControls, playback.playbackErrorMessage == nil {
                controls
                    .transition(.opacity)
                    .zIndex(10)
            }
        }
        .statusBarHidden(true)
        .persistentSystemOverlays(.hidden)
        .onAppear {
            OrientationController.request(.landscape)
            showControlsTemporarily()
        }
        .onDisappear {
            hideTask?.cancel()
            hideTask = nil
            OrientationController.request(.portrait)
        }
        .confirmationDialog("Subtitrări", isPresented: $showSubtitlePicker,
                            titleVisibility: .visible) {
            Button("Fără subtitrare") { playback.selectSubtitle(nil) }
            if playback.hasExternalSubtitle {
                Button(playback.externalSubtitleEnabled
                       ? "✓ Română" : "Română") {
                    playback.selectExternalSubtitle()
                }
            }
            ForEach(playback.subtitleTracks) { track in
                Button(playback.selectedSubtitleIndex == track.id
                       ? "✓ \(track.label)" : track.label) {
                    playback.selectSubtitle(track.id)
                }
            }
            Button("Anulează", role: .cancel) {}
        } message: {
            Text(playback.hasSubtitleOptions
                 ? "Alege pista de subtitrare."
                 : "Fără subtitrări disponibile pentru acest canal.")
        }
        .sheet(isPresented: $showSubtitleSync) {
            SubtitleSyncSheet(playback: playback)
        }
    }

    private var controls: some View {
        ZStack {
            LinearGradient(
                colors: [Color.black.opacity(0.5), Color.clear,
                         Color.black.opacity(0.5)],
                startPoint: .top, endPoint: .bottom)
                .ignoresSafeArea()
                .allowsHitTesting(false)
            VStack(spacing: 0) {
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
                    .allowsHitTesting(false)
                    Spacer(minLength: 0)
                    controlButton("arrow.down.right.and.arrow.up.left",
                                  label: "Ieși din ecran complet") { onExit() }
                }
                Spacer(minLength: 0)
                // Aceleași controale mari, centrate, ca pe ecranul mic:
                // −10s, pauză/redare, +10s la filme.
                HStack(spacing: 36) {
                    if channel.section != .live {
                        controlButton("gobackward.10",
                                      label: "Înapoi 10 secunde") {
                            playback.seek(by: -10)
                            showControlsTemporarily()
                        }
                    }
                    Button {
                        playback.togglePlayPause()
                        showControlsTemporarily()
                    } label: {
                        Image(systemName: playback.isPlaying
                              ? "pause.fill" : "play.fill")
                            .font(.system(size: 34, weight: .bold))
                            .foregroundStyle(Theme.onAccent)
                            .offset(x: playback.isPlaying ? 0 : 3)
                            .frame(width: 84, height: 84)
                            .background(Circle().fill(Theme.accentGradient))
                            .overlay(Circle().stroke(Theme.silver, lineWidth: 1.5))
                            .contentShape(Circle())
                            .padding(6)
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel(playback.isPlaying ? "Pauză" : "Redă")
                    if channel.section != .live {
                        controlButton("goforward.10",
                                      label: "Înainte 10 secunde") {
                            playback.seek(by: 10)
                            showControlsTemporarily()
                        }
                    }
                }
                Spacer(minLength: 0)
                VolumeControlView(playback: playback, onVideo: true)
                    .frame(maxWidth: 420)
                    .padding(.bottom, 10)
                HStack(spacing: 18) {
                    if !playback.isLoadingStream,
                       let duration = playback.durationSeconds, duration > 0,
                       channel.section != .live {
                        Text("\(Int(playback.currentTimeSeconds / 60)):"
                             + String(format: "%02d",
                                      Int(playback.currentTimeSeconds) % 60))
                            .font(.caption.monospacedDigit())
                            .foregroundStyle(Theme.silver)
                            .allowsHitTesting(false)
                        ThinProgressBar(
                            value: playback.currentTimeSeconds / duration,
                            height: 5)
                            .allowsHitTesting(false)
                    }
                    Spacer(minLength: 0)
                    controlButton("captions.bubble", label: "Subtitrări") {
                        Task {
                            await playback.refreshTracks()
                            showSubtitlePicker = true
                        }
                    }
                    if playback.hasExternalSubtitle {
                        controlButton("timer",
                                      label: "Sincronizare traducere") {
                            showSubtitleSync = true
                        }
                    }
                    if playback.isPictureInPicturePossible {
                        controlButton("pip.enter",
                                      label: "Fereastră mică (Picture in Picture)") {
                            playback.startPictureInPicture()
                        }
                    }
                }
            }
            .padding(.horizontal, 24)
            .padding(.vertical, 18)
        }
    }

    private func controlButton(_ systemImage: String, label: String,
                               action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: systemImage)
                .font(.title2)
                .foregroundStyle(Theme.textPrimary)
                .frame(width: 64, height: 64)
                .background(Circle().fill(Theme.background.opacity(0.72)))
                .overlay(Circle().stroke(Theme.silverBorder, lineWidth: 1))
                .contentShape(Circle())
                .padding(6)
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
                    .fill(Theme.pill))
            .overlay(
                RoundedRectangle(cornerRadius: 18, style: .continuous)
                    .stroke(Theme.silverBorder, lineWidth: 1))
            .shadow(color: Color.black.opacity(0.35), radius: 12, y: 4)
        }
    }
}
