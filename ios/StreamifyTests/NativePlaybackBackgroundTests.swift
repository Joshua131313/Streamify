import AVFoundation
import XCTest
@testable import Streamify

@MainActor
final class NativePlaybackBackgroundTests: XCTestCase {
    func testMissingFileAndTerminalFailureRemoveCarPlayControls() async throws {
        let missing = FileManager.default.temporaryDirectory.appendingPathComponent("missing-\(UUID().uuidString).mp4")
        let model = NativePlaybackModel()
        defer { model.stop() }
        await model.load(missing, title: "Missing file")
        XCTAssertNotNil(model.error)
        XCTAssertNil(CarPlayPlaybackCoordinator.shared.snapshot)

        // A load-time rejection happens before registration. Also exercise the
        // actual terminal-notification handler after a video is registered.
        let source = try XCTUnwrap(Bundle.main.url(forResource: "offline-player", withExtension: "mp4"))
        await model.load(source, title: "Terminal failure")
        let item = try XCTUnwrap(model.player?.currentItem, model.error ?? "Fixture must load")
        XCTAssertNotNil(CarPlayPlaybackCoordinator.shared.snapshot)
        let failure = NSError(domain: NSURLErrorDomain, code: NSURLErrorFileDoesNotExist,
                              userInfo: [NSURLErrorFailingURLErrorKey: missing])
        NotificationCenter.default.post(name: .AVPlayerItemFailedToPlayToEndTime, object: item,
                                         userInfo: [AVPlayerItemFailedToPlayToEndTimeErrorKey: failure])
        let deadline = Date().addingTimeInterval(5)
        while model.error == nil && Date() < deadline {
            try await Task.sleep(for: .milliseconds(20))
        }
        XCTAssertNotNil(model.error)
        XCTAssertNil(CarPlayPlaybackCoordinator.shared.snapshot, "A failed source must not remain as a loading CarPlay video")
        try await Task.sleep(for: .milliseconds(250))
        XCTAssertEqual(model.player?.rate, 0)
    }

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
