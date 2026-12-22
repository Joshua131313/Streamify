import Foundation
import XCTest
@testable import Streamify

final class UpcomingCatalogTests: XCTestCase {
    private func client() -> (TMDBClient, URLSession) {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [UpcomingCatalogFixture.self]
        let session = URLSession(configuration: configuration)
        return (TMDBClient(token: UUID().uuidString, session: session), session)
    }

    func testPopularitySkipsFutureOnlyPageAndPreservesPagingCursor() async throws {
        let (client, session) = client(); defer { session.invalidateAndCancel() }
        let page = try await client.catalog(path: "movie/popular", kind: .movie)
        XCTAssertEqual(page.items.map(\.id), [2])
        XCTAssertEqual(page.page, 2)
        XCTAssertEqual(page.totalPages, 5)
    }

    func testEmptyFilteredBatchStopsAfterThreePagesWithoutEndingCatalog() async throws {
        let (client, session) = client(); defer { session.invalidateAndCancel() }
        let page = try await client.catalog(path: "movie/top_rated", kind: .movie)
        XCTAssertTrue(page.items.isEmpty)
        XCTAssertEqual(page.page, 3)
        XCTAssertEqual(page.totalPages, 5, "Load more must remain reachable even with no visible cards.")
    }

    func testExplicitSearchStillReturnsFutureAndUndatedTitles() async throws {
        let (client, session) = client(); defer { session.invalidateAndCancel() }
        let page = try await client.catalog(path: "search/movie", kind: .movie, query: "Fixture")
        XCTAssertEqual(page.items.map(\.id), [1, 3])
    }

    func testUpcomingRequiresDateBoundAndRetainsFutureOnly() async throws {
        let (client, session) = client(); defer { session.invalidateAndCancel() }
        for kind in [MediaKind.movie, .tv] {
            let page = try await client.catalog(path: "discover/\(kind.rawValue)", kind: kind, releaseScope: .upcoming)
            XCTAssertEqual(page.items.map(\.id), [1, 3])
        }
    }

    func testReleasedDiscoverUsesFirstAirDateForTVAndReleaseDateForMovie() async throws {
        let (client, session) = client(); defer { session.invalidateAndCancel() }
        for kind in [MediaKind.movie, .tv] {
            let page = try await client.catalog(path: "discover/\(kind.rawValue)", kind: kind)
            XCTAssertEqual(page.items.map(\.id), [2])
        }
    }

    @MainActor
    func testMixedUpcomingKeepsPopularityRanksInsteadOfSortingEarlyReleaseDatesFirst() {
        let familiarMovie = MediaItem(id: 1, kind: .movie, title: "Familiar sequel", releaseDate: "2999-12-01")
        let quieterMovie = MediaItem(id: 2, kind: .movie, title: "Smaller premiere", releaseDate: "2999-01-01")
        let familiarShow = MediaItem(id: 3, kind: .tv, title: "Popular new show", releaseDate: "2999-11-01")
        let items = UpcomingModel.interleaving([[familiarMovie, quieterMovie], [familiarShow]])
        XCTAssertEqual(items.map(\.key), ["movie:1", "tv:3", "movie:2"])
        XCTAssertEqual(UpcomingModel.interleaving([[familiarMovie, quieterMovie]]), [familiarMovie, quieterMovie])
        XCTAssertTrue(UpcomingModel.interleaving([]).isEmpty)
    }

    func testDirectUnreleasedDetailRetainsTitleButFiltersRecommendations() async throws {
        let (client, session) = client(); defer { session.invalidateAndCancel() }
        let details = try await client.details(MediaItem(id: 1, kind: .movie, title: "Future"))
        XCTAssertEqual(details.media.id, 1)
        XCTAssertEqual(details.related.map(\.id), [2])
    }
}

private final class UpcomingCatalogFixture: URLProtocol {
    override class func canInit(with request: URLRequest) -> Bool { request.url?.host == "api.themoviedb.org" }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func stopLoading() {}
    override func startLoading() {
        do {
            guard let url = request.url else { throw URLError(.badURL) }
            let query = Dictionary(uniqueKeysWithValues: (URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems ?? []).map { ($0.name, $0.value ?? "") })
            let page = Int(query["page"] ?? "1") ?? 1
            let tv = url.path.contains("/tv")
            func item(_ id: Int, _ date: String) -> CatalogJSON {
                ["id": id, tv ? "name" : "title": "Fixture \(id)", tv ? "first_air_date" : "release_date": date]
            }
            let future = item(1, "2999-01-01"), released = item(2, "2000-01-01"), unknown = item(3, "")
            var json: CatalogJSON
            if url.path.contains("discover/") {
                let key = tv ? "first_air_date" : "primary_release_date"
                guard query["\(key).lte"] != nil || query["\(key).gte"] != nil else { throw URLError(.badServerResponse) }
                if query["\(key).gte"] != nil {
                    guard query["sort_by"] == "popularity.desc", query["vote_count.gte"] == nil,
                          query["vote_average.gte"] == nil, query["with_original_language"] == nil else { throw URLError(.badServerResponse) }
                }
                json = ["page": page, "total_pages": 1, "results": [future, released, unknown]]
            } else if url.path.contains("/search/") { json = ["page": page, "total_pages": 1, "results": [future, unknown]] }
            else if url.path.hasSuffix("/movie/1") {
                json = future; json["recommendations"] = ["results": [future, released, unknown]]
            } else {
                json = ["page": page, "total_pages": 5, "results": url.path.hasSuffix("/popular") && page == 2 ? [released] : [future, unknown]]
            }
            let response = HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil, headerFields: ["Content-Type": "application/json"])!
            client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
            client?.urlProtocol(self, didLoad: try JSONSerialization.data(withJSONObject: json))
            client?.urlProtocolDidFinishLoading(self)
        } catch { client?.urlProtocol(self, didFailWithError: error) }
    }
}
