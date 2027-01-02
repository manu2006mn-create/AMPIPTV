import AVFoundation
import AVKit
import MediaPlayer
import SwiftUI
import UIKit

/// Decizia de redare în fundal se ia după intenția utilizatorului
/// (`wantsPlay`), nu după `isPlaying`: la blocarea ecranului iOS pune
/// AVPlayer pe pauză înaintea fallback-ului vechi, `isPlaying` devenea
/// false și muzica nu mai repornea niciodată.
enum BackgroundPlaybackPolicy {
    static func shouldKeepAudio(wantsPlay: Bool, hasChannel: Bool,
                                isPictureInPictureActive: Bool) -> Bool {
        wantsPlay && hasChannel && !isPictureInPictureActive
    }
}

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
    /// Intenția utilizatorului: true cât timp nu a apăsat pauză/stop,
    /// chiar dacă iOS a pus temporar playerul pe pauză la blocare.
    @Published private(set) var wantsPlay = false
    @Published private(set) var isBackgroundAudioActive = false
    /// Timer de somn: momentul opririi și secundele rămase (afișate
    /// în player/mini-player). Funcționează și cu ecranul stins,
    /// pentru că redarea audio ține aplicația activă în fundal.
    @Published private(set) var sleepTimerEndDate: Date?
    @Published private(set) var sleepTimerRemainingSeconds: Int?
    @Published private(set) var sleepTimerMinutes: Int?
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
    /// Subtitrarea externă a fost pusă ca pistă nativă legible într-o
    /// compoziție AVFoundation: aceea se randează și în PiP. Dacă
    /// compoziția eșuează, rămâne overlay-ul din aplicație.
    @Published private(set) var nativeExternalSubtitleActive = false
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
    private var sleepTimerTask: Task<Void, Never>?
    /// În fundal fără PiP, straturile video se detașează de player ca
    /// iOS să nu pună pauză: sunetul continuă, imaginea revine în față.
    private var detachedForBackground = false
    private var wasPlayingBeforeInterruption = false
    private var nowPlayingProgramme: String?
    private var artworkImage: UIImage?
    private var artworkChannelKey: String?
    private var lastResumeSaveAt: Date?
    private var nativeSubtitleTask: Task<Void, Never>?
    private var nativeExternalOptionIndex: Int?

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
        item.canUseNetworkResourcesForLiveStreamingWhilePaused = true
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
        // Continuă vizionarea: filmele VOD reiau de unde a rămas.
        if newChannel.section == .movies, !newChannel.isVirtualChannel,
           let record = Store.shared.resumeRecord(forKey: newChannel.favoriteKey),
           let target = ResumePolicy.resumeTarget(
               position: record.positionSeconds,
               duration: record.durationSeconds) {
            pendingSeekTarget = target
            currentTimeSeconds = target
        }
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
        nativeExternalSubtitleActive = false
        nativeExternalOptionIndex = nil
        nativeSubtitleTask?.cancel()
        nativeSubtitleTask = nil
        resetExternalSubtitle(for: newChannel)
        if pendingSeekTarget == nil { currentTimeSeconds = 0 }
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
        if UIApplication.shared.applicationState != .active,
           !isPictureInPictureActive {
            isBackgroundAudioActive = true
        }
        player.playImmediately(atRate: 1)
        updateNowPlaying()
    }

    func pause() {
        saveResumePositionNow()
        wantsPlay = false
        isBackgroundAudioActive = false
        player?.pause()
        isPlaying = false
        updateNowPlaying()
    }

    /// Pornește/oprește timerul de somn (15/30/60 de minute sau nil
    /// pentru anulare). La expirare pune pauză completă, inclusiv cu
    /// ecranul stins.
    func setSleepTimer(minutes: Int?) {
        sleepTimerTask?.cancel()
        sleepTimerTask = nil
        guard let minutes, minutes > 0 else {
            sleepTimerEndDate = nil
            sleepTimerRemainingSeconds = nil
            sleepTimerMinutes = nil
            return
        }
        sleepTimerMinutes = minutes
        let end = Date().addingTimeInterval(Double(minutes) * 60)
        sleepTimerEndDate = end
        sleepTimerRemainingSeconds = minutes * 60
        sleepTimerTask = Task { @MainActor [weak self] in
            while !Task.isCancelled {
                guard let self, let end = self.sleepTimerEndDate else {
                    return
                }
                let remaining = Int(ceil(end.timeIntervalSinceNow))
                if remaining <= 0 {
                    self.sleepTimerEndDate = nil
                    self.sleepTimerRemainingSeconds = nil
                    self.sleepTimerMinutes = nil
                    self.sleepTimerTask = nil
                    self.pause()
                    return
                }
                self.sleepTimerRemainingSeconds = remaining
                try? await Task.sleep(nanoseconds: 1_000_000_000)
            }
        }
    }

    var sleepTimerLabel: String? {
        guard let seconds = sleepTimerRemainingSeconds else { return nil }
        return String(format: "%d:%02d", seconds / 60, seconds % 60)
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
        saveResumePositionNow()
        setSleepTimer(minutes: nil)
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
        nativeExternalSubtitleActive = false
        nativeExternalOptionIndex = nil
        nativeSubtitleTask?.cancel()
        nativeSubtitleTask = nil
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
        isBackgroundAudioActive = false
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
                let isNativeExternal = nativeExternalSubtitleActive
                    && index == group.options.count - 1
                return TrackInfo(
                    id: index,
                    label: isNativeExternal
                        ? "Română"
                        : Self.trackLabel(option,
                                          fallback: "Subtitrare \(index + 1)"))
            }
            if nativeExternalSubtitleActive, hasExternalSubtitle {
                // Ultima opțiune legible e pista externă nativă (PiP).
                nativeExternalOptionIndex = group.options.count - 1
                if externalSubtitleEnabled,
                   let index = nativeExternalOptionIndex,
                   group.options.indices.contains(index) {
                    item.select(group.options[index], in: group)
                } else {
                    item.select(nil, in: group)
                }
                selectedSubtitleIndex = nil
            } else if externalSubtitleEnabled, hasExternalSubtitle {
                // Traducerea externă e afișată de noi ca overlay; pista
                // din stream rămâne oprită, ca să nu apară două.
                item.select(nil, in: group)
                selectedSubtitleIndex = nil
            } else if let selected = item.currentMediaSelection
                .selectedMediaOption(in: group),
                      let index = group.options.firstIndex(of: selected) {
                selectedSubtitleIndex = index
            } else {
                selectedSubtitleIndex = nil
                // Pista încorporată română pornită automat: selectată
                // nativ, deci apare și în PiP.
                if !hasExternalSubtitle,
                   SettingsKeys.boolDefaultTrue(SettingsKeys.autoSubtitles),
                   let index = group.options.firstIndex(where: { option in
                       option.locale?.languageCode == "ro"
                           || option.displayName.localizedCaseInsensitiveContains("rom")
                   }) {
                    item.select(group.options[index], in: group)
                    selectedSubtitleIndex = index
                }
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
        if let index, nativeExternalSubtitleActive,
           index == nativeExternalOptionIndex {
            selectExternalSubtitle()
            return
        }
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
            if nativeExternalSubtitleActive,
               let index = nativeExternalOptionIndex,
               group.options.indices.contains(index) {
                item.select(group.options[index], in: group)
            } else {
                item.select(nil, in: group)
            }
        }
        selectedSubtitleIndex = nil
        updateCurrentSubtitleText()
    }

    /// Reafirmă selecția legible înainte de PiP, ca subtitrarea
    /// nativă (încorporată sau externă compusă) să fie randată acolo.
    func reassertSubtitleSelectionForPiP() {
        guard let item = player?.currentItem, let group = legibleGroup
        else { return }
        if externalSubtitleEnabled, nativeExternalSubtitleActive,
           let index = nativeExternalOptionIndex,
           group.options.indices.contains(index) {
            item.select(group.options[index], in: group)
        } else if let index = selectedSubtitleIndex,
                  group.options.indices.contains(index) {
            item.select(group.options[index], in: group)
        }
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
        if nativeExternalSubtitleActive {
            scheduleNativeSubtitleRebuild()
        }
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
                self.scheduleNativeSubtitleRebuild()
            }
        }
    }

    /// Construiește compoziția video+audio+text nativ pentru filmele
    /// MP4 cu subtitrare externă. Doar VOD MP4 (nu live/HLS/virtual).
    /// La eșec rămâne overlay-ul existent, fără să stricăm redarea.
    private func scheduleNativeSubtitleRebuild() {
        guard let channel, channel.section == .movies,
              !channel.isVirtualChannel, hasExternalSubtitle,
              !subtitleCues.isEmpty,
              URL(string: channel.url)?.path.lowercased()
                  .hasSuffix(".mp4") == true
        else { return }
        nativeSubtitleTask?.cancel()
        let generation = subtitleGeneration
        let cues = subtitleCues
        let offset = subtitleOffsetSeconds
        nativeSubtitleTask = Task { @MainActor [weak self] in
            // Mică așteptare: reglajele rapide de sincronizare se adună.
            try? await Task.sleep(nanoseconds: 400_000_000)
            guard let self, !Task.isCancelled,
                  self.subtitleGeneration == generation,
                  self.channel?.favoriteKey == channel.favoriteKey
            else { return }
            await self.installNativeSubtitleComposition(
                channel: channel, cues: cues, offset: offset,
                generation: generation)
        }
    }

    private func installNativeSubtitleComposition(
        channel: Channel, cues: [SubtitleCue], offset: Double,
        generation: Int) async {
        guard let url = URL(string: channel.url) else { return }
        var headers: [String: String] = [:]
        if let userAgent = channel.userAgent, !userAgent.isEmpty {
            headers["User-Agent"] = userAgent
        }
        if let referer = channel.referer, !referer.isEmpty {
            headers["Referer"] = referer
        }
        let source = AVURLAsset(
            url: url,
            options: headers.isEmpty
                ? nil : ["AVURLAssetHTTPHeaderFieldsKey": headers])
        let vtt = WebVttWriter.make(cues: cues, offsetSeconds: offset)
        let tempURL = FileManager.default.temporaryDirectory
            .appendingPathComponent("ampiptv-sub-\(channel.favoriteKey).vtt")
        do {
            try vtt.write(to: tempURL, atomically: true, encoding: .utf8)
            let duration = try await source.load(.duration)
            guard duration.isNumeric, duration.seconds > 0 else { return }
            let composition = AVMutableComposition()
            let range = CMTimeRange(start: .zero, duration: duration)
            for mediaType in [AVMediaType.video, .audio, .text] {
                let tracks = try await source.loadTracks(withMediaType: mediaType)
                for track in tracks {
                    guard let dst = composition.addMutableTrack(
                        withMediaType: mediaType,
                        preferredTrackID: kCMPersistentTrackID_Invalid)
                    else { continue }
                    try dst.insertTimeRange(range, of: track, at: .zero)
                    if mediaType == .video {
                        dst.preferredTransform = track.preferredTransform
                    }
                }
            }
            let subtitleAsset = AVURLAsset(url: tempURL)
            let subtitleTracks = try await subtitleAsset
                .loadTracks(withMediaType: .text)
            guard let subtitleTrack = subtitleTracks.first,
                  let dst = composition.addMutableTrack(
                      withMediaType: .text,
                      preferredTrackID: kCMPersistentTrackID_Invalid)
            else { return }
            let subtitleDuration = try await subtitleAsset.load(.duration)
            let subtitleRange = CMTimeRange(
                start: .zero,
                duration: subtitleDuration.isNumeric
                    ? min(subtitleDuration, duration) : duration)
            try dst.insertTimeRange(subtitleRange, of: subtitleTrack, at: .zero)
            guard subtitleGeneration == generation,
                  self.channel?.favoriteKey == channel.favoriteKey,
                  let player else { return }
            let resumeAt = player.currentTime().seconds
            let item = AVPlayerItem(asset: composition)
            item.canUseNetworkResourcesForLiveStreamingWhilePaused = true
            item.preferredForwardBufferDuration = 5
            item.textStyleRules = [AVTextStyleRule(textMarkupAttributes: [
                kCMTextMarkupAttribute_ForegroundColorARGB as String:
                    [1, 1, 1, 1],
                kCMTextMarkupAttribute_BackgroundColorARGB as String:
                    [0.65, 0, 0, 0],
            ])].compactMap { $0 }
            playGeneration += 1
            let itemGeneration = playGeneration
            itemStartedAt = Date()
            nativeExternalSubtitleActive = true
            currentSubtitleText = nil
            player.replaceCurrentItem(with: item)
            observeItem(item, generation: itemGeneration)
            if resumeAt.isFinite, resumeAt > 1 {
                pendingSeekTarget = resumeAt
            }
            if wantsPlay { resume() }
            scheduleLoadingTimeout(generation: itemGeneration)
            await refreshTracks()
            reassertSubtitleSelectionForPiP()
            refreshPictureInPicture()
        } catch {
            // Fallback onest: overlay-ul din aplicație rămâne activ.
            nativeExternalSubtitleActive = false
            nativeExternalOptionIndex = nil
            updateCurrentSubtitleText()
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
              !nativeExternalSubtitleActive,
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

    /// Salvează poziția filmului pentru Continuă vizionarea.
    func saveResumePositionNow() {
        guard let channel, channel.section == .movies,
              !channel.isVirtualChannel,
              let duration = durationSeconds, duration > 0 else { return }
        let position = player?.currentTime().seconds ?? currentTimeSeconds
        guard position.isFinite else { return }
        Store.shared.saveResumePosition(key: channel.favoriteKey,
                                        position: position,
                                        duration: duration)
        lastResumeSaveAt = Date()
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
        if time.isFinite, channel?.section == .movies,
           channel?.isVirtualChannel == false,
           lastResumeSaveAt.map({ Date().timeIntervalSince($0) >= 5 }) ?? true {
            saveResumePositionNow()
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
        reassertSubtitleSelectionForPiP()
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
        isBackgroundAudioActive = false
        for entry in layers { entry.layer?.player = player }
    }

    /// Fundal fără PiP (inclusiv ecran blocat): detașăm imaginea ca
    /// iOS să nu mai țină playerul pe pauză pentru stratul video,
    /// reactivăm sesiunea audio și reluăm după intenție (`wantsPlay`),
    /// nu după `isPlaying`, pe care sistemul îl poate fi stins deja.
    private func detachLayersForBackgroundAudio() {
        guard player != nil else { return }
        detachedForBackground = true
        for entry in layers { entry.layer?.player = nil }
        if BackgroundPlaybackPolicy.shouldKeepAudio(
            wantsPlay: wantsPlay, hasChannel: channel != nil,
            isPictureInPictureActive: isPictureInPictureActive) {
            configureAudioSession(activate: true)
            isBackgroundAudioActive = true
            isPlaying = true
            player?.playImmediately(atRate: 1)
            updateNowPlaying()
        }
    }

    /// Trecere spre fundal/blocare: păstrăm intenția și sesiunea audio
    /// pregătită. Nu detașăm încă la willResignActive, ca PiP-ul automat
    /// la ieșirea din aplicație (ecran deblocat) să poată porni.
    private func appWillResignActive() {
        guard wantsPlay, channel != nil else { return }
        configureAudioSession(activate: true)
        updateNowPlaying()
    }

    /// Blocarea ecranului: datele protejate devin indisponibile.
    /// Detașăm imediat imaginea și reluăm sunetul, inclusiv dacă PiP
    /// era deschis și sistemul urmează să-l oprească.
    private func protectedDataWillBecomeUnavailable() {
        guard wantsPlay, channel != nil else { return }
        backgroundFallbackTask?.cancel()
        backgroundFallbackTask = nil
        if isPictureInPictureActive {
            // PiP se va opri la blocare; didStop reia sunetul. Pregătim
            // sesiunea acum, ca tranziția să nu piardă redarea.
            configureAudioSession(activate: true)
            isBackgroundAudioActive = true
            updateNowPlaying()
        } else {
            detachLayersForBackgroundAudio()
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
            if channel.section == .movies {
                Store.shared.clearResumePosition(key: channel.favoriteKey)
            }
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
            wantsPlay = false
            isBackgroundAudioActive = false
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
                // iOS a pus pauză la blocare, dar utilizatorul nu a
                // cerut pauză: trecem pe sunet în fundal și reluăm.
                if !playing, self.wantsPlay,
                   UIApplication.shared.applicationState == .background,
                   !self.isPictureInPictureActive {
                    self.detachLayersForBackgroundAudio()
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
                self.configureAudioSession(activate: self.wantsPlay)
                if self.wantsPlay { self.player?.playImmediately(atRate: 1) }
                self.updateNowPlaying()
            }
        })
        notificationTokens.append(center.addObserver(
            forName: UIApplication.willResignActiveNotification,
            object: nil, queue: .main) { [weak self] _ in
            Task { @MainActor in self?.appWillResignActive() }
        })
        notificationTokens.append(center.addObserver(
            forName: UIApplication.protectedDataWillBecomeUnavailableNotification,
            object: nil, queue: .main) { [weak self] _ in
            Task { @MainActor in
                self?.protectedDataWillBecomeUnavailable()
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
            wasPlayingBeforeInterruption = wantsPlay || isPlaying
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
        guard wantsPlay, channel != nil else { return }
        configureAudioSession(activate: true)
        // Lăsăm o fereastră scurtă PiP-ului automat (ieșire din
        // aplicație cu ecranul deblocat). Dacă PiP nu rulează —
        // inclusiv blocare de ecran, unde sistemul a pus deja pauză
        // și isPlaying e false — detașăm imaginea și reluăm sunetul
        // după wantsPlay.
        backgroundFallbackTask?.cancel()
        backgroundFallbackTask = Task { @MainActor [weak self] in
            try? await Task.sleep(nanoseconds: 350_000_000)
            guard let self, !Task.isCancelled,
                  UIApplication.shared.applicationState == .background,
                  BackgroundPlaybackPolicy.shouldKeepAudio(
                    wantsPlay: self.wantsPlay,
                    hasChannel: self.channel != nil,
                    isPictureInPictureActive:
                        self.isPictureInPictureActive)
            else { return }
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
            MPNowPlayingInfoPropertyPlaybackRate: (isPlaying || (wantsPlay && isBackgroundAudioActive)) ? 1.0 : 0.0,
            MPNowPlayingInfoPropertyIsLiveStream: channel.section == .live,
        ]
        let image = artworkImage ?? Self.fallbackArtworkImage()
        if let image {
            info[MPMediaItemPropertyArtwork] = MPMediaItemArtwork(
                boundsSize: CGSize(width: 600, height: 600)) { _ in image }
        }
        if let duration = durationSeconds, duration > 0 {
            info[MPMediaItemPropertyPlaybackDuration] = duration
            info[MPNowPlayingInfoPropertyElapsedPlaybackTime] =
                currentTimeSeconds
        }
        MPNowPlayingInfoCenter.default().nowPlayingInfo = info
        MPNowPlayingInfoCenter.default().playbackState =
            (isPlaying || (wantsPlay && isBackgroundAudioActive))
                ? .playing : .paused
    }

    /// Artwork mare pătrat: logo-ul canalului centrat pe fundal
    /// albastru AMPIPTV, ca pe ecranul blocat să nu fie spațiu gol.
    static func composedArtwork(from logo: UIImage) -> UIImage {
        let size = CGSize(width: 600, height: 600)
        return UIGraphicsImageRenderer(size: size).image { context in
            let rect = CGRect(origin: .zero, size: size)
            let colors = [UIColor(red: 0.02, green: 0.10, blue: 0.28, alpha: 1),
                          UIColor(red: 0.01, green: 0.03, blue: 0.10, alpha: 1)]
            if let gradient = CGGradient(
                colorsSpace: CGColorSpaceCreateDeviceRGB(),
                colors: colors.map(\.cgColor) as CFArray,
                locations: [0, 1]) {
                context.cgContext.drawLinearGradient(
                    gradient, start: .zero,
                    end: CGPoint(x: size.width, y: size.height), options: [])
            }
            let maxSide: CGFloat = 460
            let scale = min(maxSide / max(logo.size.width, 1),
                            maxSide / max(logo.size.height, 1))
            let drawn = CGSize(width: logo.size.width * scale,
                               height: logo.size.height * scale)
            logo.draw(in: CGRect(
                x: (size.width - drawn.width) / 2,
                y: (size.height - drawn.height) / 2,
                width: drawn.width, height: drawn.height))
            _ = rect
        }
    }

    static func fallbackArtworkImage() -> UIImage? {
        if let logo = UIImage(named: "LogoFull") {
            return composedArtwork(from: logo)
        }
        // Fără asset (build local): triunghi de redare desenat.
        let size = CGSize(width: 600, height: 600)
        return UIGraphicsImageRenderer(size: size).image { context in
            UIColor(red: 0.01, green: 0.05, blue: 0.16, alpha: 1)
                .setFill()
            context.fill(CGRect(origin: .zero, size: size))
            let path = UIBezierPath()
            path.move(to: CGPoint(x: 230, y: 180))
            path.addLine(to: CGPoint(x: 230, y: 420))
            path.addLine(to: CGPoint(x: 420, y: 300))
            path.close()
            UIColor(red: 0.37, green: 0.69, blue: 1, alpha: 1).setFill()
            path.fill()
        }
    }

    private func loadArtwork(for channel: Channel) {
        guard let logo = channel.logo, let url = URL(string: logo) else {
            artworkImage = Self.fallbackArtworkImage()
            updateNowPlaying()
            return
        }
        let key = channel.favoriteKey
        Task { [weak self] in
            guard let (data, _) = try? await URLSession.shared.data(from: url),
                  let image = UIImage(data: data) else { return }
            await MainActor.run {
                guard let self, self.channel?.favoriteKey == key else { return }
                self.artworkImage = Self.composedArtwork(from: image)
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
               self.wantsPlay {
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
                // Ecran stins cu PiP deschis: rămâne sunetul, chiar
                // dacă sistemul a stins deja isPlaying.
                if self.wantsPlay { self.detachLayersForBackgroundAudio() }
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

/// Bare animate de egalizator pentru modul muzică.
struct EqualizerBarsView: View {
    let isPlaying: Bool
    var body: some View {
        TimelineView(.animation(minimumInterval: 0.12)) { context in
            let t = context.date.timeIntervalSinceReferenceDate
            HStack(alignment: .bottom, spacing: 5) {
                ForEach(0..<7, id: \.self) { index in
                    let phase = sin(t * 5 + Double(index) * 0.9)
                    let height = isPlaying
                        ? 14 + 22 * abs(phase) : 10.0
                    Capsule()
                        .fill(Theme.accentGradient)
                        .frame(width: 6, height: CGFloat(height))
                }
            }
            .frame(height: 40, alignment: .bottom)
        }
        .accessibilityHidden(true)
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
    @State private var showSleepPicker = false
    @State private var isFullscreen = false
    @State private var gestureLabel: String?
    @State private var gestureValue: Double = 0
    @State private var gestureIsBrightness = false
    @State private var gestureStartVolume: Float?
    @State private var gestureStartBrightness: CGFloat?
    @State private var gestureHideTask: Task<Void, Never>?
    /// Ziua aleasă în secțiunea Program (0 = azi).
    @State private var selectedDayOffset = 0

    init(playback: PlaybackController, channel: Channel) {
        self._playback = ObservedObject(wrappedValue: playback)
        self.initialChannel = channel
        self._channel = State(initialValue: channel)
    }

    private var isLive: Bool { channel.section == .live }

    /// Mod muzică: grup/nume de muzică sau radio.
    private var isMusicChannel: Bool {
        let text = (channel.group + " " + channel.name)
            .folding(options: .diacriticInsensitive, locale: .current)
            .lowercased()
        return text.contains("muzic") || text.contains("music")
            || text.contains("radio")
    }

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
                    playerTopBar
                    videoArea
                    channelHeader
                    bigPlayButton
                    progressBlock
                    mainControls
                    sleepTimerChips
                    screenOffIndicator
                    if playback.sleepTimerLabel != nil {
                        sleepTimerRow
                    }
                    VolumeControlView(playback: playback)
                    if isLive {
                        programSection
                    }
                }
                .padding(.horizontal, 16)
                .padding(.top, 10)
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
            if playback.hasExternalSubtitle,
               !playback.nativeExternalSubtitleActive {
                Button(playback.externalSubtitleEnabled
                       ? "✓ Română" : "Română") {
                    playback.selectExternalSubtitle()
                }
            }
            ForEach(playback.subtitleTracks) { track in
                Button((playback.selectedSubtitleIndex == track.id
                        || (playback.nativeExternalSubtitleActive
                            && playback.externalSubtitleEnabled
                            && track.label == "Română"))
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
        .confirmationDialog("Timer de somn", isPresented: $showSleepPicker,
                            titleVisibility: .visible) {
            Button("15 minute") { playback.setSleepTimer(minutes: 15) }
            Button("30 de minute") { playback.setSleepTimer(minutes: 30) }
            Button("60 de minute") { playback.setSleepTimer(minutes: 60) }
            if playback.sleepTimerLabel != nil {
                Button("Anulează timerul", role: .destructive) {
                    playback.setSleepTimer(minutes: nil)
                }
            }
            Button("Închide", role: .cancel) {}
        } message: {
            Text("Redarea se oprește singură, chiar și cu ecranul stins.")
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

    // MARK: - Player minimal din mockup

    private var playerTopBar: some View {
        HStack {
            Button { dismiss() } label: {
                Image(systemName: "chevron.down")
                    .font(.system(size: 16, weight: .bold))
                    .foregroundStyle(Theme.silver)
                    .frame(width: 42, height: 42)
                    .background(Circle().fill(Theme.pill))
                    .overlay(Circle().stroke(Theme.silverBorder, lineWidth: 1))
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Minimizează, înapoi la listă")
            Spacer()
            Menu {
                Button {
                    showSleepPicker = true
                } label: {
                    Label(playback.sleepTimerLabel.map {
                        "Timer de somn (\($0))"
                    } ?? "Timer de somn", systemImage: "moon.zzz.fill")
                }
                Button {
                    Task {
                        await playback.refreshTracks()
                        showAudioPicker = true
                    }
                } label: {
                    Label("Pistă audio", systemImage: "speaker.wave.2")
                }
                if playback.hasExternalSubtitle {
                    Button { showSubtitleSync = true } label: {
                        Label("Sincronizare traducere",
                              systemImage: "timer")
                    }
                }
                Button { enterFullscreen() } label: {
                    Label("Ecran complet",
                          systemImage: "arrow.up.left.and.arrow.down.right")
                }
                if isLive {
                    Button { switchChannel(offset: -1) } label: {
                        Label("Canalul anterior",
                              systemImage: "backward.end.fill")
                    }
                    Button { switchChannel(offset: 1) } label: {
                        Label("Canalul următor",
                              systemImage: "forward.end.fill")
                    }
                } else {
                    Button { playback.seek(by: -10) } label: {
                        Label("Înapoi 10 secunde",
                              systemImage: "gobackward.10")
                    }
                    Button { playback.seek(by: 10) } label: {
                        Label("Înainte 10 secunde",
                              systemImage: "goforward.10")
                    }
                }
            } label: {
                Image(systemName: "ellipsis")
                    .font(.system(size: 18, weight: .bold))
                    .foregroundStyle(Theme.silver)
                    .frame(width: 42, height: 42)
                    .background(Circle().fill(Theme.pill))
                    .overlay(Circle().stroke(Theme.silverBorder, lineWidth: 1))
            }
            .accessibilityLabel("Mai multe opțiuni")
        }
    }

    private var channelHeader: some View {
        HStack(spacing: 14) {
            ChannelLogo(channel: channel, size: 56, circular: true)
            VStack(alignment: .leading, spacing: 3) {
                Text(channel.name)
                    .font(.title2.bold())
                    .foregroundStyle(Theme.textPrimary)
                    .lineLimit(2)
                Text(headerSubtitle)
                    .font(.subheadline)
                    .foregroundStyle(Theme.silver)
                    .lineLimit(1)
            }
            Spacer(minLength: 0)
            if isMusicChannel {
                EqualizerBarsView(isPlaying: playback.isPlaying)
                    .frame(width: 72)
            }
        }
    }

    private var headerSubtitle: String {
        if isMusicChannel {
            return currentProgramme.map { "\($0.title) · Live" }
                ?? "Muzică · Live"
        }
        if let programme = currentProgramme {
            return programme.title
        }
        return isLive ? "\(channel.group) · Live" : channel.section.title
    }

    private var bigPlayButton: some View {
        HStack {
            Spacer()
            Button {
                if isCurrentPlayback {
                    playback.togglePlayPause()
                } else {
                    app.play(channel)
                }
                showOverlayTemporarily()
            } label: {
                Image(systemName: playback.isPlaying && isCurrentPlayback
                      ? "pause.fill" : "play.fill")
                    .font(.system(size: 34, weight: .bold))
                    .foregroundStyle(.white)
                    .offset(x: playback.isPlaying && isCurrentPlayback ? 0 : 3)
                    .frame(width: 88, height: 88)
                    .background(Circle().fill(LinearGradient(
                        colors: [Color(red: 0.25, green: 0.72, blue: 1.0),
                                 Color(red: 0.02, green: 0.30, blue: 0.95)],
                        startPoint: .topLeading,
                        endPoint: .bottomTrailing)))
                    .overlay(Circle().stroke(Theme.silver.opacity(0.75),
                                             lineWidth: 1.5))
                    .overlay(Circle().stroke(Theme.accent.opacity(0.35),
                                             lineWidth: 6)
                        .padding(-7))
                    .shadow(color: Theme.accent.opacity(0.65),
                            radius: 22, y: 5)
            }
            .buttonStyle(.plain)
            .accessibilityLabel(playback.isPlaying ? "Pauză" : "Redă")
            Spacer()
        }
    }

    private var progressBlock: some View {
        VStack(spacing: 6) {
            progressArea
            if let programme = currentProgramme {
                HStack {
                    Text(programme.title)
                        .font(.caption)
                        .foregroundStyle(Theme.silverDim)
                        .lineLimit(1)
                    Spacer()
                    Text(EpgRemaining.label(stop: programme.stop))
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(Theme.accent)
                }
            }
        }
    }

    /// Cele trei controale principale din mockup.
    private var mainControls: some View {
        HStack(alignment: .top, spacing: 0) {
            mainControl(
                icon: app.isFavorite(channel) ? "heart.fill" : "heart",
                label: "Favorite",
                tint: app.isFavorite(channel) ? Theme.accent : Theme.silver) {
                app.toggleFavorite(channel)
            }
            mainControl(icon: "captions.bubble", label: "Subtitrări",
                        tint: Theme.silver) {
                Task {
                    await playback.refreshTracks()
                    showSubtitlePicker = true
                }
            }
            mainControl(icon: "pip.enter", label: "Picture-in-Picture",
                        tint: playback.isPictureInPicturePossible
                            ? Theme.silver : Theme.silverDim) {
                playback.startPictureInPicture()
            }
        }
    }

    private func mainControl(icon: String, label: String, tint: Color,
                             action: @escaping () -> Void) -> some View {
        Button(action: action) {
            VStack(spacing: 7) {
                Image(systemName: icon)
                    .font(.title3)
                    .foregroundStyle(tint)
                    .frame(width: 58, height: 58)
                    .background(Circle().fill(LinearGradient(
                        colors: [Theme.surface, Theme.surfaceDeep],
                        startPoint: .topLeading,
                        endPoint: .bottomTrailing)))
                    .overlay(Circle().stroke(LinearGradient(
                        colors: [Theme.silver.opacity(0.5),
                                  Theme.accent.opacity(0.18)],
                        startPoint: .topLeading,
                        endPoint: .bottomTrailing), lineWidth: 1))
                    .shadow(color: Color.black.opacity(0.45),
                            radius: 10, y: 5)
                Text(label)
                    .font(.caption)
                    .foregroundStyle(Theme.silver)
                    .multilineTextAlignment(.center)
            }
            .frame(maxWidth: .infinity)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(label)
    }

    private var screenOffIndicator: some View {
        HStack {
            Spacer()
            Label("Ecran stins: muzica continuă",
                  systemImage: "moon.fill")
                .font(.caption.weight(.semibold))
                .foregroundStyle(Theme.silver)
                .padding(.horizontal, 14)
                .padding(.vertical, 9)
                .background(Capsule().fill(Theme.surfaceMuted))
                .overlay(Capsule().stroke(Theme.silverBorder, lineWidth: 1))
            Spacer()
        }
    }

    private var sleepTimerChips: some View {
        VStack(spacing: 10) {
            Text("Cronometru de somn")
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(Theme.silver)
            HStack(spacing: 10) {
                ForEach([15, 30, 60], id: \.self) { minutes in
                    let selected = playback.sleepTimerMinutes == minutes
                    Button {
                        playback.setSleepTimer(
                            minutes: selected ? nil : minutes)
                    } label: {
                        Text("\(minutes) min")
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(selected ? .white : Theme.silver)
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, 11)
                            .background(Capsule().fill(selected
                                ? LinearGradient(
                                    colors: [Color(red: 0.10, green: 0.62, blue: 1.0),
                                             Color(red: 0.03, green: 0.32, blue: 0.92)],
                                    startPoint: .topLeading,
                                    endPoint: .bottomTrailing)
                                : LinearGradient(
                                    colors: [Theme.surface, Theme.surfaceMuted],
                                    startPoint: .topLeading,
                                    endPoint: .bottomTrailing)))
                            .overlay(Capsule().stroke(
                                selected ? Theme.silver.opacity(0.55)
                                    : Theme.silverBorder, lineWidth: 1))
                            .shadow(color: selected
                                    ? Theme.accent.opacity(0.45) : .clear,
                                    radius: 10, y: 3)
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel(
                        "Timer de somn \(minutes) minute")
                    .accessibilityAddTraits(selected ? [.isSelected] : [])
                }
            }
        }
    }

    private var sleepTimerRow: some View {
        HStack(spacing: 10) {
            Image(systemName: "moon.zzz.fill")
                .foregroundStyle(Theme.accent)
            Text("Timer de somn: se oprește în \(playback.sleepTimerLabel ?? "")")
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(Theme.textPrimary)
            Spacer()
            Button("Anulează") { playback.setSleepTimer(minutes: nil) }
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(Theme.accent)
        }
        .padding(14)
        .background(RoundedRectangle(cornerRadius: 16, style: .continuous)
            .fill(Theme.surfaceMuted))
        .overlay(RoundedRectangle(cornerRadius: 16, style: .continuous)
            .stroke(Theme.silverBorder, lineWidth: 1))
    }

    // MARK: - Video + controale suprapuse

    @ViewBuilder
    private var videoArea: some View {
        ZStack {
            Rectangle().fill(Color.black)
            if let player = playback.player, isCurrentPlayback {
                PlayerLayerView(player: player, playback: playback)
                    .opacity(isMusicChannel ? 0.03 : 1)
            }
            if isMusicChannel, isCurrentPlayback {
                musicArtwork
            } else if playback.channel == nil && !isCurrentPlayback {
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
            } else if !isCurrentPlayback {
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
        .clipShape(RoundedRectangle(cornerRadius: 20, style: .continuous))
        .overlay(RoundedRectangle(cornerRadius: 20, style: .continuous)
            .stroke(Theme.silverBorder, lineWidth: 1))
        .overlay(alignment: .topLeading) {
            if isLive {
                Text("● LIVE")
                    .font(.caption2.weight(.bold))
                    .foregroundStyle(.white)
                    .padding(.horizontal, 8)
                    .padding(.vertical, 4)
                    .background(Capsule().fill(Color.red.opacity(0.8)))
                    .padding(12)
                    .allowsHitTesting(false)
            }
        }
        .overlay(alignment: gestureIsBrightness ? .leading : .trailing) {
            if let gestureLabel {
                VStack(spacing: 8) {
                    Image(systemName: gestureIsBrightness
                          ? "sun.max.fill" : "speaker.wave.2.fill")
                        .font(.caption.weight(.bold))
                        .foregroundStyle(.white)
                    ZStack(alignment: .bottom) {
                        Capsule().fill(Color.white.opacity(0.25))
                            .frame(width: 7, height: 110)
                        Capsule().fill(Theme.accentGradient)
                            .frame(width: 7,
                                   height: 110 * CGFloat(gestureValue))
                    }
                    Text(gestureLabel)
                        .font(.caption2.weight(.bold))
                        .foregroundStyle(.white)
                }
                .padding(.horizontal, 10)
                .padding(.vertical, 12)
                .background(Capsule().fill(Color.black.opacity(0.55)))
                .overlay(Capsule().stroke(Theme.silverBorder, lineWidth: 1))
                .padding(.horizontal, 10)
                .allowsHitTesting(false)
                .transition(.opacity)
            }
        }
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
            GeometryReader { geometry in
                Color.clear
                    .contentShape(Rectangle())
                    .gesture(
                        TapGesture(count: 2).onEnded { enterFullscreen() }
                            .exclusively(before: TapGesture(count: 1)
                                .onEnded { showOverlayTemporarily() }))
                    .simultaneousGesture(
                        DragGesture(minimumDistance: 24)
                            .onChanged { value in
                                handleVerticalSwipe(
                                    value, width: geometry.size.width,
                                    height: geometry.size.height)
                            }
                            .onEnded { _ in endVerticalSwipe() })
            }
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

    /// Mod muzică: logo/artwork mare + bare animate, peste stratul
    /// video păstrat pentru PiP/fundal.
    private var musicArtwork: some View {
        ZStack {
            LinearGradient(colors: [Theme.surface, Theme.background],
                           startPoint: .topLeading,
                           endPoint: .bottomTrailing)
            VStack(spacing: 14) {
                ChannelLogo(channel: channel, size: 118, circular: true)
                    .overlay(Circle().stroke(LinearGradient(
                        colors: [Theme.silver, Theme.accent,
                                 Theme.silver.opacity(0.35)],
                        startPoint: .topLeading,
                        endPoint: .bottomTrailing), lineWidth: 3)
                        .padding(-6))
                    .shadow(color: Theme.accent.opacity(0.5),
                            radius: 24, y: 6)
                EqualizerBarsView(isPlaying: playback.isPlaying)
            }
        }
        .allowsHitTesting(false)
    }

    /// Gesturi simple: swipe vertical în stânga = luminozitate,
    /// în dreapta = volum. Nu atinge tap/dublu-tap/seek/PiP.
    private func handleVerticalSwipe(_ value: DragGesture.Value,
                                     width: CGFloat, height: CGFloat) {
        guard height > 0,
              abs(value.translation.height)
                > abs(value.translation.width) else { return }
        let delta = Double(-value.translation.height / height)
        if value.startLocation.x < width / 2 {
            if gestureStartBrightness == nil {
                gestureStartBrightness = UIScreen.main.brightness
            }
            let newValue = min(1, max(0.05,
                Double(gestureStartBrightness ?? 0.5) + delta))
            UIScreen.main.brightness = CGFloat(newValue)
            gestureLabel = "\(Int(newValue * 100))%"
            gestureIsBrightness = true
            gestureValue = newValue
        } else {
            if gestureStartVolume == nil {
                gestureStartVolume = playback.isMuted ? 0 : playback.volume
            }
            let newValue = min(1, max(0,
                Double(gestureStartVolume ?? 1) + delta))
            playback.setVolume(Float(newValue))
            gestureLabel = "\(Int(newValue * 100))%"
            gestureIsBrightness = false
            gestureValue = newValue
        }
        gestureHideTask?.cancel()
    }

    private func endVerticalSwipe() {
        gestureStartVolume = nil
        gestureStartBrightness = nil
        gestureHideTask?.cancel()
        gestureHideTask = Task { @MainActor in
            try? await Task.sleep(nanoseconds: 900_000_000)
            guard !Task.isCancelled else { return }
            withAnimation(.easeOut(duration: 0.25)) {
                gestureLabel = nil
            }
        }
    }

    /// Controalele suprapuse peste video, ca în macheta aprobată:
    /// logo AMPIPTV + titlu sus, butoane de sticlă, play mare centrat
    /// cu -10s/+10s, progres strălucitor jos. Toate acțiuni reale.
    private var controlsOverlay: some View {
        ZStack {
            LinearGradient(
                colors: [Color.black.opacity(0.42), Color.clear,
                         Color.black.opacity(0.52)],
                startPoint: .top, endPoint: .bottom)
                .allowsHitTesting(false)
            VStack(spacing: 0) {
                HStack(spacing: 8) {
                    AmpLogo(markSize: 20, wordmarkSize: 13)
                        .allowsHitTesting(false)
                    Spacer(minLength: 0)
                    VStack(spacing: 1) {
                        Text(channel.name)
                            .font(.subheadline.weight(.bold))
                            .foregroundStyle(.white)
                            .lineLimit(1)
                        Text(isLive ? overlayProgrammeText : channel.group)
                            .font(.caption2)
                            .foregroundStyle(Theme.silver)
                            .lineLimit(1)
                    }
                    Spacer(minLength: 0)
                    overlayCircleButton(
                        app.isFavorite(channel) ? "heart.fill" : "heart",
                        size: 38, label: "Favorite") {
                        app.toggleFavorite(channel)
                        showOverlayTemporarily()
                    }
                    overlayCircleButton(
                        "captions.bubble", size: 38, label: "Subtitrări") {
                        Task {
                            await playback.refreshTracks()
                            showSubtitlePicker = true
                        }
                    }
                    if playback.isPictureInPicturePossible {
                        overlayCircleButton(
                            "pip.enter", size: 38,
                            label: "Fereastră mică (Picture in Picture)") {
                            playback.startPictureInPicture()
                        }
                    }
                }
                Spacer(minLength: 0)
                HStack(spacing: 30) {
                    if isLive {
                        overlayCircleButton(
                            "backward.end.fill", size: 50,
                            label: "Canalul anterior",
                            enabled: siblingChannels.count > 1) {
                            switchChannel(offset: -1)
                        }
                    } else {
                        overlayCircleButton(
                            "gobackward.10", size: 50,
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
                            .font(.system(size: 28, weight: .bold))
                            .foregroundStyle(.white)
                            .offset(x: playback.isPlaying ? 0 : 2)
                            .frame(width: 72, height: 72)
                            .background(Circle().fill(LinearGradient(
                                colors: [Color(red: 0.25, green: 0.72, blue: 1.0),
                                         Color(red: 0.02, green: 0.30, blue: 0.95)],
                                startPoint: .topLeading,
                                endPoint: .bottomTrailing)))
                            .overlay(Circle().stroke(Theme.silver.opacity(0.8),
                                                     lineWidth: 1.5))
                            .shadow(color: Theme.accent.opacity(0.65),
                                    radius: 18, y: 4)
                            .contentShape(Circle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel(playback.isPlaying ? "Pauză" : "Redă")
                    if isLive {
                        overlayCircleButton(
                            "forward.end.fill", size: 50,
                            label: "Canalul următor",
                            enabled: siblingChannels.count > 1) {
                            switchChannel(offset: 1)
                        }
                    } else {
                        overlayCircleButton(
                            "goforward.10", size: 50,
                            label: "Înainte 10 secunde") {
                            playback.seek(by: 10)
                            showOverlayTemporarily()
                        }
                    }
                }
                Spacer(minLength: 0)
                progressArea
                    .allowsHitTesting(false)
                HStack(spacing: 10) {
                    if !isLive, let duration = playback.durationSeconds,
                       duration > 0 {
                        Text("\(Self.formatDuration(playback.currentTimeSeconds)) / \(Self.formatDuration(duration))")
                            .font(.caption.monospacedDigit().weight(.semibold))
                            .foregroundStyle(.white)
                            .allowsHitTesting(false)
                    }
                    Spacer(minLength: 0)
                    overlayCircleButton(
                        "arrow.up.left.and.arrow.down.right", size: 38,
                        label: "Ecran complet") {
                        enterFullscreen()
                    }
                }
                .padding(.top, 6)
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
                .background(Circle().fill(Color.black.opacity(0.42)))
                .overlay(Circle().stroke(
                    LinearGradient(colors: [Theme.silver.opacity(0.65),
                                            Theme.accent.opacity(0.3)],
                                   startPoint: .topLeading,
                                   endPoint: .bottomTrailing),
                    lineWidth: 1))
                .shadow(color: Color.black.opacity(0.45), radius: 8, y: 3)
                .contentShape(Circle())
                .padding(6)
        }
        .buttonStyle(.plain)
        .disabled(!enabled)
        .opacity(enabled ? 1 : 0.4)
        .accessibilityLabel(label)
    }

    /// Canalele din același grup și secțiune, alfabetic cu Info
    /// primul (ca în lista grupului), fără duplicate: lista pentru
    /// anterior/următor la live.
    private var siblingChannels: [Channel] {
        var seen = Set<String>()
        let unique = app.channels.filter {
            $0.group == channel.group && $0.section == channel.section
                && seen.insert($0.favoriteKey).inserted
        }
        return ChannelOrdering.sortedWithinGroup(unique)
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
    @State private var showSleepPicker = false
    @State private var showVolume = false
    @State private var gestureLabel: String?
    @State private var gestureValue: Double = 0
    @State private var gestureIsBrightness = false
    @State private var gestureStartVolume: Float?
    @State private var gestureStartBrightness: CGFloat?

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
            GeometryReader { geometry in
                Color.clear
                    .contentShape(Rectangle())
                    .gesture(
                        TapGesture(count: 2).onEnded { onExit() }
                            .exclusively(before: TapGesture(count: 1)
                                .onEnded { showControlsTemporarily() }))
                    .simultaneousGesture(
                        DragGesture(minimumDistance: 24)
                            .onChanged { value in
                                handleSwipe(value,
                                            width: geometry.size.width,
                                            height: geometry.size.height)
                            }
                            .onEnded { _ in
                                gestureStartVolume = nil
                                gestureStartBrightness = nil
                                gestureLabel = nil
                            })
            }
            if let gestureLabel {
                HStack {
                    if gestureIsBrightness {
                        sideIndicator(icon: "sun.max.fill",
                                      value: gestureValue,
                                      label: gestureLabel)
                        Spacer()
                    } else {
                        Spacer()
                        sideIndicator(icon: "speaker.wave.2.fill",
                                      value: gestureValue,
                                      label: gestureLabel)
                    }
                }
                .padding(.horizontal, 18)
                .allowsHitTesting(false)
            }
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
            if playback.hasExternalSubtitle,
               !playback.nativeExternalSubtitleActive {
                Button(playback.externalSubtitleEnabled
                       ? "✓ Română" : "Română") {
                    playback.selectExternalSubtitle()
                }
            }
            ForEach(playback.subtitleTracks) { track in
                Button((playback.selectedSubtitleIndex == track.id
                        || (playback.nativeExternalSubtitleActive
                            && playback.externalSubtitleEnabled
                            && track.label == "Română"))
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
        .confirmationDialog("Timer de somn", isPresented: $showSleepPicker,
                            titleVisibility: .visible) {
            Button("15 minute") { playback.setSleepTimer(minutes: 15) }
            Button("30 de minute") { playback.setSleepTimer(minutes: 30) }
            Button("60 de minute") { playback.setSleepTimer(minutes: 60) }
            if playback.sleepTimerLabel != nil {
                Button("Anulează timerul", role: .destructive) {
                    playback.setSleepTimer(minutes: nil)
                }
            }
            Button("Închide", role: .cancel) {}
        } message: {
            Text("Redarea se oprește singură, chiar și cu ecranul stins.")
        }
    }

    private func sideIndicator(icon: String, value: Double,
                               label: String) -> some View {
        VStack(spacing: 8) {
            Image(systemName: icon)
                .font(.caption.weight(.bold)).foregroundStyle(.white)
            ZStack(alignment: .bottom) {
                Capsule().fill(Color.white.opacity(0.25))
                    .frame(width: 7, height: 130)
                Capsule().fill(Theme.accentGradient)
                    .frame(width: 7, height: 130 * CGFloat(min(1, max(0, value))))
            }
            Text(label).font(.caption2.weight(.bold)).foregroundStyle(.white)
        }
        .padding(.horizontal, 10).padding(.vertical, 12)
        .background(Capsule().fill(Color.black.opacity(0.45)))
        .overlay(Capsule().stroke(Theme.silverBorder, lineWidth: 1))
        .shadow(color: Theme.accent.opacity(0.35), radius: 10, y: 3)
    }

    private func glassChip(icon: String, title: String,
                           action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Label(title, systemImage: icon)
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(.white)
                .padding(.horizontal, 16).padding(.vertical, 10)
                .background(Capsule().fill(Color.black.opacity(0.45)))
                .overlay(Capsule().stroke(
                    LinearGradient(colors: [Theme.silver.opacity(0.6),
                                            Theme.accent.opacity(0.35)],
                                   startPoint: .topLeading,
                                   endPoint: .bottomTrailing),
                    lineWidth: 1))
                .shadow(color: Color.black.opacity(0.45), radius: 8, y: 3)
        }
        .buttonStyle(.plain)
        .accessibilityLabel(title)
    }

    private static func clock(_ seconds: Double) -> String {
        let total = max(0, Int(seconds.rounded()))
        if total >= 3600 {
            return String(format: "%d:%02d:%02d", total / 3600,
                          (total % 3600) / 60, total % 60)
        }
        return String(format: "%d:%02d", total / 60, total % 60)
    }

    private var controls: some View {
        ZStack {
            LinearGradient(
                colors: [Color.black.opacity(0.45), Color.clear,
                         Color.black.opacity(0.55)],
                startPoint: .top, endPoint: .bottom)
                .ignoresSafeArea()
                .allowsHitTesting(false)
            // Indicatori slim laterali, ca în machetă.
            HStack {
                sideIndicator(icon: "sun.max.fill",
                              value: Double(UIScreen.main.brightness),
                              label: "\(Int(UIScreen.main.brightness * 100))%")
                Spacer()
                sideIndicator(icon: "speaker.wave.2.fill",
                              value: Double(playback.isMuted ? 0 : playback.volume),
                              label: "\(Int((playback.isMuted ? 0 : playback.volume) * 100))%")
            }
            .padding(.horizontal, 14)
            .allowsHitTesting(false)
            .opacity(0.85)
            VStack(spacing: 0) {
                HStack(alignment: .top, spacing: 12) {
                    controlButton("chevron.left",
                                  label: "Ieși din ecran complet") { onExit() }
                    AmpLogo(markSize: 26, wordmarkSize: 16)
                        .padding(.top, 8)
                        .allowsHitTesting(false)
                    Spacer(minLength: 0)
                    VStack(spacing: 2) {
                        Text(channel.name)
                            .font(.headline)
                            .foregroundStyle(.white)
                            .lineLimit(1)
                            .shadow(color: .black.opacity(0.7), radius: 4, y: 1)
                        Text(channel.section == .live
                             ? programmeText : channel.group)
                            .font(.caption)
                            .foregroundStyle(Theme.silver)
                            .lineLimit(1)
                    }
                    .frame(maxWidth: 420)
                    Spacer(minLength: 0)
                    controlButton(app.isFavorite(channel)
                                  ? "heart.fill" : "heart",
                                  label: "Favorite") {
                        app.toggleFavorite(channel)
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
                }
                Spacer(minLength: 0)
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
                            .font(.system(size: 36, weight: .bold))
                            .foregroundStyle(.white)
                            .offset(x: playback.isPlaying ? 0 : 3)
                            .frame(width: 92, height: 92)
                            .background(Circle().fill(LinearGradient(
                                colors: [Color(red: 0.25, green: 0.72, blue: 1.0),
                                         Color(red: 0.02, green: 0.30, blue: 0.95)],
                                startPoint: .topLeading,
                                endPoint: .bottomTrailing)))
                            .overlay(Circle().stroke(Theme.silver.opacity(0.8),
                                                     lineWidth: 1.5))
                            .overlay(Circle().stroke(Theme.accent.opacity(0.35),
                                                     lineWidth: 6)
                                .padding(-7))
                            .shadow(color: Theme.accent.opacity(0.7),
                                    radius: 24, y: 5)
                            .contentShape(Circle())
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
                if showVolume {
                    VolumeControlView(playback: playback, onVideo: true)
                        .frame(maxWidth: 420)
                        .padding(.bottom, 8)
                }
                if channel.section != .live,
                   let duration = playback.durationSeconds, duration > 0 {
                    ThinProgressBar(
                        value: playback.currentTimeSeconds / duration,
                        height: 5)
                        .allowsHitTesting(false)
                        .padding(.bottom, 8)
                }
                HStack(spacing: 12) {
                    if channel.section != .live,
                       let duration = playback.durationSeconds, duration > 0 {
                        Text("\(Self.clock(playback.currentTimeSeconds)) / \(Self.clock(duration))")
                            .font(.subheadline.monospacedDigit().weight(.semibold))
                            .foregroundStyle(.white)
                            .allowsHitTesting(false)
                    } else {
                        Text(programmeText)
                            .font(.caption)
                            .foregroundStyle(Theme.silver)
                            .lineLimit(1)
                            .allowsHitTesting(false)
                    }
                    Spacer(minLength: 0)
                    glassChip(icon: "captions.bubble", title: "Subtitrări") {
                        Task {
                            await playback.refreshTracks()
                            showSubtitlePicker = true
                        }
                    }
                    glassChip(icon: "speaker.wave.2.fill", title: "Volum") {
                        showVolume.toggle()
                        showControlsTemporarily()
                    }
                    glassChip(icon: "moon.zzz.fill",
                              title: playback.sleepTimerLabel
                                  .map { "Timer \($0)" } ?? "Timer") {
                        showSleepPicker = true
                    }
                    if playback.hasExternalSubtitle {
                        glassChip(icon: "timer", title: "Sincronizare") {
                            showSubtitleSync = true
                        }
                    }
                }
            }
            .padding(.horizontal, 64)
            .padding(.vertical, 16)
        }
    }

    private func controlButton(_ systemImage: String, label: String,
                               action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: systemImage)
                .font(.title3.weight(.semibold))
                .foregroundStyle(.white)
                .frame(width: 52, height: 52)
                .background(Circle().fill(Color.black.opacity(0.42)))
                .overlay(Circle().stroke(
                    LinearGradient(colors: [Theme.silver.opacity(0.65),
                                            Theme.accent.opacity(0.3)],
                                   startPoint: .topLeading,
                                   endPoint: .bottomTrailing),
                    lineWidth: 1))
                .shadow(color: Color.black.opacity(0.45), radius: 8, y: 3)
                .contentShape(Circle())
                .padding(6)
        }
        .buttonStyle(.plain)
        .accessibilityLabel(label)
    }

    /// Swipe vertical: stânga luminozitate, dreapta volum.
    private func handleSwipe(_ value: DragGesture.Value,
                             width: CGFloat, height: CGFloat) {
        guard height > 0,
              abs(value.translation.height)
                > abs(value.translation.width) else { return }
        let delta = Double(-value.translation.height / height)
        if value.startLocation.x < width / 2 {
            if gestureStartBrightness == nil {
                gestureStartBrightness = UIScreen.main.brightness
            }
            let newValue = min(1, max(0.05,
                Double(gestureStartBrightness ?? 0.5) + delta))
            UIScreen.main.brightness = CGFloat(newValue)
            gestureLabel = "\(Int(newValue * 100))%"
            gestureIsBrightness = true
            gestureValue = newValue
        } else {
            if gestureStartVolume == nil {
                gestureStartVolume = playback.isMuted ? 0 : playback.volume
            }
            let newValue = min(1, max(0,
                Double(gestureStartVolume ?? 1) + delta))
            playback.setVolume(Float(newValue))
            gestureLabel = "\(Int(newValue * 100))%"
            gestureIsBrightness = false
            gestureValue = newValue
        }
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
                            Text(miniSubtitle(for: channel))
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
            .glassCard(cornerRadius: 22)
            .shadow(color: Theme.accent.opacity(0.18), radius: 18, y: 3)
        }
    }

    private func miniSubtitle(for channel: Channel) -> String {
        var parts: [String] = []
        if let programme = app.nowProgramme(for: channel) {
            parts.append(programme.title)
            parts.append(EpgRemaining.label(stop: programme.stop))
        } else {
            parts.append(channel.group)
        }
        if let label = playback.sleepTimerLabel {
            parts.append("🌙 \(label)")
        }
        return parts.joined(separator: " · ")
    }
}
