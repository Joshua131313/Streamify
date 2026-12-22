import XCTest
import UIKit
@testable import Streamify

final class CatalogPlayerChromeTests: XCTestCase {
    @MainActor
    func testProfileChoicesRespectTheDefaultAndAreDiscardedWithTheProfile() throws {
        let suite = UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let credential = CatalogCredentialSync(packagedDefault: "", syncEnabled: false)
        let first = SettingsStore(defaults: defaults, profileKey: "one", catalogCredential: credential)
        let second = SettingsStore(defaults: defaults, profileKey: "two", catalogCredential: credential)
        first.rememberCatalogPlayback(mode: "original", providerKey: "provider.original", provider: "vidy")
        first.rememberCatalogPlayback(mode: "streamify", providerKey: "provider.streamify", provider: "streamex")
        first.setCatalogPlaybackPreference("streamex", for: "lastNative")
        XCTAssertEqual(first.catalogPlaybackPreference("provider.original"), "vidy")
        XCTAssertEqual(first.catalogPlaybackPreference("provider.streamify"), "streamex")
        XCTAssertNil(second.catalogPlaybackPreference("provider"))
        XCTAssertNil(second.catalogPlaybackPreference("provider.streamify"))
        first.serverID = "framex"
        XCTAssertEqual(first.catalogPlaybackPreference("provider"), "framex")
        XCTAssertNil(first.catalogPlaybackPreference("provider.original"))
        XCTAssertNil(first.catalogPlaybackPreference("provider.streamify"))
        first.rememberCatalogPlayback(mode: "original", providerKey: "provider.original", provider: "vidy")
        first.discardProfilePreferences()
        for key in ["provider", "mode", "lastNative", "provider.original", "provider.streamify"] {
            XCTAssertNil(first.catalogPlaybackPreference(key))
        }
    }

    func testAutoAdvanceNeedsFiveActiveSecondsAndFiresOnce() {
        var clock = EpisodeCountdown()
        XCTAssertFalse(clock.tick(2.5, active: true))
        XCTAssertFalse(clock.tick(30, active: false))
        XCTAssertFalse(clock.tick(.infinity, active: true))
        XCTAssertEqual(clock.fraction, 0.5)
        XCTAssertFalse(clock.tick(2.4, active: true))
        XCTAssertTrue(clock.tick(0.11, active: true))
        XCTAssertFalse(clock.tick(0.1, active: true))
        XCTAssertEqual(clock.fraction, 1)
    }

    private func canHide(playing: Bool? = true, loaded: Bool = true, error: Bool = false,
                         interacting: Bool = false, panel: Bool = false, voiceOver: Bool = false,
                         active: Bool = true) -> Bool {
        CatalogPlayerChromePolicy.canHide(playing: playing, loaded: loaded, error: error,
            interacting: interacting, panelOpen: panel, voiceOver: voiceOver, sceneActive: active)
    }

    func testOnlyConfirmedPlayingCanHideControls() {
        XCTAssertFalse(canHide(playing: nil), "A loaded provider document alone is not proof that its video is playing.")
        XCTAssertFalse(canHide(playing: false), "Paused and buffering playback keep controls visible.")
        XCTAssertFalse(canHide(loaded: false))
        XCTAssertTrue(canHide())
    }

    func testControlsRemainDuringTouchMenusAccessibilityAndInactiveScene() {
        XCTAssertFalse(canHide(interacting: true), "Holding a seek slider must not hide its transport controls.")
        XCTAssertFalse(canHide(panel: true))
        XCTAssertFalse(canHide(voiceOver: true))
        XCTAssertFalse(canHide(active: false))
        XCTAssertFalse(canHide(error: true))
    }

    @MainActor
    func testPassiveObserverCannotCancelOrDelayNativeAndProviderControls() {
        let observer = CatalogPlayerInteractionObserver.PassiveTouches()
        let competing = UITapGestureRecognizer()
        XCTAssertFalse(observer.canPrevent(competing))
        XCTAssertFalse(observer.canBePrevented(by: competing))
        // The coordinator supplies explicit non-delaying flags before attach.
        let scope = CatalogPlayerInteractionScope()
        let bridge = CatalogPlayerInteractionObserver(scope: scope, onInteraction: { _ in })
        let coordinator = bridge.makeCoordinator()
        XCTAssertFalse(coordinator.observer.cancelsTouchesInView)
        XCTAssertFalse(coordinator.observer.delaysTouchesBegan)
        XCTAssertFalse(coordinator.observer.delaysTouchesEnded)
    }
}
