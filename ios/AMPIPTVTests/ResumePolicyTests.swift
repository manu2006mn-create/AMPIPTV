import XCTest
@testable import AMPIPTV

final class ResumePolicyTests: XCTestCase {
    func testSavesAfterThirtySeconds() {
        XCTAssertFalse(ResumePolicy.shouldSave(position: 10, duration: 3600))
        XCTAssertTrue(ResumePolicy.shouldSave(position: 1800, duration: 3600))
    }
    func testFinishedNearEndClears() {
        XCTAssertTrue(ResumePolicy.isFinished(position: 3500, duration: 3600))
        XCTAssertTrue(ResumePolicy.isFinished(position: 3550, duration: 3600))
        XCTAssertFalse(ResumePolicy.shouldSave(position: 3500, duration: 3600))
        XCTAssertNil(ResumePolicy.resumeTarget(position: 3500, duration: 3600))
    }
    func testResumeTargetRewindsFiveSeconds() {
        XCTAssertEqual(ResumePolicy.resumeTarget(position: 1800, duration: 3600), 1795)
    }
    func testInvalidDurationNeverSaves() {
        XCTAssertFalse(ResumePolicy.shouldSave(position: 100, duration: 0))
        XCTAssertNil(ResumePolicy.resumeTarget(position: 100, duration: .nan))
    }
    func testWebVttWriterShiftsForOffset() {
        let cues = [SubtitleCue(start: 10, end: 12, text: "Salut")]
        let earlier = WebVttWriter.make(cues: cues, offsetSeconds: 2)
        XCTAssertTrue(earlier.contains("00:00:08.000 --> 00:00:10.000"))
        XCTAssertTrue(earlier.contains("Salut"))
        let later = WebVttWriter.make(cues: cues, offsetSeconds: -1.5)
        XCTAssertTrue(later.contains("00:00:11.500 --> 00:00:13.500"))
    }
}
