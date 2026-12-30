import Compression
import Foundation

/// Un program din ghidul TV (XMLTV).
struct EpgProgramme: Identifiable, Hashable {
    let channelId: String
    let start: Date
    let stop: Date
    let title: String
    let description: String?

    var id: String { "\(channelId)|\(start.timeIntervalSince1970)|\(title)" }

    func isNow(_ now: Date) -> Bool { now >= start && now < stop }

    /// Fracția scursă din program (0...1), pentru bara de progres.
    func progress(_ now: Date) -> Double {
        let span = stop.timeIntervalSince(start)
        guard span > 0 else { return 0 }
        return min(1, max(0, now.timeIntervalSince(start) / span))
    }
}

/// Index EPG în memorie: programe pe canal XMLTV, sortate, plus hărți de
/// potrivire (id exact, id/nume normalizat) către canalele din playlist.
struct EpgIndex {
    let programmesByChannel: [String: [EpgProgramme]]
    let channelIdByExact: [String: String]
    let channelIdByNormalized: [String: String]
    let channelCount: Int
    let programmeCount: Int

    func channelId(for channel: Channel) -> String? {
        if let tvgId = channel.tvgId?.trimmingCharacters(in: .whitespaces),
           !tvgId.isEmpty,
           let exact = channelIdByExact[tvgId.lowercased()] {
            return exact
        }
        let keys = [channel.tvgId.map(Epg.normalize),
                    Epg.normalize(channel.name)].compactMap { $0 }
        for key in keys where !key.isEmpty {
            if let match = channelIdByNormalized[key] { return match }
        }
        return nil
    }

    func programmes(for channel: Channel) -> [EpgProgramme] {
        guard let id = channelId(for: channel) else { return [] }
        return programmesByChannel[id] ?? []
    }

    func nowProgramme(for channel: Channel, now: Date = Date()) -> EpgProgramme? {
        programmes(for: channel).first { $0.isNow(now) }
    }

    func nextProgramme(for channel: Channel, now: Date = Date()) -> EpgProgramme? {
        programmes(for: channel).first { $0.start > now }
    }

    func programmes(for channel: Channel, between from: Date, and to: Date) -> [EpgProgramme] {
        programmes(for: channel).filter { $0.stop > from && $0.start < to }
    }
}

/// EPG real XMLTV, ca în aplicația Android.
///
/// Sursa, în ordine:
/// 1. antetul playlistului M3U (`url-tvg` / `x-tvg-url` / `tvg-url` din
///    `#EXTM3U`), dacă administratorul a pus unul în lista din panou;
/// 2. altfel ghidul public gratuit pentru România de la epgshare01
///    (proiect comunitar, fișier XMLTV .gz regenerat zilnic):
///    https://epgshare01.online/epgshare01/epg_ripper_RO1.xml.gz
///    Verificat la 2026-12-29: răspunde 200, ~370 de canale românești.
///    Ghidurile gata făcute iptv-org nu mai sunt publicate din 2023 (404),
///    deci nu sunt folosite. Fără credențiale, fără surse piratate.
///
/// Parsarea e un scaner XML pe octeți (rapid pe fișiere de zeci de MB),
/// ține doar programele din fereastra [-12h, +72h] față de acum.
enum Epg {

    static let fallbackURL =
        "https://epgshare01.online/epgshare01/epg_ripper_RO1.xml.gz"
    static let fallbackName = "ghid public epgshare01 (România)"
    static let playlistSourceName = "ghidul din playlist (url-tvg)"

    /// Reîmprospătare la pornire dacă ghidul salvat e mai vechi de atât.
    static let maxAge: TimeInterval = 6 * 60 * 60

    static func sources(forPlaylist content: String?) -> [String] {
        let fromPlaylist = content.map(M3uParser.epgUrls) ?? []
        return fromPlaylist.isEmpty ? [fallbackURL] : fromPlaylist
    }

    static func sourceName(_ url: String) -> String {
        url == fallbackURL ? fallbackName : playlistSourceName
    }

