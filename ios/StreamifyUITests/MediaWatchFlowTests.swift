import XCTest

/// Physical taps exercise the complete visible Watch surface, not accessibility
/// activation of its centered text. All catalogs and player HTML are local.
final class MediaWatchFlowTests: XCTestCase {
    private var app: XCUIApplication!

    override func setUpWithError() throws {
        continueAfterFailure = false
        XCUIDevice.shared.orientation = .portrait
        app = XCUIApplication()
        app.launchArguments = ["--ui-fixtures"]
        if name.contains("testNative") {
            app.launchArguments += ["--ui-native-catalog", "--ui-stable-offline-controls"]
            if name.contains("Fallback") { app.launchArguments.append("--ui-catalog-fail-first") }
        }
        app.launch()
        XCTAssertTrue(app.buttons["tab-home"].waitForExistence(timeout: 15))
    }

    override func tearDownWithError() throws {
        if (testRun?.failureCount ?? 0) > 0, let app {
            capture("FAILURE media Watch flow")
            let hierarchy = XCTAttachment(string: app.debugDescription)
            hierarchy.name = "FAILURE media Watch hierarchy"
            hierarchy.lifetime = .keepAlways
            add(hierarchy)
        }
        XCUIDevice.shared.orientation = .portrait
        app?.terminate()
    }

    func testMovieWatchRespondsAtBothVisibleEdgesWhileTrailerIsPresent() {
        openDetail("movie:42")
        let watch = app.buttons["detail-watch-movie:42"]
        reveal(watch)
        XCTAssertTrue(watch.isHittable)
        XCTAssertGreaterThan(watch.frame.width, 250)
        XCTAssertGreaterThanOrEqual(watch.frame.height, 50)
        XCTAssertFalse(app.navigationBars.firstMatch.exists, "Media details must keep the header removed.")
        let trailer = element("trailer-preview")
        XCTAssertTrue(trailer.exists)
        XCTAssertFalse(trailer.frame.intersects(watch.frame), "The preview must not extend over the action's hit region in either stacked or side-by-side layouts.")
        capture("Movie details full-width Watch target")

        watch.coordinate(withNormalizedOffset: CGVector(dx: 0.06, dy: 0.5)).tap()
        assertRealPlayer()
        capture("Movie Watch left padding opens the real player")
        closePlayer()
        XCTAssertTrue(app.buttons["close-media-details"].exists)

        let restored = app.buttons["detail-watch-movie:42"]
        reveal(restored)
        restored.coordinate(withNormalizedOffset: CGVector(dx: 0.94, dy: 0.5)).tap()
        assertRealPlayer()
        capture("Movie Watch right padding opens the real player again")
        closePlayer()
        XCTAssertFalse(app.navigationBars.firstMatch.exists)
    }

