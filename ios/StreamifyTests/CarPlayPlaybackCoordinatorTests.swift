import AVFoundation
import MediaPlayer
import XCTest
@testable import Streamify

@MainActor
final class CarPlayPlaybackCoordinatorTests: XCTestCase {
    private func player() -> AVPlayer {
        // No playback or network request is started by these ownership tests.
        AVPlayer(playerItem: AVPlayerItem(url: URL(fileURLWithPath: "/streamify-test-unopened.mp4")))
    }

    func testLateCloseCannotRemoveReplacementPlayer() {
        let coordinator = CarPlayPlaybackCoordinator()
        let first = UUID(), replacement = UUID()
        let firstPlayer = player(), replacementPlayer = player()
        coordinator.attach(player: firstPlayer, title: "First", owner: first)
        coordinator.attach(player: replacementPlayer, title: "Replacement", owner: replacement)
        defer { coordinator.detach(owner: replacement) }

        coordinator.detach(owner: first)
        coordinator.updateTitle("Stale update", owner: first)

        XCTAssertEqual(coordinator.snapshot?.owner, replacement)
        XCTAssertEqual(coordinator.snapshot?.title, "Replacement")
        XCTAssertFalse(coordinator.pause(owner: first))
    }

    func testClosingPlayerClearsControlsAndRejectsLateCommands() {
        let coordinator = CarPlayPlaybackCoordinator()
        let owner = UUID()
        let openedPlayer = player()
        var pauses = 0
        coordinator.attach(player: openedPlayer, title: "Current", owner: owner, onPause: { pauses += 1 })
        coordinator.detach(owner: owner)
        openedPlayer.replaceCurrentItem(with: nil)
        XCTAssertNil(coordinator.snapshot)
        XCTAssertFalse(coordinator.play(owner: owner))
        XCTAssertFalse(coordinator.pause(owner: owner))
        XCTAssertEqual(pauses, 0)
    }

    func testDetachDoesNotClearAnotherOwnersNowPlayingMetadata() {
        let coordinator = CarPlayPlaybackCoordinator()
        let owner = UUID(), otherOwner = UUID()
        let openedPlayer = player()
        let center = MPNowPlayingInfoCenter.default()
        let original = center.nowPlayingInfo
        defer { center.nowPlayingInfo = original }
        coordinator.attach(player: openedPlayer, title: "Current", owner: owner)
        center.nowPlayingInfo = [MPMediaItemPropertyTitle: "Other playback",
                                MPNowPlayingInfoPropertyExternalContentIdentifier: otherOwner.uuidString]

        coordinator.detach(owner: owner)

        XCTAssertNil(coordinator.snapshot)
        XCTAssertEqual(center.nowPlayingInfo?[MPMediaItemPropertyTitle] as? String, "Other playback")
    }

    func testDisconnectOnlyPausesCarControlledVideoForMatchingConnection() {
        let coordinator = CarPlayPlaybackCoordinator()
        let owner = UUID(), connection = UUID()
        let openedPlayer = player()
        var pauses = 0
        coordinator.attach(player: openedPlayer, title: "Current", owner: owner, onPause: { pauses += 1 })
        defer { coordinator.detach(owner: owner) }
        coordinator.carDidConnect(connection)
        coordinator.carDidDisconnect(UUID())
        XCTAssertEqual(pauses, 0)
        coordinator.carDidDisconnect(connection)
        XCTAssertEqual(pauses, 0, "Connecting alone must not take ownership of phone playback")

        coordinator.carDidConnect(connection)
        XCTAssertTrue(coordinator.pause(owner: owner, fromCar: true))
        XCTAssertTrue(coordinator.isCarPlaybackActive(owner: owner))
        coordinator.carDidDisconnect(UUID())
        XCTAssertEqual(pauses, 1)
        coordinator.carDidDisconnect(connection)
        XCTAssertEqual(pauses, 2)
        XCTAssertFalse(coordinator.isCarPlaybackActive(owner: owner))
    }
}
