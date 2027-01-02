import XCTest
@testable import AMPIPTV

/// Deep-linkurile din widgetul iOS: fiecare buton trebuie să ajungă
/// în tabul/grupul corect, iar URL-urile străine sunt ignorate.
final class WidgetDeepLinkTests: XCTestCase {

    func testWidgetDestinations() {
        XCTAssertEqual(WidgetDestination(url: URL(string: "ampiptv://home")!),
                       .home)
        XCTAssertEqual(WidgetDestination(url: URL(string: "ampiptv://live")!),
                       .live)
        XCTAssertEqual(WidgetDestination(url: URL(string: "ampiptv://music")!),
                       .music)
        XCTAssertEqual(WidgetDestination(url: URL(string: "ampiptv://movies")!),
                       .movies)
        XCTAssertEqual(
            WidgetDestination(url: URL(string: "ampiptv://favorites")!),
            .favorites)
        XCTAssertEqual(
            WidgetDestination(url: URL(string: "ampiptv://continue")!),
            .continueWatching)
    }

    func testBareSchemeOpensHome() {
        XCTAssertEqual(WidgetDestination(url: URL(string: "ampiptv://")!),
                       .home)
    }

    func testForeignOrUnknownURLsIgnored() {
        XCTAssertNil(WidgetDestination(
            url: URL(string: "https://example.com/live")!))
        XCTAssertNil(WidgetDestination(
            url: URL(string: "ampiptv://settings")!))
        XCTAssertNil(WidgetDestination(
            url: URL(string: "otherapp://live")!))
    }
}