    func testShowWatchOpensPlayerAndItsSeasonEpisodeSelectionStillWorks() {
        openDetail("tv:43")
        let watch = app.buttons["detail-watch-tv:43"]
        reveal(watch)
        watch.coordinate(withNormalizedOffset: CGVector(dx: 0.94, dy: 0.5)).tap()
        assertRealPlayer()
        XCTAssertTrue(app.staticTexts["Season 1 · Episode 1"].waitForExistence(timeout: 5))
        app.buttons["Episodes"].tap()
        XCTAssertTrue(app.navigationBars["Episodes"].waitForExistence(timeout: 5))
        // Details remain mounted below this sheet. These IDs belong only to
        // the player's visible sheet, never its covered detail-page controls.
        let season = app.buttons["player-episode-season-picker"]
        XCTAssertTrue(season.waitForExistence(timeout: 5))
        XCTAssertTrue(season.isHittable, "The Episodes sheet's visible season picker must receive the tap.")
        XCTAssertTrue(app.buttons["player-episode-choice-1-1"].waitForExistence(timeout: 8))
        capture("Player episode picker shows season 1 artwork and selected episode")
        season.tap()
        let secondSeason = app.buttons["Season 2"]
        XCTAssertTrue(secondSeason.waitForExistence(timeout: 5))
        XCTAssertTrue(secondSeason.isHittable)
        secondSeason.tap()
        let episode = app.buttons["player-episode-choice-2-3"]
        XCTAssertTrue(episode.waitForExistence(timeout: 8))
        XCTAssertTrue(episode.isHittable, "The selected season's visible episode row must receive the tap.")
        XCTAssertTrue(episode.label.contains("3. A New Horizon"))
        capture("Player episode picker shows season 2 before choosing an episode")
        episode.tap()
        XCTAssertTrue(app.navigationBars["Episodes"].waitForNonExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["Season 2 · Episode 3"].waitForExistence(timeout: 8))
        XCTAssertTrue(app.buttons["Close player"].isHittable)
        XCTAssertTrue(app.webViews.staticTexts["Streamify preview player"].waitForExistence(timeout: 30))
        capture("Show Watch retains the player after season and episode selection")
        closePlayer()
        XCTAssertTrue(app.buttons["detail-watch-tv:43"].exists)
        XCTAssertTrue(app.buttons["close-media-details"].isHittable)
        XCTAssertFalse(app.navigationBars.firstMatch.exists)
    }

