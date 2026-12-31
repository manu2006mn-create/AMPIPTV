import Foundation

enum ChannelSection: String, CaseIterable {
    case live, movies, series

    var title: String {
        switch self {
        case .live: return "TV în direct"
        case .movies: return "Filme"
        case .series: return "Seriale"
        }
    }

    var systemImage: String {
        switch self {
        case .live: return "tv"
        case .movies: return "film"
        case .series: return "play.rectangle.on.rectangle"
        }
    }
}

struct Channel: Identifiable, Hashable {
    let name: String
    let url: String
    let group: String
    let logo: String?
    let tvgId: String?
    let section: ChannelSection
    let userAgent: String?
    let referer: String?
    /// Subtitrare externă (WebVTT) din atributul `subtitles="..."` sau
    /// din `#EXTVLCOPT:sub-file=...`, pentru filmele din catalog.
    var subtitleUrl: String? = nil
    /// Canal virtual 24/7 (episoade în buclă de pe serverul nostru):
    /// la finalul episodului aplicația reîncarcă același URL și
    /// serverul dă episodul următor. Filmele nu au acest marcaj.
    var isVirtualChannel: Bool = false

    var id: String { favoriteKey }

    /// Cheie stabilă pentru favorite (hash determinist, nu depinde doar de tvg-id).
    var favoriteKey: String {
        var hash: UInt64 = 0xcbf29ce484222325
        for byte in (name.lowercased() + "|" + url).utf8 {
            hash ^= UInt64(byte)
            hash = hash &* 0x100000001b3
        }
        return String(hash, radix: 16)
    }
}

/// Parser M3U echivalent celui din aplicația Android:
/// - atribute #EXTINF: tvg-id, tvg-name, tvg-logo, group-title, subtitles
///   (cu/fără ghilimele)
/// - numele canalului: după prima virgulă aflată în afara ghilimelelor
/// - #EXTGRP ca grup implicit, #EXTVLCOPT pentru User-Agent/Referer și
///   sub-file (subtitrare externă)
/// - ordinea din playlist este păstrată
enum M3uParser {

    static func parse(_ content: String) -> [Channel] {
        var channels: [Channel] = []
        var pendingAttrs: [String: String] = [:]
        var pendingName: String?
        var pendingGroup: String?
        var pendingUserAgent: String?
        var pendingReferer: String?
        var pendingSubtitleUrl: String?
        var hasPending = false

        for rawLine in content.components(separatedBy: .newlines) {
            var line = rawLine.trimmingCharacters(in: .whitespaces)
            if line.hasPrefix("\u{FEFF}") { line.removeFirst() }
            if line.isEmpty { continue }
            let lower = line.lowercased()

            if lower.hasPrefix("#extinf") {
                let rest = line.firstIndex(of: ":").map { String(line[line.index(after: $0)...]) } ?? ""
                let comma = commaOutsideQuotes(rest)
                let head: String
                if let comma {
                    head = String(rest[..<comma])
                    pendingName = String(rest[rest.index(after: comma)...])
                        .trimmingCharacters(in: .whitespaces)
                } else {
                    head = rest
                    pendingName = nil
                }
                pendingAttrs = parseAttributes(head)
                pendingGroup = nil
                pendingUserAgent = nil
                pendingReferer = nil
                pendingSubtitleUrl = nil
                hasPending = true
            } else if lower.hasPrefix("#extgrp:") {
                pendingGroup = String(line.dropFirst("#EXTGRP:".count))
                    .trimmingCharacters(in: .whitespaces)
            } else if lower.hasPrefix("#extvlcopt:") {
                let opt = String(line.dropFirst("#EXTVLCOPT:".count))
                    .trimmingCharacters(in: .whitespaces)
                let parts = opt.split(separator: "=", maxSplits: 1)
                if parts.count == 2 {
                    let key = parts[0].trimmingCharacters(in: .whitespaces).lowercased()
                    let value = parts[1].trimmingCharacters(in: .whitespaces)
                    if key == "http-user-agent" { pendingUserAgent = value }
                    if key == "http-referrer" || key == "http-referer" { pendingReferer = value }
                    if key == "sub-file" { pendingSubtitleUrl = value }
                }
            } else if line.hasPrefix("#") {
                continue
            } else {
                let url = line
                if !hasPending {
                    let derived = url.split(separator: "/").last
                        .map { String($0.split(separator: "?").first ?? "") } ?? ""
                    channels.append(makeChannel(
                        name: derived.isEmpty ? "Canal" : derived,
                        url: url, attrs: [:], group: nil,
                        userAgent: nil, referer: nil, subtitleUrl: nil))
                } else {
                    let name = [pendingName, pendingAttrs["tvg-name"]]
                        .compactMap { $0 }
                        .first { !$0.isEmpty } ?? "Canal"
                    channels.append(makeChannel(
                        name: name, url: url, attrs: pendingAttrs,
                        group: pendingGroup,
                        userAgent: pendingUserAgent, referer: pendingReferer,
                        subtitleUrl: pendingSubtitleUrl))
                }
                hasPending = false
                pendingAttrs = [:]
                pendingName = nil
                pendingGroup = nil
                pendingUserAgent = nil
                pendingReferer = nil
                pendingSubtitleUrl = nil
            }
        }
        return channels
    }

