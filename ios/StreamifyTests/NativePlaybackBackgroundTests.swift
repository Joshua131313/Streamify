import AVFoundation
import XCTest
@testable import Streamify

@MainActor
final class NativePlaybackBackgroundTests: XCTestCase {
    func testReadinessDoesNotRestartVideoAfterBackgroundingDuringLoad() async throws {
        let source = try XCTUnwrap(Bundle.main.url(forResource: "offline-player", withExtension: "mp4"))
        let model = NativePlaybackModel()
        defer { model.stop() }
        let load = Task { await model.load(source, title: "Background test") }
        let loadingDeadline = Date().addingTimeInterval(5)
        while !model.loading && model.player == nil && Date() < loadingDeadline { await Task.yield() }
        model.pauseForBackground(isInBackground: true, preservingPlayback: false)
        await load.value
        let player = try XCTUnwrap(model.player, model.error ?? "Fixture must load")
        let deadline = Date().addingTimeInterval(15)
        while player.currentItem?.status == .unknown && Date() < deadline {
            try await Task.sleep(for: .milliseconds(20))
        }
        XCTAssertEqual(player.currentItem?.status, .readyToPlay)
        try await Task.sleep(for: .milliseconds(150))
        XCTAssertEqual(player.rate, 0, "Late readiness must not restart background video")
        model.pauseForBackground(isInBackground: false, preservingPlayback: false)
        XCTAssertEqual(player.rate, 0, "Returning to the foreground must not resume paused video")
        model.stop()
        XCTAssertNil(CarPlayPlaybackCoordinator.shared.snapshot)
    }

    func testOpeningWithoutAutoplayStaysPausedAfterReadiness() async throws {
        let source = try XCTUnwrap(Bundle.main.url(forResource: "offline-player", withExtension: "mp4"))
        let model = NativePlaybackModel()
        defer { model.stop() }
        await model.load(source, title: "Paused test", autoplay: false)
        let player = try XCTUnwrap(model.player, model.error ?? "Fixture must load")
        let deadline = Date().addingTimeInterval(15)
        while player.currentItem?.status == .unknown && Date() < deadline {
            try await Task.sleep(for: .milliseconds(20))
        }
        XCTAssertEqual(player.currentItem?.status, .readyToPlay)
        try await Task.sleep(for: .milliseconds(150))
        XCTAssertEqual(player.rate, 0)
    }
}
