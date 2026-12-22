import Foundation

/// Public provider titles must identify both opponents, the league and the game
/// date. A city fragment or a broadcaster name cannot stand in for a matchup.
enum SportsSourceIdentity {
    static func normalized(_ text: String) -> String {
        text.folding(options: [.diacriticInsensitive, .caseInsensitive], locale: Locale(identifier: "en_US_POSIX")).lowercased()
            .replacingOccurrences(of: "st. louis", with: "saint louis")
            .replacingOccurrences(of: "st louis", with: "saint louis")
            .replacingOccurrences(of: "\\bla\\b", with: "los angeles", options: .regularExpression)
            .filter { $0.isLetter || $0.isNumber }
    }

    static func leagueMatches(_ label: String, game: SportsGame, sport: String? = nil) -> Bool {
        if game.league == .ncaaf, normalized(label) == "ncaadivision1" {
            return normalized(sport ?? "") == "americanfootball"
        }
        let aliases: Set<String>
        switch game.league {
        case .nfl: aliases = ["nfl", "nationalfootballleague"]
        case .cfl: aliases = ["cfl", "canadianfootballleague", "canadiancfl", "canadacfl", "greycup"]
        case .ncaaf: aliases = ["ncaaf", "cfb", "ncaafootball", "collegefootball", "ncaafbs", "ncaafcs", "ncaadivision1football"]
        case .ncaam: aliases = ["ncaam", "ncaamb", "ncaab", "cbb", "collegebasketball", "menscollegebasketball", "ncaamensbasketball", "ncaamensdivision1", "ncaadivision1mensbasketball", "ncaabasketballmen", "ncaadivision1men", "ncaadivisionibasketballmen"]
        case .ncaaw: aliases = ["ncaaw", "ncaawb", "wncaab", "wcbb", "womenscollegebasketball", "ncaawomensbasketball", "ncaawomensdivision1", "ncaadivision1womensbasketball", "ncaabasketballwomen", "ncaadivision1women", "ncaadivisionibasketballwomen"]
        case .nba: aliases = ["nba", "nationalbasketballassociation"]
        case .wnba: aliases = ["wnba", "womensnationalbasketballassociation"]
        case .nhl: aliases = ["nhl", "nationalhockeyleague", "nhlicehockey"]
        case .mlb: aliases = ["mlb", "majorleaguebaseball"]
        case .tennis:
            // Tennis providers name tournaments, not a shared team league.
            // Exact competition-ID matching is handled by their tennis adapter.
            return game.tennis.map { normalized(label) == normalized($0.tournament) } ?? false
        }
        return aliases.contains(normalized(label))
    }

    static func teamsMatch(_ title: String, game: SportsGame) -> Bool {
        let text = title.components(separatedBy: ":").last ?? title
        let sides = text.replacingOccurrences(of: "\\s+(?:vs\\.?|v\\.?|at|versus)\\s+|\\s*@\\s*",
            with: "\n", options: [.regularExpression, .caseInsensitive]).components(separatedBy: "\n")
        guard sides.count == 2 else { return false }
        func teamName(_ value: String) -> String {
            // College listings sometimes publish a school's formal prefix while
            // ESPN's location alias omits it. Only this anchored prefix is optional;
            // "State", "Tech" and the rest of each school's name stay significant.
            guard game.league.isCollege else { return normalized(value) }
            let school = game.league == .ncaaw ? value.replacingOccurrences(of: #"\s+(?:\(W\)|W|Women(?:'s|s)?)$"#, with: "",
                options: [.regularExpression, .caseInsensitive]) : value
            let unranked = school.replacingOccurrences(of: #"^\s*(?:(?:No\.?|#)\s*(?:[1-9]|1[0-9]|2[0-5])|\((?:[1-9]|1[0-9]|2[0-5])\))\s+"#, with: "",
                options: [.regularExpression, .caseInsensitive])
            let name = normalized(unranked.replacingOccurrences(of: "^\\s*university\\s+of\\s+", with: "",
                options: [.regularExpression, .caseInsensitive]))
            // A published college-football alias, not a general city/mascot match.
            return name == "cssacramento" ? "sacramentostate" : name
        }
        func aliases(_ team: SportsTeam) -> Set<String> {
            let full = teamName(team.name)
            return Set(([team.name] + team.streamNames).map(teamName).filter {
                !$0.isEmpty && (game.league.isCollege || game.league == .tennis || $0 == full || full.hasSuffix($0))
            })
        }
        func names(_ side: String) -> Set<String> {
            let name = teamName(side)
            var result: Set<String> = [name]
            if game.league == .wnba || game.league == .ncaaw, name.hasSuffix("w") { result.insert(String(name.dropLast())) }
            return result
        }
        let first = names(sides[0]), second = names(sides[1])
        guard !first.contains(""), !second.contains(""), first.isDisjoint(with: second) else { return false }
        let home = aliases(game.home), away = aliases(game.away)
        return (!first.isDisjoint(with: home) && !second.isDisjoint(with: away)) ||
            (!first.isDisjoint(with: away) && !second.isDisjoint(with: home))
    }

