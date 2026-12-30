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
                })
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