    /// Normalizare pentru potrivire: fără diacritice/majuscule/punctuație,
    /// fără sufix de țară (.ro etc.) și fără sufixe HD/UHD/FHD/SD/4K.
    static func normalize(_ raw: String) -> String {
        var s = raw.trimmingCharacters(in: .whitespaces).lowercased()
        s = s.replacingOccurrences(of: "&amp;", with: " and ")
            .replacingOccurrences(of: "&", with: " and ")
        if s.count > 3, s.dropLast(2).last == ".",
           s.suffix(2).allSatisfy({ $0.isLetter }) {
            s = String(s.dropLast(3))
        }
        let folded = s.folding(options: .diacriticInsensitive,
                               locale: Locale(identifier: "ro"))
        var result = String(folded.unicodeScalars.filter {
            CharacterSet.alphanumerics.contains($0) && $0.isASCII
        }.map(Character.init))
        var changed = true
        while changed {
            changed = false
            for suffix in ["uhd", "fhd", "hd", "sd", "4k"] {
                if result.hasSuffix(suffix), result.count > suffix.count + 2 {
                    result = String(result.dropLast(suffix.count))
                    changed = true
                }
            }
        }
        return result
    }

    /// Ora XMLTV: „20261229150000 -0600”, fără offset (UTC) sau scurtă.
    static func parseXmltvTime(_ raw: String?) -> Date? {
        guard let raw, !raw.isEmpty else { return nil }
        let parts = raw.split(separator: " ")
        guard let first = parts.first else { return nil }
        let digits = first.filter { $0.isNumber }
        guard digits.count >= 12 else { return nil }
        func num(_ from: Int, _ len: Int) -> Int? {
            let start = digits.index(digits.startIndex, offsetBy: from)
            let end = digits.index(start, offsetBy: len)
            return Int(digits[start..<end])
        }
        guard let year = num(0, 4), let month = num(4, 2), let day = num(6, 2),
              let hour = num(8, 2), let minute = num(10, 2) else { return nil }
        let second = digits.count >= 14 ? (num(12, 2) ?? 0) : 0
        guard (1...12).contains(month), (1...31).contains(day),
              (0...23).contains(hour), (0...59).contains(minute),
              (0...60).contains(second) else { return nil }

        var offsetMinutes = 0
        if parts.count > 1 {
            let offsetRaw = String(parts[1])
            let sign: Int
            if offsetRaw.hasPrefix("-") { sign = -1 }
            else if offsetRaw.hasPrefix("+") { sign = 1 }
            else { return nil }
            let offsetDigits = offsetRaw.dropFirst().filter { $0.isNumber }
            guard offsetDigits.count >= 3 else { return nil }
            let padded = String(repeating: "0", count: max(0, 4 - offsetDigits.count))
                + offsetDigits
            guard let oh = Int(padded.prefix(2)),
                  let om = Int(padded.suffix(2)) else { return nil }
            offsetMinutes = sign * (oh * 60 + om)
        }
        let days = daysFromCivil(year: year, month: month, day: day)
        let epoch = days * 86_400 + hour * 3600 + minute * 60 + second
            - offsetMinutes * 60
        return Date(timeIntervalSince1970: TimeInterval(epoch))
    }

    /// Zile de la 1970-01-01 (algoritmul civil al lui Howard Hinnant).
    static func daysFromCivil(year: Int, month: Int, day: Int) -> Int {
        var y = year
        if month <= 2 { y -= 1 }
        let era = (y >= 0 ? y : y - 399) / 400
        let yoe = y - era * 400
        let mp = (month + 9) % 12
        let doy = (153 * mp + 2) / 5 + day - 1
        let doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        return era * 146_097 + doe - 719_468
    }

    // MARK: - Parsare XMLTV

