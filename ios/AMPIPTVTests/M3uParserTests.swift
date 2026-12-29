import XCTest
@testable import AMPIPTV

final class M3uParserTests: XCTestCase {

    func testParseAttributesAndNameWithComma() {
        let content = """
        #EXTM3U
        #EXTINF:-1 tvg-id="protv.ro" tvg-name="Pro TV" tvg-logo="https://exemplu.ro/logo.png" group-title="Romania, HD",Pro TV HD
        https://exemplu.ro/protv.m3u8
        """
        let channels = M3uParser.parse(content)
        XCTAssertEqual(channels.count, 1)
        XCTAssertEqual(channels[0].name, "Pro TV HD")
        XCTAssertEqual(channels[0].tvgId, "protv.ro")
        XCTAssertEqual(channels[0].logo, "https://exemplu.ro/logo.png")
        XCTAssertEqual(channels[0].group, "Romania, HD")
        XCTAssertEqual(channels[0].section, .live)
    }

    func testOrderPreservedAndExtGrpAndVlcOpt() {
        let content = """
        #EXTM3U
        #EXTINF:-1 group-title="Sport",Canal Unu
        https://exemplu.ro/unu.m3u8
        #EXTINF:-1,Canal Doi
        #EXTGRP:Stiri
        #EXTVLCOPT:http-user-agent=AgentTest/1.0
        #EXTVLCOPT:http-referrer=https://exemplu.ro/
        https://exemplu.ro/doi.m3u8
        """
        let channels = M3uParser.parse(content)
        XCTAssertEqual(channels.map(\.name), ["Canal Unu", "Canal Doi"])
        XCTAssertEqual(channels[1].group, "Stiri")
        XCTAssertEqual(channels[1].userAgent, "AgentTest/1.0")
        XCTAssertEqual(channels[1].referer, "https://exemplu.ro/")
    }

    func testClassifyMoviesAndSeries() {
        let content = """
        #EXTM3U
        #EXTINF:-1 group-title="Filme Actiune",Film Test (2024)
        https://exemplu.ro/film.mp4
        #EXTINF:-1 group-title="General",Serial Test S01E03
        https://exemplu.ro/episod.m3u8
        #EXTINF:-1 group-title="VOD",Alt Film
        https://exemplu.ro/alt.m3u8
        #EXTINF:-1 group-title="Romania",Canal Live
        https://exemplu.ro/live.m3u8
        """
        let channels = M3uParser.parse(content)
        XCTAssertEqual(channels.map(\.section), [.movies, .series, .movies, .live])
    }

    func testNameFallbackToTvgNameAndUrlWithoutExtinf() {
        let content = """
        #EXTM3U
        #EXTINF:-1 tvg-name="Nume Din Atribut" group-title="General",
        https://exemplu.ro/a.m3u8
        https://exemplu.ro/fara-extinf.m3u8
        """
        let channels = M3uParser.parse(content)
        XCTAssertEqual(channels.count, 2)
        XCTAssertEqual(channels[0].name, "Nume Din Atribut")
        XCTAssertEqual(channels[1].name, "fara-extinf.m3u8")
    }

    func testFavoriteKeyStable() {
        let a = Channel(name: "Pro TV", url: "https://exemplu.ro/p.m3u8",
                        group: "Romania", logo: nil, tvgId: nil, section: .live,
                        userAgent: nil, referer: nil)
        let b = Channel(name: "pro tv", url: "https://exemplu.ro/p.m3u8",
                        group: "Alt grup", logo: nil, tvgId: "x", section: .live,
                        userAgent: nil, referer: nil)
        XCTAssertEqual(a.favoriteKey, b.favoriteKey)
    }
}