    private static func makeChannel(name: String, url: String, attrs: [String: String],
                                    group: String?, userAgent: String?,
                                    referer: String?,
                                    subtitleUrl: String?) -> Channel {
        let finalGroup = [attrs["group-title"], group]
            .compactMap { $0 }
            .first { !$0.isEmpty } ?? "General"
        return Channel(
            name: name,
            url: url,
            group: finalGroup,
            logo: attrs["tvg-logo"].flatMap { $0.isEmpty ? nil : $0 },
            tvgId: attrs["tvg-id"].flatMap { $0.isEmpty ? nil : $0 },
            section: classify(name: name, group: finalGroup, url: url),
            userAgent: userAgent,
            referer: referer,
            // Atributul din #EXTINF are prioritate; #EXTVLCOPT:sub-file
            // e rezerva. Doar adrese http(s).
            subtitleUrl: [attrs["subtitles"], attrs["subtitle"], subtitleUrl]
                .compactMap { $0?.trimmingCharacters(in: .whitespaces) }
                .first {
                    $0.lowercased().hasPrefix("http://")
                        || $0.lowercased().hasPrefix("https://")
                },
            // Marcaj explicit din playlist (amp-virtual="1") sau ruta
            // cunoscută a canalelor virtuale de pe server: /canal/<id>.
            isVirtualChannel: ["1", "true", "yes", "da"].contains(
                (attrs["amp-virtual"] ?? "")
                    .trimmingCharacters(in: .whitespaces).lowercased())
                || isVirtualChannelURL(url))
    }

    /// Separare Live / Filme / Seriale după grup, nume și extensie.
    static func classify(name: String, group: String, url: String) -> ChannelSection {
        let g = group.lowercased()
        let n = name.lowercased()
        let path = url.split(separator: "?").first.map(String.init)?.lowercased() ?? ""
        let isVodFile = [".mp4", ".mkv", ".avi", ".mov", ".wmv"].contains { path.hasSuffix($0) }
        let seriesWords = ["seriale", "series", "serial", "sezon", "season"]
        let movieWords = ["filme", "movies", "movie", "film", "vod", "cinema"]

        if name.range(of: #"\bS\d{1,2}\s?E\d{1,3}\b"#,
                      options: [.regularExpression, .caseInsensitive]) != nil {
            return .series
        }
        if seriesWords.contains(where: { g.contains($0) }) { return .series }
        if movieWords.contains(where: { g.contains($0) }) { return .movies }
        if isVodFile {
            return seriesWords.contains(where: { n.contains($0) }) ? .series : .movies
        }
        return .live
    }

