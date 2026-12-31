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

    func testExternalSubtitleFromAttributeAndSubFile() {
        let content = """
        #EXTM3U
        #EXTINF:-1 tvg-logo="https://exemplu.ro/herbie.jpg" group-title="Filme" subtitles="https://exemplu.ro/r2-subtitle?key=herbie&token=abc",Herbie Fully Loaded (2005)
        #EXTVLCOPT:sub-file=https://exemplu.ro/r2-subtitle?key=herbie&token=abc
        https://exemplu.ro/herbie.mp4
        #EXTINF:-1 group-title="Filme",Film doar cu sub-file
        #EXTVLCOPT:sub-file=https://exemplu.ro/film.ro.vtt
        https://exemplu.ro/film.mp4
        #EXTINF:-1 group-title="Filme" subtitles="cale/locala.srt",Film fara subtitrare valida
        https://exemplu.ro/alt.mp4
        #EXTINF:-1 group-title="Romania",Canal Live
        https://exemplu.ro/live.m3u8
        """
        let channels = M3uParser.parse(content)
        XCTAssertEqual(channels.count, 4)
        XCTAssertEqual(channels[0].subtitleUrl,
                       "https://exemplu.ro/r2-subtitle?key=herbie&token=abc")
        XCTAssertEqual(channels[0].section, .movies)
        XCTAssertEqual(channels[1].subtitleUrl,
                       "https://exemplu.ro/film.ro.vtt")
        XCTAssertNil(channels[2].subtitleUrl)
        XCTAssertNil(channels[3].subtitleUrl)
    }

    func testWebVttParseAndLookup() {
        let vtt = """
        WEBVTT

        NOTE comentariu ignorat

        1
        00:00:01.000 --> 00:00:03.500
        <i>Salut, Herbie!</i>

        00:01:02,250 --> 00:01:05.000 align:center
        Prima linie
        a doua &amp; ultima

        02:00.000 --> 02:02.000
        Fara ore in timp
        """
        let cues = WebVttParser.parse(vtt)
        XCTAssertEqual(cues.count, 3)
        XCTAssertEqual(cues[0].text, "Salut, Herbie!")
        XCTAssertEqual(cues[1].start, 62.25, accuracy: 0.001)
        XCTAssertEqual(cues[1].text, "Prima linie\na doua & ultima")
        XCTAssertEqual(WebVttParser.text(at: 2, in: cues), "Salut, Herbie!")
        XCTAssertNil(WebVttParser.text(at: 10, in: cues))
        XCTAssertEqual(WebVttParser.text(at: 121, in: cues),
                       "Fara ore in timp")
        XCTAssertNil(WebVttParser.text(at: 200, in: cues))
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

    // MARK: - Canale virtuale 24/7

    func testVirtualChannelReloadsNextEpisodeAfterNormalEnd() {
        let (action, count) = VirtualChannelLogic.endAction(
            isVirtualChannel: true, playedSeconds: 25 * 60, quickEndCount: 2)
        XCTAssertEqual(action, .reloadNextEpisode)
        XCTAssertEqual(count, 0)
    }

    func testCatalogFilmDoesNotRestartItself() {
        let (action, count) = VirtualChannelLogic.endAction(
            isVirtualChannel: false, playedSeconds: 90 * 60, quickEndCount: 0)
        XCTAssertEqual(action, .stop)
        XCTAssertEqual(count, 0)
    }

    func testRepeatedQuickEndsStopTheLoopWithError() {
        var count = 0
        var action = VirtualChannelLogic.EndAction.reloadNextEpisode
        for _ in 0...VirtualChannelLogic.maxQuickEnds {
            (action, count) = VirtualChannelLogic.endAction(
                isVirtualChannel: true, playedSeconds: 5, quickEndCount: count)
        }
        XCTAssertEqual(action, .showError)
    }

    func testParserRecognizesVirtualChannelByURLAndMarker() {
        let content = """
        #EXTM3U
        #EXTINF:-1 tvg-id="simsala-grimm.ampiptv" group-title="Desene Animate",Simsala Grimm
        https://exemplu.ro/canal/simsala-grimm?token=abc
        #EXTINF:-1 amp-virtual="1" group-title="Desene Animate",Alt Canal
        https://exemplu.ro/stream/alt
        #EXTINF:-1 group-title="Filme",Herbie Fully Loaded (2005)
        https://exemplu.ro/r2-video?key=Filme%2FHerbie.mp4
        #EXTINF:-1 group-title="Romania",Canal Live
        https://exemplu.ro/live.m3u8
        """
        let channels = M3uParser.parse(content)
        XCTAssertEqual(channels.map(\.isVirtualChannel),
                       [true, true, false, false])
    }

    func testVirtualStartOffsetIncludesSkippedIntro() {
        // Simsala Grimm: episodul următor începe la 0:46.
        XCTAssertEqual(VirtualChannelLogic.startOffsetSeconds(
            fromJSON: Data(#"{"sarireIntroSecunde":46,"acum":{"offsetSecunde":46}}"#.utf8)), 46)
        XCTAssertEqual(VirtualChannelLogic.startOffsetSeconds(
            fromJSON: Data(#"{"acum":{"offsetSecunde":392}}"#.utf8)), 392)
        XCTAssertNil(VirtualChannelLogic.startOffsetSeconds(
            fromJSON: Data("{}".utf8)))
        XCTAssertNil(VirtualChannelLogic.startOffsetSeconds(
            fromJSON: Data("nu e json".utf8)))
    }

    func testVirtualPlaybackEndSkipsOutro() {
        XCTAssertEqual(VirtualChannelLogic.playbackEndSeconds(
            fromJSON: Data(#"{"acum":{"offsetSecunde":60,"sfarsitRedareSecunde":1500}}"#.utf8)), 1500)
        XCTAssertNil(VirtualChannelLogic.playbackEndSeconds(
            fromJSON: Data("{}".utf8)))
        XCTAssertTrue(VirtualChannelLogic.shouldAdvance(
            positionSeconds: 1499, endSeconds: 1500))
        XCTAssertFalse(VirtualChannelLogic.shouldAdvance(
            positionSeconds: 1400, endSeconds: 1500))
        XCTAssertFalse(VirtualChannelLogic.shouldAdvance(
            positionSeconds: 2000, endSeconds: nil))
    }

    func testVirtualAdvanceAsksServerForNextEpisodeMoment() {
        // Sfârșitul programat din JSON + URL cu `la` după el:
        // serverul dă episodul următor, nu tot cel vechi (blocarea
        // la finalul episodului Simsala Grimm).
        let json = Data(#"{"acum":{"offsetSecunde":1485,"sfarsit":"2026-12-31T00:11:37Z"}}"#.utf8)
        let end = VirtualChannelLogic.episodeEndDate(fromJSON: json)
        XCTAssertNotNil(end)
        let url = VirtualChannelLogic.channelURL(
            "https://exemplu.ro/canal/simsala-grimm?token=<redacted>",
            at: end!.addingTimeInterval(1))
        XCTAssertTrue(url.contains("&la=2026-12-31T00%3A11%3A38Z"))
        XCTAssertNil(VirtualChannelLogic.episodeEndDate(
            fromJSON: Data("{}".utf8)))
    }

    func testVirtualChannelBufferIsNotLiveBuffer() {
        XCTAssertEqual(VirtualChannelLogic.forwardBufferSeconds(
            isVirtualChannel: true, section: .live), 10)
        XCTAssertEqual(VirtualChannelLogic.forwardBufferSeconds(
            isVirtualChannel: false, section: .live), 2)
        XCTAssertEqual(VirtualChannelLogic.forwardBufferSeconds(
            isVirtualChannel: false, section: .movies), 5)
    }
}
