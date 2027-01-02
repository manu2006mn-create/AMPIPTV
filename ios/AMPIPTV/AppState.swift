import Foundation
import SwiftUI

/// Un grup de canale cu numărul de elemente, în ordinea din playlist.
struct ChannelGroup: Identifiable, Hashable {
    let name: String
    let count: Int
    var id: String { name }
}

/// Ordinea canalelor în grupuri, cerută de Manu: alfabetic A–Z,
/// românesc, fără diferență de majuscule/diacritice, iar canalul
/// Info (MANU-INFO / Info) rămâne fixat primul în grupul lui.
/// Doar canalele live se sortează; titlurile din catalog
/// Filme/Desene își păstrează locul și ordinea relativă.
enum ChannelOrdering {
    static func isInfoChannel(_ channel: Channel) -> Bool {
        let name = normalized(channel.name)
        return name == "info" || name == "manu-info"
            || name.hasPrefix("manu-info ") || name.hasPrefix("info ")
            || name.contains("manu-info")
    }

    static func normalized(_ text: String) -> String {
        text.folding(options: [.diacriticInsensitive, .caseInsensitive],
                     locale: Locale(identifier: "ro"))
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .lowercased()
    }

    /// Comparație A–Z românească, naturală pentru numere
    /// (ex. TVR 2 înainte de TVR 10), Info mereu primul.
    static func areInOrder(_ lhs: Channel, _ rhs: Channel) -> Bool {
        let leftInfo = isInfoChannel(lhs)
        let rightInfo = isInfoChannel(rhs)
        if leftInfo != rightInfo { return leftInfo }
        let result = normalized(lhs.name).compare(
            normalized(rhs.name), options: [.numeric],
            range: nil, locale: Locale(identifier: "ro"))
        if result != .orderedSame { return result == .orderedAscending }
        return normalized(lhs.group) < normalized(rhs.group)
    }

    /// Sortează canalele live alfabetic, păstrând titlurile de
    /// catalog pe locurile lor (nu le reordonează).
    static func sortedWithinGroup(_ channels: [Channel]) -> [Channel] {
        let liveSorted = channels
            .filter { $0.section == .live }
            .sorted(by: areInOrder)
        var iterator = liveSorted.makeIterator()
        return channels.map { channel in
            channel.section == .live ? (iterator.next() ?? channel) : channel
        }
    }
}

/// Destinațiile deschise din widgetul iOS (ampiptv://live, /music,
/// /movies, /favorites, /continue, /home). Widgetul este static și
/// fără App Groups, deci nu împarte date cu aplicația: trimite doar
/// destinația, iar aplicația alege canalul/titlul curent din datele ei.
enum WidgetDestination: String, Equatable {
    case home
    case live
    case music
    case movies
    case favorites
    case continueWatching = "continue"

    init?(url: URL) {
        guard url.scheme?.lowercased() == "ampiptv" else { return nil }
        let raw = (url.host ?? url.path)
            .trimmingCharacters(in: CharacterSet(charactersIn: "/"))
            .lowercased()
        if raw.isEmpty {
            self = .home
        } else if let destination = WidgetDestination(rawValue: raw) {
            self = destination
        } else {
            return nil
        }
    }
}

/// Starea aplicației și fluxul de activare, ca în aplicația Android:
/// e-mail -> cerere în panoul administratorului -> aprobare + listă din
/// panou -> aplicația primește lista automat și intră în canale.
/// Fluxul acesta rămâne principal și neschimbat: activarea e doar prin
/// e-mail. Un playlist personalizat deja salvat pe dispozitiv (din
/// versiuni vechi) poate fi încă afișat/comutat, dar nu se mai adaugă
/// playlisturi noi din interfață.
@MainActor
final class AppState: ObservableObject {

    enum Phase: Equatable {
        case needsEmail
        case working(String)
        case waitingApproval
        case waitingPlaylist
        case inactive(String)
        case ready
    }

