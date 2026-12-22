import Foundation

struct CinejoyDownloadOption: Decodable, Identifiable, Equatable {
    let id: String
    let quality: Int
    let sizeBytes: Int64
    let label: String
    let container: String

    var isSupported: Bool {
        Self.validID(id) && [1080, 2160].contains(quality) && sizeBytes > 0 && container == "mkv" &&
            !label.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && label.count <= 400
    }

    static func validID(_ id: String) -> Bool {
        id.range(of: #"^[A-Za-z0-9_-]{1,160}$"#, options: .regularExpression) != nil
    }
}

/// The preview service converts a selected Matroska file to an offline MP4.
/// This client never sends the published MKV address to the native player.
struct CinejoyDownloadResolver {
    static let providerID = "Cinejoy"
    private static let preparedPath = #"^/api/cinejoy/[A-Za-z0-9_-]{1,128}/video\.mp4$"#
    private static let statusPath = #"^/api/cinejoy/[A-Za-z0-9_-]{1,128}/status$"#

    static var previewOrigin: URL? {
        #if DEBUG
        if let configured = ProcessInfo.processInfo.environment["STREAMIFY_LOCAL_DOWNLOADS_ORIGIN"] {
            return previewOrigin(configured)
        }
        #if targetEnvironment(simulator)
        return previewOrigin("http://localhost:5185")
        #else
        return nil
        #endif
        #else
        return nil
        #endif
    }

    static func previewOrigin(_ configured: String) -> URL? {
        guard let url = URL(string: configured), let components = URLComponents(url: url, resolvingAgainstBaseURL: false),
              let host = components.host?.lowercased(), !host.isEmpty,
              components.user == nil, components.password == nil, components.query == nil, components.fragment == nil,
              components.path.isEmpty || components.path == "/",
              components.scheme == "https" || (components.scheme == "http" && host == "localhost") else { return nil }
        return url
    }

    static func acceptsPreparedFile(_ address: URL) -> Bool {
        guard let origin = previewOrigin else { return false }
        return validPath(address, at: origin, pattern: preparedPath)
    }

    private struct Catalog: Decodable { let options: [CinejoyDownloadOption] }
    struct PreparationProgress: Sendable {
        let phase: String?
        let fraction: Double?

        var label: String {
            switch phase {
            case "fetching": return "Receiving source file…"
            case "converting": return "Preparing offline MP4…"
            default: return "Preparing offline file…"
            }
        }
    }
    private struct Job: Decodable {
        let status: String
        let statusURL: String?
        let url: String?
        let quality: Int?
        let sizeBytes: Int64?
        let container: String?
        let error: String?
        let phase: String?
        let fraction: Double?
    }
    private struct ServerError: Decodable { let error: String }
    private struct RequestFailure: LocalizedError {
        let message: String
        var errorDescription: String? { message }
    }

    let origin: URL
    private let session: URLSession

    init(origin: URL, session: URLSession = .shared) {
        self.origin = origin
        self.session = session
    }

    func options(media: MediaItem, season: Int, episode: Int) async throws -> [CinejoyDownloadOption] {
        let url = try address(path: "/api/media-download-options", media: media, season: season, episode: episode)
        let catalog = try await get(Catalog.self, from: URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 20))
        var seen = Set<String>()
        return catalog.options.filter { $0.isSupported && seen.insert($0.id).inserted }
    }

