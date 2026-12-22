import Foundation
import XCTest
@testable import Streamify

final class OfficialCollegeSourceTests: XCTestCase {
    private func game(_ league: SportsLeague = .ncaam, state: String = "in") -> SportsGame {
        SportsGame(eventID: "401911707", league: league, date: Date(), state: state, status: "Live",
            home: SportsTeam(id: "1", name: "Tennessee State Tigers", abbreviation: "TSU", logo: ""),
            away: SportsTeam(id: "2", name: "Murray State Racers", abbreviation: "MUR", logo: ""), venue: "", broadcasts: "", link: "")
    }
    func testCanonicalOfficialYouTubeAddressesRejectOtherHostsPathsCredentialsAndQueries() {
        XCTAssertEqual(SportsService.officialCollegeEmbed("https://www.youtube.com/embed/zVVdBffub48")?.lastPathComponent, "zVVdBffub48")
        for address in ["http://www.youtube.com/embed/zVVdBffub48", "https://www.youtube.com.evil.example/embed/zVVdBffub48",
            "https://youtube.com/embed/zVVdBffub48", "https://www.youtube.com/watch?v=zVVdBffub48",
            "https://user@www.youtube.com/embed/zVVdBffub48", "https://www.youtube.com:8443/embed/zVVdBffub48",
            "https://www.youtube.com/embed/short", "https://www.youtube.com/embed/zVVdBffub48?other=1",
            "https://www.youtube.com/embed/zVVdBffub48#other", "https://www.youtube.com/embed/%7aVVdBffub48"] {
            XCTAssertNil(SportsService.officialCollegeEmbed(address), address)
        }
    }
    func testOfficialLookupUsesExactCollegeIdentityAndSurvivesThirdPartyFailures() async throws {
        let fixture = OfficialCollegeFixture(body: [["embedUrl": "https://www.youtube.com/embed/zVVdBffub48", "label": "Official · The Field of 68"]])
        defer { fixture.session.invalidateAndCancel() }
        let streams = try await SportsService(session: fixture.session).streams(game())
        XCTAssertEqual(streams.map(\.title), ["Official · The Field of 68"])
        XCTAssertEqual(streams.first?.url.absoluteString, "https://www.youtube.com/embed/zVVdBffub48")
        let request = try XCTUnwrap(fixture.requests.first { $0.host == "streamify.watch" && $0.path == "/api/official-streams" })
        let parts = try XCTUnwrap(URLComponents(url: request, resolvingAgainstBaseURL: false))
        XCTAssertEqual(parts.path, "/api/official-streams")
        XCTAssertEqual(parts.queryItems?.first { $0.name == "league" }?.value, "mens-college-basketball")
        XCTAssertEqual(parts.queryItems?.first { $0.name == "gameId" }?.value, "401911707")
    }
    func testOfficialCandidatesAreDeduplicatedAndNeverOfferedForFinalOrOtherSports() {
        let values: [[String: Any]] = [["embedUrl": "https://www.youtube.com/embed/zVVdBffub48", "label": "Official"],
            ["embedUrl": "https://www.youtube.com/embed/zVVdBffub48"], ["embedUrl": "https://evil.example/video"]]
        XCTAssertEqual(SportsService.officialCollegeSources(values, game: game(.ncaaw)).count, 1)
        XCTAssertTrue(SportsService.officialCollegeSources(values, game: game(state: "post")).isEmpty)
        XCTAssertTrue(SportsService.officialCollegeSources(values, game: game(.nba)).isEmpty)
    }
    func testNoPublishedOfficialVideoProducesAnEmptyResultAndFinalGameMakesNoRequests() async throws {
        let fixture = OfficialCollegeFixture(body: [])
        defer { fixture.session.invalidateAndCancel() }
        let service = SportsService(session: fixture.session)
        let final = try await service.streams(game(state: "post"))
        XCTAssertTrue(final.isEmpty)
        XCTAssertTrue(fixture.requests.isEmpty)
        let live = try await service.streams(game())
        XCTAssertTrue(live.isEmpty)
    }

    func testSharedCollegeAPIAddsBothLeaguesAndDeduplicatesTheOfficialSource() async throws {
        for league in [SportsLeague.ncaam, .ncaaw] {
            let official: [String: Any] = ["embedUrl": "https://www.youtube.com/embed/zVVdBffub48", "label": "Official · The Field of 68"]
            let shared: [String: Any] = ["embedUrl": "https://fixture.streamify.test/published-college", "label": "Published college source"]
            let fixture = OfficialCollegeFixture(body: [official], aggregateBody: [shared, official, shared])
            defer { fixture.session.invalidateAndCancel() }
            let streams = try await SportsService(session: fixture.session).streams(game(league))
            XCTAssertEqual(streams.map(\.title), ["Official · The Field of 68", "Published college source"])
            let requests = fixture.requests.filter { $0.host == "streamify.watch" && $0.path == "/api/streams" }
            XCTAssertEqual(requests.count, 1)
            let request = try XCTUnwrap(requests.first)
            let parts = try XCTUnwrap(URLComponents(url: request, resolvingAgainstBaseURL: false))
            XCTAssertEqual(parts.queryItems?.first { $0.name == "league" }?.value, league.rawValue)
            XCTAssertEqual(parts.queryItems?.first { $0.name == "gameId" }?.value, "401911707")
            XCTAssertTrue(fixture.requests.allSatisfy { $0.host != "fixture.streamify.test" }, "Discovery never opens a player.")
        }
    }

