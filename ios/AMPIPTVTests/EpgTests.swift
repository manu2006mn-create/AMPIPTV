import XCTest
@testable import AMPIPTV

final class EpgTests: XCTestCase {

    // „Acum” fix: 2026-12-29 21:00 UTC.
    private var now: Date { Epg.parseXmltvTime("20261229210000 +0000")! }

    private let xml = """
    <?xml version="1.0" encoding="UTF-8"?>
    <tv>
      <channel id="Antena.Stars.HD.ro">
        <display-name lang="ro">Antena Stars HD</display-name>
      </channel>
      <channel id="TVR.1.ro">
        <display-name lang="ro">TVR 1</display-name>
      </channel>
      <channel id="ProTV.ro">
        <display-name lang="ro">PRO TV</display-name>
      </channel>
      <programme channel="Antena.Stars.HD.ro" start="20261229150000 -0600" stop="20261229155959 -0600">
        <title lang="ro">Emisiunea &amp; prietenii</title>
        <desc lang="ro">Descriere de test.</desc>
      </programme>
      <programme channel="Antena.Stars.HD.ro" start="20261229160000 -0600" stop="20261229170000 -0600">
        <title lang="ro">Programul următor</title>
      </programme>
      <programme channel="TVR.1.ro" start="20261229203000 +0000" stop="20261229213000 +0000">
        <title lang="ro">Știrile TVR</title>
      </programme>
      <programme channel="ProTV.ro" start="20261220000000 +0000" stop="20261220010000 +0000">
        <title lang="ro">Program vechi, în afara ferestrei</title>
      </programme>
    </tv>
    """

    private func channel(_ name: String, _ tvgId: String?) -> Channel {
        Channel(name: name, url: "https://exemplu.ro/x.m3u8", group: "General",
                logo: nil, tvgId: tvgId, section: .live,
                userAgent: nil, referer: nil)
    }

    func testParseProgrammesWithOffsetAndEntities() {
        let index = Epg.parse(Data(xml.utf8), now: now)
        XCTAssertEqual(index.channelCount, 3)
        XCTAssertEqual(index.programmeCount, 3)
        let current = index.nowProgramme(
            for: channel("Antena Stars", "AntenaStars.ro"), now: now)
        XCTAssertEqual(current?.title, "Emisiunea & prietenii")
        XCTAssertEqual(current?.description, "Descriere de test.")
        XCTAssertEqual(current?.start, now)
        let next = index.nextProgramme(
            for: channel("Antena Stars", "AntenaStars.ro"), now: now)
        XCTAssertEqual(next?.title, "Programul următor")
    }

    func testMatchingByIdAndNormalizedName() {
        let index = Epg.parse(Data(xml.utf8), now: now)
        XCTAssertNotNil(index.nowProgramme(for: channel("Alt nume", "TVR.1.ro"), now: now))
        XCTAssertNotNil(index.nowProgramme(for: channel("ANTENA STARS HD", nil), now: now))
        XCTAssertNil(index.nowProgramme(for: channel("Canal Necunoscut", "Necunoscut.ro"), now: now))
        XCTAssertTrue(index.programmes(for: channel("Canal Necunoscut", nil)).isEmpty)
    }

    func testProgressAndDayList() {
        let index = Epg.parse(Data(xml.utf8), now: now)
        let ch = channel("Antena Stars", "AntenaStars.ro")
        let later = now.addingTimeInterval(30 * 60)
        let current = index.nowProgramme(for: ch, now: later)
        XCTAssertNotNil(current)
        XCTAssertTrue((0.49...0.51).contains(current!.progress(later)))
        let day = index.programmes(
            for: ch, between: now.addingTimeInterval(-3600),
            and: now.addingTimeInterval(3 * 3600))
        XCTAssertEqual(day.count, 2)
    }

    func testXmltvTimeForms() {
        XCTAssertEqual(Epg.parseXmltvTime("20261229210000"), now)
        XCTAssertEqual(Epg.parseXmltvTime("202612292100"), now)
        XCTAssertEqual(Epg.parseXmltvTime("20261229230000 +0200"), now)
        XCTAssertNil(Epg.parseXmltvTime("nu-i ora"))
        XCTAssertNil(Epg.parseXmltvTime(nil))
    }

