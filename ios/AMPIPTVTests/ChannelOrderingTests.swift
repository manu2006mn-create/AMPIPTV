import XCTest
@testable import AMPIPTV

/// Sortarea alfabetică în grupuri, cu Info fixat primul.
final class ChannelOrderingTests: XCTestCase {

    private func channel(_ name: String, group: String = "General",
                         section: ChannelSection = .live) -> Channel {
        Channel(name: name, url: "https://exemplu.ro/\(name).m3u8",
                group: group, logo: nil, tvgId: nil, section: section,
                userAgent: nil, referer: nil)
    }

    func testAlphabeticalRomanianWithInfoPinnedFirst() {
        let input = [
            channel("TVR 10"),
            channel("ștefan TV"),
            channel("Antena Stars"),
            channel("MANU-INFO"),
            channel("TVR 2"),
            channel("Atomic TV"),
            channel("Întâi TV"),
        ]
        let sorted = ChannelOrdering.sortedWithinGroup(input)
        XCTAssertEqual(sorted.map(\.name), [
            "MANU-INFO",
            "Antena Stars",
            "Atomic TV",
            "Întâi TV",
            "ștefan TV",
            "TVR 2",
            "TVR 10",
        ])
    }

    func testPlainInfoAlsoPinned() {
        let sorted = ChannelOrdering.sortedWithinGroup([
            channel("Zebra TV"),
            channel("Info"),
            channel("Alfa TV"),
        ])
        XCTAssertEqual(sorted.map(\.name),
                       ["Info", "Alfa TV", "Zebra TV"])
    }

    func testCatalogTitlesKeepTheirPlaces() {
        let film = channel("Zebra Film", group: "Filme",
                           section: .movies)
        let input = [
            channel("Zebra TV"),
            film,
            channel("Alfa TV"),
        ]
        let sorted = ChannelOrdering.sortedWithinGroup(input)
        XCTAssertEqual(sorted.map(\.name),
                       ["Alfa TV", "Zebra Film", "Zebra TV"])
    }
}
