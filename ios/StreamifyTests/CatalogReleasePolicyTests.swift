import Foundation
import XCTest
@testable import Streamify

final class CatalogReleasePolicyTests: XCTestCase {
    private var calendar: Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "America/Toronto")!
        return calendar
    }
    private var now: Date { calendar.date(from: DateComponents(year: 2026, month: 12, day: 14, hour: 12))! }
    private func item(_ date: String, kind: MediaKind = .movie, status: String? = nil) -> MediaItem {
        MediaItem(id: 1, kind: kind, title: "Fixture", releaseDate: date, catalogReleaseStatus: status)
    }

    func testTodayIsReleasedWhileTomorrowIsHiddenForMoviesAndShows() {
        for kind in [MediaKind.movie, .tv] {
            XCTAssertTrue(CatalogReleasePolicy.isReleased(item("2026-12-14", kind: kind), now: now, calendar: calendar))
            XCTAssertFalse(CatalogReleasePolicy.isReleased(item("2026-12-15", kind: kind), now: now, calendar: calendar))
            XCTAssertTrue(CatalogReleasePolicy.isReleased(item("2022-09-01", kind: kind), now: now, calendar: calendar),
                "Existing shows remain released when later seasons have not premiered.")
        }
    }

    func testUnknownPartialAndImpossibleDatesNeverBecomeWatchable() {
        for date in ["", "2026", "2026-12", "2026-02-30", "2025-02-29", "2026-13-01", "0000-01-01", "2026-1-01", "not-a-date"] {
            XCTAssertFalse(CatalogReleasePolicy.isReleased(item(date), now: now, calendar: calendar), date)
        }
        XCTAssertNotNil(CatalogReleasePolicy.validDate("2024-02-29", calendar: calendar))
    }

    func testLocalMidnightDoesNotFollowUTCReleaseDayEarly() {
        let instant = ISO8601DateFormatter().date(from: "2026-12-15T02:00:00Z")!
        XCTAssertEqual(CatalogReleasePolicy.dateKey(instant, calendar: calendar), "2026-12-14")
        XCTAssertFalse(CatalogReleasePolicy.isReleased(item("2026-12-15"), now: instant, calendar: calendar))
    }

    func testAnnouncedAnimeDoesNotLeakAndKnownAiredStatusHandlesFuzzyDates() {
        XCTAssertFalse(CatalogReleasePolicy.isReleased(item("2020-01-01", kind: .anime, status: "NOT_YET_RELEASED"), now: now, calendar: calendar))
        XCTAssertTrue(CatalogReleasePolicy.isReleased(item("2026", kind: .anime, status: "RELEASING"), now: now, calendar: calendar))
        XCTAssertTrue(CatalogReleasePolicy.isReleased(item("1998", kind: .anime), now: now, calendar: calendar))
        XCTAssertFalse(CatalogReleasePolicy.isReleased(item("2027", kind: .anime), now: now, calendar: calendar))
    }

    func testLegacySavedMediaDecodesWithoutNewReleaseStatus() throws {
        let data = Data(#"{"id":7,"kind":"movie","title":"Legacy","overview":"","posterPath":"","backdropPath":"","rating":0,"releaseDate":"2000-01-01","genreIDs":[]}"#.utf8)
        let media = try JSONDecoder().decode(MediaItem.self, from: data)
        XCTAssertNil(media.catalogReleaseStatus)
        XCTAssertTrue(CatalogReleasePolicy.isReleased(media, now: now, calendar: calendar))
    }

    func testSearchScopeRetainsUpcomingAndLabelsUnknownDates() {
        XCTAssertTrue(CatalogReleasePolicy.includes(item("2999-01-01"), scope: .all, now: now))
        XCTAssertTrue(CatalogReleasePolicy.includes(item(""), scope: .upcoming, now: now))
        XCTAssertEqual(CatalogReleasePolicy.label(item("")), "Release date TBA")
    }

    func testDetailsTreatOnlyExplicitFutureTitlesAndEpisodesAsUnavailable() {
        let announced = item("2026-12-15", kind: .tv)
        let sparse = item("", kind: .tv)
        let released = item("2026-12-14", kind: .tv)
        let episodeLabel = CatalogReleasePolicy.upcomingDateLabel(announced.releaseDate, now: now, calendar: calendar)
        XCTAssertNotNil(episodeLabel)
        XCTAssertEqual(CatalogReleasePolicy.upcomingLabel(announced, now: now, calendar: calendar), episodeLabel)
        XCTAssertEqual(CatalogReleasePolicy.upcomingLabel(sparse, fallback: announced, now: now, calendar: calendar), episodeLabel)
        XCTAssertNil(CatalogReleasePolicy.upcomingLabel(released, fallback: announced, now: now, calendar: calendar))
        XCTAssertNil(CatalogReleasePolicy.upcomingLabel(sparse, now: now, calendar: calendar))
        XCTAssertNil(CatalogReleasePolicy.upcomingDateLabel("2026-12-14", now: now, calendar: calendar))
        XCTAssertNil(CatalogReleasePolicy.upcomingDateLabel("2026-02-30", now: now, calendar: calendar))
        XCTAssertEqual(CatalogReleasePolicy.upcomingLabel(item("", kind: .anime, status: "NOT_YET_RELEASED"),
            now: now, calendar: calendar), "Release date TBA")
    }

    func testContinueWatchingIncludesLaterTVEpisodesAtZeroWithSparseHistory() {
        func visible(_ entry: WatchEntry) -> Bool {
            CatalogReleasePolicy.canContinueWatching(entry, now: now, calendar: calendar)
        }

        let sparseShow = item("", kind: .tv)
        XCTAssertTrue(visible(WatchEntry(media: sparseShow, season: 1, episode: 2)))
        XCTAssertTrue(visible(WatchEntry(media: sparseShow, season: 2, episode: 1)))
        XCTAssertTrue(visible(WatchEntry(media: item("2022-02-20", kind: .tv), episode: 2, durationSeconds: 3600)))
        XCTAssertFalse(visible(WatchEntry(media: sparseShow)))
        XCTAssertFalse(visible(WatchEntry(media: item("2026-12-15", kind: .tv), episode: 2)))
        XCTAssertFalse(visible(WatchEntry(media: sparseShow, episode: 2, positionSeconds: 3600, durationSeconds: 3600)))
    }

    func testTVMappingAlwaysUsesFirstPremiereNotMovieReleaseOrNextEpisode() throws {
        let media = try XCTUnwrap(TMDBClient.media(["id": 5, "name": "Existing show", "first_air_date": "2022-09-01",
            "release_date": "2999-01-01", "next_episode_to_air": ["air_date": "2999-01-01"]], kind: .tv))
        XCTAssertEqual(media.releaseDate, "2022-09-01")
        XCTAssertTrue(CatalogReleasePolicy.isReleased(media, now: now, calendar: calendar))
    }
}
