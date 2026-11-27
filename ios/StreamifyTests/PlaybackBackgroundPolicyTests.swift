import XCTest
@testable import Streamify

final class PlaybackBackgroundPolicyTests: XCTestCase {
    func testLocalVideoPausesOnlyAfterTheAppActuallyEntersBackground() {
        XCTAssertFalse(PlaybackBackgroundPolicy.shouldPause(isInBackground: false, externalVideoActive: false),
            "An inactive scene during a system route picker must not interrupt the video handoff.")
        XCTAssertTrue(PlaybackBackgroundPolicy.shouldPause(isInBackground: true, externalVideoActive: false))
    }

    func testExternalVideoSurvivesLockingThePhoneAndPausesIfTheRouteDisconnects() {
        XCTAssertFalse(PlaybackBackgroundPolicy.shouldPause(isInBackground: true, externalVideoActive: true))
        XCTAssertTrue(PlaybackBackgroundPolicy.shouldPause(isInBackground: true, externalVideoActive: false),
            "After an external-video disconnect, ordinary playback must not continue locally behind the lock screen.")
        XCTAssertFalse(PlaybackBackgroundPolicy.shouldPause(isInBackground: false, externalVideoActive: false),
            "Returning video to a foreground app must not interrupt it.")
    }

    func testSportsAndPictureInPictureKeepTheirExistingBackgroundOwnership() {
        for external in [false, true] {
            XCTAssertFalse(PlaybackBackgroundPolicy.shouldPause(isInBackground: true,
                externalVideoActive: external, preservingPlayback: true))
        }
        XCTAssertTrue(PlaybackBackgroundPolicy.shouldPause(isInBackground: true,
            externalVideoActive: false, preservingPlayback: false),
            "Stopping PiP without an external route must restore ordinary background pausing.")
        XCTAssertFalse(PlaybackBackgroundPolicy.shouldPause(isInBackground: true,
            externalVideoActive: true, preservingPlayback: false),
            "Stopping PiP must not stop a separate active AirPlay video route.")
    }
}
