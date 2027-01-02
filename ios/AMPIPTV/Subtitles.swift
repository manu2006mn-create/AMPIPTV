import Foundation

/// O replică de subtitrare externă, cu timpii în secunde de la
/// începutul filmului.
struct SubtitleCue: Equatable {
    let start: TimeInterval
    let end: TimeInterval
    let text: String
}

/// Parser WebVTT minimal, fără dependențe: AVPlayer nu încarcă simplu
/// o subtitrare VTT externă la un MP4, așa că o descărcăm noi de la
/// adresa protejată din playlist și o afișăm ca overlay sincronizat
/// cu timpul playerului. Acceptă și timpi în format SRT (virgulă),
/// în caz că serverul trimite vreodată SRT neconvertit.
enum WebVttParser {

    static func parse(_ content: String) -> [SubtitleCue] {
        var cues: [SubtitleCue] = []
        // Blocurile sunt separate prin linii goale.
        let normalized = content
            .replacingOccurrences(of: "\r\n", with: "\n")
            .replacingOccurrences(of: "\r", with: "\n")
        for block in normalized.components(separatedBy: "\n\n") {
            let lines = block.components(separatedBy: "\n")
                .map { $0.trimmingCharacters(in: .whitespaces) }
                .filter { !$0.isEmpty }
            guard let first = lines.first else { continue }
            let upper = first.uppercased()
            // Antet și blocuri de metadate: nu sunt replici.
            if upper.hasPrefix("WEBVTT") || upper.hasPrefix("NOTE")
                || upper.hasPrefix("STYLE") || upper.hasPrefix("REGION") {
                continue
            }
            // Linia de timp poate fi prima sau a doua (după id-ul replicii).
            guard let timingIndex = lines.firstIndex(where: {
                $0.contains("-->")
            }), let times = parseTiming(lines[timingIndex]) else {
                continue
            }
            let textLines = lines[(timingIndex + 1)...]
                .map(cleanText)
                .filter { !$0.isEmpty }
            guard !textLines.isEmpty, times.end > times.start else { continue }
            cues.append(SubtitleCue(start: times.start, end: times.end,
                                    text: textLines.joined(separator: "\n")))
        }
        return cues.sorted { $0.start < $1.start }
    }