    func resolve(media: MediaItem, season: Int, episode: Int, quality: Int, optionID: String,
                 onProgress: (@MainActor (PreparationProgress) -> Void)? = nil) async throws -> ResolvedMediaDownload {
        guard [1080, 2160].contains(quality), CinejoyDownloadOption.validID(optionID) else {
            throw MediaDownloadResolutionError.qualityUnavailable
        }
        let preparation = try address(path: "/api/media-download", media: media, season: season, episode: episode,
            selection: [URLQueryItem(name: "quality", value: String(quality)), URLQueryItem(name: "option", value: optionID)])
        var request = URLRequest(url: preparation, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 30)
        request.httpMethod = "POST"
        var job = try await get(Job.self, from: request)
        let clock = ContinuousClock()
        let deadline = clock.now + .seconds(7200)
        var pollURL: URL?
        while job.status == "preparing" {
            if let onProgress {
                let fraction = job.fraction.flatMap { $0.isFinite && (0...1).contains($0) ? $0 : nil }
                await onProgress(PreparationProgress(phase: job.phase, fraction: fraction))
            }
            if let status = job.statusURL {
                guard let candidate = absoluteURL(status, pattern: Self.statusPath), pollURL == nil || candidate == pollURL else {
                    throw MediaDownloadResolutionError.invalidResponse
                }
                pollURL = candidate
            }
            guard let pollURL else { throw MediaDownloadResolutionError.invalidResponse }
            guard clock.now < deadline else {
                throw RequestFailure(message: "The offline file is taking longer to prepare. Choose the same file to check its status again.")
            }
            try await Task.sleep(for: .seconds(2))
            job = try await get(Job.self, from: URLRequest(url: pollURL, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 15))
        }
        if job.status == "failed" { throw Self.failure(job.error) }
        guard job.status == "ready", job.container == "mp4", job.quality == quality, let size = job.sizeBytes, size > 0,
              let url = job.url.flatMap({ absoluteURL($0, pattern: Self.preparedPath) }) else {
            throw MediaDownloadResolutionError.invalidResponse
        }
        if let pollURL, pollURL.deletingLastPathComponent() != url.deletingLastPathComponent() {
            throw MediaDownloadResolutionError.invalidResponse
        }
        return ResolvedMediaDownload(url: url, quality: quality, sourceID: optionID, providerID: Self.providerID)
    }

    private func address(path: String, media: MediaItem, season: Int, episode: Int, selection: [URLQueryItem] = []) throws -> URL {
        guard media.id > 0, media.kind == .movie || media.kind == .tv else { throw MediaDownloadResolutionError.unsupportedMedia }
        guard var components = URLComponents(url: origin, resolvingAgainstBaseURL: false) else {
            throw MediaDownloadResolutionError.invalidResponse
        }
        var query: [URLQueryItem] = [
            .init(name: "source", value: "cinejoy"), .init(name: "kind", value: media.kind.rawValue),
            .init(name: "id", value: String(media.id))
        ]
        if media.kind == .tv {
            guard season > 0, episode > 0 else { throw MediaDownloadResolutionError.invalidEpisode }
            query += [.init(name: "season", value: String(season)), .init(name: "episode", value: String(episode))]
        }
        components.path = path
        components.queryItems = query + selection
        guard let url = components.url else { throw MediaDownloadResolutionError.invalidResponse }
        return url
    }

    private func absoluteURL(_ address: String, pattern: String) -> URL? {
        guard let url = URL(string: address, relativeTo: origin)?.absoluteURL,
              Self.validPath(url, at: origin, pattern: pattern) else { return nil }
        return url
    }

    private static func validPath(_ address: URL, at origin: URL, pattern: String) -> Bool {
        guard let components = URLComponents(url: address, resolvingAgainstBaseURL: false),
              components.scheme == origin.scheme, components.host?.lowercased() == origin.host?.lowercased(),
              components.port == origin.port, components.user == nil, components.password == nil,
              components.query == nil, components.fragment == nil else { return false }
        return components.percentEncodedPath.range(of: pattern, options: .regularExpression) != nil
    }

    private func get<T: Decodable>(_ type: T.Type, from request: URLRequest) async throws -> T {
        try Task.checkCancellation()
        let limit = 256 * 1024
        let (bytes, response) = try await session.bytes(for: request, delegate: CinejoyNoRedirects())
        defer { bytes.task.cancel() }
        guard let http = response as? HTTPURLResponse, http.url == request.url,
              http.mimeType == "application/json", response.expectedContentLength <= Int64(limit) else {
            throw MediaDownloadResolutionError.invalidResponse
        }
        var data = Data()
        for try await byte in bytes {
            guard data.count < limit else { throw MediaDownloadResolutionError.invalidResponse }
            data.append(byte)
        }
        let decoder = JSONDecoder()
        guard [200, 202].contains(http.statusCode) else {
            throw Self.failure((try? decoder.decode(ServerError.self, from: data))?.error)
        }
        guard let decoded = try? decoder.decode(type, from: data) else {
            throw MediaDownloadResolutionError.invalidResponse
        }
        return decoded
    }

    private static func failure(_ message: String?) -> RequestFailure {
        let notice = String((message ?? "").trimmingCharacters(in: .whitespacesAndNewlines).prefix(280))
        return RequestFailure(message: notice.isEmpty ? "The local Cinejoy preview could not prepare this download." : notice)
    }
}

private final class CinejoyNoRedirects: NSObject, URLSessionTaskDelegate {
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        completionHandler(nil)
    }
}