    func testNormalize() {
        XCTAssertEqual(Epg.normalize("Antena.Stars.HD.ro"), "antenastars")
        XCTAssertEqual(Epg.normalize("Antena Stars"), "antenastars")
        XCTAssertEqual(Epg.normalize("Știri"), "stiri")
        XCTAssertEqual(Epg.normalize("PRO TV"), "protv")
    }

    func testGunzip() {
        // gzip al textului de mai jos, generat extern (mtime=0).
        let base64 = "H4sIAAAAAAACA7MpKbOzSc5IzMtLzVHITLFVctQryleys0nJLC7ISazUzUvMTbVztNFH4dvoQ3UAWUD9AOXXutdEAAAA"
        let compressed = Data(base64Encoded: base64)!
        let plain = Epg.gunzipIfNeeded(compressed)
        XCTAssertEqual(
            plain.flatMap { String(data: $0, encoding: .utf8) },
            "<tv><channel id=\"A.ro\"><display-name>A</display-name></channel></tv>")
        XCTAssertEqual(Epg.gunzipIfNeeded(Data(xml.utf8)), Data(xml.utf8))
    }

    func testEpgUrlsFromPlaylistHeader() {
        let playlist = """
        #EXTM3U url-tvg="https://exemplu.ro/ghid.xml,https://exemplu.ro/ghid2.xml.gz"
        #EXTINF:-1 tvg-id="a",Canal
        https://exemplu.ro/a.m3u8
        """
        XCTAssertEqual(M3uParser.epgUrls(playlist),
                       ["https://exemplu.ro/ghid.xml",
                        "https://exemplu.ro/ghid2.xml.gz"])
        XCTAssertEqual(
            M3uParser.epgUrls("#EXTM3U x-tvg-url=\"https://exemplu.ro/x.xml\"\n"),
            ["https://exemplu.ro/x.xml"])
        XCTAssertTrue(M3uParser.epgUrls("#EXTM3U\n").isEmpty)
        XCTAssertEqual(Epg.sources(forPlaylist: "#EXTM3U\n"), [Epg.fallbackURL])
        XCTAssertEqual(Epg.sources(forPlaylist: playlist).count, 2)
    }

    func testUpdateVersion() {
        let remote = UpdateChecker.parseVersionJson(
            #"{"versionCode": 3, "versionName": "1.2.0"}"#)
        XCTAssertEqual(remote?.versionCode, 3)
        XCTAssertEqual(remote?.versionName, "1.2.0")
        XCTAssertTrue(UpdateChecker.isNewer(remote!, installedBuild: 2))
        XCTAssertFalse(UpdateChecker.isNewer(remote!, installedBuild: 3))
        XCTAssertNil(UpdateChecker.parseVersionJson("{}"))
        // 1.2.6 instalat nu trebuie să-și ofere singur actualizare,
        // nici prin build, nici prin numele versiunii.
        let current = UpdateChecker.RemoteVersion(versionCode: 9,
                                                  versionName: "1.2.6")
        XCTAssertFalse(UpdateChecker.isNewer(
            current, installedBuild: 9, installedVersionName: "1.2.6"))
        XCTAssertFalse(UpdateChecker.isNewer(
            current, installedBuild: 0, installedVersionName: "1.2.6"))
        XCTAssertTrue(UpdateChecker.isNewer(
            current, installedBuild: 0, installedVersionName: "1.2.5"))
        // Salturi ±10s: adunare la apăsări repetate, limite la capete.
        XCTAssertEqual(PlaybackController.seekTarget(
            current: 100, by: 10, duration: 6000), 110)
        XCTAssertEqual(PlaybackController.seekTarget(
            current: 110, by: 10, duration: 6000), 120)
        XCTAssertEqual(PlaybackController.seekTarget(
            current: 5, by: -10, duration: 6000), 0)
        XCTAssertEqual(PlaybackController.seekTarget(
            current: 5995, by: 10, duration: 6000), 5999.5)
        // Volumul integrat rămâne mereu între 0 și 1.
        XCTAssertEqual(PlaybackController.clampedVolume(0.5), 0.5)
        XCTAssertEqual(PlaybackController.clampedVolume(-0.2), 0)
        XCTAssertEqual(PlaybackController.clampedVolume(1.4), 1)
    }
}