    @Published var phase: Phase = .needsEmail
    @Published var channels: [Channel] = []
    @Published var favorites: Set<String> = []
    @Published var errorMessage: String?
    @Published var isRefreshing = false
    /// Istoric local „Cele mai vizionate”: cheie canal -> redări + ultima dată.
    @Published var watchHistory: [String: WatchRecord] = [:]
    /// Numele listei afișate în selectorul de pe Acasă.
    @Published var playlistName = "Lista din panou"
    @Published var isCustomPlaylist = false
    /// Ghidul TV (EPG XMLTV) încărcat; nil până sosește / fără date.
    @Published var epg: EpgIndex?
    @Published var epgStatus = "Ghidul TV se încarcă…"
    /// Versiune nouă disponibilă (anunț + îndrumare iloader).
    @Published var updateAvailable: UpdateChecker.RemoteVersion?
    /// Destinație cerută din widget; rămâne în așteptare până când
    /// aplicația e gata (activare/listă încărcată), apoi se consumă o dată.
    @Published var pendingWidgetDestination: WidgetDestination?
    /// Conținutul playlistului afișat acum (pentru sursa EPG url-tvg).
    private var currentPlaylistContent: String?
    private var epgLoading = false
    private var accessCheckTask: Task<Void, Never>?
    private var lastAccessCheck = Date.distantPast

    /// Playerul partajat: același AVPlayer în ecranul de redare și în
    /// mini-playerul de jos, ca redarea să continue la revenirea în listă.
    let playback = PlaybackController()

    let store = Store.shared
    private var client: ActivationClient { ActivationClient(store: store) }
    private var pollTask: Task<Void, Never>?

    var deviceId: String { store.deviceId() }
    var ownerEmail: String? { store.ownerEmail }

    func handleDeepLink(_ url: URL) {
        if let destination = WidgetDestination(url: url) {
            pendingWidgetDestination = destination
        }
    }

    func start() {
        favorites = store.favorites()
        watchHistory = store.watchHistory()
        if let email = store.ownerEmail, !email.isEmpty {
            if store.isApprovedCached, let content = store.readPlaylist() {
                // Lista din panou e principală; dacă utilizatorul alesese
                // playlistul personalizat, îl reafișăm pe acela, dar
                // verificarea aprobării de pe server rulează oricum.
                if store.isCustomPlaylistActive,
                   let custom = store.readCustomPlaylist() {
                    currentPlaylistContent = custom
                    channels = M3uParser.parse(custom)
                    playlistName = store.customPlaylistName ?? "Playlist personalizat"
                    isCustomPlaylist = true
                } else {
                    currentPlaylistContent = content
                channels = M3uParser.parse(content)
                    playlistName = "Lista din panou"
                    isCustomPlaylist = false
                }
                phase = .ready
                loadEpgInBackground()
                checkForUpdate(manual: false)
                startPeriodicAccessChecks()
                Task { await refreshFromServer(silent: true) }
            } else {
                phase = .working("Verific activarea…")
                Task { await checkStatusFlow() }
            }
        } else {
            phase = .needsEmail
        }
    }

    func submitEmail(_ email: String) {
        let cleaned = email.trimmingCharacters(in: .whitespaces).lowercased()
        guard cleaned.contains("@"), cleaned.contains(".") else {
            errorMessage = "Scrie un e-mail valid."
            return
        }
        errorMessage = nil
        store.ownerEmail = cleaned
        phase = .working("Trimit cererea de activare…")
        Task {
            let result = await client.register(email: cleaned)
            await handle(result)
        }
    }

    func checkNow() {
        Task { await checkStatusFlow() }
    }

    func changeEmail() {
        stopPolling()
        playback.stop()
        store.ownerEmail = nil
        store.isApprovedCached = false
        store.clearCustomPlaylist()
        isCustomPlaylist = false
        playlistName = "Lista din panou"
        phase = .needsEmail
    }

    func resetActivation() {
        stopPolling()
        playback.stop()
        store.resetActivation()
        channels = []
        isCustomPlaylist = false
        playlistName = "Lista din panou"
        errorMessage = nil
        phase = .needsEmail
    }

    func refreshFromServer(silent: Bool = false) async {
        if !silent { isRefreshing = true }
        defer { isRefreshing = false }
        let result = await client.downloadPlaylist()
        switch result {
        case .playlist(let content):
            store.savePlaylist(content)
            store.isApprovedCached = true
            // Dacă e afișat playlistul personalizat, lista din panou se
            // actualizează în fundal, fără să înlocuiască ce vede utilizatorul.
            if !isCustomPlaylist {
                currentPlaylistContent = content
                channels = M3uParser.parse(content)
                playlistName = "Lista din panou"
            }
            phase = .ready
            stopPolling()
            loadEpgInBackground()
            startPeriodicAccessChecks()
        case .waitingPlaylist:
            if phase != .ready { phase = .waitingPlaylist; startPolling() }
        case .active(let accessActive) where !accessActive:
            blockAccess(message: "Abonament expirat. Contactează administratorul pentru reînnoire; după reînnoire accesul revine automat.")
        case .revoked:
            blockAccess(message: "Acces dezactivat. Acest dispozitiv a fost dezactivat de administrator; contactează administratorul.")
        case .unknownDevice:
            if let email = store.ownerEmail {
                await handle(await client.register(email: email))
            }
        case .error(let message):
            if !silent { errorMessage = message }
        case .pending, .active:
            break
        }
    }

