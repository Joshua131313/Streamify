import Foundation
import CoreFoundation

/// Today includes games still in progress from the preceding local date.
/// Resolve duplicate states before date filtering so a stale live copy cannot
/// bring a game back after another response has already reported it final.
enum SportsScheduleDayPolicy {
    static func canonicalGames(_ games: [SportsGame]) -> [SportsGame] {
        var latest: [String: SportsGame] = [:]
        for game in games {
            if let previous = latest[game.id], phase(previous) > phase(game) { continue }
            latest[game.id] = game
        }
        return latest.values.sorted {
            if $0.date != $1.date { return ($0.date ?? .distantFuture) < ($1.date ?? .distantFuture) }
            return $0.id < $1.id
        }
    }

    static func games(_ games: [SportsGame], for day: Date, now: Date, calendar: Calendar) -> [SportsGame] {
        canonicalGames(games).filter { includes($0, on: day, now: now, calendar: calendar) }
    }

    static func includes(_ game: SportsGame, on day: Date, now: Date, calendar: Calendar) -> Bool {
        guard let start = game.date else { return false }
        if calendar.isDate(start, inSameDayAs: day) { return true }
        let today = calendar.startOfDay(for: now)
        guard calendar.isDate(day, inSameDayAs: today), game.isLive || game.isInPostgameWindow(at: now),
              let yesterday = calendar.date(byAdding: .day, value: -1, to: today) else { return false }
        return start >= yesterday && start < today
    }

    static func markerDay(for game: SportsGame, now: Date, calendar: Calendar) -> Date? {
        guard let start = game.date else { return nil }
        let today = calendar.startOfDay(for: now)
        return start < today && includes(game, on: today, now: now, calendar: calendar) ? today : calendar.startOfDay(for: start)
    }

    static func selectedDay(_ selection: Date, now: Date, calendar: Calendar) -> Date {
        let today = calendar.startOfDay(for: now)
        let firstDay = calendar.date(byAdding: .day, value: -2, to: today) ?? today
        let lastDay = calendar.date(byAdding: .day, value: 13, to: today) ?? today
        return min(lastDay, max(firstDay, calendar.startOfDay(for: selection)))
    }

    private static func phase(_ game: SportsGame) -> Int {
        game.isFinal ? 2 : game.isLive ? 1 : 0
    }
}

enum SportsStreamCatalog: Sendable, Equatable {
    case automatic, timStreams, streamed
}

/// ESPN supplies game identities; providers supply their own actual player URLs.
struct SportsService: Sendable {
    var backend = ""
    var session: URLSession = .shared
    var calendar: Calendar = .current
    var now: @Sendable () -> Date = { Date() }
    var forceReload = false
    var streamCatalog: SportsStreamCatalog = .automatic
    var postgameHistory = SportsPostgameHistory.shared
    // Both names are explicitly configured by the provider's own frontend.
    // Keep its normal .com API first when a device cannot resolve timst.top.
    var timStreamAPIHosts = ["tim-streams.com", "timst.top"]
    private static let timStreamHostnames: Set<String> = ["tim-streams.com", "timst.top"]
    private static let cflAPI = "https://streamify.watch/api"

    static func cflScoreboardURL(date: String, includeNeighbors: Bool = false) -> String {
        "\(cflAPI)/scores?league=cfl&date=\(date)\(includeNeighbors ? "&live=1" : "")"
    }

    static func cflDateKey(_ date: Date, timeZone: TimeZone) -> String {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.calendar = Calendar(identifier: .gregorian)
        formatter.timeZone = timeZone
        formatter.dateFormat = "yyyyMMdd"
        return formatter.string(from: date)
    }

    private static func cflGameURL(_ endpoint: String, game: SportsGame) -> String {
        var url = "\(cflAPI)/\(endpoint)?league=cfl&gameId=\(game.eventID)"
        if let date = game.date { url += "&date=\(cflDateKey(date, timeZone: TimeZone(secondsFromGMT: 0)!))" }
        return url
    }

    private func cflArray(_ url: String) async throws -> [[String: Any]] {
        guard let result = try await json(url) as? [[String: Any]] else { throw SportsServiceError.invalidResponse }
        return result
    }

    func cflCalendar(first: Date, last: Date) async throws -> (days: [Date], partial: Bool) {
        let leagueTime = TimeZone(identifier: "America/Toronto")!
        let cutoff = calendar.date(byAdding: .day, value: 1, to: last) ?? last
        let dates = "\(Self.cflDateKey(first, timeZone: leagueTime))-\(Self.cflDateKey(cutoff.addingTimeInterval(-1), timeZone: leagueTime))"
        let value = try await object("\(Self.cflAPI)/calendar?league=cfl&date=\(dates)")
        guard let timestamps = value["dates"] as? [String], timestamps.count <= 64 else { throw SportsServiceError.invalidResponse }
        let days = Set(timestamps.compactMap(Self.parseDate).map(calendar.startOfDay(for:))).filter { $0 >= first && $0 <= last }.sorted()
        return (days, value["partial"] as? Bool ?? false)
    }

    static func cflTeam(_ value: [String: Any]) -> SportsTeam? {
        let id = value.sportsText("id"), name = value.sportsText("name")
        guard validEventID(id), !name.isEmpty else { return nil }
        return SportsTeam(id: id, name: name, abbreviation: value.sportsText("abbrev"), logo: value.sportsText("logo"),
            score: value.sportsText("score"), record: value.sportsText("record"),
            streamNames: value["streamNames"] as? [String] ?? [], primaryColorHex: teamColor(value.sportsText("color")))
    }

    static func cflGame(_ value: [String: Any]) -> SportsGame? {
        let id = value.sportsText("id"), state = value.sportsText("state")
        let teams = value.sportsObjects("teams")
        guard validEventID(id), value.sportsText("league") == "cfl", ["pre", "in", "post"].contains(state),
              let date = parseDate(value.sportsText("date")), teams.count == 2,
              let away = teams.first(where: { $0.sportsText("homeAway") == "away" }).flatMap(cflTeam),
              let home = teams.first(where: { $0.sportsText("homeAway") == "home" }).flatMap(cflTeam), home.id != away.id else { return nil }
        let situation = value.sportsObject("situation")
        let status: [String: Any] = ["period": value["period"] ?? NSNull(), "displayClock": value["clock"] ?? NSNull()]
        var seen = Set<URL>()
        let broadcastLinks = value.sportsObjects("broadcastLinks").prefix(12).compactMap { link -> SportsBroadcastLink? in
            let label = link.sportsText("label").trimmingCharacters(in: .whitespacesAndNewlines)
            let hosts: Set<String> = ["www.tsn.ca", "www.ctv.ca", "www.crave.ca", "www.rds.ca", "cfl.ca", "www.dazn.com"]
            guard !label.isEmpty, let url = sportsHTTPSURL(link.sportsText("url")), let host = url.host, hosts.contains(host.lowercased()),
                  url.port == nil || url.port == 443, seen.insert(url).inserted else { return nil }
            return SportsBroadcastLink(label: String(label.prefix(80)), url: url)
        }
        let eventName = (value["notes"] as? [String])?.first(where: { !$0.isEmpty }).map { String($0.prefix(80)) }
        return SportsGame(eventID: id, league: .cfl, date: date, state: state, status: value.sportsText("detail"),
            home: home, away: away, venue: value.sportsText("venue"), broadcasts: value.sportsText("broadcast"), link: "https://cfl.ca/games/\(id)/",
            liveSituation: liveSituation(situation, status: status, state: state, league: .cfl, home: home, away: away), broadcastLinks: broadcastLinks,
            eventName: eventName, endedAt: state == "post" ? parseDate(value.sportsText("endedAt")) : nil)
    }

    private func cflCenter(_ fallback: SportsGame) async throws -> SportsGameCenter {
        guard Self.validEventID(fallback.eventID), let response = try await cflArray(Self.cflGameURL("game", game: fallback))
            .first(where: { $0.sportsText("id") == fallback.eventID }), let fresh = Self.cflGame(response),
            fresh.away.id == fallback.away.id, fresh.home.id == fallback.home.id else { throw SportsServiceError.invalidResponse }
        let game = observePostgame([fresh])[0]
        let teams = response.sportsObjects("teams")
        func scores(_ team: SportsTeam) -> [String] {
            teams.first { $0.sportsText("id") == team.id }?["linescores"] as? [String] ?? []
        }
        let away = scores(game.away), home = scores(game.home)
        let scoring = (0..<min(50, max(away.count, home.count))).compactMap { index -> SportsStatRow? in
            let a = away.indices.contains(index) ? away[index] : ""
            let h = home.indices.contains(index) ? home[index] : ""
            guard !a.isEmpty || !h.isEmpty else { return nil }
            let period = index + 1
            return SportsStatRow(id: String(period), label: game.league.periodTitle(period),
                away: a.isEmpty ? "—" : a, home: h.isEmpty ? "—" : h, period: period)
        }
        let details = response.sportsObject("details")
        func stats(_ team: SportsTeam) -> [[String: Any]] {
            details.sportsObjects("teamStats").first { $0.sportsText("id") == team.id }?.sportsObjects("stats")
                ?? teams.first { $0.sportsText("id") == team.id }?.sportsObjects("stats") ?? []
        }
        let awayStats = stats(game.away), homeStats = stats(game.home)
        var seen = Set<String>()
        let statistics = (awayStats + homeStats).compactMap { stat -> SportsStatRow? in
            let name = stat.sportsText("name"), label = stat.sportsText("label")
            guard !name.isEmpty, seen.insert(name).inserted else { return nil }
            return SportsStatRow(id: name, label: label.isEmpty ? name : label,
                away: awayStats.first { $0.sportsText("name") == name }?.sportsText("value") ?? "—",
                home: homeStats.first { $0.sportsText("name") == name }?.sportsText("value") ?? "—")
        }
        let plays = details.sportsObjects("scoringPlays").compactMap { play -> SportsGamePlay? in
            let id = play.sportsText("id"), text = play.sportsText("text")
            guard !id.isEmpty, !text.isEmpty, let period = Int(play.sportsText("period")), (1...50).contains(period) else { return nil }
            return SportsGamePlay(id: id, period: period, clock: play.sportsText("clock"), text: text,
                awayScore: play.sportsText("awayScore"), homeScore: play.sportsText("homeScore"), teamID: play.sportsText("teamId"), scoring: true)
        }
        let grouped = Dictionary(grouping: plays, by: \.period)
        let periods = grouped.keys.sorted().map { SportsPlayPeriod(number: $0, plays: grouped[$0] ?? []) }
        let latest = response.sportsObject("situation").sportsText("lastPlay")
        let players = details.sportsObjects("playerStats").compactMap { group -> SportsPlayerStatGroup? in
            let id = group.sportsText("teamId"), title = group.sportsText("label")
            guard [game.away.id, game.home.id].contains(id), let columns = group["columns"] as? [String] else { return nil }
            let rows = group.sportsObjects("players").compactMap { player -> SportsPlayerStatLine? in
                let playerID = player.sportsText("id"), name = player.sportsText("name")
                guard !playerID.isEmpty, !name.isEmpty, let values = player["values"] as? [String] else { return nil }
                return SportsPlayerStatLine(id: playerID, name: name, number: player.sportsText("number"), position: player.sportsText("position"),
                    photo: player.sportsText("portrait"), values: Array(values.prefix(columns.count)), didNotPlay: false)
            }
            guard !rows.isEmpty else { return nil }
            return SportsPlayerStatGroup(id: "\(id):\(group.sportsText("name"))", teamID: id, title: title, labels: columns, descriptions: [], players: rows)
        }
        return SportsGameCenter(game: game, scoring: scoring, statistics: statistics, latest: latest.isEmpty ? plays.last?.text ?? "" : latest,
            playByPlay: periods, playerStats: players)
    }

