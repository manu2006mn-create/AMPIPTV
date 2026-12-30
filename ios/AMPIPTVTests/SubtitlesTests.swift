import XCTest
@testable import AMPIPTV

/// Sincronizarea traducerii externe: direcția decalajului, limitele
/// și memorarea per titlu. Offset pozitiv = traducerea apare mai
/// devreme (cazul Herbie: venea cu ~2–3s în urmă, deci +2,5s).
final class SubtitlesTests: XCTestCase {

    private let cues = [
        SubtitleCue(start: 10, end: 12, text: "Salut, Herbie!")
    ]

    func testPositiveOffsetShowsCueEarlier() {
        // Fără decalaj, la 7,5s replica (10–12s) nu a apărut încă.
        XCTAssertNil(WebVttParser.text(at: 7.5, offsetSeconds: 0, in: cues))
        // Cu +2,5s apare cu 2,5s mai devreme.
        XCTAssertEqual(
            WebVttParser.text(at: 7.5, offsetSeconds: 2.5, in: cues),
            "Salut, Herbie!")
        XCTAssertNil(WebVttParser.text(at: 7.4, offsetSeconds: 2.5, in: cues))
        XCTAssertNil(WebVttParser.text(at: 9.5, offsetSeconds: 2.5, in: cues))
    }

    func testNegativeOffsetShowsCueLater() {
        // Cu −2,5s replica 10–12s se vede la 12,5–14,5s.
        XCTAssertNil(WebVttParser.text(at: 11, offsetSeconds: -2.5, in: cues))
        XCTAssertEqual(
            WebVttParser.text(at: 12.5, offsetSeconds: -2.5, in: cues),
            "Salut, Herbie!")
        XCTAssertEqual(
            WebVttParser.text(at: 14.4, offsetSeconds: -2.5, in: cues),
            "Salut, Herbie!")
        XCTAssertNil(WebVttParser.text(at: 14.5, offsetSeconds: -2.5, in: cues))
    }

    func testClampAndLabel() {
        XCTAssertEqual(SubtitleSync.clamped(99), 10)
        XCTAssertEqual(SubtitleSync.clamped(-99), -10)
        XCTAssertEqual(SubtitleSync.clamped(2.5), 2.5)
        XCTAssertEqual(SubtitleSync.stepSeconds, 0.5)
        XCTAssertEqual(SubtitleSync.label(for: 2.5), "+2,5 s (mai devreme)")
        XCTAssertEqual(SubtitleSync.label(for: -2.5), "−2,5 s (mai târziu)")
        XCTAssertEqual(SubtitleSync.label(for: 0), "0 s (fără decalaj)")
        XCTAssertEqual(SubtitleSync.label(for: 10), "+10 s (mai devreme)")
        XCTAssertEqual(SubtitleSync.label(for: -10), "−10 s (mai târziu)")
    }

    func testEarlierButtonFiveTimesReachesPlusTwoPointFive() {
        var offset = 0.0
        for _ in 1...5 { offset = SubtitleSync.earlier(from: offset) }
        XCTAssertEqual(offset, 2.5)
        XCTAssertEqual(SubtitleSync.label(for: offset),
                       "+2,5 s (mai devreme)")
        // Replica 10–12s apare la 7,5s, cu 2,5s mai devreme.
        XCTAssertEqual(
            WebVttParser.text(at: 7.5, offsetSeconds: offset, in: cues),
            "Salut, Herbie!")
        var later = 0.0
        for _ in 1...5 { later = SubtitleSync.later(from: later) }
        XCTAssertEqual(later, -2.5)
        // Migrarea păstrează sensul valorii salvate corect afișate.
        XCTAssertEqual(SubtitleSync.migratedFromLegacy(2), 2)
        XCTAssertEqual(SubtitleSync.migratedFromLegacy(-2.5), -2.5)
    }

    func testOffsetStoredPerTitleWithDefaultZero() {
        let title = "Film test sincronizare \(UUID().uuidString)"
        let other = "Alt film test \(UUID().uuidString)"
        // Implicit 0 pentru un titlu nereglat vreodată.
        XCTAssertEqual(Store.shared.subtitleOffsetSeconds(title: title), 0)
        Store.shared.setSubtitleOffsetSeconds(2.5, title: title)
        XCTAssertEqual(Store.shared.subtitleOffsetSeconds(title: title), 2.5)
        // Alt titlu nu moștenește reglajul.
        XCTAssertEqual(Store.shared.subtitleOffsetSeconds(title: other), 0)
        // Peste limită se taie la ±10s; resetarea revine la 0.
        Store.shared.setSubtitleOffsetSeconds(99, title: title)
        XCTAssertEqual(Store.shared.subtitleOffsetSeconds(title: title), 10)
        Store.shared.setSubtitleOffsetSeconds(0, title: title)
        XCTAssertEqual(Store.shared.subtitleOffsetSeconds(title: title), 0)
    }
}