    static func parse(_ data: Data, now: Date = Date()) -> EpgIndex {
        let bytes = [UInt8](data)
        let windowStart = now.addingTimeInterval(-12 * 3600)
        let windowEnd = now.addingTimeInterval(72 * 3600)

        var displayNames: [String: [String]] = [:]
        var programmes: [String: [EpgProgramme]] = [:]

        var currentChannelId: String?
        var programmeChannel: String?
        var programmeStart: Date?
        var programmeStop: Date?
        var programmeTitle: String?
        var programmeDesc: String?
        var captureTag: String?
        var captureBytes: [UInt8] = []

        let lt: UInt8 = 0x3C // <
        let gt: UInt8 = 0x3E // >
        var i = 0
        let n = bytes.count
        while i < n {
            guard let tagStart = bytes[i...].firstIndex(of: lt) else { break }
            if captureTag != nil, tagStart > i {
                captureBytes.append(contentsOf: bytes[i..<tagStart])
            }
            // Comentarii și CDATA.
            if matches(bytes, at: tagStart, "<!--") {
                i = find(bytes, "-->", from: tagStart + 4).map { $0 + 3 } ?? n
                continue
            }
            if matches(bytes, at: tagStart, "<![CDATA[") {
                let end = find(bytes, "]]>", from: tagStart + 9) ?? n
                if captureTag != nil {
                    captureBytes.append(contentsOf: bytes[(tagStart + 9)..<end])
                }
                i = min(n, end + 3)
                continue
            }
            guard let tagEnd = findTagEnd(bytes, from: tagStart) else { break }
            let inside = String(decoding: bytes[(tagStart + 1)..<tagEnd], as: UTF8.self)
                .trimmingCharacters(in: .whitespacesAndNewlines)
            i = tagEnd + 1
            _ = gt
            if inside.isEmpty || inside.hasPrefix("?") || inside.hasPrefix("!") {
                continue
            }
            let closing = inside.hasPrefix("/")
            let selfClosing = !closing && inside.hasSuffix("/")
            var body = inside
            if closing { body.removeFirst() }
            if selfClosing { body.removeLast() }
            body = body.trimmingCharacters(in: .whitespaces)
            let tag = String(body.prefix { !$0.isWhitespace }).lowercased()
            let attrsText = String(body.dropFirst(tag.count))

            if closing {
                switch tag {
                case "display-name":
                    if let id = currentChannelId, captureTag == tag {
                        let name = decodeEntities(
                            String(decoding: captureBytes, as: UTF8.self))
                            .trimmingCharacters(in: .whitespacesAndNewlines)
                        if !name.isEmpty {
                            displayNames[id, default: []].append(name)
                        }
                    }
                    captureTag = nil
                case "title":
                    if captureTag == tag {
                        programmeTitle = decodeEntities(
                            String(decoding: captureBytes, as: UTF8.self))
                            .trimmingCharacters(in: .whitespacesAndNewlines)
                    }
                    captureTag = nil
                case "desc":
                    if captureTag == tag {
                        let desc = decodeEntities(
                            String(decoding: captureBytes, as: UTF8.self))
                            .trimmingCharacters(in: .whitespacesAndNewlines)
                        if !desc.isEmpty { programmeDesc = String(desc.prefix(400)) }
                    }
                    captureTag = nil
                case "channel":
                    currentChannelId = nil
                case "programme":
                    if let channelId = programmeChannel,
                       let start = programmeStart, let stop = programmeStop,
                       stop > start,
                       let title = programmeTitle, !title.isEmpty,
                       stop > windowStart, start < windowEnd {
                        programmes[channelId, default: []].append(EpgProgramme(
                            channelId: channelId, start: start, stop: stop,
                            title: title, description: programmeDesc))
                    }
                    programmeChannel = nil
                    programmeStart = nil
                    programmeStop = nil
                    programmeTitle = nil
                    programmeDesc = nil
                default:
                    break
                }
            } else {
                switch tag {
                case "channel":
                    currentChannelId = attribute(attrsText, "id").map(decodeEntities)
                    if selfClosing { currentChannelId = nil }
                case "programme":
                    programmeChannel = attribute(attrsText, "channel").map(decodeEntities)
                    programmeStart = parseXmltvTime(attribute(attrsText, "start"))
                    programmeStop = parseXmltvTime(attribute(attrsText, "stop"))
                    programmeTitle = nil
                    programmeDesc = nil
                    if selfClosing { programmeChannel = nil }
                case "display-name" where currentChannelId != nil && !selfClosing:
                    captureTag = tag
                    captureBytes = []
                case "title" where programmeChannel != nil && !selfClosing
                    && (programmeTitle ?? "").isEmpty:
                    captureTag = tag
                    captureBytes = []
                case "desc" where programmeChannel != nil && !selfClosing
                    && (programmeDesc ?? "").isEmpty:
                    captureTag = tag
                    captureBytes = []
                default:
                    break
                }
            }
        }

        let sorted = programmes.mapValues { $0.sorted { $0.start < $1.start } }
        var byExact: [String: String] = [:]
        var byNormalized: [String: String] = [:]
        let allIds = Set(sorted.keys).union(displayNames.keys)
        for id in allIds {
            if byExact[id.lowercased()] == nil { byExact[id.lowercased()] = id }
            let normalizedId = normalize(id)
            if !normalizedId.isEmpty, byNormalized[normalizedId] == nil {
                byNormalized[normalizedId] = id
            }
            for name in displayNames[id] ?? [] {
                let normalizedName = normalize(name)
                if !normalizedName.isEmpty, byNormalized[normalizedName] == nil {
                    byNormalized[normalizedName] = id
                }
            }
        }
        return EpgIndex(
            programmesByChannel: sorted,
            channelIdByExact: byExact,
            channelIdByNormalized: byNormalized,
            channelCount: allIds.count,
            programmeCount: sorted.values.reduce(0) { $0 + $1.count })
    }

