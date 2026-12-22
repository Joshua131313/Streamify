import Foundation

enum CatalogDownloadTransport: String, Codable, Sendable {
    case progressiveFile
    case hlsVOD
}

/// The verified file-provider address. Saved media keeps its AniList identity.
struct AnimeFileIdentity: Codable, Sendable, Equatable {
    let id: Int
    let season: Int
    let episode: Int
    var kind: MediaKind { season == 0 ? .movie : .tv }
    var isValid: Bool { id > 0 && (season == 0 && episode == 0 || season > 0 && episode > 0) }
}

/// Resolve against release-level episode IDs, never season numbers from a different catalog.
enum AnimeDownloadCatalog {
    private struct Release {
        let series: Int
        let season: Int
        let offset: Int
        let count: Int

        init(_ series: Int, _ season: Int, _ offset: Int, _ count: Int) {
            self.series = series; self.season = season; self.offset = offset; self.count = count
        }
    }

    private static let releases: [Int: Release] = [
        16498: Release(1429, 1, 0, 25),
        20958: Release(1429, 2, 0, 12),
        99147: Release(1429, 3, 0, 12),
        104578: Release(1429, 3, 12, 10),
        110277: Release(1429, 4, 0, 16),
        131681: Release(1429, 4, 16, 12)
    ]

    static func fileEpisode(id: Int, episode: Int) -> AnimeFileIdentity? {
        guard let release = releases[id], episode > 0, episode <= release.count else { return nil }
        return AnimeFileIdentity(id: release.series, season: release.season, episode: release.offset + episode)
    }

    static func resolve(id: Int, episode: Int, catalog: TMDBClient, session: URLSession = .shared) async throws -> AnimeFileIdentity {
        guard id > 0, episode > 0,
              let url = URL(string: "https://api.ani.zip/mappings?anilist_id=\(id)") else {
            throw MediaDownloadResolutionError.unverifiedAnimeEpisode
        }
        let maxBytes = 8 * 1024 * 1024
        let request = URLRequest(url: url, cachePolicy: .useProtocolCachePolicy, timeoutInterval: 12)
        let (bytes, response) = try await session.bytes(for: request)
        defer { bytes.task.cancel() }
        guard let http = response as? HTTPURLResponse, http.url == url, http.statusCode == 200,
              http.mimeType == "application/json", response.expectedContentLength <= Int64(maxBytes) else {
            throw MediaDownloadResolutionError.unverifiedAnimeEpisode
        }
        var data = Data()
        for try await byte in bytes {
            guard data.count < maxBytes else { throw MediaDownloadResolutionError.unverifiedAnimeEpisode }
            data.append(byte)
        }
        guard let json = try JSONSerialization.jsonObject(with: data) as? CatalogJSON else {
            throw MediaDownloadResolutionError.unverifiedAnimeEpisode
        }
        return try await verify(json, id: id, episode: episode, catalog: catalog)
    }

    static func verify(_ json: CatalogJSON, id: Int, episode: Int, catalog: TMDBClient) async throws -> AnimeFileIdentity {
        let mapping = json.object("mappings")
        let tmdb = mapping.integer("themoviedb_id")
        guard id > 0, episode > 0, mapping.integer("anilist_id") == id, tmdb > 0 else {
            throw MediaDownloadResolutionError.unverifiedAnimeEpisode
        }
        let showID = mapping.integer("thetvdb_id")
        if showID > 0 {
            let local = json.object("episodes").object(String(episode))
            let episodeID = local.integer("tvdbId")
            guard local.integer("episode") == episode, local.integer("tvdbShowId") == showID, episodeID > 0 else {
                throw MediaDownloadResolutionError.unverifiedAnimeEpisode
            }
            return try await catalog.verifiedAnimeEpisode(series: tmdb, tvdbEpisode: episodeID)
        }
        let imdb = mapping.string("imdb_id")
        if episode == 1, imdb.range(of: #"^tt[0-9]{5,12}$"#, options: .regularExpression) != nil,
           try await catalog.verifiesAnimeMovie(id: tmdb, imdb: imdb) {
            return AnimeFileIdentity(id: tmdb, season: 0, episode: 0)
        }
        throw MediaDownloadResolutionError.unverifiedAnimeEpisode
    }
}

/// Created only after checking the exact returned VOD video and audio
/// manifests. Apple handles ordinary identity AES-128; no key bytes are read.
struct HLSDownloadSource: Sendable {
    enum Protection: String, Codable, Sendable { case clearOrIdentityAES128 }
    let masterURL: URL
    let quality: Int
    let audioLanguage: String
    let protection: Protection
    let isVOD: Bool
}

struct ResolvedMediaDownload: Sendable {
    let url: URL
    var quality: Int
    var headers: [String: String] = [:]
    var expiresAt: Date? = nil
    var codec: String? = nil
    var requiresProxy: Bool = false
    var sourceID: String? = nil
    var actualWidth: Int? = nil
    var actualHeight: Int? = nil
    var actualCodecs: [String]? = nil
    var transport: CatalogDownloadTransport = .progressiveFile
    var audioLanguage: String? = nil
    var hlsSource: HLSDownloadSource? = nil
    var providerID: String? = nil
    var animeIdentity: AnimeFileIdentity? = nil

    var needsRefresh: Bool { expiresAt.map { $0.timeIntervalSinceNow < 30 } ?? false }
}

enum MediaDownloadResolutionError: LocalizedError, Equatable {
    case unsupportedMedia
    case unverifiedAnimeEpisode
    case invalidEpisode
    case unavailable
    case invalidResponse
    case streamingOnly
    case qualityUnavailable
    case unsafeSource
    case incompatibleSource

    var errorDescription: String? {
        switch self {
        case .unsupportedMedia:
            return "Offline downloads aren’t available for this title yet."
        case .unverifiedAnimeEpisode:
            return "Streamify couldn’t match this anime episode to an offline source."
        case .invalidEpisode:
            return "Choose a season and episode before downloading this show."
        case .unavailable:
            return "The download source is unavailable. Please try again later."
        case .invalidResponse:
            return "The download source returned an unreadable response. Please try again later."
        case .streamingOnly:
            return "This title is available for streaming only; no video file is available to download."
        case .qualityUnavailable:
            return "No download is available at the selected quality. Choose another resolution and try again."
        case .unsafeSource:
            return "The source did not provide a supported HTTPS video file. Try streaming this title instead."
        case .incompatibleSource:
            return "The selected quality cannot be played by this device. Choose another quality or watch online."
        }
    }
}
