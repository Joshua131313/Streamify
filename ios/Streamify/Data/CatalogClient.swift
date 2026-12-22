import Foundation

enum CatalogError: LocalizedError {
    case missingToken, invalidResponse, connection, service(String), http(Int)
    var errorDescription: String? {
        switch self {
        case .missingToken: return "Add your TMDB API key or read access token in Settings to browse movies and shows."
        case .invalidResponse: return "The catalog returned an unreadable response. Please retry."
        case .connection: return "The catalog could not be reached. Please retry."
        case .service(let message): return message
        case .http(let status):
            switch status {
            case 401, 403: return "The catalog could not authorize this request. Check your TMDB key in Settings."
            case 404: return "This title is no longer available in the catalog."
            case 429: return "The catalog is busy. Please wait a moment and retry."
            default: return "The catalog could not respond (\(status)). Please retry."
            }
        }
    }
}

struct TMDBClient {
    let token: String
    private let session: URLSession
    private let forceReload: Bool

    init(token: String, session: URLSession = .shared, forceReload: Bool = false) {
        self.token = token; self.session = session; self.forceReload = forceReload
    }

    func reloading(_ enabled: Bool = true) -> TMDBClient { TMDBClient(token: token, session: session, forceReload: enabled) }

    func mediaMetadata(_ media: MediaItem) async throws -> MediaItem {
        if media.kind == .anime { return try await details(media).media }
        let json = try await request(path: "\(media.kind.rawValue)/\(media.id)")
        guard let result = Self.media(json, kind: media.kind) else { throw CatalogError.invalidResponse }
        return result
    }

    func catalog(path: String, kind: MediaKind? = nil, page: Int = 1, query: String = "",
                 parameters: [String: String] = [:], releaseScope: CatalogReleaseScope = .released) async throws -> MediaPage {
        let scope: CatalogReleaseScope = query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? releaseScope : .all
        if kind == .anime {
            return try await AnimeCatalogClient.shared.catalog(page: page, search: query,
                topRated: path.contains("top_rated"), genre: parameters["genre"], forceReload: forceReload, releaseScope: scope)
        }
        var parameters = parameters
        if !query.isEmpty { parameters["query"] = query }
        if path.hasPrefix("discover/"), let kind {
            for (key, value) in CatalogReleasePolicy.parameters(kind: kind, scope: scope) where parameters[key] == nil { parameters[key] = value }
        }
        var currentPage = max(1, min(500, page))
        // Small bounded batches avoid a blank first page when popularity feeds
        // contain only future titles, without scanning entire catalogs.
        for attempt in 0..<3 {
            parameters["page"] = String(currentPage)
            let json = try await request(path: path, parameters: parameters)
            let items = json.objects("results").compactMap { Self.media($0, kind: kind) }
                .filter { CatalogReleasePolicy.includes($0, scope: scope) }
            let receivedPage = max(currentPage, json.integer("page"))
            let totalPages = min(500, max(receivedPage, json.integer("total_pages")))
            if !items.isEmpty || receivedPage >= totalPages || attempt == 2 {
                return MediaPage(items: items, page: receivedPage, totalPages: totalPages)
            }
            currentPage = receivedPage + 1
        }
        throw CatalogError.invalidResponse
    }

    func seriesIMDbID(id: Int) async throws -> String {
        let json = try await request(path: "tv/\(id)/external_ids")
        let imdb = json.string("imdb_id")
        guard json.integer("id") == id, !imdb.isEmpty else {
            throw CatalogError.invalidResponse
        }
        return imdb
    }

    func details(_ media: MediaItem) async throws -> MediaDetails {
        if media.kind == .anime { return try await AnimeCatalogClient.shared.details(id: media.id) }
        let json = try await request(path: "\(media.kind.rawValue)/\(media.id)",
                                     parameters: ["append_to_response": "credits,recommendations,videos"])
        let runtime = json.integer("runtime") > 0 ? json.integer("runtime") : (json["episode_run_time"] as? [Int])?.first ?? 0
        let trailerURL = Self.youtubeTrailer(in: json)
        return MediaDetails(media: Self.media(json, kind: media.kind) ?? media,
            genres: json.objects("genres").map { CatalogGenre(id: $0.integer("id"), name: $0.string("name")) },
            runtime: runtime > 0 ? "\(runtime) min" : "",
            seasons: json.objects("seasons").filter { $0.integer("season_number") > 0 }.map {
                MediaSeason(number: $0.integer("season_number"), name: $0.string("name"), count: $0.integer("episode_count"))
            }, cast: json.object("credits").objects("cast").prefix(20).map {
                CastMember(id: $0.integer("id"), name: $0.string("name"), character: $0.string("character"), profilePath: $0.string("profile_path"))
            }, related: json.object("recommendations").objects("results").compactMap { Self.media($0, kind: media.kind) }
                .filter { CatalogReleasePolicy.isReleased($0) }, trailer: trailerURL)
    }