    func toggleFavorite(_ channel: Channel) {
        let key = channel.favoriteKey
        let isFavorite = !favorites.contains(key)
        store.setFavorite(key, isFavorite)
        favorites = store.favorites()
    }

    func isFavorite(_ channel: Channel) -> Bool {
        favorites.contains(channel.favoriteKey)
    }

    // MARK: - Grupuri, favorite, istoric

    /// Grupurile unei secțiuni (sau ale întregii liste), cu număr de elemente,
    /// în ordinea în care apar în playlist.
    func groups(in section: ChannelSection? = nil) -> [ChannelGroup] {
        var order: [String] = []
        var counts: [String: Int] = [:]
        for channel in channels where section == nil || channel.section == section {
            if counts[channel.group] == nil { order.append(channel.group) }
            counts[channel.group, default: 0] += 1
        }
        return order.map { ChannelGroup(name: $0, count: counts[$0] ?? 0) }
    }

    func channels(inGroup group: String, section: ChannelSection? = nil) -> [Channel] {
        ChannelOrdering.sortedWithinGroup(channels.filter {
            $0.group == group && (section == nil || $0.section == section)
        })
    }

    var favoriteChannels: [Channel] {
        channels.filter { isFavorite($0) }
    }

    var hasWatchHistory: Bool {
        channels.contains { watchHistory[$0.favoriteKey] != nil }
    }

    /// „Cele mai vizionate”: după numărul de redări, apoi cea mai recentă.
    /// Fără istoric, întoarce primele canale live ca recomandări oneste
    /// (titlul secțiunii se schimbă în „Recomandate” în interfață).
    func mostWatched(limit: Int = 12) -> [Channel] {
        var seen = Set<String>()
        let unique = channels.filter { seen.insert($0.favoriteKey).inserted }
        let watched = unique
            .filter { watchHistory[$0.favoriteKey] != nil }
            .sorted { lhs, rhs in
                let left = watchHistory[lhs.favoriteKey]
                let right = watchHistory[rhs.favoriteKey]
                if left?.count != right?.count {
                    return (left?.count ?? 0) > (right?.count ?? 0)
                }
                return (left?.lastPlayed ?? .distantPast)
                    > (right?.lastPlayed ?? .distantPast)
            }
        if !watched.isEmpty { return Array(watched.prefix(limit)) }
        let live = unique.filter { $0.section == .live }
        return Array((live.isEmpty ? unique : live).prefix(limit))
    }

    func playCount(for channel: Channel) -> Int {
        watchHistory[channel.favoriteKey]?.count ?? 0
    }

    /// Pornește redarea și notează în istoric doar pornirea unui canal nou
    /// (reluarea din mini-player nu umflă contorul).
    func play(_ channel: Channel) {
        let isNew = playback.play(channel)
        playback.setNowPlayingProgramme(nowProgramme(for: channel)?.title)
        if isNew {
            watchHistory = store.recordWatch(channel.favoriteKey)
        }
    }

    // MARK: - Playlist personalizat deja salvat (doar comutare/întoarcere)

    /// Revine la lista primită din panoul administratorului.
    func usePanelPlaylist() {
        playback.stop()
        store.isCustomPlaylistActive = false
        isCustomPlaylist = false
        playlistName = "Lista din panou"
        if let content = store.readPlaylist() {
            currentPlaylistContent = content
            channels = M3uParser.parse(content)
        }
        loadEpgInBackground()
        Task { await refreshFromServer(silent: true) }
    }

    /// Reafișează playlistul personalizat salvat, dacă există.
    func useCustomPlaylist() {
        guard let content = store.readCustomPlaylist() else { return }
        playback.stop()
        store.isCustomPlaylistActive = true
        currentPlaylistContent = content
                channels = M3uParser.parse(content)
        playlistName = store.customPlaylistName ?? "Playlist personalizat"
        isCustomPlaylist = true
        loadEpgInBackground()
    }

    var hasCustomPlaylist: Bool { store.readCustomPlaylist() != nil }

    // MARK: - Expirare abonament