    func testShowDetailSeasonRowOpensTheExactSelectedEpisode() {
        openDetail("tv:43")
        let selector = app.buttons["detail-season-picker-tv:43"]
        reveal(selector)
        selector.tap()
        XCTAssertTrue(app.buttons["Season 2"].waitForExistence(timeout: 5))
        app.buttons["Season 2"].tap()
        let row = app.buttons["detail-play-tv:43:2:2"]
        XCTAssertTrue(row.waitForExistence(timeout: 8))
        reveal(row)
        row.coordinate(withNormalizedOffset: CGVector(dx: 0.85, dy: 0.5)).tap()
        assertRealPlayer()
        XCTAssertTrue(app.staticTexts["Season 2 · Episode 2"].waitForExistence(timeout: 5))
        capture("Detail episode row opens season 2 episode 2")
        closePlayer()
        XCTAssertTrue(app.buttons["detail-season-picker-tv:43"].exists)
        app.buttons["close-media-details"].tap()
        XCTAssertTrue(app.buttons["tab-library"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["tab-library"].isSelected)
    }

    private func startNative(_ key: String) {
        openDetail(key)
        let watch = app.buttons["detail-watch-\(key)"]
        reveal(watch)
        watch.tap()
        let activeVideo = app.buttons.matching(NSPredicate(
            format: "identifier == %@ AND label == %@ AND enabled == YES", "offline-play-pause", "Pause"
        )).firstMatch
        XCTAssertTrue(activeVideo.waitForExistence(timeout: 35))
        XCTAssertTrue(wait {
            guard self.app.buttons["catalog-sources"].exists else { return false }
            let provider = self.app.buttons["catalog-sources"].value as? String
            return provider == "FrameX" || provider == "StreamEx"
        }, "A native stream needs a decoded video frame, not audio alone.")
        XCTAssertFalse(app.buttons["Reload player"].exists)
        XCTAssertFalse(app.webViews.staticTexts["Streamify preview player"].exists)
        assertTransportLayout()
    }

    private func assertTransportLayout() {
        let controls = ["offline-close", "offline-lock", "offline-play-pause",
                        "offline-speed", "offline-audio-subtitles", "catalog-sources"]
            .map { app.buttons[$0] }
        for control in controls {
            XCTAssertTrue(control.isHittable, "\(control.identifier) must be reachable")
            XCTAssertTrue(app.frame.insetBy(dx: -1, dy: -1).contains(control.frame))
        }
        for (index, button) in controls.enumerated() {
            for other in controls.dropFirst(index + 1) {
                XCTAssertFalse(button.frame.insetBy(dx: 1, dy: 1).intersects(other.frame))
            }
        }
        XCTAssertTrue(app.sliders["offline-progress"].isHittable)
        XCTAssertTrue(app.staticTexts["offline-remaining"].exists)
        XCTAssertEqual(app.buttons["offline-play-pause"].frame.midX, app.frame.midX, accuracy: 12)
    }

    func testNativeMovieControlsAndOriginalPlayer() {
        startNative("movie:42")
        XCTAssertFalse(app.buttons["catalog-episodes"].exists)
        capture("Native movie portrait")
        let play = app.buttons["offline-play-pause"]
        play.tap()
        XCTAssertTrue(wait { play.label == "Play" })
        let remaining = app.staticTexts["offline-remaining"]
        let beforeSkip = remaining.label
        app.buttons["offline-forward-10"].tap()
        XCTAssertTrue(wait { remaining.label != beforeSkip })
        app.buttons["offline-speed"].tap()
        let rate = app.buttons["offline-rate-1.5"]
        XCTAssertTrue(rate.waitForExistence(timeout: 5))
        capture("Native playback speed")
        rate.tap()
        XCTAssertTrue(wait { self.app.buttons["offline-audio-subtitles"].isHittable })
        app.buttons["offline-audio-subtitles"].tap()
        XCTAssertTrue(app.navigationBars["Audio & Subtitles"].waitForExistence(timeout: 5))
        capture("Native audio and subtitles")
        app.navigationBars.buttons["Done"].tap()
        XCUIDevice.shared.orientation = .landscapeLeft
        XCTAssertTrue(wait { self.app.frame.width > self.app.frame.height && play.isHittable })
        assertTransportLayout()
        capture("Native movie landscape")
        XCUIDevice.shared.orientation = .portrait
        XCTAssertTrue(wait { self.app.frame.width < self.app.frame.height && play.isHittable })
        app.buttons["catalog-sources"].tap()
        XCTAssertTrue(app.buttons["catalog-quality-0"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["catalog-source-streamex"].exists)
        capture("Native source and quality")
        let original = app.buttons["catalog-original"]
        if !original.isHittable { app.swipeUp() }
        original.tap()
        assertRealPlayer()
        XCTAssertFalse(app.buttons["offline-play-pause"].exists)
        closePlayer()
    }

    func testNativeShowFallbackAndEpisodeSelection() {
        startNative("tv:43")
        let sources = app.buttons["catalog-sources"]
        XCTAssertEqual(sources.value as? String, "StreamEx")
        XCTAssertTrue(app.buttons["catalog-episodes"].isHittable)
        XCTAssertTrue(app.buttons["catalog-next"].waitForExistence(timeout: 5))
        capture("Native series fallback portrait")
        app.buttons["catalog-episodes"].tap()
        let episode = app.buttons["player-episode-choice-1-2"]
        XCTAssertTrue(episode.waitForExistence(timeout: 8))
        capture("Native series episode selection")
        episode.tap()
        XCTAssertTrue(wait { self.app.staticTexts.matching(NSPredicate(format: "label CONTAINS 'S1 E2'")).firstMatch.exists })
        XCTAssertTrue(wait { sources.exists && (sources.value as? String) == "StreamEx"
                             && self.app.buttons["offline-play-pause"].label == "Pause" })
        XCUIDevice.shared.orientation = .landscapeLeft
        XCTAssertTrue(wait { self.app.frame.width > self.app.frame.height && sources.isHittable })
        assertTransportLayout()
        capture("Native series landscape")
        app.buttons["offline-close"].tap()
        XCTAssertTrue(app.buttons["close-media-details"].waitForExistence(timeout: 5))
    }

    func testNativeSwitchCarriesPositionButNextStartsFresh() {
        startNative("tv:43")
        let play = app.buttons["offline-play-pause"]
        let sources = app.buttons["catalog-sources"]
        let slider = app.sliders["offline-progress"]
        func elapsed() -> Int {
            guard let value = slider.value as? String, let time = value.components(separatedBy: " of ").first else { return -1 }
            let digits = time.split(separator: ":").compactMap { Int($0) }
            guard digits.count >= 2 else { return -1 }
            return digits.reduce(0) { $0 * 60 + $1 }
        }
        play.tap()
        XCTAssertTrue(wait { play.label == "Play" })
        let position = elapsed()
        XCTAssertGreaterThanOrEqual(position, 300, "The seeded S1 E1 position must be restored.")
        app.buttons["offline-forward-10"].tap()
        XCTAssertTrue(wait { elapsed() >= position + 9 })
        sources.tap()
        let streamEx = app.buttons["catalog-source-streamex"]
        XCTAssertTrue(streamEx.waitForExistence(timeout: 5))
        streamEx.tap()
        XCTAssertTrue(wait { sources.exists && play.exists && sources.value as? String == "StreamEx" && play.label == "Pause" })
        XCTAssertGreaterThanOrEqual(elapsed(), position + 9)
        capture("Native second source resumes the exact episode")
        app.buttons["catalog-next"].tap()
        XCTAssertTrue(wait { self.app.staticTexts.matching(NSPredicate(format: "label CONTAINS 'S1 E2'")).firstMatch.exists })
        XCTAssertTrue(wait { play.label == "Pause" && (0..<30).contains(elapsed()) })
        app.buttons["offline-close"].tap()
    }

    private func openDetail(_ key: String) {
        app.buttons["tab-library"].tap()
        let card = app.buttons.matching(identifier: "media-link-\(key)").firstMatch
        reveal(card)
        XCTAssertTrue(card.isHittable)
        card.tap()
        XCTAssertTrue(app.buttons["close-media-details"].waitForExistence(timeout: 8))
        XCTAssertTrue(app.buttons["detail-watch-\(key)"].waitForExistence(timeout: 8))
    }

    private func assertRealPlayer() {
        XCTAssertTrue(app.buttons["Close player"].waitForExistence(timeout: 8), "A physical Watch tap must present MediaPlayerView.")
        XCTAssertTrue(app.buttons["Reload player"].exists)
        XCTAssertTrue(app.webViews.staticTexts["Streamify preview player"].waitForExistence(timeout: 30), "The player must load its provider document, not just set a navigation flag.")
    }

    private func closePlayer() {
        app.buttons["Close player"].tap()
        XCTAssertTrue(wait { !self.app.buttons["Close player"].exists })
        XCTAssertTrue(app.buttons["close-media-details"].waitForExistence(timeout: 5))
    }

    private func element(_ id: String) -> XCUIElement { app.descendants(matching: .any).matching(identifier: id).firstMatch }
    private func reveal(_ target: XCUIElement) {
        for _ in 0..<12 {
            if target.exists && target.isHittable && target.frame.minY > app.frame.minY + 90 && target.frame.maxY < app.frame.maxY - 95 { return }
            let up = !(target.exists && target.frame.minY < app.frame.midY)
            let start = app.reviewScrollSurface.coordinate(withNormalizedOffset: CGVector(dx: 0.985, dy: up ? 0.78 : 0.28))
            let end = app.reviewScrollSurface.coordinate(withNormalizedOffset: CGVector(dx: 0.985, dy: up ? 0.28 : 0.78))
            start.press(forDuration: 0.05, thenDragTo: end)
        }
        XCTAssertTrue(target.exists && target.isHittable, "Expected control must be reachable.")
    }
    private func wait(_ condition: @escaping () -> Bool) -> Bool {
        let expectation = XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in condition() }, object: nil)
        return XCTWaiter.wait(for: [expectation], timeout: 20) == .completed
    }
    private func capture(_ name: String) {
        let image = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        image.name = name; image.lifetime = .keepAlways; add(image)
    }
}
