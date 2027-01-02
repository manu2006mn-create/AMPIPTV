import Foundation
import Security

/// O intrare din istoricul „Cele mai vizionate” (local, UserDefaults).
struct WatchRecord: Codable {
    var count: Int
    var lastPlayed: Date
}

/// Poziția salvată pentru „Continuă vizionarea” (filme/titluri VOD).
struct ResumeRecord: Codable, Equatable {
    var positionSeconds: Double
    var durationSeconds: Double
    var updatedAt: Date
    var progress: Double {
        durationSeconds > 0 ? min(1, max(0, positionSeconds / durationSeconds)) : 0
    }
}

/// Reguli pure pentru reluare: salvăm doar după 30s, ștergem la
/// final (>95% sau ultimele 60s = generic), reluăm puțin înainte
/// ca să nu pierdem contextul.
enum ResumePolicy {
    static func shouldSave(position: Double, duration: Double) -> Bool {
        guard position.isFinite, duration.isFinite, duration > 0 else { return false }
        return position >= 30 && !isFinished(position: position, duration: duration)
    }
    static func isFinished(position: Double, duration: Double) -> Bool {
        guard position.isFinite, duration.isFinite, duration > 0 else { return false }
        return position / duration >= 0.95 || duration - position <= 60
    }
    static func resumeTarget(position: Double, duration: Double) -> Double? {
        guard shouldSave(position: position, duration: duration) else { return nil }
        return max(0, position - 5)
    }
}

/// Stocare locală: identitatea dispozitivului, e-mailul, aprobarea,
/// favoritele, istoricul de vizionare și playlisturile (fișiere private
/// în Documents). Cheia dispozitivului stă în Keychain; restul în
/// UserDefaults. URL-urile din playlist pot conține credențiale:
/// nu se loghează niciodată.
final class Store {
    static let shared = Store()

    private let defaults = UserDefaults.standard
    private enum Keys {
        static let deviceId = "device_id"
        static let ownerEmail = "owner_email"
        static let approved = "approved"
        static let favorites = "favorites"
        static let watchHistory = "watch_history"
        static let resumePositions = "resume_positions"
        static let customPlaylistActive = "custom_playlist_active"
        static let customPlaylistName = "custom_playlist_name"
        static let epgSource = "epg_source"
        static let epgFetchedAt = "epg_fetched_at"
        static let updateSnoozedAt = "update_snoozed_at"
    }
    private let keychainService = "com.ampiptv.app.ios"
    private let keychainAccount = "device_secret"

    private var playlistURL: URL {
        FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("playlist.m3u")
    }

    /// Playlistul personalizat (opțiune secundară, după aprobare) stă separat,
    /// ca să nu suprascrie lista primită din panoul administratorului.
    private var customPlaylistURL: URL {
        FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("custom-playlist.m3u")
    }

    // MARK: - Identitate dispozitiv

    func deviceId() -> String {
        if let id = defaults.string(forKey: Keys.deviceId),
           UUID(uuidString: id) != nil {
            return id
        }
        let id = UUID().uuidString.lowercased()
        defaults.set(id, forKey: Keys.deviceId)
        return id
    }

    func deviceSecret() -> String {
        if let secret = keychainRead(), !secret.isEmpty {
            return secret
        }
        var bytes = [UInt8](repeating: 0, count: 32)
        _ = SecRandomCopyBytes(kSecRandomDefault, bytes.count, &bytes)
        let secret = bytes.map { String(format: "%02x", $0) }.joined()
        keychainWrite(secret)
        return secret
    }

    var ownerEmail: String? {
        get { defaults.string(forKey: Keys.ownerEmail) }
        set {
            defaults.set(newValue?.trimmingCharacters(in: .whitespaces).lowercased(),
                         forKey: Keys.ownerEmail)
        }
    }

    /// Aprobarea confirmată de server, păstrată ca aplicația să pornească
    /// direct în canale chiar dacă serverul nu răspunde momentan.
    var isApprovedCached: Bool {
        get { defaults.bool(forKey: Keys.approved) }
        set { defaults.set(newValue, forKey: Keys.approved) }
    }

