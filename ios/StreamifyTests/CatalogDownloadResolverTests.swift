import Foundation
import XCTest
@testable import Streamify

final class CatalogDownloadResolverTests: XCTestCase {
    private let show = MediaItem(id: 124364, kind: .tv, title: "FROM")

    func testNativeVODSourceIsPreferredWithoutContactingTheFileProvider() async throws {
        let resolver = CatalogDownloadResolver(hls: { media, season, episode, quality, _ in
            XCTAssertEqual(media.id, 124364); XCTAssertEqual(season, 1); XCTAssertEqual(episode, 2)
            return Self.source(quality: quality, hls: true)
        }, file: { _, _, _, _, _ in XCTFail("The compatible first source should finish resolution"); throw TestError.failed })
        let result = try await resolver.resolve(media: show, season: 1, episode: 2)
        XCTAssertEqual(result.transport, .hlsVOD)
        XCTAssertEqual(result.quality, 1080)
    }

    func testUnavailableHLSFallsBackToTheSameEpisodeAndResolution() async throws {
        let resolver = CatalogDownloadResolver(hls: { _, _, _, _, _ in throw TestError.failed },
            file: { media, season, episode, quality, _ in
                XCTAssertEqual(media.id, 124364); XCTAssertEqual(season, 2); XCTAssertEqual(episode, 3)
                XCTAssertEqual(quality, 720)
                return Self.source(quality: quality, hls: false)
            })
        let result = try await resolver.resolve(media: show, season: 2, episode: 3, maximumQuality: 720)
        XCTAssertEqual(result.quality, 720)
    }

    func testCancellationNeverStartsAnotherProvider() async {
        let resolver = CatalogDownloadResolver(hls: { _, _, _, _, _ in throw CancellationError() },
            file: { _, _, _, _, _ in XCTFail("Cancellation must stop the whole request"); throw TestError.failed })
        do { _ = try await resolver.resolve(media: show); XCTFail("Expected cancellation") }
        catch { XCTAssertTrue(error is CancellationError) }
    }

    func testRejectedProviderIsSkippedDuringAutomaticRecovery() async throws {
        let excluded = Set(["https://vixsrc.to/playlist/rejected"])
        let resolver = CatalogDownloadResolver(hls: { _, _, _, _, _ in XCTFail("Rejected provider must be skipped"); throw TestError.failed },
            file: { _, _, _, quality, sources in
                XCTAssertEqual(sources, excluded)
                return Self.source(quality: quality, hls: false)
            })
        let result = try await resolver.resolve(media: show, excludingSources: excluded, excludingProviders: ["VixSrc"])
        XCTAssertEqual(result.transport, .progressiveFile)
    }

    func testWrongResolutionIsRejectedInsteadOfSavedUnderTheChosenLabel() async {
        let resolver = CatalogDownloadResolver(hls: { _, _, _, _, _ in Self.source(quality: 480, hls: true) },
            file: { _, _, _, _, _ in Self.source(quality: 480, hls: false) })
        do { _ = try await resolver.resolve(media: show, maximumQuality: 1080); XCTFail("Wrong quality accepted") }
        catch { XCTAssertEqual(error as? CatalogDownloadResolutionError, .unavailable(quality: 1080)) }
    }

    func testLowerTierUsesOnlyTheFileProviderAndInvalidEpisodeUsesNeither() async throws {
        let resolver = CatalogDownloadResolver(hls: { _, _, _, _, _ in XCTFail("HLS adapter currently advertises only720/1080"); throw TestError.failed },
            file: { _, _, _, quality, _ in Self.source(quality: quality, hls: false) })
        let result = try await resolver.resolve(media: show, maximumQuality: 480)
        XCTAssertEqual(result.quality, 480)
        do { _ = try await resolver.resolve(media: show, episode: 0); XCTFail("Invalid episode accepted") }
        catch { XCTAssertEqual(error as? MediaDownloadResolutionError, .invalidEpisode) }
    }

    func testAnimeSecondCourUsesTheCorrectTVEpisodeAtOrBelowMaximum() async throws {
        let anime = MediaItem(id: 104578, kind: .anime, title: "Attack on Titan")
        let resolver = CatalogDownloadResolver(hls: { _, _, _, _, _ in XCTFail("Anime uses its verified file source"); throw TestError.failed },
            file: { media, season, episode, maximum, _ in
                XCTAssertEqual(media.kind, .tv)
                XCTAssertEqual(media.id, 1429)
                XCTAssertEqual(season, 3)
                XCTAssertEqual(episode, 13)
                XCTAssertEqual(maximum, 720)
                return Self.source(quality: 480, hls: false)
            })
        let result = try await resolver.resolve(media: anime, episode: 1, maximumQuality: 720)
        XCTAssertEqual(result.quality, 480)
    }

