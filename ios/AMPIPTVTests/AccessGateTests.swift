import XCTest
@testable import AMPIPTV

/// Poarta de acces: expirare/dezactivare/ștergere/pending opresc
/// transmisia complet; erorile de rețea nu blochează sesiunea validă.
final class AccessGateTests: XCTestCase {

    func testActiveAccessAllowed() {
        XCTAssertEqual(AccessGate.decision(for: .active(accessActive: true)),
                       .allow)
        XCTAssertEqual(AccessGate.decision(for: .playlist("#EXTM3U")),
                       .allow)
    }

    func testExpiredOrInactiveBlocked() {
        XCTAssertEqual(AccessGate.decision(for: .active(accessActive: false)),
                       .blockExpired)
    }

    func testRevokedPendingDeletedWaitingBlocked() {
        XCTAssertEqual(AccessGate.decision(for: .revoked), .blockRevoked)
        XCTAssertEqual(AccessGate.decision(for: .pending), .blockPending)
        XCTAssertEqual(AccessGate.decision(for: .unknownDevice),
                       .blockDeleted)
        XCTAssertEqual(AccessGate.decision(for: .waitingPlaylist),
                       .blockWaitingPlaylist)
    }

    func testNetworkErrorDoesNotBlockCachedSession() {
        XCTAssertEqual(
            AccessGate.decision(for: .error("Nu mă pot conecta la server.")),
            .allow)
    }

    func testRecheckEveryFiveMinutes() {
        XCTAssertEqual(AccessGate.recheckIntervalSeconds, 5 * 60)
    }
}