    private static func matches(_ bytes: [UInt8], at index: Int, _ text: String) -> Bool {
        let pattern = [UInt8](text.utf8)
        guard index + pattern.count <= bytes.count else { return false }
        return Array(bytes[index..<(index + pattern.count)]) == pattern
    }

    private static func find(_ bytes: [UInt8], _ text: String, from: Int) -> Int? {
        let pattern = [UInt8](text.utf8)
        guard !pattern.isEmpty, from < bytes.count else { return nil }
        var i = from
        while i + pattern.count <= bytes.count {
            if bytes[i] == pattern[0],
               Array(bytes[i..<(i + pattern.count)]) == pattern {
                return i
            }
            i += 1
        }
        return nil
    }

    private static func findTagEnd(_ bytes: [UInt8], from: Int) -> Int? {
        var quote: UInt8?
        var i = from + 1
        while i < bytes.count {
            let c = bytes[i]
            if let q = quote {
                if c == q { quote = nil }
            } else if c == 0x22 || c == 0x27 { // " sau '
                quote = c
            } else if c == 0x3E { // >
                return i
            }
            i += 1
        }
        return nil
    }

    private static func attribute(_ attrsText: String, _ name: String) -> String? {
        var searchFrom = attrsText.startIndex
        while let range = attrsText.range(
            of: name, options: .caseInsensitive,
            range: searchFrom..<attrsText.endIndex) {
            let beforeOk = range.lowerBound == attrsText.startIndex
                || attrsText[attrsText.index(before: range.lowerBound)].isWhitespace
            var j = range.upperBound
            while j < attrsText.endIndex, attrsText[j].isWhitespace {
                j = attrsText.index(after: j)
            }
            if beforeOk, j < attrsText.endIndex, attrsText[j] == "=" {
                j = attrsText.index(after: j)
                while j < attrsText.endIndex, attrsText[j].isWhitespace {
                    j = attrsText.index(after: j)
                }
                guard j < attrsText.endIndex,
                      attrsText[j] == "\"" || attrsText[j] == "'" else { return nil }
                let quote = attrsText[j]
                let valueStart = attrsText.index(after: j)
                guard let valueEnd = attrsText[valueStart...].firstIndex(of: quote)
                else { return nil }
                return String(attrsText[valueStart..<valueEnd])
            }
            searchFrom = range.upperBound
        }
        return nil
    }

    static func decodeEntities(_ text: String) -> String {
        guard text.contains("&") else { return text }
        var result = ""
        result.reserveCapacity(text.count)
        var index = text.startIndex
        while index < text.endIndex {
            let c = text[index]
            if c == "&",
               let semi = text[index...].prefix(11).firstIndex(of: ";") {
                let entity = String(text[text.index(after: index)..<semi])
                let decoded: String?
                switch entity {
                case "amp": decoded = "&"
                case "lt": decoded = "<"
                case "gt": decoded = ">"
                case "quot": decoded = "\""
                case "apos": decoded = "'"
                default:
                    let code: UInt32?
                    if entity.lowercased().hasPrefix("#x") {
                        code = UInt32(entity.dropFirst(2), radix: 16)
                    } else if entity.hasPrefix("#") {
                        code = UInt32(entity.dropFirst())
                    } else {
                        code = nil
                    }
                    decoded = code.flatMap(UnicodeScalar.init).map(String.init)
                }
                if let decoded {
                    result += decoded
                    index = text.index(after: semi)
                    continue
                }
            }
            result.append(c)
            index = text.index(after: index)
        }
        return result
    }

    // MARK: - Gzip (fișierul public e .xml.gz; Foundation nu are gunzip)