    /// Textul replicii active la timpul dat, sau nil între replici.
    /// Căutare binară: se cheamă de câteva ori pe secundă.
    static func text(at seconds: TimeInterval,
                     in cues: [SubtitleCue]) -> String? {
        guard seconds >= 0, !cues.isEmpty else { return nil }
        var low = 0
        var high = cues.count - 1
        var candidate: SubtitleCue?
        while low <= high {
            let mid = (low + high) / 2
            if cues[mid].start <= seconds {
                candidate = cues[mid]
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        guard let candidate, seconds < candidate.end else { return nil }
        return candidate.text
    }

    /// Replica activă ținând cont de reglajul de sincronizare:
    /// offset pozitiv = traducerea apare mai devreme (căutăm replica
    /// de la timpul curent + decalaj), negativ = mai târziu.
    static func text(at seconds: TimeInterval, offsetSeconds: Double,
                     in cues: [SubtitleCue]) -> String? {
        text(at: seconds + SubtitleSync.clamped(offsetSeconds), in: cues)
    }

    private static func parseTiming(
        _ line: String
    ) -> (start: TimeInterval, end: TimeInterval)? {
        let parts = line.components(separatedBy: "-->")
        guard parts.count == 2,
              let start = parseTimestamp(parts[0]),
              // După timpul de sfârșit pot urma setări de poziție VTT.
              let end = parseTimestamp(
                parts[1].split(separator: " ").first.map(String.init)
                    ?? parts[1])
        else { return nil }
        return (start, end)
    }

    /// `HH:MM:SS.mmm` sau `MM:SS.mmm` (virgula SRT e acceptată).
    private static func parseTimestamp(_ raw: String) -> TimeInterval? {
        let value = raw.trimmingCharacters(in: .whitespaces)
            .replacingOccurrences(of: ",", with: ".")
        let pieces = value.split(separator: ":")
        guard pieces.count == 2 || pieces.count == 3 else { return nil }
        var total: TimeInterval = 0
        for (index, piece) in pieces.enumerated() {
            guard let number = Double(piece) else { return nil }
            if index == pieces.count - 1 {
                total += number
            } else {
                total = (total + number) * 60
            }
        }
        return total
    }

    /// Scoate marcajele VTT/HTML (`<i>`, `<c.ro>`, timestamp-uri inline)
    /// și decodează entitățile uzuale.
    private static func cleanText(_ line: String) -> String {
        var text = line
        while let open = text.firstIndex(of: "<"),
              let close = text[open...].firstIndex(of: ">") {
            text.removeSubrange(open...close)
        }
        return text
            .replacingOccurrences(of: "&nbsp;", with: " ")
            .replacingOccurrences(of: "&lt;", with: "<")
            .replacingOccurrences(of: "&gt;", with: ">")
            .replacingOccurrences(of: "&quot;", with: "\"")
            .replacingOccurrences(of: "&#39;", with: "'")
            .replacingOccurrences(of: "&amp;", with: "&")
            .trimmingCharacters(in: .whitespaces)
    }
}

/// Reglajul de sincronizare a traducerii externe, ca pe Android:
/// pași de 0,5s, interval −10s…+10s, implicit 0. Pozitiv =
/// traducerea apare mai devreme, negativ = mai târziu.
enum SubtitleSync {
    static let minimumSeconds: Double = -10
    static let maximumSeconds: Double = 10
    static let stepSeconds: Double = 0.5

    static func clamped(_ seconds: Double) -> Double {
        min(maximumSeconds, max(minimumSeconds, seconds))
    }

    /// „Mai devreme” CREȘTE offset-ul: 0 → +0,5 → … → +2,5 după
    /// 5 apăsări, iar replica apare cu 2,5s mai devreme.
    static func earlier(from current: Double) -> Double {
        clamped(current + stepSeconds)
    }

    /// „Mai târziu” SCADE offset-ul spre negativ.
    static func later(from current: Double) -> Double {
        clamped(current - stepSeconds)
    }

    /// Valorile deja salvate și afișate corect se păstrează ca atare
    /// la migrare (+2 = mai devreme rămâne +2, fără inversare).
    static func migratedFromLegacy(_ saved: Double) -> Double {
        clamped(saved)
    }

    /// Eticheta reglajului, cu direcția clară pentru utilizator.
    static func label(for seconds: Double) -> String {
        let value = clamped(seconds)
        let formatted = String(format: "%+.1f", value)
            .replacingOccurrences(of: ".0", with: "")
            .replacingOccurrences(of: ".", with: ",")
            .replacingOccurrences(of: "-", with: "−")
        if value > 0 { return "\(formatted) s (mai devreme)" }
        if value < 0 { return "\(formatted) s (mai târziu)" }
        return "0 s (fără decalaj)"
    }
}

/// Scrie cue-urile ca WebVTT pentru pista nativă legible din
/// compoziție (aceea apare și în PiP, spre deosebire de overlay).
/// Offset pozitiv = mai devreme, deci timpii nativi se mută înapoi.
enum WebVttWriter {
    static func make(cues: [SubtitleCue], offsetSeconds: Double) -> String {
        var out = "WEBVTT\n\n"
        for cue in cues {
            let start = max(0, cue.start - offsetSeconds)
            let end = max(start + 0.1, cue.end - offsetSeconds)
            out += "\(timestamp(start)) --> \(timestamp(end))\n"
            out += cue.text + "\n\n"
        }
        return out
    }
    static func timestamp(_ seconds: Double) -> String {
        let total = max(0, seconds)
        let h = Int(total) / 3600
        let m = (Int(total) % 3600) / 60
        let s = total - Double(h * 3600 + m * 60)
        return String(format: "%02d:%02d:%06.3f", h, m, s)
    }
}