    /// Resetare completă a activării: identitate nouă, fără e-mail/listă.
    func resetActivation() {
        defaults.removeObject(forKey: Keys.deviceId)
        defaults.removeObject(forKey: Keys.ownerEmail)
        defaults.set(false, forKey: Keys.approved)
        keychainDelete()
        clearPlaylist()
        clearCustomPlaylist()
        _ = deviceId()
        _ = deviceSecret()
    }

    // MARK: - Playlist

    var hasPlaylist: Bool {
        let size = (try? playlistURL.resourceValues(forKeys: [.fileSizeKey]).fileSize) ?? nil
        return (size ?? 0) > 0
    }

    func readPlaylist() -> String? {
        guard hasPlaylist else { return nil }
        return try? String(contentsOf: playlistURL, encoding: .utf8)
    }

    func savePlaylist(_ content: String) {
        try? content.write(to: playlistURL, atomically: true, encoding: .utf8)
    }

    func clearPlaylist() {
        try? FileManager.default.removeItem(at: playlistURL)
    }

    // MARK: - Playlist personalizat (secundar, după aprobare)

    var isCustomPlaylistActive: Bool {
        get { defaults.bool(forKey: Keys.customPlaylistActive) }
        set { defaults.set(newValue, forKey: Keys.customPlaylistActive) }
    }

    var customPlaylistName: String? {
        get { defaults.string(forKey: Keys.customPlaylistName) }
        set { defaults.set(newValue, forKey: Keys.customPlaylistName) }
    }

    func readCustomPlaylist() -> String? {
        guard let size = (try? customPlaylistURL
            .resourceValues(forKeys: [.fileSizeKey]).fileSize) ?? nil,
            size > 0 else { return nil }
        return try? String(contentsOf: customPlaylistURL, encoding: .utf8)
    }

    func saveCustomPlaylist(_ content: String, name: String) {
        try? content.write(to: customPlaylistURL, atomically: true, encoding: .utf8)
        customPlaylistName = name
        isCustomPlaylistActive = true
    }

    func clearCustomPlaylist() {
        try? FileManager.default.removeItem(at: customPlaylistURL)
        defaults.removeObject(forKey: Keys.customPlaylistName)
        defaults.set(false, forKey: Keys.customPlaylistActive)
    }

    // MARK: - Istoric „Cele mai vizionate”

    func watchHistory() -> [String: WatchRecord] {
        guard let data = defaults.data(forKey: Keys.watchHistory),
              let decoded = try? JSONDecoder().decode(
                [String: WatchRecord].self, from: data) else { return [:] }
        return decoded
    }

    /// Notează o redare și întoarce istoricul actualizat.
    @discardableResult
    func recordWatch(_ key: String) -> [String: WatchRecord] {
        var history = watchHistory()
        var record = history[key] ?? WatchRecord(count: 0, lastPlayed: Date())
        record.count += 1
        record.lastPlayed = Date()
        history[key] = record
        if let data = try? JSONEncoder().encode(history) {
            defaults.set(data, forKey: Keys.watchHistory)
        }
        return history
    }

    // MARK: - Continuă vizionarea (poziții filme)

    func resumePositions() -> [String: ResumeRecord] {
        guard let data = defaults.data(forKey: Keys.resumePositions),
              let decoded = try? JSONDecoder().decode(
                [String: ResumeRecord].self, from: data) else { return [:] }
        return decoded
    }

    func resumeRecord(forKey key: String) -> ResumeRecord? {
        resumePositions()[key]
    }

    /// Salvează poziția sau o șterge dacă filmul e terminat.
    func saveResumePosition(key: String, position: Double, duration: Double) {
        var all = resumePositions()
        if ResumePolicy.isFinished(position: position, duration: duration) {
            all.removeValue(forKey: key)
        } else if ResumePolicy.shouldSave(position: position, duration: duration) {
            all[key] = ResumeRecord(positionSeconds: position,
                                    durationSeconds: duration,
                                    updatedAt: Date())
        } else {
            return
        }
        if let data = try? JSONEncoder().encode(all) {
            defaults.set(data, forKey: Keys.resumePositions)
        }
    }

    func clearResumePosition(key: String) {
        var all = resumePositions()
        guard all.removeValue(forKey: key) != nil else { return }
        if let data = try? JSONEncoder().encode(all) {
            defaults.set(data, forKey: Keys.resumePositions)
        }
    }

    // MARK: - Favorite

    func favorites() -> Set<String> {
        Set(defaults.stringArray(forKey: Keys.favorites) ?? [])
    }