    func testSharedCollegeFailureRetainsPublishedOfficialSources() async throws {
        let fixture = OfficialCollegeFixture(body: [["embedUrl": "https://www.youtube.com/embed/zVVdBffub48", "label": "Official"]],
            aggregateStatus: 503)
        defer { fixture.session.invalidateAndCancel() }
        let streams = try await SportsService(session: fixture.session).streams(game())
        XCTAssertEqual(streams.map(\.url.absoluteString), ["https://www.youtube.com/embed/zVVdBffub48"])
        XCTAssertTrue(fixture.requests.contains { $0.path == "/api/streams" })
    }

    func testSharedCollegeSourcesRejectUnsafePlayersAndPreservePublishedQueries() {
        let accepted = "https://fixture.streamify.test/published?channel=12"
        var values: [[String: Any]] = [["embedUrl": accepted, "label": "  Published   source  "]]
        values += ["http://fixture.streamify.test/player", "javascript:alert(1)", "/embed/guessed",
             "https://user:secret@fixture.streamify.test/player", "https://fixture.streamify.test:8443/player",
             "https://fixture.streamify.test/\nplayer"].map { ["embedUrl": $0] }
        let streams = SportsService.sharedCollegeSources(values + [["embedUrl": accepted]], game: game())
        XCTAssertEqual(streams.map(\.url.absoluteString), [accepted])
        XCTAssertEqual(streams.map(\.title), ["Published source"])
        XCTAssertTrue(SportsService.sharedCollegeSources(values, game: game(.nba)).isEmpty)
        XCTAssertTrue(SportsService.sharedCollegeSources(values, game: game(state: "post")).isEmpty)
    }
}

private final class OfficialCollegeFixture: @unchecked Sendable {
    let session: URLSession
    let data: Data
    private let aggregateData: Data
    private let aggregateStatus: Int
    private let lock = NSLock()
    private var recorded: [URL] = []
    private let id = UUID().uuidString
    var requests: [URL] { lock.lock(); defer { lock.unlock() }; return recorded }
    init(body: [[String: Any]], aggregateBody: [[String: Any]] = [], aggregateStatus: Int = 200) {
        data = try! JSONSerialization.data(withJSONObject: body)
        aggregateData = try! JSONSerialization.data(withJSONObject: aggregateBody)
        self.aggregateStatus = aggregateStatus
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [OfficialCollegeProtocol.self]
        configuration.httpAdditionalHeaders = ["X-Official-College-Test": id]
        session = URLSession(configuration: configuration)
        OfficialCollegeProtocol.register(self, id: id)
    }
    deinit { OfficialCollegeProtocol.unregister(id) }
    func response(_ request: URLRequest) -> (Int, Data) {
        if let url = request.url { lock.lock(); recorded.append(url); lock.unlock() }
        if request.url?.host == "streamify.watch", request.url?.path == "/api/streams" { return (aggregateStatus, aggregateData) }
        return request.url?.host == "streamify.watch" ? (200, data) : (503, Data("{}".utf8))
    }
}
private final class OfficialCollegeProtocol: URLProtocol {
    private final class WeakFixture {
        weak var value: OfficialCollegeFixture?
        init(_ value: OfficialCollegeFixture) { self.value = value }
    }
    private static let lock = NSLock()
    private static var fixtures: [String: WeakFixture] = [:]
    static func register(_ fixture: OfficialCollegeFixture, id: String) { lock.lock(); fixtures[id] = WeakFixture(fixture); lock.unlock() }
    static func unregister(_ id: String) { lock.lock(); fixtures.removeValue(forKey: id); lock.unlock() }
    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func startLoading() {
        Self.lock.lock(); let fixture = request.value(forHTTPHeaderField: "X-Official-College-Test").flatMap { Self.fixtures[$0]?.value }; Self.lock.unlock()
        guard let fixture, let url = request.url else { client?.urlProtocol(self, didFailWithError: URLError(.badServerResponse)); return }
        let (status, data) = fixture.response(request)
        guard let response = HTTPURLResponse(url: url, statusCode: status,
            httpVersion: nil, headerFields: ["Content-Type": "application/json"]) else { client?.urlProtocol(self, didFailWithError: URLError(.badServerResponse)); return }
        client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: data)
        client?.urlProtocolDidFinishLoading(self)
    }
    override func stopLoading() {}
}