    /**
     * Blochează accesul la expirare/dezactivare: oprește redarea
     * (inclusiv mini-playerul), șterge lista cache locală și arată
     * ecranul „Abonament expirat” cu e-mail + Device ID. Polling-ul
     * existent readuce accesul automat după reînnoirea din panou.
     */
    func blockAccess(message: String) {
        playback.stop()
        store.clearPlaylist()
        store.clearCustomPlaylist()
        store.isApprovedCached = false
        channels = []
        currentPlaylistContent = nil
        isCustomPlaylist = false
        playlistName = "Lista din panou"
        phase = .inactive(message)
        startPolling()
    }

    /// Verificare periodică (15 minute) cât timp aplicația e folosită.
    func startPeriodicAccessChecks() {
        guard accessCheckTask == nil else { return }
        accessCheckTask = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 15 * 60 * 1_000_000_000)
                guard let self, !Task.isCancelled else { return }
                if self.phase == .ready {
                    await self.checkAccessNow()
                }
            }
        }
    }

    /// Verifică abonamentul acum (pornire, periodic, revenire în prim-plan).
    /// Fără internet nu blochează: doar răspunsul explicit al serverului.
    func checkAccessNow() async {
        guard phase == .ready else { return }
        lastAccessCheck = Date()
        switch await client.status() {
        case .active(let accessActive) where !accessActive:
            blockAccess(message: "Abonament expirat. Contactează administratorul pentru reînnoire; după reînnoire accesul revine automat.")
        case .revoked:
            blockAccess(message: "Acces dezactivat. Acest dispozitiv a fost dezactivat de administrator; contactează administratorul.")
        default:
            break
        }
    }

    /// Revenire în prim-plan: reverifică, cu throttle de 60 de secunde.
    func appBecameActive() {
        guard phase == .ready,
              Date().timeIntervalSince(lastAccessCheck) > 60 else { return }
        Task { await checkAccessNow() }
    }

    // MARK: - EPG (ghid TV XMLTV)

    /**
     * Încarcă ghidul în fundal: întâi cache-ul local, apoi descărcare
     * dacă lipsește, e mai vechi de ~6 ore, sursa s-a schimbat sau
     * [force]. Sursa: url-tvg din playlist, altfel ghidul public RO.
     */
    func loadEpgInBackground(force: Bool = false) {
        if epgLoading && !force { return }
        epgLoading = true
        let playlistContent = currentPlaylistContent
        let store = self.store
        Task.detached(priority: .utility) { [weak self] in
            let sources = Epg.sources(forPlaylist: playlistContent)
            let cachedSource = store.epgSourceUrl
            let cacheUsable = cachedSource.map(sources.contains) ?? false
            let cacheAge = store.epgFetchedAt.map { Date().timeIntervalSince($0) }
                ?? .infinity
            var haveIndex = false
            if cacheUsable, let cached = store.readEpgCache() {
                let index = Epg.parse(cached)
                if index.programmeCount > 0 {
                    haveIndex = true
                    let status = Self.epgStatusText(index, source: cachedSource,
                                                    fetchedAt: store.epgFetchedAt)
                    await self?.applyEpg(index, status: status)
                }
            }
            let fresh = cacheUsable && cacheAge < Epg.maxAge
            if !force && fresh && haveIndex {
                await self?.finishEpgLoading()
                return
            }
            for source in sources {
                guard let url = URL(string: source) else { continue }
                var request = URLRequest(url: url)
                request.timeoutInterval = 60
                request.setValue("AMPIPTV/1.2 (iOS)", forHTTPHeaderField: "User-Agent")
                guard let (data, response) = try? await URLSession.shared.data(for: request),
                      let http = response as? HTTPURLResponse,
                      (200...299).contains(http.statusCode),
                      data.count <= 64 * 1024 * 1024,
                      let xml = Epg.gunzipIfNeeded(data) else { continue }
                let index = Epg.parse(xml)
                guard index.programmeCount > 0 else { continue }
                store.saveEpgCache(xml, source: source)
                let status = Self.epgStatusText(index, source: source,
                                                fetchedAt: Date())
                await self?.applyEpg(index, status: status)
                await self?.finishEpgLoading()
                return
            }
            if !haveIndex {
                await self?.applyEpgStatus(
                    "Ghidul TV nu a putut fi descărcat. Verifică internetul; " +
                    "canalele merg în continuare.")
            }
            await self?.finishEpgLoading()
        }
    }

    private func applyEpg(_ index: EpgIndex, status: String) {
        epg = index
        epgStatus = status
    }

    private func applyEpgStatus(_ status: String) {
        if epg == nil { epgStatus = status }
    }

    private func finishEpgLoading() {
        epgLoading = false
    }

    private nonisolated static func epgStatusText(
        _ index: EpgIndex, source: String?, fetchedAt: Date?
    ) -> String {
        var text = "Sursa: \(source.map(Epg.sourceName) ?? "—")" +
            " · \(index.channelCount) canale în ghid"
        if let fetchedAt {
            let formatter = DateFormatter()
            formatter.dateFormat = "HH:mm"
            text += " · actualizat \(formatter.string(from: fetchedAt))"
        }
        return text
    }

    func nowProgramme(for channel: Channel) -> EpgProgramme? {
        epg?.nowProgramme(for: channel)
    }

    // MARK: - Actualizare (verificare + îndrumare iloader)

    var installedVersionName: String {
        (Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString")
            as? String) ?? "?"
    }

    var installedBuild: Int {
        Int((Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion")
            as? String) ?? "") ?? 0
    }

    var installedVersionDisplay: String {
        installedBuild > 0
            ? "\(installedVersionName) (\(installedBuild))"
            : installedVersionName
    }

    /**
     * Verifică versiunea de pe GitHub. La pornire e tăcut (anunț doar
     * dacă e ceva nou și nu a fost amânat recent); manual, din Setări,
     * spune și dacă ești la zi. Instalarea se face prin iloader.
     */
    func checkForUpdate(manual: Bool) {
        if !manual, let snoozed = store.updateSnoozedAt,
           Date().timeIntervalSince(snoozed) < 24 * 3600 {
            return
        }
        Task {
            var remote: UpdateChecker.RemoteVersion?
            for urlString in UpdateChecker.versionURLs {
                guard let url = URL(string: urlString) else { continue }
                var request = URLRequest(url: url)
                request.timeoutInterval = 15
                request.cachePolicy = .reloadIgnoringLocalCacheData
                if let (data, response) = try? await URLSession.shared.data(for: request),
                   let http = response as? HTTPURLResponse,
                   (200...299).contains(http.statusCode),
                   let text = String(data: data, encoding: .utf8),
                   let parsed = UpdateChecker.parseVersionJson(text) {
                    remote = parsed
                    break
                }
            }
            guard let remote else {
                if manual {
                    errorMessage = "Nu am putut verifica actualizările. Verifică internetul."
                }
                return
            }
            if UpdateChecker.isNewer(remote, installedBuild: installedBuild,
                                         installedVersionName: installedVersionName) {
                updateAvailable = remote
            } else if manual {
                errorMessage = "Ești la zi: AMPIPTV \(installedVersionName) " +
                    "este cea mai nouă versiune."
            }
        }
    }

    func snoozeUpdate() {
        store.updateSnoozedAt = Date()
        updateAvailable = nil
    }

    // MARK: - Privat

    private func checkStatusFlow() async {
        await handle(await client.status())
    }

    private func handle(_ result: ActivationResult) async {
        switch result {
        case .pending:
            phase = .waitingApproval
            startPolling()
        case .active(let accessActive):
            if accessActive {
                store.isApprovedCached = true
                phase = .waitingPlaylist
                await refreshFromServer(silent: true)
            } else {
                blockAccess(message: "Abonament expirat. Contactează administratorul pentru reînnoire; după reînnoire accesul revine automat.")
            }
        case .revoked:
            blockAccess(message: "Acces dezactivat. Acest dispozitiv a fost dezactivat de administrator; contactează administratorul.")
        case .unknownDevice:
            if let email = store.ownerEmail {
                phase = .working("Trimit cererea de activare…")
                await handle(await client.register(email: email))
            } else {
                phase = .needsEmail
            }
        case .playlist(let content):
            store.savePlaylist(content)
            store.isApprovedCached = true
            if !isCustomPlaylist {
                currentPlaylistContent = content
                channels = M3uParser.parse(content)
                playlistName = "Lista din panou"
            }
            phase = .ready
            stopPolling()
            loadEpgInBackground()
        case .waitingPlaylist:
            phase = .waitingPlaylist
            startPolling()
        case .error(let message):
            errorMessage = message
            if store.ownerEmail != nil {
                phase = .waitingApproval
                startPolling()
            } else {
                phase = .needsEmail
            }
        }
    }

    private func startPolling() {
        guard pollTask == nil else { return }
        pollTask = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: Config.activationPollSeconds * 1_000_000_000)
                guard let self, !Task.isCancelled else { return }
                switch self.phase {
                case .waitingApproval, .inactive:
                    await self.checkStatusFlow()
                case .waitingPlaylist:
                    await self.refreshFromServer(silent: true)
                default:
                    self.stopPolling()
                    return
                }
            }
        }
    }

    private func stopPolling() {
        pollTask?.cancel()
        pollTask = nil
    }
}