    /// Adresele ghidului TV (XMLTV) din antetul `#EXTM3U`:
    /// `url-tvg`, `x-tvg-url` sau `tvg-url`, eventual mai multe separate
    /// prin virgulă. Doar http(s), în ordine, fără duplicate.
    static func epgUrls(_ content: String) -> [String] {
        for rawLine in content.components(separatedBy: .newlines) {
            var line = rawLine.trimmingCharacters(in: .whitespaces)
            if line.hasPrefix("\u{FEFF}") { line.removeFirst() }
            if line.isEmpty { continue }
            guard line.lowercased().hasPrefix("#extm3u") else { return [] }
            let attrs = parseAttributes(line)
            guard let raw = attrs["url-tvg"] ?? attrs["x-tvg-url"] ?? attrs["tvg-url"]
            else { return [] }
            var seen = Set<String>()
            return raw.split(separator: ",")
                .map { $0.trimmingCharacters(in: .whitespaces) }
                .filter {
                    ($0.lowercased().hasPrefix("http://")
                        || $0.lowercased().hasPrefix("https://"))
                        && seen.insert($0).inserted
                }
        }
        return []
    }

    private static func parseAttributes(_ head: String) -> [String: String] {
        var attrs: [String: String] = [:]
        let pattern = #"([\w-]+)\s*=\s*(?:"([^"]*)"|([^\s,]+))"#
        guard let regex = try? NSRegularExpression(pattern: pattern) else { return attrs }
        let range = NSRange(head.startIndex..., in: head)
        for match in regex.matches(in: head, range: range) {
            func group(_ i: Int) -> String {
                guard let r = Range(match.range(at: i), in: head) else { return "" }
                return String(head[r])
            }
            let quoted = group(2)
            attrs[group(1).lowercased()] = quoted.isEmpty ? group(3) : quoted
        }
        return attrs
    }

    private static func commaOutsideQuotes(_ s: String) -> String.Index? {
        var inQuotes = false
        for index in s.indices {
            switch s[index] {
            case "\"": inQuotes.toggle()
            case ",": if !inQuotes { return index }
            default: break
            }
        }
        return nil
    }
}


/// Logica pură pentru canalele virtuale 24/7 (testabilă unitar):
/// recunoașterea URL-ului de canal și decizia la finalul episodului.
enum VirtualChannelLogic {

    /// Sub atâtea secunde redate, un „final” e suspect (buclă de eroare).
    static let quickEndSeconds: Double = 60
    /// Câte finaluri rapide consecutive tolerăm înainte de eroare.
    static let maxQuickEnds = 3

    enum EndAction: Equatable {
        case reloadNextEpisode
        case stop
        case showError
    }

    /// URL de canal virtual 24/7: http(s) cu calea /canal/<id>.
    static func isVirtualChannelURL(_ url: String) -> Bool {
        guard let parsed = URL(string: url.trimmingCharacters(
                in: .whitespaces)),
              let scheme = parsed.scheme?.lowercased(),
              scheme == "http" || scheme == "https" else { return false }
        return parsed.path.range(
            of: #"^/canal/[a-z0-9-]+(\.m3u8)?$"#,
            options: [.regularExpression, .caseInsensitive]) != nil
    }

    /// Secunda de pornire în fișier din răspunsul JSON al canalului
    /// virtual (intro sărit + offsetul curent din program), sau nil
    /// dacă răspunsul nu e valid. Aplicația face seek aici, pentru
    /// că fragmentul #t din redirect nu e respectat de AVPlayer.
    static func startOffsetSeconds(fromJSON data: Data) -> Double? {
        guard let object = try? JSONSerialization.jsonObject(with: data)
                as? [String: Any],
              let now = object["acum"] as? [String: Any],
              let offset = (now["offsetSecunde"] as? NSNumber)?.doubleValue,
              offset.isFinite, offset >= 0, offset <= 86_400
        else { return nil }
        return offset
    }