    func trailer(_ media: MediaItem) async throws -> URL? {
        if media.kind == .anime { return try await AnimeCatalogClient.shared.details(id: media.id).trailer }
        let json = try await request(path: "\(media.kind.rawValue)/\(media.id)", parameters: ["append_to_response": "videos"])
        return Self.youtubeTrailer(in: json)
    }

    private static func youtubeTrailer(in json: CatalogJSON) -> URL? {
        let trailers = json.object("videos").objects("results").filter {
            $0.string("site") == "YouTube" && $0.string("type") == "Trailer"
                && $0.string("key").range(of: #"^[A-Za-z0-9_-]{11}$"#, options: .regularExpression) != nil
        }
        guard let trailer = trailers.first(where: { $0["official"] as? Bool == true }) ?? trailers.first else { return nil }
        return secureURL("https://www.youtube.com/watch?v=\(trailer.string("key"))")
    }

    func episodes(media: MediaItem, season: Int) async throws -> [MediaEpisode] {
        if media.kind == .anime { return try await AnimeCatalogClient.shared.episodes(id: media.id) }
        guard media.kind == .tv else { return [] }
        return try await request(path: "tv/\(media.id)/season/\(max(0, season))").objects("episodes").map {
            MediaEpisode(number: $0.integer("episode_number"), title: $0.string("name"), overview: $0.string("overview"),
                         stillPath: $0.string("still_path"), runtime: $0.integer("runtime"), airDate: $0.string("air_date"))
        }
    }

    func verifiedAnimeEpisode(series: Int, tvdbEpisode: Int) async throws -> AnimeFileIdentity {
        let json = try await request(path: "find/\(tvdbEpisode)", parameters: ["external_source": "tvdb_id"])
        let matches = json.objects("tv_episode_results").filter {
            $0.integer("id") > 0 && $0.integer("show_id") == series && $0.string("media_type") == "tv_episode"
        }
        guard matches.count == 1, let result = matches.first else { throw MediaDownloadResolutionError.unverifiedAnimeEpisode }
        let identity = AnimeFileIdentity(id: series, season: result.integer("season_number"), episode: result.integer("episode_number"))
        guard identity.isValid, identity.kind == .tv else { throw MediaDownloadResolutionError.unverifiedAnimeEpisode }
        return identity
    }

    func verifiesAnimeMovie(id: Int, imdb: String) async throws -> Bool {
        let json = try await request(path: "movie/\(id)/external_ids")
        return json.integer("id") == id && json.string("imdb_id") == imdb
    }

    func genres(kind: MediaKind) async throws -> [CatalogGenre] {
        if kind == .anime { return [] }
        return try await request(path: "genre/\(kind.rawValue)/list").objects("genres").map {
            CatalogGenre(id: $0.integer("id"), name: $0.string("name"))
        }
    }

    func providerLogoPaths(kind: MediaKind) async throws -> [Int: String] {
        guard kind != .anime else { return [:] }
        let response = try await request(path: "watch/providers/\(kind.rawValue)", parameters: ["watch_region": "US"])
        return response.objects("results").reduce(into: [:]) { logos, provider in
            let id = provider.integer("provider_id")
            let path = provider.string("logo_path")
            if id > 0, path.hasPrefix("/") { logos[id] = path }
        }
    }

    func collection(id: Int) async throws -> CollectionDetails {
        let json = try await request(path: "collection/\(id)")
        let base = json.objects("parts").compactMap { Self.media($0, kind: .movie) }
        var seen = Set(base.map(\.key))
        let includes = (FilmCollection.bundled.first { $0.id == id }?.includes ?? []).filter {
            $0.id > 0 && $0.kind != .anime && seen.insert($0.key).inserted
        }
        let additional = try await withThrowingTaskGroup(of: MediaItem?.self) { group in
            for reference in includes {
                group.addTask {
                    do {
                        let json = try await request(path: "\(reference.kind.rawValue)/\(reference.id)")
                        guard let media = Self.media(json, kind: reference.kind), media.id == reference.id else { return nil }
                        return media
                    } catch {
                        try Task.checkCancellation()
                        // A temporarily missing extra title must not hide the rest of the franchise.
                        return nil
                    }
                }
            }
            var titles: [MediaItem] = []
            for try await item in group { if let item { titles.append(item) } }
            return titles
        }
        try Task.checkCancellation()
        return .merging(overview: json.string("overview"), base: base.filter { CatalogReleasePolicy.isReleased($0) },
                        additional: additional.filter { CatalogReleasePolicy.isReleased($0) },
                        unavailableCount: includes.count - additional.count)
    }

    func person(id: Int) async throws -> PersonDetails {
        let json = try await request(path: "person/\(id)", parameters: ["append_to_response": "combined_credits"])
        var seen = Set<String>()
        let credits = json.object("combined_credits").objects("cast").compactMap { Self.media($0) }
            .filter { CatalogReleasePolicy.isReleased($0) && seen.insert($0.key).inserted }.sorted { $0.rating > $1.rating }
        return PersonDetails(name: json.string("name"), profilePath: json.string("profile_path"),
            biography: json.string("biography"), birthday: json.string("birthday"), birthplace: json.string("place_of_birth"), credits: credits)
    }

    func animeIdentity(id: Int) async throws -> AnimeIdentity {
        try await AnimeCatalogClient.shared.identity(id: id)
    }

    private func request(path: String, parameters: [String: String] = [:]) async throws -> CatalogJSON {
        let cleanToken = token.trimmingCharacters(in: .whitespacesAndNewlines)
        let hasBearerPrefix = cleanToken.lowercased().hasPrefix("bearer ")
        let credential = hasBearerPrefix ? String(cleanToken.dropFirst(7)).trimmingCharacters(in: .whitespacesAndNewlines) : cleanToken
        guard !credential.isEmpty else { throw CatalogError.missingToken }
        guard !path.isEmpty, !path.contains(".."), !path.contains(":") else { throw CatalogError.invalidResponse }
        var components = URLComponents(string: "https://api.themoviedb.org/3/\(path)")!
        var values = parameters.filter { !$0.value.isEmpty }
        values["language"] = "en-US"; values["include_adult"] = "false"
        let bearer = hasBearerPrefix || credential.hasPrefix("eyJ")
        if !bearer { values["api_key"] = credential }
        components.queryItems = values.sorted(by: { $0.key < $1.key }).map { URLQueryItem(name: $0.key, value: $0.value) }
        guard let url = components.url else { throw CatalogError.invalidResponse }
        var request = URLRequest(url: url, cachePolicy: .useProtocolCachePolicy, timeoutInterval: 25)
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        if bearer { request.setValue("Bearer \(credential)", forHTTPHeaderField: "Authorization") }
        if forceReload { request.cachePolicy = .reloadIgnoringLocalCacheData }
        let prepared = request
        let data = try await ResponseMemoryCache.shared.data(key: ResponseMemoryCache.key(for: prepared, session: session),
            lifetime: path.hasPrefix("genre/") ? 3600 : 300, reload: forceReload) {
                let result: (Data, URLResponse)
                do { result = try await session.data(for: prepared) }
                catch {
                    try Task.checkCancellation()
                    if error is CancellationError || (error as? URLError)?.code == .cancelled { throw CancellationError() }
                    throw CatalogError.connection
                }
                let (data, response) = result
                guard let http = response as? HTTPURLResponse else { throw CatalogError.invalidResponse }
                guard (200..<300).contains(http.statusCode) else { throw CatalogError.http(http.statusCode) }
                guard (try? JSONSerialization.jsonObject(with: data)) is CatalogJSON else { throw CatalogError.invalidResponse }
                return data
            }
        try Task.checkCancellation()
        guard let json = (try? JSONSerialization.jsonObject(with: data)) as? CatalogJSON else { throw CatalogError.invalidResponse }
        return json
    }

    static func media(_ json: CatalogJSON, kind: MediaKind? = nil) -> MediaItem? {
        guard let resolvedKind = kind ?? MediaKind(rawValue: json.string("media_type")), resolvedKind != .anime,
              json.integer("id") > 0 else { return nil }
        let title = json.string("title").isEmpty ? json.string("name") : json.string("title")
        guard !title.isEmpty else { return nil }
        let genreIDs = json["genre_ids"] as? [Int] ?? json.objects("genres").map { $0.integer("id") }
        return MediaItem(id: json.integer("id"), kind: resolvedKind, title: title, overview: json.string("overview"),
            posterPath: json.string("poster_path"), backdropPath: json.string("backdrop_path"), rating: json.decimal("vote_average"),
            releaseDate: json.string(resolvedKind == .tv ? "first_air_date" : "release_date"), genreIDs: genreIDs)
    }
}

typealias CatalogJSON = [String: Any]

extension Dictionary where Key == String, Value == Any {
    func string(_ key: String) -> String { self[key] as? String ?? "" }
    func integer(_ key: String) -> Int { (self[key] as? NSNumber)?.intValue ?? Int(string(key)) ?? 0 }
    func decimal(_ key: String) -> Double { (self[key] as? NSNumber)?.doubleValue ?? 0 }
    func object(_ key: String) -> CatalogJSON { self[key] as? CatalogJSON ?? [:] }
    func objects(_ key: String) -> [CatalogJSON] { self[key] as? [CatalogJSON] ?? [] }
}

func catalogJSON(_ request: URLRequest, session: URLSession = .shared) async throws -> CatalogJSON {
    let (data, response) = try await session.data(for: request)
    try Task.checkCancellation()
    guard let http = response as? HTTPURLResponse else { throw CatalogError.invalidResponse }
    guard (200..<300).contains(http.statusCode) else { throw CatalogError.http(http.statusCode) }
    guard let json = try JSONSerialization.jsonObject(with: data) as? CatalogJSON else { throw CatalogError.invalidResponse }
    return json
}

/// AniList IDs stay in a separate namespace from TMDB throughout the app.
actor AnimeCatalogClient {
    static let shared = AnimeCatalogClient()
    private let fields = "id idMal title { english romaji } description(asHtml:false) coverImage { extraLarge large } bannerImage averageScore startDate { year month day } episodes status nextAiringEpisode { episode } duration genres trailer { id site }"
    private let responses = ResponseMemoryCache(entryLimit: 80, byteLimit: 8 * 1024 * 1024)
    private var nextRequestAt = Date.distantPast

    func catalog(page: Int, search: String, topRated: Bool, genre: String?, forceReload: Bool = false,
                 releaseScope: CatalogReleaseScope = .released) async throws -> MediaPage {
        let scope: CatalogReleaseScope = search.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? releaseScope : .all
        let sort = topRated ? "SCORE_DESC" : "POPULARITY_DESC"
        let availability = scope == .released ? ",status_not:NOT_YET_RELEASED" : ""
        let query = "query($page:Int,$search:String,$genre:String){Page(page:$page,perPage:24){pageInfo{hasNextPage} media(type:ANIME,isAdult:false,search:$search,genre:$genre,sort:\(sort)\(availability)){\(fields)}}}"
        let data = try await request(query: query, variables: ["page": max(1, page), "search": search.isEmpty ? NSNull() : search as Any,
            "genre": genre.map { $0 as Any } ?? NSNull()], forceReload: forceReload).object("Page")
        let hasNext = data.object("pageInfo")["hasNextPage"] as? Bool ?? false
        return MediaPage(items: data.objects("media").compactMap(Self.media).filter { CatalogReleasePolicy.includes($0, scope: scope) },
            page: max(1, page), totalPages: max(1, page) + (hasNext ? 1 : 0))
    }

    func details(id: Int) async throws -> MediaDetails {
        let json = try await title(id: id)
        guard let media = Self.media(json) else { throw CatalogError.invalidResponse }
        let genreNames = json["genres"] as? [String] ?? []
        let genres = genreNames.enumerated().map { CatalogGenre(id: $0.offset + 1, name: $0.element) }
        let trailer = json.object("trailer")
        let key = trailer.string("id")
        let trailerURL = trailer.string("site").lowercased() == "youtube" && !key.isEmpty && key.allSatisfy({ $0.isLetter || $0.isNumber || $0 == "-" || $0 == "_" })
            ? secureURL("https://www.youtube.com/watch?v=\(key)") : nil
        let runtime = json.integer("duration")
        return MediaDetails(media: media, genres: genres, runtime: runtime > 0 ? "\(runtime) min" : "",
            seasons: [MediaSeason(number: 1, name: "Episodes", count: Self.episodeCount(json))], cast: [], related: [], trailer: trailerURL)
    }

    func episodes(id: Int) async throws -> [MediaEpisode] {
        let json = try await title(id: id)
        let count = Self.episodeCount(json)
        guard count > 0 else { return [] }
        return (1...count).map { MediaEpisode(number: $0, title: "Episode \($0)", runtime: json.integer("duration")) }
    }

    func identity(id: Int) async throws -> AnimeIdentity {
        let json = try await title(id: id)
        let names = json.object("title")
        return AnimeIdentity(malID: json.integer("idMal"), names: [names.string("english"), names.string("romaji")].filter { !$0.isEmpty })
    }

    private func title(id: Int) async throws -> CatalogJSON {
        try await request(query: "query($id:Int){Media(id:$id,type:ANIME,isAdult:false){\(fields)}}", variables: ["id": id]).object("Media")
    }

    private func request(query: String, variables: CatalogJSON, forceReload: Bool = false) async throws -> CatalogJSON {
        let body = try JSONSerialization.data(withJSONObject: ["query": query, "variables": variables], options: .sortedKeys)
        let cacheKey = body.base64EncodedString()
        let data = try await responses.data(key: cacheKey, lifetime: 300, reload: forceReload) {
            try await self.fetch(body: body)
        }
        try Task.checkCancellation()
        guard let json = try JSONSerialization.jsonObject(with: data) as? CatalogJSON else { throw CatalogError.invalidResponse }
        return json.object("data")
    }

    private func fetch(body: Data) async throws -> Data {
        let delay = max(0, nextRequestAt.timeIntervalSinceNow)
        nextRequestAt = max(Date(), nextRequestAt).addingTimeInterval(2.1)
        if delay > 0 { try await Task.sleep(nanoseconds: UInt64(delay * 1_000_000_000)) }
        try Task.checkCancellation()
        var request = URLRequest(url: URL(string: "https://graphql.anilist.co")!, timeoutInterval: 25)
        request.httpMethod = "POST"; request.httpBody = body
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        let (data, response) = try await URLSession.shared.data(for: request)
        guard let http = response as? HTTPURLResponse else { throw CatalogError.invalidResponse }
        guard (200..<300).contains(http.statusCode) else { throw CatalogError.http(http.statusCode) }
        guard let json = try JSONSerialization.jsonObject(with: data) as? CatalogJSON else { throw CatalogError.invalidResponse }
        guard json["errors"] == nil else { throw CatalogError.service("The anime catalog could not complete this request. Please retry.") }
        guard !json.object("data").isEmpty else { throw CatalogError.invalidResponse }
        return data
    }

    private static func media(_ json: CatalogJSON) -> MediaItem? {
        guard json.integer("id") > 0 else { return nil }
        let title = json.object("title")
        let name = title.string("english").isEmpty ? title.string("romaji") : title.string("english")
        let start = json.object("startDate")
        let year = start.integer("year"), month = start.integer("month"), day = start.integer("day")
        let releaseDate = year > 0 && month > 0 && day > 0 ? String(format: "%04d-%02d-%02d", year, month, day) : (year > 0 ? String(year) : "")
        return MediaItem(id: json.integer("id"), kind: .anime, title: name,
            overview: json.string("description").replacingOccurrences(of: "<[^>]+>", with: "", options: .regularExpression),
            posterPath: json.object("coverImage").string("extraLarge").isEmpty ? json.object("coverImage").string("large") : json.object("coverImage").string("extraLarge"), backdropPath: json.string("bannerImage"),
            rating: json.decimal("averageScore") / 10, releaseDate: releaseDate, catalogReleaseStatus: json.string("status"))
    }

    private static func episodeCount(_ json: CatalogJSON) -> Int {
        if json.string("status") == "NOT_YET_RELEASED" { return 0 }
        let next = json.object("nextAiringEpisode").integer("episode")
        return min(3000, max(0, next > 0 ? next - 1 : json.integer("episodes")))
    }
}
