import XCTest
@testable import Streamify

final class StreamifyPlayerAPITests: XCTestCase {
    private typealias API = StreamifyPlayerAPI
    private let movie = MediaItem(id: 42, kind: .movie, title: "Film")
    private let series = MediaItem(id: 84, kind: .tv, title: "Series")

    func testInitialCaptionsPreferDefaultDialogueOverUnrelatedForcedTrack() throws {
        let signs = ["url": "/api/player/media?token=a.sig", "label": "Signs", "language": "de", "forced": true] as [String: Any]
        let dialogue = ["url": "/api/player/media?token=b.sig", "label": "English", "language": "en", "default": true] as [String: Any]
        let both = try source(["subtitles": [signs, dialogue]])
        XCTAssertEqual(both.initialSubtitle(preferredLanguages: ["de-DE"])?.label, "English")
        let forced = try source(["subtitles": [signs]])
        XCTAssertNil(forced.initialSubtitle(preferredLanguages: ["fr-CA"]))
        XCTAssertEqual(forced.initialSubtitle(preferredLanguages: ["de-AT"])?.label, "Signs")
    }

    func testProviderOrderAndExactCatalogIdentity() throws {
        XCTAssertEqual(API.candidates(for: "framex"), ["framex", "streamex"])
        XCTAssertEqual(API.candidates(for: "streamex"), ["streamex"])
        XCTAssertEqual(API.candidates(for: "unknown"), [])
        let film = try API.sourceURL(media: movie, season: 4, episode: 8, provider: "framex")
        XCTAssertEqual(film.absoluteString, "https://streamify.watch/api/player/source?provider=framex&kind=movie&id=42")
        let show = try API.sourceURL(media: series, season: 4, episode: 8, provider: "streamex")
        XCTAssertEqual(show.absoluteString, "https://streamify.watch/api/player/source?provider=streamex&kind=tv&id=84&season=4&episode=8")
        XCTAssertThrowsError(try API.sourceURL(media: movie, season: 1, episode: 1, provider: "unknown"))
        XCTAssertThrowsError(try API.sourceURL(media: series, season: 0, episode: 4, provider: "streamex"))
        XCTAssertThrowsError(try API.sourceURL(media: series, season: 1, episode: -1, provider: "framex"))
        let anime = MediaItem(id: 42, kind: .anime, title: "Anime")
        XCTAssertThrowsError(try API.sourceURL(media: anime, season: 1, episode: 1, provider: "framex"))
    }

    private func source(_ overrides: [String: Any] = [:]) throws -> API.Source {
        let row: [String: Any] = ["label": "FrameX", "provider": "framex", "type": "hls",
                                  "url": "/api/player/media?token=pa_yl-oad.s_ig-1", "expiresAt": 120_000]
        let data = try JSONSerialization.data(withJSONObject: row.merging(overrides) { _, new in new })
        return try API.decodeSource(data, provider: "framex", now: Date(timeIntervalSince1970: 100))
    }

    func testSourceRequiresNativeTransportCurrentProviderAndValidExpiry() throws {
        let playlist = try source()
        XCTAssertEqual(playlist.url.absoluteString, "https://streamify.watch/api/player/media?token=pa_yl-oad.s_ig-1")
        XCTAssertEqual(playlist.mimeType, "application/vnd.apple.mpegurl")
        XCTAssertEqual(try source(["type": "mp4"]).mimeType, "video/mp4")
        XCTAssertThrowsError(try source(["provider": "streamex"]))
        XCTAssertThrowsError(try source(["type": "iframe"]))
        XCTAssertThrowsError(try source(["transport": "browser-leaf"]))
        XCTAssertThrowsError(try source(["expiresAt": 100_000]))
        XCTAssertThrowsError(try source(["expiresAt": NSNull()]))
    }

    func testAddressGuardsApplyToBothVideoAndSubtitleURLs() throws {
        let path = "/api/player/media?token=data.sig"
        for url in ["http://streamify.watch" + path, "https://streamify.watch.example" + path,
                    "//example.com" + path, "https://user@streamify.watch" + path,
                    "https://streamify.watch:8484" + path, path + "#fragment", path + "&token=b.c",
                    path + "&url=other", path + "\n", path + "\\", path + "%0A",
                    "/api/player/media?token=", "/api/player/media?token=invalid",
                    "/api/player/media?token=" + String(repeating: "a", count: 24_577) + ".sig",
                    "/api/player/other?token=data.sig"] {
            XCTAssertThrowsError(try source(["url": url]))
            let valid = try source(["subtitles": [["url": url, "label": "English", "language": "en"]]])
            XCTAssertTrue(valid.subtitles.isEmpty)
        }
    }

