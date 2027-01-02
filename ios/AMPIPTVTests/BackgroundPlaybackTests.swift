import XCTest
@testable import AMPIPTV

/// Ecran stins: decizia de a continua sunetul urmează intenția
/// utilizatorului, nu starea momentană impusă de iOS la blocare.
final class BackgroundPlaybackTests: XCTestCase {

    func testKeepsAudioWhenUserWantsPlayAndNoPiP() {
        XCTAssertTrue(BackgroundPlaybackPolicy.shouldKeepAudio(
            wantsPlay: true, hasChannel: true,
            isPictureInPictureActive: false))
    }

    func testDoesNotFightUserPause() {
        XCTAssertFalse(BackgroundPlaybackPolicy.shouldKeepAudio(
            wantsPlay: false, hasChannel: true,
            isPictureInPictureActive: false))
    }

    func testPiPKeepsVideoPath() {
        XCTAssertFalse(BackgroundPlaybackPolicy.shouldKeepAudio(
            wantsPlay: true, hasChannel: true,
            isPictureInPictureActive: true))
    }

    func testNoChannelNoAudio() {
        XCTAssertFalse(BackgroundPlaybackPolicy.shouldKeepAudio(
            wantsPlay: true, hasChannel: false,
            isPictureInPictureActive: false))
    }
}