    func testUnknownAnimeAndFinaleSpecialsNeverGuessTVIdentity() async throws {
        let unreachable: CatalogDownloadResolver.Source = { _, _, _, _, _ in
            XCTFail("Unmapped anime must not reach any provider"); throw TestError.failed
        }
        let resolver = CatalogDownloadResolver(hls: unreachable, file: unreachable)
        for (id, episode) in [(1429, 1), (162314, 1), (131681, 13)] {
            do {
                _ = try await resolver.resolve(media: MediaItem(id: id, kind: .anime, title: "Anime"), episode: episode)
                XCTFail("Expected an unmapped release error")
            } catch { XCTAssertEqual(error as? MediaDownloadResolutionError, .unsupportedMedia) }
        }
    }

    func testAnimeReleaseEpisodeUsesTMDBFindCoordinatesRatherThanTVDBNumbering() async throws {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [AnimeCatalogFixtureProtocol.self]
        let catalog = TMDBClient(token: "fixture-key", session: URLSession(configuration: configuration))
        // The local release lists Pokémon's 83rd episode as the first episode of TMDB season 2.
        let payload: CatalogJSON = [
            "mappings": ["anilist_id": 527, "themoviedb_id": "60572", "thetvdb_id": 76703],
            "episodes": ["83": ["tvdbShowId": 76703, "tvdbId": 208400, "episode": "83", "seasonNumber": 9, "episodeNumber": 142]]
        ]
        let match = try await AnimeDownloadCatalog.verify(payload, id: 527, episode: 83, catalog: catalog)
        XCTAssertEqual(match, AnimeFileIdentity(id: 60572, season: 2, episode: 1))
        do {
            _ = try await AnimeDownloadCatalog.verify(payload, id: 527, episode: 84, catalog: catalog)
            XCTFail("A missing release episode must not guess the file coordinates")
        } catch { XCTAssertEqual(error as? MediaDownloadResolutionError, .unverifiedAnimeEpisode) }
    }

    func testAnimeFilmRequiresTheExactIMDbIdentity() async throws {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [AnimeCatalogFixtureProtocol.self]
        let catalog = TMDBClient(token: "fixture-key", session: URLSession(configuration: configuration))
        let payload: CatalogJSON = ["mappings": ["anilist_id": 21519, "themoviedb_id": "372058", "imdb_id": "tt5311514"]]
        let match = try await AnimeDownloadCatalog.verify(payload, id: 21519, episode: 1, catalog: catalog)
        XCTAssertEqual(match, AnimeFileIdentity(id: 372058, season: 0, episode: 0))
        let mismatch: CatalogJSON = ["mappings": ["anilist_id": 21519, "themoviedb_id": "372058", "imdb_id": "tt1234567"]]
        do {
            _ = try await AnimeDownloadCatalog.verify(mismatch, id: 21519, episode: 1, catalog: catalog)
            XCTFail("A mismatched film must remain unavailable")
        } catch { XCTAssertEqual(error as? MediaDownloadResolutionError, .unverifiedAnimeEpisode) }
    }

    private enum TestError: Error { case failed }
    private static func source(quality: Int, hls: Bool) -> ResolvedMediaDownload {
        let url = URL(string: hls ? "https://vixsrc.to/playlist/123" : "https://video.example/episode.mp4")!
        var source = ResolvedMediaDownload(url: url, quality: quality, sourceID: hls ? "VixSrc" : "VidLink",
            transport: hls ? .hlsVOD : .progressiveFile, audioLanguage: hls ? "en" : nil)
        if hls { source.hlsSource = HLSDownloadSource(masterURL: url, quality: quality, audioLanguage: "en", protection: .clearOrIdentityAES128, isVOD: true) }
        return source
    }
}

private final class AnimeCatalogFixtureProtocol: URLProtocol {
    override class func canInit(with request: URLRequest) -> Bool { request.url?.host == "api.themoviedb.org" }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func startLoading() {
        guard let url = request.url else { return }
        let body: String
        switch url.path {
        case "/3/find/208400":
            body = #"{"tv_episode_results":[{"id":101,"show_id":60572,"season_number":2,"episode_number":1,"media_type":"tv_episode"}]}"#
        case "/3/movie/372058/external_ids":
            body = #"{"id":372058,"imdb_id":"tt5311514"}"#
        default:
            client?.urlProtocol(self, didFailWithError: URLError(.badURL)); return
        }
        guard let response = HTTPURLResponse(url: url, statusCode: 200, httpVersion: "HTTP/1.1",
                                            headerFields: ["Content-Type": "application/json"]) else { return }
        client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: Data(body.utf8))
        client?.urlProtocolDidFinishLoading(self)
    }
    override func stopLoading() {}
}