    func testCaptionFilteringDeduplicatesBeforeApplyingLimit() throws {
        let tracks: [[String: Any]] = (0..<40).map { index in
            ["url": "/api/player/media?token=track\(index).sig", "label": "English \(index)",
             "language": "EN-us", "forced": index == 1, "default": true]
        }
        let bad: [Any] = [NSNull(), "unknown",
                          ["url": "/api/player/media?token=track.sig", "label": "X\nY", "language": "fr"],
                          ["url": "/api/player/media?token=track.sig", "label": "French", "language": "French"]]
        let payload: [Any] = bad + [tracks[0]] + tracks
        let parsed = try source(["subtitles": payload])
        XCTAssertEqual(parsed.subtitles.count, 32)
        XCTAssertEqual(parsed.subtitles.first?.language, "en-us")
        XCTAssertEqual(parsed.subtitles.first?.isDefault, true)
        XCTAssertEqual(parsed.subtitles.last?.label, "English 31")
        let forced = try XCTUnwrap(parsed.subtitles.first(where: \.isForced))
        XCTAssertFalse(forced.isDefault)
    }

    func testTimingPromptsRespectExactEpisodeConfidenceAndRuntime() throws {
        let payload = Data("""
        {"imdb_id":"tt1234567","season":2,"episode":3,"media_type":"tv","is_movie":false,
         "intro":{"start_sec":10,"end_sec":60,"confidence":0.8,"submission_count":1},
         "outro":{"start_sec":1100,"end_sec":1198,"confidence":1,"submission_count":3}}
        """.utf8)
        let segments = try API.decodeSegments(payload, imdbID: "tt1234567", season: 2, episode: 3)
        XCTAssertThrowsError(try API.decodeSegments(payload, imdbID: "tt1234568", season: 2, episode: 3))
        XCTAssertThrowsError(try API.decodeSegments(payload, imdbID: "tt1234567", season: 1, episode: 3))
        XCTAssertThrowsError(try API.decodeSegments(payload, imdbID: "tt1234567", season: 2, episode: 4))
        XCTAssertEqual(segments.introEnd(at: 10, duration: 1200), 60)
        XCTAssertNil(segments.introEnd(at: 15, duration: 1200))
        XCTAssertNil(segments.introEnd(at: 10, duration: 100))
        XCTAssertTrue(segments.shouldOfferNext(at: 1100, duration: 1200))
        XCTAssertFalse(segments.shouldOfferNext(at: 1099, duration: 1200))
        XCTAssertFalse(segments.shouldOfferNext(at: 1100, duration: 1280))
        XCTAssertFalse(segments.shouldOfferNext(at: 1100, duration: 1130))
    }

    func testSourceToSubtitleAndOptionalTimingsOverHTTP() async throws {
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [StreamifyPlayerFixture.self]
        let session = URLSession(configuration: config)
        defer { session.invalidateAndCancel() }
        let source = try await API.resolve(media: series, season: 2, episode: 3, provider: "streamex", session: session)
        XCTAssertEqual(source.provider, "streamex")
        let track = try XCTUnwrap(source.subtitles.first)
        let cues = try await API.subtitleCues(track, session: session)
        XCTAssertEqual(cues, [OfflineSubtitleCue(start: 1, end: 3.5, text: "Hi")])
        let segments = try await API.segments(imdbID: "tt1234567", season: 2, episode: 3, session: session)
        XCTAssertNil(segments.intro, "Low-confidence timings should be ignored")
        XCTAssertNil(segments.outro, "The no_outro flag wins over a conflicting value")
        do {
            _ = try await API.resolve(media: movie, season: 1, episode: 1, provider: "framex", session: session)
            XCTFail("An HTML error page must not be given to AVPlayer")
        } catch {
            XCTAssertEqual((error as? URLError)?.code, .badServerResponse)
        }
    }
}

private final class StreamifyPlayerFixture: URLProtocol {
    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func stopLoading() {}

    override func startLoading() {
        guard let url = request.url, url.host == "streamify.watch", url.scheme == "https" else {
            client?.urlProtocol(self, didFailWithError: URLError(.badURL))
            return
        }
        let body: String
        var type = "application/json"
        switch url.query {
        case "provider=streamex&kind=tv&id=84&season=2&episode=3":
            body = """
            {"provider":"streamex","type":"mp4","label":"StreamEx","expiresAt":4102444800000,
             "url":"https://streamify.watch/api/player/media?token=movie.sig",
             "subtitles":[{"url":"/api/player/media?token=subs.sig","language":"en","label":"English"}]}
            """
        case "token=subs.sig":
            type = "text/vtt; charset=utf-8"
            body = "WEBVTT\n\n00:00:01.000 --> 00:00:03.500\nHi\n"
        case "imdb_id=tt1234567&season=2&episode=3":
            body = """
            {"imdb_id":"tt1234567","season":2,"episode":3,"media_type":"tv","is_movie":false,
             "intro":{"start_sec":0,"end_sec":60,"confidence":0.6,"submission_count":3},
             "no_outro":true,"outro":{"start_sec":1100,"end_sec":1198,"confidence":1,"submission_count":3}}
            """
        default:
            type = "text/html"
            body = "<!doctype html>"
        }
        let response = HTTPURLResponse(url: url, statusCode: 200, httpVersion: "HTTP/1.1",
                                       headerFields: ["Content-Type": type])!
        client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: Data(body.utf8))
        client?.urlProtocolDidFinishLoading(self)
    }
}