    func setFavorite(_ key: String, _ favorite: Bool) {
        var set = favorites()
        if favorite { set.insert(key) } else { set.remove(key) }
        defaults.set(Array(set), forKey: Keys.favorites)
    }

    // MARK: - Cache ghid TV (EPG XMLTV)

    private var epgURL: URL {
        FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("epg.xml")
    }

    func readEpgCache() -> Data? {
        guard let data = try? Data(contentsOf: epgURL), !data.isEmpty else {
            return nil
        }
        return data
    }

    func saveEpgCache(_ data: Data, source: String) {
        try? data.write(to: epgURL, options: .atomic)
        defaults.set(source, forKey: Keys.epgSource)
        defaults.set(Date().timeIntervalSince1970, forKey: Keys.epgFetchedAt)
    }

    var epgSourceUrl: String? { defaults.string(forKey: Keys.epgSource) }

    var epgFetchedAt: Date? {
        let value = defaults.double(forKey: Keys.epgFetchedAt)
        return value > 0 ? Date(timeIntervalSince1970: value) : nil
    }

    /// Când a amânat utilizatorul actualizarea („Mai târziu”).
    var updateSnoozedAt: Date? {
        get {
            let value = defaults.double(forKey: Keys.updateSnoozedAt)
            return value > 0 ? Date(timeIntervalSince1970: value) : nil
        }
        set {
            defaults.set(newValue?.timeIntervalSince1970 ?? 0,
                         forKey: Keys.updateSnoozedAt)
        }
    }

    // MARK: - Sincronizare traducere externă (per titlu)

    /// Decalajul memorat pentru titlul acesta; implicit 0 (fără
    /// decalaj) dacă nu s-a reglat niciodată. Pozitiv = traducerea
    /// apare mai devreme, negativ = mai târziu.
    func subtitleOffsetSeconds(title: String) -> Double {
        let key = Self.subtitleOffsetKey(title: title)
        if defaults.object(forKey: key) != nil {
            return SubtitleSync.clamped(defaults.double(forKey: key))
        }
        // Migrare o singură dată din cheia veche, păstrând sensul
        // valorii afișate (+2 = mai devreme rămâne +2).
        let legacyKey = Self.legacySubtitleOffsetKey(title: title)
        if defaults.object(forKey: legacyKey) != nil {
            let migrated = SubtitleSync.migratedFromLegacy(
                defaults.double(forKey: legacyKey))
            defaults.set(migrated, forKey: key)
            defaults.removeObject(forKey: legacyKey)
            return migrated
        }
        return 0
    }

    func setSubtitleOffsetSeconds(_ seconds: Double, title: String) {
        defaults.set(SubtitleSync.clamped(seconds),
                     forKey: Self.subtitleOffsetKey(title: title))
    }

    private static func subtitleOffsetHash(title: String) -> UInt64 {
        var hash: UInt64 = 5381
        for scalar in title.trimmingCharacters(in: .whitespaces)
            .lowercased().unicodeScalars {
            hash = hash &* 33 &+ UInt64(scalar.value)
        }
        return hash
    }

    private static func subtitleOffsetKey(title: String) -> String {
        "subtitle_offset_v2_\(subtitleOffsetHash(title: title))"
    }

    private static func legacySubtitleOffsetKey(title: String) -> String {
        "subtitle_offset_\(subtitleOffsetHash(title: title))"
    }

    // MARK: - Keychain

    private func keychainQuery() -> [String: Any] {
        [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: keychainService,
            kSecAttrAccount as String: keychainAccount
        ]
    }

    private func keychainRead() -> String? {
        var query = keychainQuery()
        query[kSecReturnData as String] = true
        query[kSecMatchLimit as String] = kSecMatchLimitOne
        var item: CFTypeRef?
        guard SecItemCopyMatching(query as CFDictionary, &item) == errSecSuccess,
              let data = item as? Data else { return nil }
        return String(data: data, encoding: .utf8)
    }

    private func keychainWrite(_ secret: String) {
        keychainDelete()
        var query = keychainQuery()
        query[kSecValueData as String] = Data(secret.utf8)
        query[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlock
        SecItemAdd(query as CFDictionary, nil)
    }

    private func keychainDelete() {
        SecItemDelete(keychainQuery() as CFDictionary)
    }
}
