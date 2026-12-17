import AVFoundation
import Foundation

/// Native playback uses the same short-lived, same-origin media addresses as the web player.
/// Only the provider preference is safe to save between playback sessions.
enum StreamifyPlayerAPI {
    static let providers = ["framex", "streamex"]
    private static let origin = "https://streamify.watch"
    private static let validID = 1...999_999_999

    static func candidates(for provider: String) -> [String] {
        guard let index = providers.firstIndex(of: provider) else { return [] }
        return Array(providers[index...])
    }

    struct Source: Hashable, Sendable {
        let url: URL
        let mimeType: String
        let provider: String
        let subtitles: [Subtitle]

        init(url: URL, mimeType: String, provider: String, subtitles: [Subtitle] = []) {
            self.url = url
            self.mimeType = mimeType
            self.provider = provider
            self.subtitles = subtitles
        }

        func initialSubtitle(preferredLanguages: [String] = Locale.preferredLanguages) -> Subtitle? {
            if let explicit = subtitles.first(where: { $0.isDefault }) { return explicit }
            for preferred in preferredLanguages {
                let code = preferred.lowercased().split(separator: "-").first
                if let match = subtitles.first(where: { $0.isForced && $0.language.split(separator: "-").first == code }) {
                    return match
                }
            }
            return nil
        }
    }

    struct Subtitle: Identifiable, Hashable, Sendable {
        let label: String
        let language: String
        let url: URL
        let isDefault: Bool
        let isForced: Bool
        var id: URL { url }
    }

    static func resolve(media: MediaItem, season: Int, episode: Int, provider: String,
                        session: URLSession = .shared) async throws -> Source {
        let url = try sourceURL(media: media, season: season, episode: episode, provider: provider)
        // Allow the Worker's provider discovery to complete before switching servers.
        let data = try await fetch(url, accepting: "application/json", limit: 262_144, timeout: 60, session: session)
        return try decodeSource(data, provider: provider)
    }

    static func sourceURL(media: MediaItem, season: Int, episode: Int, provider: String) throws -> URL {
        guard providers.contains(provider), validID.contains(media.id),
              media.kind == .movie || media.kind == .tv else { throw URLError(.badURL) }
        var query = [URLQueryItem(name: "provider", value: provider),
                     URLQueryItem(name: "kind", value: media.kind.rawValue),
                     URLQueryItem(name: "id", value: String(media.id))]
        if media.kind == .tv {
            guard validID.contains(season), validID.contains(episode) else { throw URLError(.badURL) }
            query += [URLQueryItem(name: "season", value: String(season)),
                      URLQueryItem(name: "episode", value: String(episode))]
        }
        return URL(string: origin + "/api/player/source")!.appending(queryItems: query)
    }