    private func json(_ value: String) async throws -> Any {
        guard let url = sportsHTTPSURL(value) else { throw SportsServiceError.invalidURL }
        var request = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData)
        request.timeoutInterval = 20
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        request.setValue("Streamify/1.1", forHTTPHeaderField: "User-Agent")
        let prepared = request
        let lifetime: TimeInterval = url.path.hasSuffix("/teams") || url.path.hasSuffix("/roster") ? 3600 : 30
        let fetch: @Sendable () async throws -> Data = {
                let (data, response) = try await session.data(for: prepared)
                try Task.checkCancellation()
                guard let http = response as? HTTPURLResponse else { throw SportsServiceError.invalidResponse }
                guard (200...299).contains(http.statusCode) else { throw SportsServiceError.unavailable(http.statusCode) }
                try Self.validateJSONResponse(data, response: http, requestedURL: url)
                return data
            }
        let data: Data
        if (url.host == "streamed.pk" && url.path.hasPrefix("/api/")) ||
            (Self.timStreamHostnames.contains(url.host?.lowercased() ?? "") && url.path.hasPrefix("/api/")) {
            let fresh = url.path.hasPrefix("/api/stream/") || url.path.hasPrefix("/api/watch/")
            data = try await SportsSourceDocumentCache.shared.data(for: prepared, session: session,
                lifetime: fresh ? 0 : 30, validateJSON: true)
        } else {
            data = try await ResponseMemoryCache.shared.data(key: ResponseMemoryCache.key(for: prepared, session: session),
                lifetime: lifetime, reload: forceReload, operation: fetch)
        }
        try Task.checkCancellation()
        return try JSONSerialization.jsonObject(with: data)
    }

    /// A provider can retire an API with a successful HTML homepage redirect.
    /// Do not cache that page, expose a Cocoa parse error, or guess other sources.
    static func validateJSONResponse(_ data: Data, response: HTTPURLResponse, requestedURL: URL) throws {
        let providerAPI = (requestedURL.host?.lowercased() == "streamed.pk" &&
            (requestedURL.path.hasPrefix("/api/matches/") || requestedURL.path.hasPrefix("/api/stream/"))) ||
            (Self.timStreamHostnames.contains(requestedURL.host?.lowercased() ?? "") && requestedURL.path.hasPrefix("/api/"))
        if providerAPI, let finalURL = response.url, finalURL.path.isEmpty || finalURL.path == "/" {
            throw SportsServiceError.streamProviderUnavailable
        }
        do { _ = try JSONSerialization.jsonObject(with: data) }
        catch {
            guard providerAPI else { throw error }
            let prefix = String(decoding: data.prefix(512), as: UTF8.self)
                .drop(while: { $0.isWhitespace || $0 == "\u{FEFF}" })
            if response.mimeType?.lowercased() == "text/html" || prefix.hasPrefix("<") {
                throw SportsServiceError.streamProviderUnavailable
            }
            throw SportsServiceError.invalidResponse
        }
    }

    func object(_ url: String) async throws -> [String: Any] {
        guard let result = try await json(url) as? [String: Any] else { throw SportsServiceError.invalidResponse }
        return result
    }

    static func parseDate(_ value: String) -> Date? {
        let formatter = ISO8601DateFormatter()
        if let date = formatter.date(from: value) { return date }
        formatter.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        if let date = formatter.date(from: value) { return date }
        let short = DateFormatter()
        short.locale = Locale(identifier: "en_US_POSIX")
        short.dateFormat = "yyyy-MM-dd'T'HH:mmX"
        return short.date(from: value)
    }

    func observePostgame(_ games: [SportsGame], at reference: Date? = nil) -> [SportsGame] {
        postgameHistory.observe(games, at: reference ?? now())
    }

    private func scheduledGames(_ games: [SportsGame], day: Date, now: Date) -> [SportsGame] {
        let observed = observePostgame(SportsScheduleDayPolicy.canonicalGames(games), at: now)
        return SportsScheduleDayPolicy.games(observed, for: day, now: now, calendar: calendar)
    }

    static func summaryEnd(_ response: [String: Any], game: SportsGame) -> Date? {
        let header = response.sportsObject("header")
        let type = header.sportsObjects("competitions").first?.sportsObject("status").sportsObject("type")
        guard game.isCompleted, type?.sportsText("name") == "STATUS_FINAL" else { return nil }
        if let end = parseDate(response.sportsObject("meta").sportsText("lastPlayWallClock")) { return end }
        let drives = response.sportsObject("drives")
        let plays = response.sportsObjects("plays") + drives.sportsObjects("previous").flatMap { $0.sportsObjects("plays") }
            + drives.sportsObject("current").sportsObjects("plays")
        let terminal = ["end of game", "end of the game", "end game", "game over"]
        return plays.compactMap { play -> Date? in
            let labels = [play.sportsText("text"), play.sportsObject("type").sportsText("text")]
                .map { $0.lowercased().trimmingCharacters(in: .punctuationCharacters.union(.whitespacesAndNewlines)) }
            guard labels.contains(where: terminal.contains) else { return nil }
            return parseDate(play.sportsText("wallclock"))
        }.max()
    }

    private func parseTeam(_ raw: [String: Any]) -> SportsTeam {
        SportsTeam(id: raw.sportsText("id"), name: raw.sportsText("displayName"), abbreviation: raw.sportsText("abbreviation"),
                   logo: raw.sportsObjects("logos").first?.sportsText("href") ?? raw.sportsText("logo"),
                   record: raw.sportsObject("record").sportsObjects("items").first?.sportsText("summary") ?? "",
                   streamNames: [raw.sportsText("displayName"), raw.sportsText("shortDisplayName"), raw.sportsText("location")].filter { !$0.isEmpty },
                   primaryColorHex: Self.teamColor(raw.sportsText("color")))
    }

    static func teamColor(_ value: String) -> String? {
        let value = value.trimmingCharacters(in: .whitespacesAndNewlines)
        let hex = value.hasPrefix("#") ? String(value.dropFirst()) : value
        guard hex.range(of: "^[0-9a-fA-F]{6}$", options: .regularExpression) != nil else { return nil }
        return hex.uppercased()
    }

    func parseGame(_ raw: [String: Any], league: SportsLeague, situationOverride: [String: Any]? = nil) -> SportsGame? {
        guard let competition = raw.sportsObjects("competitions").first else { return nil }
        let competitors = competition.sportsObjects("competitors")
        func side(_ name: String) -> SportsTeam? {
            guard let entry = competitors.first(where: { $0.sportsText("homeAway") == name }) else { return nil }
            let item = entry.sportsObject("team")
            var team = parseTeam(item)
            team.score = (entry["score"] as? [String: Any])?.sportsText("displayValue") ?? entry.sportsText("score")
            team.record = entry.sportsObjects("records").first?.sportsText("summary") ?? team.record
            if league.isCollegeBasketball { team.rank = Self.count(entry.sportsObject("curatedRank")["current"], range: 1...25) }
            return team
        }
        guard let home = side("home"), let away = side("away"), !home.id.isEmpty, !away.id.isEmpty else { return nil }
        let status = competition["status"] as? [String: Any] ?? raw.sportsObject("status")
        let type = status.sportsObject("type")
        let dateText = raw.sportsText("date").isEmpty ? competition.sportsText("date") : raw.sportsText("date")
        let detail = type.sportsText("shortDetail").isEmpty ? type.sportsText("description") : type.sportsText("shortDetail")
        let eventID = raw.sportsText("id")
        let broadcastEntries = competition.sportsObjects("broadcasts") + competition.sportsObjects("geoBroadcasts")
        var seenBroadcasts = Set<String>()
        let broadcasts = broadcastEntries.flatMap { entry in
            (entry["names"] as? [String] ?? []) + [entry.sportsObject("media").sportsText("shortName")]
        }.map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty && seenBroadcasts.insert($0).inserted }
        var broadcastLinks: [SportsBroadcastLink] = []
        let espnNetwork = #"^(?:espn[+23u]?|espnews|espn deportes|accnx?|acc network(?: extra)?|secn\+?|sec network\+?)$"#
        if league.isCollegeBasketball, Self.validEventID(eventID),
           let channel = broadcasts.first(where: { $0.range(of: espnNetwork, options: [.regularExpression, .caseInsensitive]) != nil }),
           let url = URL(string: "https://www.espn.com/watch/player/_/eventCalendarId/\(eventID)") {
            broadcastLinks = [SportsBroadcastLink(label: channel, url: url)]
        }
        var situation = competition.sportsObject("situation")
            .merging(raw.sportsObject("situation")) { _, latest in latest }
            .merging(situationOverride ?? [:]) { _, latest in latest }
        // ESPN summary headers can publish a possession flag per competitor.
        // The alternating-possession arrow is separate from the current ball.
        // Both false (or both true) remain unknown.
        let possessing = competitors.filter { Self.explicitBool($0["possession"]) == true }
        if ["football", "basketball"].contains(league.sport), possessing.count == 1 {
            situation["competitorPossessionTeamID"] = possessing[0].sportsObject("team").sportsText("id")
        }
        return SportsGame(eventID: eventID, league: league, date: Self.parseDate(dateText), state: type.sportsText("state"),
                          status: detail, home: home, away: away, venue: competition.sportsObject("venue").sportsText("fullName"),
                          broadcasts: broadcasts.joined(separator: " · "), link: raw.sportsObjects("links").first?.sportsText("href") ?? "",
                          liveSituation: Self.liveSituation(situation, status: status, state: type.sportsText("state"), league: league, home: home, away: away),
                          broadcastLinks: broadcastLinks,
                          endedAt: type.sportsText("state") == "post" ? Self.parseDate(competition.sportsText("endedAt")) ?? Self.parseDate(raw.sportsText("endedAt")) : nil)
    }

    static func liveSituation(_ raw: [String: Any], status: [String: Any], state: String,
                              league: SportsLeague, home: SportsTeam, away: SportsTeam) -> SportsLiveSituation? {
        guard state == "in" else { return nil }
        let period = Int(status.sportsText("period")).flatMap { (1...30).contains($0) ? $0 : nil }
        let rawClock = status.sportsText("displayClock").trimmingCharacters(in: .whitespacesAndNewlines)
        let clock = league == .mlb || rawClock.range(of: #"^(?:[0-9]{1,2}:[0-5][0-9](?:\.[0-9]{1,2})?|[0-9]{1,2}(?:\.[0-9]{1,2})?)$"#, options: .regularExpression) == nil ? nil : rawClock
        let possessionObject = raw.sportsObject("possession")
        let possessionCandidates = [raw.sportsText("possession"), possessionObject.sportsText("id"),
            possessionObject.sportsObject("team").sportsText("id"), raw.sportsText("possessionTeamId"),
            raw.sportsText("possessionTeamID"), raw.sportsText("competitorPossessionTeamID"),
            possessionReference(possessionObject.sportsText("$ref"), league: league) ?? "",
            possessionReference(possessionObject.sportsObject("team").sportsText("$ref"), league: league) ?? ""]
        let validPossession = Set(possessionCandidates.filter { !$0.isEmpty && ($0 == home.id || $0 == away.id) })
        let possession = ["football", "basketball"].contains(league.sport) && validPossession.count == 1 ? validPossession.first : nil
        var result = SportsLiveSituation(period: period, clock: clock, possessionTeamID: possession)
        if league == .nfl || league == .ncaaf {
            let short = raw.sportsText("shortDownDistanceText").trimmingCharacters(in: .whitespacesAndNewlines)
            let long = raw.sportsText("downDistanceText").components(separatedBy: " at ").first ?? ""
            let down = (short.isEmpty ? long : short).trimmingCharacters(in: .whitespacesAndNewlines)
            if !down.isEmpty && down.count <= 48 { result.downDistance = down }
            let field = raw.sportsText("possessionText").trimmingCharacters(in: .whitespacesAndNewlines)
            if let position = footballPosition(field, possession: possession, home: home, away: away) {
                result.fieldPosition = field
                result.fieldProgress = position.progress
            }
        }
        if league == .mlb {
            let halfText = status.sportsText("periodPrefix").lowercased()
            let half: SportsInningHalf? = ["top": .top, "bottom": .bottom, "middle": .middle, "mid": .middle, "end": .end][halfText]
            let baseball = SportsBaseballSituation(firstOccupied: baseOccupied(raw["onFirst"]),
                secondOccupied: baseOccupied(raw["onSecond"]), thirdOccupied: baseOccupied(raw["onThird"]),
                balls: count(raw["balls"], range: 0...4), strikes: count(raw["strikes"], range: 0...3),
                outs: count(raw["outs"], range: 0...3), inning: period, half: half)
            if baseball.hasBaseData || baseball.balls != nil || baseball.strikes != nil || baseball.outs != nil || baseball.inning != nil || baseball.half != nil {
                result.baseball = baseball
            }
        }
        return result.period == nil && result.clock == nil && result.possessionTeamID == nil &&
            result.downDistance == nil && result.fieldPosition == nil && result.baseball == nil ? nil : result
    }

    private static func explicitBool(_ raw: Any?) -> Bool? {
        guard let number = raw as? NSNumber, CFGetTypeID(number) == CFBooleanGetTypeID() else { return nil }
        return number.boolValue
    }

    private static func possessionReference(_ value: String, league: SportsLeague) -> String? {
        guard let url = URL(string: value), let scheme = url.scheme?.lowercased(), ["http", "https"].contains(scheme),
              url.host?.lowercased() == "sports.core.api.espn.com", url.user == nil, url.password == nil,
              url.port == nil, url.fragment == nil else { return nil }
        let parts = url.path.split(separator: "/").map(String.init)
        guard parts.count == 7, Array(parts.prefix(6)) == ["v2", "sports", league.sport, "leagues", league.rawValue, "teams"],
              validEventID(parts[6]) else { return nil }
        return parts[6]
    }
    private static func count(_ raw: Any?, range: ClosedRange<Int>) -> Int? {
        guard explicitBool(raw) == nil else { return nil }
        let value: Int?
        if let number = raw as? NSNumber, number.doubleValue.isFinite, number.doubleValue.rounded() == number.doubleValue,
           number.doubleValue >= Double(range.lowerBound), number.doubleValue <= Double(range.upperBound) { value = number.intValue }
        else if let text = raw as? String { value = Int(text) }
        else { value = nil }
        return value.flatMap { range.contains($0) ? $0 : nil }
    }
    private static func baseOccupied(_ raw: Any?) -> Bool? {
        if let flag = explicitBool(raw) { return flag }
        guard let player = raw as? [String: Any] else { return nil }
        let athlete = player.sportsObject("athlete")
        let identifiers = [player.sportsText("playerId"), player.sportsText("id"), athlete.sportsText("id")]
        if identifiers.contains(where: { validEventID($0) && $0.contains(where: { $0 != "0" }) }) { return true }
        // ESPN Core represents an occupied base with an athlete reference.
        if let url = URL(string: athlete.sportsText("$ref")), url.host == "sports.core.api.espn.com",
           url.path.contains("/athletes/"), validEventID(url.lastPathComponent) { return true }
        return nil
    }

    /// ESPN's `possessionText` explicitly identifies the side of midfield. Its
    /// unqualified `yardLine` can use the home team's coordinate system, so it
    /// must not be treated as offense-relative progress or guessed from score.
    private static func footballPosition(_ text: String, possession: String?, home: SportsTeam, away: SportsTeam) -> (progress: Double?, yards: Int)? {
        let parts = text.split(whereSeparator: { $0.isWhitespace })
        guard let final = parts.last, let yards = Int(final), (0...50).contains(yards) else { return nil }
        if parts.count == 1 {
            return yards == 50 ? (possession == nil ? nil : 0.5, yards) : nil
        }
        let abbreviation = parts.dropLast().joined(separator: " ").uppercased()
        let teams = [home, away].filter { !$0.abbreviation.isEmpty && $0.abbreviation.uppercased() == abbreviation }
        guard teams.count == 1, let side = teams.first else { return nil }
        guard let possession else { return (nil, yards) }
        return (Double(side.id == possession ? yards : 100 - yards) / 100, yards)
    }

    private func backendGame(_ raw: [String: Any], league: SportsLeague) -> SportsGame? {
        func side(_ key: String) -> SportsTeam {
            let team = raw.sportsObject(key)
            return SportsTeam(id: team.sportsText("id"), name: team.sportsText("name"), abbreviation: team.sportsText("abbreviation"),
                              logo: team.sportsText("logo"), score: team.sportsText("score"), record: team.sportsText("record"),
                              primaryColorHex: Self.teamColor(team.sportsText("color")))
        }
        let home = side("homeTeam"), away = side("awayTeam")
        guard !home.id.isEmpty, !away.id.isEmpty else { return nil }
        var situation = raw.sportsObject("live")
        if situation["shortDownDistanceText"] == nil { situation["shortDownDistanceText"] = situation["downDistance"] }
        let status: [String: Any] = ["period": raw.sportsObject("period")["current"] ?? raw["period"] ?? NSNull(),
                                     "displayClock": raw["clock"] ?? NSNull()]
        return SportsGame(eventID: raw.sportsText("id"), league: league, date: Self.parseDate(raw.sportsText("date")), state: raw.sportsText("state"),
                          status: raw.sportsText("status"), home: home, away: away, venue: raw.sportsObject("venue").sportsText("name"),
                          broadcasts: (raw["broadcasts"] as? [String] ?? []).joined(separator: " · "), link: raw.sportsText("gameLink"),
                          liveSituation: Self.liveSituation(situation, status: status, state: raw.sportsText("state"), league: league, home: home, away: away),
                          endedAt: raw.sportsText("state") == "post" ? Self.parseDate(raw.sportsText("endedAt")) : nil)
    }

    func schedule(leagues: [SportsLeague], day: Date) async throws -> SportsSchedule {
        let referenceTime = now()
        let selectedDay = calendar.startOfDay(for: day)
        let selected = SportsLeague.allCases.filter { leagues.contains($0) }
        guard !selected.isEmpty else { return SportsSchedule(games: [], failedLeagues: [], partial: false) }
        var games: [SportsGame] = []
        var failures: [SportsLeague] = []
        var partial = false
        // Each league requests its adjacent UTC days in order.
        try await withThrowingTaskGroup(of: LeagueScheduleResult.self) { group in
            for league in selected {
                group.addTask {
                    do {
                        let result = try await self.schedule(league: league, day: selectedDay, now: referenceTime)
                        return LeagueScheduleResult(league: league, schedule: result)
                    } catch is CancellationError { throw CancellationError() }
                    catch { try Task.checkCancellation(); return LeagueScheduleResult(league: league, schedule: nil) }
                }
            }
            for try await result in group {
                if let loaded = result.schedule { games += loaded.games; partial = partial || loaded.partial }
                else { failures.append(result.league) }
            }
        }
        guard failures.count < selected.count else { throw SportsServiceError.noSchedule }
        return SportsSchedule(games: games.sorted { ($0.date ?? .distantFuture) < ($1.date ?? .distantFuture) }, failedLeagues: failures, partial: partial || !failures.isEmpty)
    }

    private struct LeagueScheduleResult: Sendable {
        let league: SportsLeague
        let schedule: SportsSchedule?
    }

    /// The schedule is displayed first. This optional second phase adds current
    /// possession data that the legacy backend omits, without clearing cards or
    /// turning a valid scoreboard into an error when an enrichment feed fails.
    func enrichLiveGames(_ games: [SportsGame], day: Date) async -> [SportsGame] {
        let supported = Set(SportsLeague.allCases.filter { $0 != .cfl && ["football", "basketball", "baseball"].contains($0.sport) })
        let missing = games.filter {
            $0.isLive && supported.contains($0.league) &&
            ($0.home.primaryColorHex == nil || $0.away.primaryColorHex == nil ||
             ($0.league == .mlb ? $0.liveSituation?.baseball?.hasBaseData != true : $0.possessionTeam == nil))
        }
        guard !Task.isCancelled else { return games }
        if missing.isEmpty { return await enrichHockey(games) }
        let utc = DateFormatter()
        utc.locale = Locale(identifier: "en_US_POSIX")
        utc.timeZone = TimeZone(secondsFromGMT: 0)
        utc.dateFormat = "yyyyMMdd"
        var jobs: [(league: SportsLeague, date: String, parameters: String)] = []
        for league in SportsLeague.allCases where supported.contains(league) {
            let days = Set(missing.filter { $0.league == league }.compactMap(\.date).map { utc.string(from: $0) })
            for date in days.sorted() {
                for parameters in league.scoreboardParameters { jobs.append((league, date, parameters)) }
            }
        }
        let requests = jobs
        // At most three ESPN requests at once, independent of the live card count.
        let snapshots = await withTaskGroup(of: [SportsGame].self) { group in
            for worker in 0..<min(3, requests.count) {
                group.addTask {
                    var result: [SportsGame] = []
                    for index in stride(from: worker, to: requests.count, by: 3) {
                        guard !Task.isCancelled else { break }
                        let job = requests[index]
                        do {
                            let response = try await object("\(job.league.endpoint)/scoreboard?dates=\(job.date)\(job.parameters)")
                            result += response.sportsObjects("events").compactMap { parseGame($0, league: job.league) }
                        } catch { /* The visible base schedule remains useful. */ }
                    }
                    return result
                }
            }
            var result: [SportsGame] = []
            for await batch in group { result += batch }
            return result
        }
        guard !Task.isCancelled else { return games }
        var enriched = Self.applyingLiveSnapshots(observePostgame(SportsScheduleDayPolicy.canonicalGames(snapshots)), to: games)
        // Basketball feeds may supply possession only on their game summary.
        // Never infer it from lastPlay.team, which can name a scorer or defender.
        let summaryGames = enriched.filter { $0.isLive &&
            (($0.league.sport == "basketball" && $0.possessionTeam == nil) ||
             ($0.league == .mlb && $0.liveSituation?.baseball?.hasBaseData != true)) }
        let summaries = await withTaskGroup(of: [SportsGame].self) { group in
            for worker in 0..<min(3, summaryGames.count) {
                group.addTask {
                    var result: [SportsGame] = []
                    for index in stride(from: worker, to: summaryGames.count, by: 3) {
                        guard !Task.isCancelled else { break }
                        let game = summaryGames[index]
                        var allowed = CharacterSet.urlQueryAllowed
                        allowed.remove(charactersIn: "&+=?#")
                        guard let event = game.eventID.addingPercentEncoding(withAllowedCharacters: allowed) else { continue }
                        do {
                            let response = try await object("\(game.league.endpoint)/summary?event=\(event)")
                            if let snapshot = await summaryGame(response, fallback: game) { result.append(snapshot) }
                        } catch { /* Unknown possession stays hidden. */ }
                    }
                    return result
                }
            }
            var result: [SportsGame] = []
            for await batch in group { result += batch }
            return result
        }
        guard !Task.isCancelled else { return games }
        enriched = Self.applyingLiveSnapshots(summaries, to: enriched)
        enriched = await enrichHockey(enriched)
        return SportsScheduleDayPolicy.games(enriched, for: day, now: now(), calendar: calendar)
    }

    private func enrichHockey(_ games: [SportsGame]) async -> [SportsGame] {
        let live = games.filter { $0.league == .nhl && $0.isLive }
        guard !live.isEmpty, !Task.isCancelled else { return games }
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.timeZone = TimeZone(identifier: "America/New_York")
        formatter.dateFormat = "yyyy-MM-dd"
        let dates = Set(live.compactMap(\.date).map { formatter.string(from: $0) })
        var official: [[String: Any]] = []
        for date in dates.sorted() {
            guard !Task.isCancelled else { return games }
            if let response = try? await object("https://api-web.nhle.com/v1/score/\(date)") {
                official += response.sportsObjects("games")
            }
        }
        return games.map { game in
            guard game.league == .nhl, game.isLive,
                  let match = official.first(where: { Self.matchesHockey($0, game: game) }) else { return game }
            var updated = game
            var live = updated.liveSituation ?? SportsLiveSituation()
            live.hockey = Self.hockeySituation(match, game: game, observedAt: now())
            updated.liveSituation = live
            return updated
        }
    }

    static func matchesHockey(_ raw: [String: Any], game: SportsGame) -> Bool {
        func normalized(_ value: String) -> String {
            let upper = value.uppercased()
            return ["LA": "LAK", "NJ": "NJD", "SJ": "SJS", "TB": "TBL", "MON": "MTL", "UTAH": "UTA"][upper] ?? upper
        }
        guard game.league == .nhl, !game.away.abbreviation.isEmpty, !game.home.abbreviation.isEmpty,
              normalized(raw.sportsObject("awayTeam").sportsText("abbrev")) == normalized(game.away.abbreviation),
              normalized(raw.sportsObject("homeTeam").sportsText("abbrev")) == normalized(game.home.abbreviation),
              let start = parseDate(raw.sportsText("startTimeUTC")), let date = game.date,
              abs(start.timeIntervalSince(date)) < 6 * 3600 else { return false }
        return ["LIVE", "CRIT"].contains(raw.sportsText("gameState"))
    }

    static func hockeySituation(_ raw: [String: Any], game: SportsGame, observedAt: Date) -> SportsHockeySituation? {
        guard game.league == .nhl, game.isLive, matchesHockey(raw, game: game) else { return nil }
        let situation = raw.sportsObject("situation")
        let away = situation.sportsObject("awayTeam"), home = situation.sportsObject("homeTeam")
        let code = Array(raw.sportsText("situationCode"))
        let validCode = code.count == 4 && code.allSatisfy(\.isNumber)
        let awaySkaters = count(away["strength"], range: 3...6) ?? (validCode ? Int(String(code[1])) : nil)
        let homeSkaters = count(home["strength"], range: 3...6) ?? (validCode ? Int(String(code[2])) : nil)
        guard let awaySkaters, let homeSkaters, (3...6).contains(awaySkaters), (3...6).contains(homeSkaters) else { return nil }
        let awayTags = Set((away["situationDescriptions"] as? [String] ?? []).map { $0.uppercased() })
        let homeTags = Set((home["situationDescriptions"] as? [String] ?? []).map { $0.uppercased() })
        var empty = Set<String>()
        if awayTags.contains("EN") || (validCode && code[0] == "0") { empty.insert(game.away.id) }
        if homeTags.contains("EN") || (validCode && code[3] == "0") { empty.insert(game.home.id) }
        let ppTeams = [(game.away.id, awayTags), (game.home.id, homeTags)].filter { $0.1.contains("PP") }.map(\.0)
        let pp = ppTeams.count == 1 ? ppTeams[0] : nil
        let timer = situation.sportsText("timeRemaining")
        let time = timer.range(of: #"^[0-9]{1,2}:[0-5][0-9]$"#, options: .regularExpression) == nil ? nil : timer
        return SportsHockeySituation(awaySkaters: awaySkaters, homeSkaters: homeSkaters,
            powerPlayTeamID: pp, emptyNetTeamIDs: empty, strengthTime: time, observedAt: observedAt)
    }

    static func applyingLiveSnapshots(_ snapshots: [SportsGame], to games: [SportsGame]) -> [SportsGame] {
        let freshest = Dictionary(uniqueKeysWithValues: SportsScheduleDayPolicy.canonicalGames(snapshots).map { ($0.id, $0) })
        return games.map { game in
            // A result can advance a live game to Final, but cannot revive a
            // final card or attach a different matchup's possession snapshot.
            guard game.isLive, let next = freshest[game.id], next.state != "pre",
                  next.home.id == game.home.id, next.away.id == game.away.id else { return game }
            return preservingPresentation(next, from: game)
        }
    }

    private static func preservingPresentation(_ next: SportsGame, from game: SportsGame) -> SportsGame {
        func team(_ next: SportsTeam, _ previous: SportsTeam) -> SportsTeam {
            SportsTeam(id: next.id, name: next.name.isEmpty ? previous.name : next.name,
                abbreviation: next.abbreviation.isEmpty ? previous.abbreviation : next.abbreviation,
                logo: next.logo.isEmpty ? previous.logo : next.logo, score: next.score, record: next.record.isEmpty ? previous.record : next.record,
                streamNames: next.streamNames.isEmpty ? previous.streamNames : next.streamNames,
                primaryColorHex: next.primaryColorHex ?? previous.primaryColorHex, rank: next.rank)
        }
        return SportsGame(eventID: next.eventID, league: next.league, date: next.date ?? game.date,
            state: next.state, status: next.status, home: team(next.home, game.home), away: team(next.away, game.away),
            venue: next.venue.isEmpty ? game.venue : next.venue, broadcasts: next.broadcasts.isEmpty ? game.broadcasts : next.broadcasts,
            link: next.link.isEmpty ? game.link : next.link, liveSituation: next.liveSituation,
            broadcastLinks: next.broadcastLinks.isEmpty ? game.broadcastLinks : next.broadcastLinks,
            eventName: next.eventName ?? game.eventName, endedAt: next.endedAt ?? game.endedAt)
    }

    private func summaryGame(_ response: [String: Any], fallback game: SportsGame) async -> SportsGame? {
        let header = response.sportsObject("header")
        var situation = response.sportsObject("situation")
        guard var fresh = parseGame(header, league: game.league, situationOverride: situation),
              fresh.eventID == game.eventID, fresh.home.id == game.home.id, fresh.away.id == game.away.id else { return nil }
        if fresh.isLive, game.league.sport == "basketball", fresh.possessionTeam == nil, Self.validEventID(game.eventID) {
            // Some feeds expose the explicit possession only on the core
            // situation. A last play's team is never treated as possession.
            let url = "https://sports.core.api.espn.com/v2/sports/basketball/leagues/\(game.league.rawValue)/events/\(game.eventID)/competitions/\(game.eventID)/situation"
            if let core = try? await object(url), !Task.isCancelled {
                situation.merge(core) { _, current in current }
                fresh = parseGame(header, league: game.league, situationOverride: situation) ?? fresh
            }
        }
        if fresh.isLive, game.league == .mlb, fresh.liveSituation?.baseball?.hasBaseData != true, Self.validEventID(game.eventID) {
            let url = "https://sports.core.api.espn.com/v2/sports/baseball/leagues/mlb/events/\(game.eventID)/competitions/\(game.eventID)/situation"
            if let core = try? await object(url), !Task.isCancelled {
                situation.merge(core) { _, current in current }
                fresh = parseGame(header, league: game.league, situationOverride: situation) ?? fresh
            }
        }
        fresh.endedAt = fresh.endedAt ?? Self.summaryEnd(response, game: fresh)
        return observePostgame([Self.preservingPresentation(fresh, from: game)])[0]
    }

    private func schedule(league: SportsLeague, day: Date, now: Date) async throws -> SportsSchedule {
        if league == .tennis { return try await tennisSchedule(day: day, now: now) }
        if league == .cfl {
            let date = Self.cflDateKey(day, timeZone: TimeZone(identifier: "America/Toronto")!)
            let url = Self.cflScoreboardURL(date: date, includeNeighbors: true)
            let games = try await cflArray(url).compactMap(Self.cflGame)
            return SportsSchedule(games: scheduledGames(games, day: day, now: now), failedLeagues: [], partial: false)
        }
        let date = DateFormatter()
        date.locale = Locale(identifier: "en_US_POSIX")
        date.timeZone = calendar.timeZone
        date.dateFormat = "yyyy-MM-dd"
        let utc = DateFormatter()
        utc.locale = Locale(identifier: "en_US_POSIX")
        utc.timeZone = TimeZone(secondsFromGMT: 0)
        utc.dateFormat = "yyyy-MM-dd"
        let base = backend.trimmingCharacters(in: .whitespacesAndNewlines).trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        var backendGames: [SportsGame] = []
        if !base.isEmpty && !league.isCollege {
            guard sportsHTTPSURL(base) != nil else { throw SportsServiceError.invalidURL }
            do {
                let dayText = date.string(from: day)
                let firstDay = calendar.isDate(day, inSameDayAs: now) ? calendar.date(byAdding: .day, value: -1, to: day) ?? day : day
                var backendCalendar = Calendar(identifier: .gregorian)
                backendCalendar.timeZone = TimeZone(secondsFromGMT: 0)!
                let minimumDay = backendCalendar.date(byAdding: .day, value: -1, to: now) ?? now
                // The backend accepts UTC yesterday onward and already returns
                // adjacent UTC feeds. Reuse those feeds, expanding the range only
                // when the previous local day starts an additional UTC day back.
                let requiredStart = backendCalendar.date(byAdding: .day, value: 1, to: backendCalendar.startOfDay(for: firstDay)) ?? firstDay
                let firstDayText = max(min(dayText, utc.string(from: requiredStart)), utc.string(from: minimumDay))
                let response = try await object("\(base)/api/schedule?league=\(league.rawValue)&start=\(firstDayText)&end=\(dayText)")
                backendGames = response.sportsObjects("games").compactMap { backendGame($0, league: league) }
                if (response["failedDates"] as? [Any] ?? []).isEmpty {
                    return SportsSchedule(games: scheduledGames(backendGames, day: day, now: now), failedLeagues: [], partial: false)
                }
            } catch is CancellationError { throw CancellationError() } catch { }
        }
        utc.dateFormat = "yyyyMMdd"
        var games = backendGames
        var failed = 0
        var attempted = 0
        // The selected local date can overlap two UTC days; include both neighbors.
        for offset in -1...1 {
            guard let target = calendar.date(byAdding: .day, value: offset, to: day) else { continue }
            for parameters in league.scoreboardParameters {
                attempted += 1
                do {
                    let response = try await object("\(league.endpoint)/scoreboard?dates=\(utc.string(from: target))\(parameters)")
                    games += response.sportsObjects("events").compactMap { parseGame($0, league: league) }
                } catch is CancellationError { throw CancellationError() } catch { failed += 1 }
            }
        }
        if failed == attempted && backendGames.isEmpty { throw SportsServiceError.noSchedule }
        return SportsSchedule(games: scheduledGames(games, day: day, now: now), failedLeagues: [], partial: failed > 0)
    }

    func teams(league: SportsLeague) async throws -> [SportsTeamResult] {
        if league == .tennis { return [] }
        if league == .cfl {
            return try await cflArray("\(Self.cflAPI)/teams?league=cfl").compactMap(Self.cflTeam)
                .map { SportsTeamResult(league: .cfl, team: $0) }
        }
        let response = try await object("\(league.endpoint)/teams?limit=1000")
        return response.sportsObjects("sports").flatMap { $0.sportsObjects("leagues") }.flatMap { $0.sportsObjects("teams") }
            .map { SportsTeamResult(league: league, team: parseTeam($0.sportsObject("team"))) }.filter { !$0.team.id.isEmpty }
    }

    func profile(_ result: SportsTeamResult) async throws -> SportsTeamProfile {
        if result.league == .cfl {
            let id = result.team.id
            guard Self.validEventID(id), let response = try await cflArray("\(Self.cflAPI)/teams?league=cfl&teamId=\(id)")
                .first(where: { $0.sportsText("id") == id }), let team = Self.cflTeam(response) else { throw SportsServiceError.invalidResponse }
            let roster = response.sportsObjects("roster").compactMap { player -> SportsRosterPlayer? in
                let id = player.sportsText("id"), name = player.sportsText("name")
                guard !id.isEmpty, !name.isEmpty else { return nil }
                return SportsRosterPlayer(id: id, name: name, number: player.sportsText("number"), position: player.sportsText("position"),
                                          height: player.sportsText("height"), photo: player.sportsText("headshot"))
            }
            return SportsTeamProfile(team: team, location: response.sportsText("location"), venue: response.sportsText("venue"),
                games: observePostgame(SportsScheduleDayPolicy.canonicalGames(response.sportsObjects("games").compactMap(Self.cflGame))), roster: roster,
                scheduleUnavailable: response["scheduleUnavailable"] as? Bool ?? false, rosterUnavailable: response["rosterUnavailable"] as? Bool ?? false)
        }
        let root = "\(result.league.endpoint)/teams/\(result.team.id.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed) ?? "")"
        let information = (try await object(root)).sportsObject("team")
        let schedule = try? await object(root + "/schedule")
        try Task.checkCancellation()
        let roster = try? await object(root + "/roster" + (result.league.isCollege ? "?limit=1000" : ""))
        try Task.checkCancellation()
        let athletes = (roster?.sportsObjects("athletes") ?? []).flatMap { group in group["items"] == nil ? [group] : group.sportsObjects("items") }
        let scheduledGames = observePostgame((schedule?.sportsObjects("events") ?? []).compactMap { parseGame($0, league: result.league) })
        let liveScores = await withTaskGroup(of: SportsGame?.self) { group in
            for game in scheduledGames where game.isLive {
                group.addTask { try? await center(game).game }
            }
            var values: [SportsGame] = []
            for await value in group { if let value { values.append(value) } }
            return values
        }
        var profileTeam = parseTeam(information)
        profileTeam.rank = result.team.rank
        return SportsTeamProfile(team: profileTeam, location: information.sportsText("location"),
                                 venue: information.sportsObject("franchise").sportsObject("venue").sportsText("fullName"),
                                 games: Self.applyingLiveSnapshots(liveScores, to: scheduledGames).sorted { ($0.date ?? .distantFuture) < ($1.date ?? .distantFuture) },
                                 roster: athletes.enumerated().map { index, player in
            let athlete = player.sportsObject("athlete")
            let photo = [player.sportsObject("headshot").sportsText("href"), player.sportsText("headshot"),
                         athlete.sportsObject("headshot").sportsText("href"), athlete.sportsText("headshot")]
                .compactMap(sportsHTTPSURL).first?.absoluteString ?? ""
            return SportsRosterPlayer(id: player.sportsText("id").isEmpty ? String(index) : player.sportsText("id"), name: player.sportsText("displayName"), number: player.sportsText("jersey"), position: player.sportsObject("position").sportsText("abbreviation"), height: player.sportsText("displayHeight"), photo: photo)
        }, scheduleUnavailable: schedule == nil, rosterUnavailable: roster == nil)
    }

    func center(_ game: SportsGame) async throws -> SportsGameCenter {
        if game.league == .tennis { return try await tennisCenter(game) }
        if game.league == .cfl {
            return try await cflCenter(game)
        }
        let response = try await object("\(game.league.endpoint)/summary?event=\(game.eventID)")
        let header = response.sportsObject("header")
        var fresh = await summaryGame(response, fallback: game) ?? game
        if fresh.league == .nhl, fresh.isLive { fresh = await enrichHockey([fresh]).first ?? fresh }
        fresh = await addingNecBroadcast(to: fresh)
        try Task.checkCancellation()
        let competitors = header.sportsObjects("competitions").first?.sportsObjects("competitors") ?? []
        let awayPeriods = competitors.first { $0.sportsText("homeAway") == "away" }?.sportsObjects("linescores") ?? []
        let homePeriods = competitors.first { $0.sportsText("homeAway") == "home" }?.sportsObjects("linescores") ?? []
        func indexed(_ values: [[String: Any]]) -> [Int: [String: Any]] {
            var result: [Int: [String: Any]] = [:]
            for (index, value) in values.enumerated() {
                let period = Int(value.sportsText("period")) ?? index + 1
                if (1...50).contains(period) { result[period] = value }
            }
            return result
        }
        let awayScores = indexed(awayPeriods), homeScores = indexed(homePeriods)
        func score(_ item: [String: Any]?) -> String {
            guard let item else { return "—" }
            return item.sportsText("displayValue").isEmpty ? item.sportsText("value") : item.sportsText("displayValue")
        }
        let scoring = Set(awayScores.keys).union(homeScores.keys).sorted().map { period in
            SportsStatRow(id: String(period), label: game.league.isCollegeBasketball ? game.league.periodTitle(period) : "\(game.league == .mlb ? "Inning" : "Period") \(period)",
                away: score(awayScores[period]), home: score(homeScores[period]), period: period)
        }
        let teams = response.sportsObject("boxscore").sportsObjects("teams")
        let away = teams.first { $0.sportsObject("team").sportsText("id") == game.away.id }?.sportsObjects("statistics") ?? []
        let home = teams.first { $0.sportsObject("team").sportsText("id") == game.home.id }?.sportsObjects("statistics") ?? []
        var seen = Set<String>()
        let keys = (away + home).map { $0.sportsText("name") }.filter { !$0.isEmpty && seen.insert($0).inserted }
        let statistics = keys.map { key -> SportsStatRow in
            let a = away.first { $0.sportsText("name") == key }, h = home.first { $0.sportsText("name") == key }
            let value = a ?? h ?? [:]
            let label = ["label", "displayName", "abbreviation", "name"].map { value.sportsText($0) }.first { !$0.isEmpty } ?? key
            return SportsStatRow(id: key, label: label, away: a?.sportsText("displayValue") ?? "—", home: h?.sportsText("displayValue") ?? "—")
        }
        let latest = response.sportsObjects("plays").last?.sportsText("text") ?? response.sportsObject("drives").sportsObject("current").sportsObjects("plays").last?.sportsText("text") ?? ""
        return SportsGameCenter(game: fresh, scoring: scoring, statistics: statistics, latest: latest,
            playByPlay: Self.playByPlay(response), playerStats: Self.playerStatistics(response, game: fresh))
    }

    static func playByPlay(_ response: [String: Any]) -> [SportsPlayPeriod] {
        let drives = response.sportsObject("drives")
        let raw = response.sportsObjects("plays") + drives.sportsObjects("previous").flatMap { $0.sportsObjects("plays") }
            + drives.sportsObject("current").sportsObjects("plays")
        var seen = Set<String>()
        let plays = raw.enumerated().compactMap { index, item -> (Double, Int, SportsGamePlay)? in
            guard let period = Int(item.sportsObject("period").sportsText("number")), (1...50).contains(period) else { return nil }
            let text = item.sportsText("text").trimmingCharacters(in: .whitespacesAndNewlines)
            guard !text.isEmpty else { return nil }
            let id = item.sportsText("id").isEmpty ? "\(period):\(item.sportsObject("clock").sportsText("displayValue")):\(text)" : item.sportsText("id")
            guard seen.insert(id).inserted else { return nil }
            let play = SportsGamePlay(id: id, period: period, clock: item.sportsObject("clock").sportsText("displayValue"),
                text: text, awayScore: item.sportsText("awayScore"), homeScore: item.sportsText("homeScore"),
                teamID: item.sportsObject("team").sportsText("id"), scoring: explicitBool(item["scoringPlay"]) == true)
            let sequence = Double(item.sportsText("sequenceNumber")).flatMap { $0.isFinite ? $0 : nil } ?? Double(index)
            return (sequence, index, play)
        }.sorted { $0.0 == $1.0 ? $0.1 < $1.1 : $0.0 < $1.0 }.map { $0.2 }
        let grouped = Dictionary(grouping: plays, by: \.period)
        return grouped.keys.sorted().map { SportsPlayPeriod(number: $0, plays: grouped[$0] ?? []) }
    }

    static func playerStatistics(_ response: [String: Any], game: SportsGame) -> [SportsPlayerStatGroup] {
        var groups: [SportsPlayerStatGroup] = []
        for side in response.sportsObject("boxscore").sportsObjects("players") {
            let teamID = side.sportsObject("team").sportsText("id")
            guard [game.away.id, game.home.id].contains(teamID) else { continue }
            for (index, table) in side.sportsObjects("statistics").enumerated() {
                let labels = table["labels"] as? [String] ?? table["names"] as? [String] ?? []
                guard !labels.isEmpty else { continue }
                var seen = Set<String>()
                let players = table.sportsObjects("athletes").compactMap { row -> SportsPlayerStatLine? in
                    let player = row.sportsObject("athlete")
                    let id = player.sportsText("id"), name = player.sportsText("displayName")
                    guard !id.isEmpty, !name.isEmpty, seen.insert(id).inserted else { return nil }
                    let rawValues = row["stats"] as? [Any] ?? []
                    let values = labels.indices.map { column -> String in
                        guard rawValues.indices.contains(column) else { return "—" }
                        let value = rawValues[column]
                        let text = value as? String ?? (value as? NSNumber)?.stringValue ?? ""
                        return text.isEmpty ? "—" : text
                    }
                    return SportsPlayerStatLine(id: id, name: name, number: player.sportsText("jersey"),
                        position: player.sportsObject("position").sportsText("abbreviation"),
                        photo: player.sportsObject("headshot").sportsText("href"), values: values,
                        didNotPlay: explicitBool(row["didNotPlay"]) == true)
                }
                guard !players.isEmpty else { continue }
                groups.append(SportsPlayerStatGroup(id: "\(teamID):\(index)", teamID: teamID,
                    title: table.sportsText("displayName").isEmpty ? table.sportsText("name").capitalized : table.sportsText("displayName"),
                    labels: labels, descriptions: table["descriptions"] as? [String] ?? [], players: players))
            }
        }
        return groups
    }

    static func validEventID(_ value: String) -> Bool {
        !value.isEmpty && value.utf8.count <= 32 && value.utf8.allSatisfy { (48...57).contains($0) }
    }

    /// Widget links contain event identities. Fetch the authoritative matchup
    /// before resolving any player URL.
    func game(league: SportsLeague, eventID: String) async throws -> SportsGame {
        if league == .tennis { return try await tennisGame(eventID: eventID) }
        guard Self.validEventID(eventID) else { throw SportsServiceError.invalidURL }
        if league == .cfl {
            guard let game = try await cflArray("\(Self.cflAPI)/game?league=cfl&gameId=\(eventID)")
                .compactMap(Self.cflGame).first(where: { $0.eventID == eventID }) else { throw SportsServiceError.invalidResponse }
            return observePostgame([game])[0]
        }
        let response = try await object("\(league.endpoint)/summary?event=\(eventID)")
        guard var game = parseGame(response.sportsObject("header"), league: league), game.eventID == eventID else {
            throw SportsServiceError.invalidResponse
        }
        game.endedAt = game.endedAt ?? Self.summaryEnd(response, game: game)
        return observePostgame([await addingNecBroadcast(to: game)])[0]
    }

    private func addingNecBroadcast(to game: SportsGame) async -> SportsGame {
        guard game.league.isCollegeBasketball, Self.validEventID(game.eventID),
              game.broadcasts.range(of: #"\bNEC\s*Front\s*Row\b"#, options: [.regularExpression, .caseInsensitive]) != nil else { return game }
        let address = "https://streamify.watch/api/game?league=\(game.league.rawValue)&gameId=\(game.eventID)"
        guard let games = (try? await json(address)) as? [[String: Any]],
              let match = games.first(where: { $0.sportsText("id") == game.eventID }),
              let raw = match.sportsObjects("broadcastLinks").first(where: {
                  $0.sportsText("url").range(of: #"^https://necfrontrow\.com/watch\.html\?e=[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$"#,
                                             options: .regularExpression) != nil
              }), let url = URL(string: raw.sportsText("url")) else { return game }
        var result = game
        result.broadcastLinks.removeAll { $0.url.host == "necfrontrow.com" }
        result.broadcastLinks.append(SportsBroadcastLink(label: "NEC Front Row (free)", url: url))
        return result
    }

    func watchSportsLink(for game: SportsGame) async -> SportsBroadcastLink? {
        let slug: String
        switch game.league {
        case .ncaaw: slug = "wcbb"
        case .ncaam: slug = "cbb"
        case .nba, .nhl, .nfl: slug = game.league.rawValue
        default: return nil
        }
        guard Self.validEventID(game.eventID), game.state == "pre" || game.state == "in",
              let date = game.date, abs(date.timeIntervalSince(now())) <= 18 * 3600 else { return nil }
        let address = "\(Self.cflAPI)/game?league=\(game.league.rawValue)&gameId=\(game.eventID)"
        let expected = "https://watchsports.su/\(slug)/\(game.eventID)"
        guard let games = (try? await json(address)) as? [[String: Any]],
              let match = games.first(where: { $0.sportsText("id") == game.eventID }),
              match.sportsObjects("broadcastLinks").contains(where: { $0.sportsText("url") == expected }),
              let url = URL(string: expected) else { return nil }
        return SportsBroadcastLink(label: "WatchSports", url: url)
    }

    func streams(_ input: SportsGame) async throws -> [SportsStream] {
        let game = postgameHistory.applyingKnownEnd(to: input)
        guard game.canWatch(at: now()) else { return [] }
        let sources = try await lookupStreams(game)
        return postgameHistory.applyingKnownEnd(to: game).canWatch(at: now()) ? sources : []
    }

    private func lookupStreams(_ game: SportsGame) async throws -> [SportsStream] {
        if game.league == .cfl {
            guard Self.validEventID(game.eventID) else { throw SportsServiceError.invalidURL }
            var seen = Set<URL>()
            return try await cflArray(Self.cflGameURL("streams", game: game)).compactMap { value in
                let label = value.sportsText("label").trimmingCharacters(in: .whitespacesAndNewlines)
                guard !label.isEmpty, let url = sportsHTTPSURL(value.sportsText("embedUrl")),
                      url.port == nil || url.port == 443, seen.insert(url).inserted else { return nil }
                return SportsStream(title: String(label.prefix(140)), url: url)
            }
        }
        if game.league == .tennis { return try await MatchoraProvider(session: session).streams(game) }
        if streamCatalog == .timStreams { return try await timstStreams(game) }
        if streamCatalog == .streamed { return try await streamedStreams(game) }
        return try await combinedStreams(game)
    }

    private func combinedStreams(_ game: SportsGame) async throws -> [SportsStream] {
        let legacyKey = ResponseMemoryCache.key(for: URLRequest(url: URL(string: "https://streamed.pk/api/matches/all")!), session: session)
        let useLegacy = await SportsLegacySourceAvailability.shared.allows(legacyKey)
        return try await withThrowingTaskGroup(of: SportsSourceProviderResult.self) { group in
            var providers = [0, 1, 2, 3]
            if game.league == .ncaaf || game.league.isCollegeBasketball { providers.append(4) }
            if useLegacy { providers.append(5) }
            if game.league.isCollegeBasketball {
                providers.insert(-1, at: 0)
                providers.append(6)
            }
            if [.nba, .wnba, .nhl, .nfl, .mlb].contains(game.league), !game.isFinal {
                providers.append(7)
            }
            if !game.league.isCollegeBasketball, !game.isFinal {
                providers.append(8)
            }
            if [.nba, .nhl, .nfl, .ncaaf].contains(game.league), !game.isFinal {
                providers.append(9)
            }
            for provider in providers {
                group.addTask {
                    do {
                        let values = try await Self.withSourceDeadline(seconds: provider == 6 ? 25 : provider == -1 ? 14 : provider == 5 ? 3 : 6) {
                            switch provider {
                            case -1: return try await self.officialCollegeStreams(game)
                            case 0: return try await self.timstStreams(game)
                            case 1: return try await MatchoraProvider(session: self.session).streams(game)
                            case 2: return try await StreamFreeProvider(session: self.session).streams(game)
                            case 3: return try await DaddyLiveProvider(session: self.session).streams(game)
                            case 4: return try await FoxTrendProvider(session: self.session).streams(game)
                            case 6: return try await self.sharedCollegeStreams(game)
                            case 7: return try await self.rockyStreams(game)
                            case 8: return try await self.onDemandStreams(game)
                            case 9: return try await self.embedSportexStreams(game)
                            default: return try await self.streamedStreams(game)
                            }
                        }
                        return SportsSourceProviderResult(provider: provider, streams: values, error: nil)
                    } catch {
                        try Task.checkCancellation()
                        if provider == 5 { await SportsLegacySourceAvailability.shared.unavailable(legacyKey) }
                        return SportsSourceProviderResult(provider: provider, streams: [], error: error)
                    }
                }
            }
            var results: [SportsSourceProviderResult] = []
            for try await result in group { results.append(result) }
            try Task.checkCancellation()
            return try Self.mergedSourceResults(results)
        }
    }

    private func officialCollegeStreams(_ game: SportsGame) async throws -> [SportsStream] {
        Self.officialCollegeSources(try await streamAPIResponse(game, endpoint: "official-streams"), game: game)
    }

    private func sharedCollegeStreams(_ game: SportsGame) async throws -> [SportsStream] {
        Self.sharedCollegeSources(try await streamAPIResponse(game, endpoint: "streams"), game: game)
    }

    private func rockyStreams(_ game: SportsGame) async throws -> [SportsStream] {
        let values = try await streamAPIResponse(game, endpoint: "streams", provider: "rocky")
        return values.compactMap { value in
            let address = value.sportsText("embedUrl")
            guard address.range(of: #"^https://rockyvideo\.st/fetch/rocky\.php\?hd=[1-9][0-9]*$"#, options: .regularExpression) != nil,
                  let url = sportsHTTPSURL(address) else { return nil }
            return SportsStream(title: value.sportsText("label"), url: url)
        }
    }

    private func onDemandStreams(_ game: SportsGame) async throws -> [SportsStream] {
        let values = try await streamAPIResponse(game, endpoint: "streams", provider: "ondemand")
        return values.compactMap { value in
            let address = value.sportsText("embedUrl")
            guard address.range(of: #"^https://ondemand\.st/embed/\?id=[A-Za-z0-9][A-Za-z0-9_-]{0,79}$"#, options: .regularExpression) != nil,
                  let url = sportsHTTPSURL(address) else { return nil }
            return SportsStream(title: "OnDemand", url: url)
        }
    }

    private func embedSportexStreams(_ game: SportsGame) async throws -> [SportsStream] {
        let values = try await streamAPIResponse(game, endpoint: "streams", provider: "esportex")
        var seen = Set<URL>()
        return values.prefix(5).compactMap { value in
            let address = value.sportsText("embedUrl")
            guard address.range(of: #"^https://streams\.esportex\.site/playb#[A-Za-z0-9+/]{4,300}={0,2}$"#, options: .regularExpression) != nil,
                  let url = sportsHTTPSURL(address), seen.insert(url).inserted else { return nil }
            return SportsStream(title: "EmbedSportex", url: url)
        }
    }

    private func streamAPIResponse(_ game: SportsGame, endpoint: String, provider: String? = nil) async throws -> [[String: Any]] {
        guard game.canWatch, Self.validEventID(game.eventID) else { return [] }
        var components = URLComponents(string: "https://streamify.watch/api/" + endpoint)!
        var query = [URLQueryItem(name: "league", value: game.league.rawValue), URLQueryItem(name: "gameId", value: game.eventID)]
        if let provider { query.append(URLQueryItem(name: "provider", value: provider)) }
        components.queryItems = query
        guard let url = components.url else { throw SportsServiceError.invalidURL }
        var request = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData)
        request.timeoutInterval = provider != nil ? 5 : (endpoint == "streams" ? 24 : 13)
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        // This verified lookup can include a cold publisher feed and watch page.
        // Keep its owned request separate from the normal eight-second cache cap.
        let (data, response) = try await session.data(for: request)
        try Task.checkCancellation()
        guard let http = response as? HTTPURLResponse, http.url == url, data.count <= 128 * 1024 else { throw SportsServiceError.invalidResponse }
        guard (200...299).contains(http.statusCode) else { throw SportsServiceError.unavailable(http.statusCode) }
        try Self.validateJSONResponse(data, response: http, requestedURL: url)
        guard let values = try JSONSerialization.jsonObject(with: data) as? [[String: Any]] else { throw SportsServiceError.invalidResponse }
        return values
    }

    /// The account-free shared resolver verifies the exact league and ESPN
    /// event. Consume its returned embeds only when the user requests Watch.
    static func sharedCollegeSources(_ values: [[String: Any]], game: SportsGame) -> [SportsStream] {
        guard game.league.isCollegeBasketball, game.canWatch else { return [] }
        var seen = Set<URL>()
        return Array(values.prefix(64)).compactMap { value in
            guard let raw = value["embedUrl"] as? String, raw.utf8.count <= 4096,
                  !raw.unicodeScalars.contains(where: { CharacterSet.controlCharacters.contains($0) }),
                  let url = sportsHTTPSURL(raw), url.port == nil || url.port == 443, seen.insert(url).inserted else { return nil }
            let label = (value["label"] as? String ?? "College basketball")
                .split(whereSeparator: \.isWhitespace).joined(separator: " ")
            return SportsStream(title: label.isEmpty ? "College basketball" : String(label.prefix(140)),
                url: url, stableID: "college-api:\(game.id):\(url.absoluteString)")
        }
    }

    /// The first-party endpoint verifies publisher, fixture and live/embeddable
    /// metadata. Clients accept only its canonical YouTube player address.
    static func officialCollegeEmbed(_ address: String) -> URL? {
        guard let value = URLComponents(string: address), value.scheme?.lowercased() == "https",
              value.host?.lowercased() == "www.youtube.com", value.user == nil, value.password == nil,
              value.port == nil || value.port == 443, value.query == nil, value.fragment == nil,
              value.percentEncodedPath.range(of: #"^/embed/[A-Za-z0-9_-]{11}$"#, options: .regularExpression) != nil else { return nil }
        return value.url
    }
    static func officialCollegeSources(_ values: [[String: Any]], game: SportsGame) -> [SportsStream] {
        guard game.league.isCollegeBasketball, game.canWatch else { return [] }
        var seen = Set<URL>()
        return Array(values.prefix(8)).compactMap { value in
            guard let raw = value["embedUrl"] as? String else { return nil }
            let swac = raw.range(of: #"^https://tv\.swac\.org/embed/[0-9a-f]{32}$"#, options: .regularExpression) != nil
            guard let url = officialCollegeEmbed(raw) ?? (swac ? URL(string: raw) : nil), seen.insert(url).inserted else { return nil }
            let label = (value["label"] as? String ?? "Official · College basketball")
                .split(whereSeparator: \.isWhitespace).joined(separator: " ")
            return SportsStream(title: label.isEmpty ? "Official · College basketball" : String(label.prefix(140)),
                url: url, stableID: "official:\(game.id):\(url.lastPathComponent)")
        }
    }

    static func mergedSourceResults(_ results: [SportsSourceProviderResult]) throws -> [SportsStream] {
        let ordered = results.sorted { $0.provider < $1.provider }
        var seen = Set<URL>()
        let streams = ordered.flatMap(\.streams).filter { sportsHTTPSURL($0.url.absoluteString) != nil && seen.insert($0.url).inserted }
        if !streams.isEmpty { return streams }
        if ordered.contains(where: { $0.error == nil }) { return [] }
        throw ordered.first?.error ?? SportsServiceError.streamsUnavailable
    }

    static func withSourceDeadline(seconds: TimeInterval,
        operation: @escaping @Sendable () async throws -> [SportsStream]) async throws -> [SportsStream] {
        try await withThrowingTaskGroup(of: [SportsStream].self) { group in
            group.addTask { try await operation() }
            group.addTask {
                try await Task.sleep(for: .seconds(seconds))
                throw SportsServiceError.streamsUnavailable
            }
            defer { group.cancelAll() }
            return try await group.next() ?? []
        }
    }

    private func timstStreams(_ game: SportsGame) async throws -> [SportsStream] {
        var seen = Set<String>()
        let hosts = timStreamAPIHosts.map { $0.lowercased() }.filter { seen.insert($0).inserted }
        guard !hosts.isEmpty, hosts.allSatisfy(Self.timStreamHostnames.contains) else { throw SportsServiceError.invalidURL }
        var failure: Error = SportsServiceError.streamProviderUnavailable
        for host in hosts {
            try Task.checkCancellation()
            do {
                // Bound the complete catalog/watch pair, not each request. A
                // hanging primary must leave time for the official alternate
                // inside the aggregate provider's six-second deadline.
                return try await Self.withSourceDeadline(seconds: 3) {
                    try await self.timstStreams(game, apiHost: host)
                }
            }
            catch is CancellationError { throw CancellationError() }
            catch {
                try Task.checkCancellation()
                if (error as? URLError)?.code == .cancelled { throw error }
                failure = error
            }
        }
        throw failure
    }

    private func timstStreams(_ game: SportsGame, apiHost: String) async throws -> [SportsStream] {
        let catalog = try await object("https://\(apiHost)/api/live-upcoming")
        // The provider returns an explicit null catalog during maintenance.
        // Try its official alternate, without treating this as a removed source
        // or inventing a watch URL from yesterday's listings.
        if catalog["events"] is NSNull { throw SportsServiceError.streamProviderUnavailable }
        guard let events = catalog["events"] as? [[String: Any]] else { throw SportsServiceError.invalidResponse }
        guard let event = events.first(where: { Self.timstEventMatches($0, game: game) }) else { return [] }
        let key = event.sportsText("url")
        // This key and every player address come from the current provider catalog.
        // The selected event is refreshed even while the shared catalog stays warm.
        let response = try await object("https://\(apiHost)/api/watch/\(key)")
        let item = response.sportsObject("item")
        guard response.sportsText("type") == "event", item.sportsText("url") == key,
              Self.timstEventMatches(item, game: game) else { throw SportsServiceError.invalidResponse }
        try Task.checkCancellation()
        return Self.timstStreams(item, game: game)
    }

    static func timstEventMatches(_ item: [String: Any], game: SportsGame) -> Bool {
        let expectedGenre: Int
        switch game.league {
        case .nba, .wnba, .ncaam, .ncaaw: expectedGenre = 7
        case .nfl, .ncaaf, .cfl: expectedGenre = 8
        case .mlb: expectedGenre = 9
        case .nhl: expectedGenre = 11
        case .tennis: return false // No verified TimStreams tennis genre contract.
        }
        let key = item.sportsText("url")
        return !game.eventID.isEmpty && key.utf8.count <= 240 &&
            key.range(of: "^[A-Za-z0-9-]+$", options: .regularExpression) != nil &&
            key.hasSuffix("-\(game.eventID)") && Int(item.sportsText("genre")) == expectedGenre &&
            explicitBool(item["isevent"]) == true && explicitBool(item["vip"]) == false
    }

    static func timstStreams(_ item: [String: Any], game: SportsGame) -> [SportsStream] {
        guard timstEventMatches(item, game: game) else { return [] }
        var seen = Set<URL>()
        return item.sportsObjects("streams").enumerated().compactMap { index, source in
            guard explicitBool(source["vip"]) == false,
                  let url = sportsHTTPSURL(source.sportsText("url")), seen.insert(url).inserted else { return nil }
            let name = source.sportsText("name").trimmingCharacters(in: .whitespacesAndNewlines)
            return SportsStream(title: "TimStreams · \(name.isEmpty ? "Stream \(index + 1)" : name)",
                url: url, stableID: "timst:\(game.league.isCollegeBasketball ? game.id : game.eventID):\(index)")
        }
    }

    private func streamedStreams(_ game: SportsGame) async throws -> [SportsStream] {
        guard let matches = try await json("https://streamed.pk/api/matches/all") as? [[String: Any]] else { throw SportsServiceError.invalidResponse }
        guard let match = Self.matchingStreamMatch(matches, game: game) else { return [] }
        var streams: [SportsStream] = []
        var failures = 0
        var providerUnavailable = false
        let sources = Array(match.sportsObjects("sources").prefix(8))
        for source in sources {
            let name = source.sportsText("source").addingPercentEncoding(withAllowedCharacters: .alphanumerics) ?? ""
            let id = source.sportsText("id").addingPercentEncoding(withAllowedCharacters: .alphanumerics) ?? ""
            do {
                let response = try await json("https://streamed.pk/api/stream/\(name)/\(id)") as? [[String: Any]] ?? []
                streams += response.compactMap { item in
                    guard let url = sportsHTTPSURL(item.sportsText("embedUrl")) else { return nil }
                    return SportsStream(title: "\(source.sportsText("source")) \(item.sportsText("streamNo")) · \(item.sportsText("language"))\((item["hd"] as? Bool) == true ? " · HD" : "")", url: url)
                }
            } catch is CancellationError { throw CancellationError() }
            catch {
                if let failure = error as? SportsServiceError, case .streamProviderUnavailable = failure { providerUnavailable = true }
                failures += 1
            }
        }
        if streams.isEmpty && providerUnavailable { throw SportsServiceError.streamProviderUnavailable }
        if failures == sources.count && !sources.isEmpty { throw SportsServiceError.streamsUnavailable }
        var seen = Set<URL>()
        return streams.filter { seen.insert($0.url).inserted }
    }

    /// Exact full-team matching prevents an unrelated game from being offered as a source.
    static func matchingStreamMatch(_ matches: [[String: Any]], game: SportsGame, now: Date = Date()) -> [String: Any]? {
        func normalized(_ value: String) -> String {
            value.lowercased().replacingOccurrences(of: "st. louis", with: "saint louis").replacingOccurrences(of: "st louis", with: "saint louis")
                .replacingOccurrences(of: "\\bla\\b", with: "los angeles", options: .regularExpression).filter { $0.isLetter || $0.isNumber }
        }
        let homeName = normalized(game.home.name), awayName = normalized(game.away.name)
        guard !homeName.isEmpty, !awayName.isEmpty else { return nil }
        func collegeTeamsMatch(_ item: [String: Any]) -> Bool {
            let home = Set(([game.home.name] + game.home.streamNames).map(normalized).filter { !$0.isEmpty })
            let away = Set(([game.away.name] + game.away.streamNames).map(normalized).filter { !$0.isEmpty })
            func pair(_ first: String, _ second: String) -> Bool {
                (home.contains(first) && away.contains(second)) || (away.contains(first) && home.contains(second))
            }
            let teams = item.sportsObject("teams")
            let first = normalized(teams.sportsObject("home").sportsText("name"))
            let second = normalized(teams.sportsObject("away").sportsText("name"))
            // Structured teams are authoritative: Alabama must not match Alabama State.
            if !first.isEmpty || !second.isEmpty { return pair(first, second) }
            let sides = item.sportsText("title")
                .replacingOccurrences(of: "\\s+(?:vs\\.?|v\\.?|at|versus)\\s+|\\s*@\\s*", with: "\n", options: [.regularExpression, .caseInsensitive])
                .components(separatedBy: "\n").map(normalized)
            return sides.count == 2 && pair(sides[0], sides[1])
        }
        let match = matches.filter { item in
            let date = (item["date"] as? NSNumber)?.doubleValue ?? 0
            let teams = item.sportsObject("teams")
            let names = [normalized(teams.sportsObject("home").sportsText("name")), normalized(teams.sportsObject("away").sportsText("name"))]
            let title = normalized(item.sportsText("title"))
            return item.sportsText("category") == game.league.category && !item.sportsObjects("sources").isEmpty &&
                (!game.league.isCollegeBasketball || SportsSourceIdentity.leagueMatches(item.sportsText("league"), game: game)) &&
                (date == 1 || abs(date / 1000 - now.timeIntervalSince1970) <= 18 * 3600) &&
                (!game.league.isCollege || (date == 1 && !game.league.isCollegeBasketball) || game.date.map { abs(date / 1000 - $0.timeIntervalSince1970) <= 6 * 3600 } == true) &&
                (game.league.isCollege ? collegeTeamsMatch(item) : ((names.contains(homeName) && names.contains(awayName)) || (title.contains(homeName) && title.contains(awayName))))
        }.min { abs((($0["date"] as? NSNumber)?.doubleValue ?? 0) / 1000 - now.timeIntervalSince1970) < abs((($1["date"] as? NSNumber)?.doubleValue ?? 0) / 1000 - now.timeIntervalSince1970) }
        return match
    }
}