    /// Decomprimă gzip prin cadrul Compression (deflate brut după antet).
    /// Întoarce datele ca atare dacă nu sunt gzip, nil la eroare.
    static func gunzipIfNeeded(_ data: Data) -> Data? {
        let bytes = [UInt8](data)
        guard bytes.count >= 2, bytes[0] == 0x1f, bytes[1] == 0x8b else {
            return data
        }
        guard bytes.count > 18 else { return nil }
        let flags = bytes[3]
        var index = 10
        if flags & 0x04 != 0 { // FEXTRA
            guard index + 2 <= bytes.count else { return nil }
            let extraLength = Int(bytes[index]) | (Int(bytes[index + 1]) << 8)
            index += 2 + extraLength
        }
        if flags & 0x08 != 0 { // FNAME
            while index < bytes.count, bytes[index] != 0 { index += 1 }
            index += 1
        }
        if flags & 0x10 != 0 { // FCOMMENT
            while index < bytes.count, bytes[index] != 0 { index += 1 }
            index += 1
        }
        if flags & 0x02 != 0 { index += 2 } // FHCRC
        guard index < bytes.count - 8 else { return nil }
        let payload = Array(bytes[index..<(bytes.count - 8)])

        var capacity = max(payload.count * 4, 1 << 20)
        let maxCapacity = 96 * 1024 * 1024
        while capacity <= maxCapacity {
            var destination = [UInt8](repeating: 0, count: capacity)
            let written = payload.withUnsafeBufferPointer { source in
                destination.withUnsafeMutableBufferPointer { dest in
                    compression_decode_buffer(
                        dest.baseAddress!, capacity,
                        source.baseAddress!, payload.count,
                        nil, COMPRESSION_ZLIB)
                }
            }
            if written > 0, written < capacity {
                return Data(destination.prefix(written))
            }
            if written == 0 { return nil }
            capacity *= 2
        }
        return nil
    }
}

/// Actualizare iOS: verificare de versiune + îndrumare spre iloader
/// (Import IPA; instalarea directă nu e posibilă fără App Store/TestFlight).
/// Mecanism ca la Android: `versionCode` (numărul de build) și
/// `versionName` cresc împreună cu `project.yml`, în același commit.
enum UpdateChecker {
    // Întâi fișierul din release (workflow pregătit), altfel cel din repo.
    static let versionURLs = [
        "https://github.com/manu2006mn-create/AMPIPTV/releases/download/ios-test/version-ios.json",
        "https://raw.githubusercontent.com/manu2006mn-create/AMPIPTV/main/ios/version-ios.json"
    ]
    static let releaseURL =
        "https://github.com/manu2006mn-create/AMPIPTV/releases/tag/ios-test"

    struct RemoteVersion: Equatable {
        let versionCode: Int
        let versionName: String
    }

    static func parseVersionJson(_ json: String) -> RemoteVersion? {
        func capture(_ pattern: String) -> String? {
            guard let regex = try? NSRegularExpression(pattern: pattern),
                  let match = regex.firstMatch(
                    in: json, range: NSRange(json.startIndex..., in: json)),
                  let range = Range(match.range(at: 1), in: json) else { return nil }
            return String(json[range])
        }
        guard let codeText = capture(#""versionCode"\s*:\s*(\d+)"#),
              let code = Int(codeText) else { return nil }
        let name = capture(#""versionName"\s*:\s*"([^"]*)""#) ?? codeText
        return RemoteVersion(versionCode: code,
                             versionName: name.isEmpty ? codeText : name)
    }

    static func isNewer(_ remote: RemoteVersion, installedBuild: Int,
                        installedVersionName: String = "") -> Bool {
        if installedBuild > 0 {
            return remote.versionCode > installedBuild
        }
        // Fără build citibil din Bundle, comparăm numele versiunii
        // numeric (1.2.6 nu trebuie să-și ofere singură actualizare).
        func parts(_ name: String) -> [Int] {
            name.split(separator: ".").map { Int($0) ?? 0 }
        }
        let remoteParts = parts(remote.versionName)
        let installedParts = parts(installedVersionName)
        for i in 0..<max(remoteParts.count, installedParts.count) {
            let r = i < remoteParts.count ? remoteParts[i] : 0
            let l = i < installedParts.count ? installedParts[i] : 0
            if r != l { return r > l }
        }
        return false
    }
}