    static func decodeSource(_ data: Data, provider: String, now: Date = Date()) throws -> Source {
        guard providers.contains(provider),
              let row = try JSONSerialization.jsonObject(with: data) as? [String: Any],
              row["provider"] as? String == provider, row["label"] is String,
              row["transport"] == nil,
              let type = row["type"] as? String, type == "hls" || type == "mp4",
              let expiry = row["expiresAt"] as? Double, expiry.isFinite,
              expiry > now.timeIntervalSince1970 * 1000,
              let rawURL = row["url"] as? String, let url = signedMediaURL(rawURL)
        else { throw URLError(.badServerResponse) }

        // Ignore individual invalid or duplicate subtitle records without sacrificing the video.
        var seen = Set<URL>()
        var tracks: [Subtitle] = []
        for case let track as [String: Any] in (row["subtitles"] as? [Any] ?? []).prefix(64) {
            guard let label = track["label"] as? String, label.utf16.count <= 160,
                  !label.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
                  label.rangeOfCharacter(from: .controlCharacters) == nil,
                  let language = track["language"] as? String,
                  language.range(of: #"^[a-zA-Z]{2,3}(?:-[a-zA-Z0-9]{2,8}){0,2}\z"#, options: .regularExpression) != nil,
                  let rawTrack = track["url"] as? String, let address = signedMediaURL(rawTrack),
                  seen.insert(address).inserted else { continue }
            let forced = track["forced"] as? Bool == true
            tracks.append(Subtitle(label: label, language: language.lowercased(), url: address,
                                   isDefault: !forced && track["default"] as? Bool == true, isForced: forced))
            if tracks.count == 32 { break }
        }
        return Source(url: url, mimeType: type == "hls" ? "application/vnd.apple.mpegurl" : "video/mp4",
                      provider: provider, subtitles: tracks)
    }

    /// The Worker signs a base64url payload and signature. It verifies the signature at fetch time.
    private static func signedMediaURL(_ value: String) -> URL? {
        guard value.utf8.count <= 32_768 else { return nil }
        let absolute = value.hasPrefix("/") ? origin + value : value
        let prefix = origin + "/api/player/media?token="
        guard absolute.hasPrefix(prefix) else { return nil }
        let token = String(absolute.dropFirst(prefix.count))
        guard token.utf8.count <= 24_576,
              token.range(of: #"^[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\z"#, options: .regularExpression) != nil
        else { return nil }
        return URL(string: absolute)
    }

    static func subtitleCues(_ track: Subtitle, session: URLSession = .shared) async throws -> [OfflineSubtitleCue] {
        guard signedMediaURL(track.url.absoluteString) == track.url else { throw URLError(.badURL) }
        let data = try await fetch(track.url, accepting: "text/vtt", limit: 2_000_000, timeout: 15, session: session)
        return try OfflineSubtitleTrack.parse(data: data)
    }

    /// Read variants from the actual playing asset, keeping HLS adaptation and subtitles intact.
    static func qualities(for asset: AVAsset) async -> [Int] {
        guard let asset = asset as? AVURLAsset, let variants = try? await asset.load(.variants) else { return [] }
        let heights = variants.compactMap { variant -> Int? in
            guard let height = variant.videoAttributes?.presentationSize.height,
                  height.isFinite, height >= 1, height <= 16_384 else { return nil }
            return Int(height.rounded())
        }
        return Set(heights).sorted(by: >)
    }

    /// Timing data from IntroDB (introdb.app, ODbL). Ignore timings incompatible with this cut.
    struct Segments: Equatable, Sendable {
        let intro: Range<Double>?
        let outro: Range<Double>?

        func introEnd(at position: Double, duration: Double) -> Double? {
            guard let intro, duration.isFinite, duration > 0,
                  intro.upperBound <= min(600, duration * 0.5),
                  intro.upperBound - intro.lowerBound <= 300,
                  position >= intro.lowerBound,
                  position < intro.lowerBound + (intro.upperBound - intro.lowerBound) * 0.1 else { return nil }
            return intro.upperBound
        }

        func shouldOfferNext(at position: Double, duration: Double) -> Bool {
            guard let outro, duration.isFinite, duration > 0 else { return false }
            return outro.lowerBound >= duration * 0.5 && outro.upperBound <= duration + 2
                && duration - outro.upperBound <= max(30, duration * 0.01)
                && position >= outro.lowerBound && position <= duration + 2
        }
    }

    static func segments(imdbID: String, season: Int, episode: Int,
                         session: URLSession = .shared) async throws -> Segments {
        guard imdbID.range(of: #"^tt[0-9]{7,8}\z"#, options: .regularExpression) != nil,
              (1...9999).contains(season), (1...9999).contains(episode) else { throw URLError(.badURL) }
        let query = [URLQueryItem(name: "imdb_id", value: imdbID),
                     URLQueryItem(name: "season", value: String(season)),
                     URLQueryItem(name: "episode", value: String(episode))]
        let url = URL(string: origin + "/api/player/segments")!.appending(queryItems: query)
        let data = try await fetch(url, accepting: "application/json", limit: 16_384, timeout: 6, session: session)
        return try decodeSegments(data, imdbID: imdbID, season: season, episode: episode)
    }

    static func decodeSegments(_ data: Data, imdbID: String, season: Int, episode: Int) throws -> Segments {
        let decoder = JSONDecoder()
        decoder.keyDecodingStrategy = .convertFromSnakeCase
        let result = try decoder.decode(Episode.self, from: data)
        guard result.imdbId == imdbID, result.mediaType == "tv", !result.isMovie,
              result.season == season, result.episode == episode else { throw URLError(.badServerResponse) }
        return Segments(intro: result.noIntro == true ? nil : result.intro?.range,
                        outro: result.noOutro == true ? nil : result.outro?.range)
    }

    private struct Episode: Decodable {
        let imdbId: String
        let mediaType: String
        let isMovie: Bool
        let season: Int
        let episode: Int
        let noIntro: Bool?
        let noOutro: Bool?
        let intro: Timing?
        let outro: Timing?
    }

    private struct Timing: Decodable {
        let startSec: Double
        let endSec: Double
        let confidence: Double
        let submissionCount: Int

        var range: Range<Double>? {
            guard startSec >= 0, endSec > startSec, endSec <= 86_400,
                  (0.8...1).contains(confidence), StreamifyPlayerAPI.validID.contains(submissionCount) else { return nil }
            return startSec..<endSec
        }
    }

    private static func fetch(_ url: URL, accepting mimeType: String, limit: Int,
                              timeout: TimeInterval, session: URLSession) async throws -> Data {
        try Task.checkCancellation()
        var request = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: timeout)
        request.httpShouldHandleCookies = false
        request.setValue(mimeType, forHTTPHeaderField: "Accept")
        let (bytes, response) = try await session.bytes(for: request, delegate: RejectRedirects())
        defer { bytes.task.cancel() }
        guard let http = response as? HTTPURLResponse, http.statusCode == 200,
              http.url == url, http.mimeType == mimeType, http.expectedContentLength <= Int64(limit)
        else { throw URLError(.badServerResponse) }
        var data = Data()
        for try await byte in bytes {
            guard data.count < limit else { throw URLError(.dataLengthExceedsMaximum) }
            data.append(byte)
        }
        try Task.checkCancellation()
        return data
    }

    private final class RejectRedirects: NSObject, URLSessionTaskDelegate {
        func urlSession(_ session: URLSession, task: URLSessionTask,
                        willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest,
                        completionHandler: @escaping (URLRequest?) -> Void) {
            completionHandler(nil)
        }
    }
}