    /// Secunda din fișier la care se trece la episodul următor
    /// (înainte de genericul de final sărit), din JSON-ul canalului.
    static func playbackEndSeconds(fromJSON data: Data) -> Double? {
        guard let object = try? JSONSerialization.jsonObject(with: data)
                as? [String: Any],
              let now = object["acum"] as? [String: Any],
              let end = (now["sfarsitRedareSecunde"] as? NSNumber)?
                .doubleValue,
              end.isFinite, end > 0, end <= 86_400
        else { return nil }
        return end
    }

    /// Momentul programat la care se termină episodul curent
    /// (câmpul `sfarsit` din JSON). La trecerea automată cerem
    /// serverului programul de la acest moment + 1s, ca să dea
    /// episodul următor — altfel, cu genericul de final sărit
    /// (ex. Simsala 30s), reîncărcarea cu „acum” ar da tot episodul
    /// vechi, seek aproape de final și avans din nou: buclă de
    /// reîncărcări care se vede ca blocare la finalul episodului.
    static func episodeEndDate(fromJSON data: Data) -> Date? {
        guard let object = try? JSONSerialization.jsonObject(with: data)
                as? [String: Any],
              let now = object["acum"] as? [String: Any],
              let stamp = now["sfarsit"] as? String
        else { return nil }
        return ISO8601DateFormatter().date(from: stamp)
    }

    /// URL-ul canalului virtual pentru un moment dat din program
    /// (parametrul `la`, respectat de server și la redirect, și la
    /// JSON): episodul de la acel moment, nu cel de acum.
    static func channelURL(_ url: String, at date: Date) -> String {
        let separator = url.contains("?") ? "&" : "?"
        let stamp = ISO8601DateFormatter().string(from: date)
        let encoded = stamp.addingPercentEncoding(
            withAllowedCharacters: .urlQueryAllowed) ?? stamp
        return url + separator + "la=" + encoded
    }

    /// Buffer înainte preferat (secunde). Canalul virtual e un
    /// fișier MP4 redat de la un offset, nu un flux live: cu
    /// bufferul mic de live (2s) redarea se bloca la orice
    /// fluctuație de rețea, mai ales pe date mobile.
    static func forwardBufferSeconds(isVirtualChannel: Bool,
                                     section: ChannelSection) -> Double {
        if isVirtualChannel { return 10 }
        return section == .live ? 2 : 5
    }

    /// A ajuns redarea la finalul efectiv al episodului virtual?
    static func shouldAdvance(positionSeconds: Double,
                              endSeconds: Double?) -> Bool {
        guard let endSeconds, endSeconds > 0 else { return false }
        return positionSeconds >= endSeconds - 1
    }

    /// Decizia la finalul redării. Episodul normal reîncarcă URL-ul
    /// canalului și serverul dă episodul următor; filmele și canalele
    /// obișnuite se opresc ca înainte. Finalurile suspect de rapide
    /// sunt numărate: după `maxQuickEnds` consecutive arătăm eroarea
    /// cu Reîncearcă, nu învârtim la nesfârșit.
    /// Întoarce acțiunea și noul contor de finaluri rapide.
    static func endAction(isVirtualChannel: Bool,
                          playedSeconds: Double,
                          quickEndCount: Int) -> (EndAction, Int) {
        guard isVirtualChannel else { return (.stop, 0) }
        if playedSeconds >= quickEndSeconds {
            return (.reloadNextEpisode, 0)
        }
        let next = quickEndCount + 1
        return next > maxQuickEnds
            ? (.showError, next)
            : (.reloadNextEpisode, next)
    }
}

extension M3uParser {
    static func isVirtualChannelURL(_ url: String) -> Bool {
        VirtualChannelLogic.isVirtualChannelURL(url)
    }
}