    static func sourceDateMatches(_ start: Date?, game: SportsGame, now: Date = Date()) -> Bool {
        guard let start, let date = game.date else { return false }
        return abs(start.timeIntervalSince(date)) <= 4 * 3600 && abs(start.timeIntervalSince(now)) <= 18 * 3600
    }
}

/// Source discovery has a strict deadline. Unlike shared catalog flights, these
/// requests stay owned by their caller so cancellation stops the network task.
actor SportsSourceDocumentCache {
    static let shared = SportsSourceDocumentCache()
    private struct Entry { let data: Data; let expires: Date; let touched: Date }
    private var entries: [String: Entry] = [:]

    func data(for request: URLRequest, session: URLSession, lifetime: TimeInterval, validateJSON: Bool = false,
              maximumBytes: Int = 2 * 1024 * 1024) async throws -> Data {
        try Task.checkCancellation()
        guard let url = request.url, sportsHTTPSURL(url.absoluteString) != nil else { throw SportsServiceError.invalidURL }
        let key = ResponseMemoryCache.key(for: request, session: session)
        let now = Date()
        entries = entries.filter { $0.value.expires > now }
        let limit = max(1, min(maximumBytes, 4 * 1024 * 1024))
        if let entry = entries[key], lifetime > 0 {
            guard entry.data.count <= limit else { throw SportsServiceError.invalidResponse }
            return entry.data
        }
        var prepared = request
        prepared.timeoutInterval = min(8, request.timeoutInterval)
        prepared.cachePolicy = .reloadIgnoringLocalCacheData
        let (data, response) = try await session.data(for: prepared)
        try Task.checkCancellation()
        guard let http = response as? HTTPURLResponse, let final = http.url,
              sportsHTTPSURL(final.absoluteString) != nil else { throw SportsServiceError.invalidResponse }
        guard (200...299).contains(http.statusCode) else { throw SportsServiceError.unavailable(http.statusCode) }
        guard data.count <= limit else { throw SportsServiceError.invalidResponse }
        if validateJSON { try SportsService.validateJSONResponse(data, response: http, requestedURL: url) }
        if lifetime > 0 {
            let completed = Date()
            entries[key] = Entry(data: data, expires: completed.addingTimeInterval(lifetime), touched: completed)
            var bytes = entries.values.reduce(0) { $0 + $1.data.count }
            for oldKey in entries.sorted(by: { $0.value.touched < $1.value.touched }).map(\.key) {
                guard entries.count > 48 || bytes > 8 * 1024 * 1024 else { break }
                if let removed = entries.removeValue(forKey: oldKey) { bytes -= removed.data.count }
            }
        }
        return data
    }
}

struct SportsSourceProviderResult: Sendable {
    let provider: Int
    let streams: [SportsStream]
    let error: Error?
}

actor SportsLegacySourceAvailability {
    static let shared = SportsLegacySourceAvailability()
    private var retryAfter: [String: Date] = [:]

    func allows(_ key: String, now: Date = Date()) -> Bool {
        retryAfter = retryAfter.filter { $0.value > now }
        return retryAfter[key] == nil
    }

    func unavailable(_ key: String, now: Date = Date()) {
        retryAfter[key] = now.addingTimeInterval(30)
    }
}
