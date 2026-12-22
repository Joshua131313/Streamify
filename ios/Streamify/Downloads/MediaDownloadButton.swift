import SwiftUI

/// The same movie/episode action is shared by details and the player.
struct MediaDownloadButton: View {
    let media: MediaItem
    var season: Int = 1
    var episode: Int = 1
    var episodeTitle: String? = nil
    var compact = false
    var onPresentationChanged: ((Bool) -> Void)? = nil
    var onRequestDownload: (() -> Void)? = nil
    @EnvironmentObject private var downloads: DownloadStore
    @State private var showOptions = false
    @State private var showDownloads = false

    private var item: DownloadItem? { downloads.item(media: media, season: season, episode: episode) }
    private var iconOnly: Bool { compact || item?.status == .downloading }
    private var label: String {
        switch item?.status {
        case .completed: return "Downloaded"
        case .downloading: return item?.isTransferPaused == true ? "Download paused" : "Downloading"
        case .failed: return "Retry download"
        case .cancelled: return "Download again"
        case nil:
            switch media.kind {
            case .movie: return "Download"
            case .tv: return "Download S\(season) E\(episode)"
            case .anime: return "Download episode \(episode)"
            }
        }
    }
    private var symbol: String {
        switch item?.status {
        case .completed: return "checkmark.circle"
        case .failed, .cancelled: return "arrow.clockwise"
        default: return "arrow.down.circle"
        }
    }

    var body: some View {
        if media.kind != .anime || (season == 1 && episode > 0) {
            Button {
                if let onRequestDownload { onRequestDownload(); return }
                if item?.status == .downloading || item?.status == .completed { showDownloads = true }
                else { showOptions = true }
            } label: {
                HStack(spacing: 10) {
                    if item?.status == .downloading {
                        ZStack {
                            DownloadActivityIndicator(progress: item?.progress, size: 26, animated: false)
                            // This action opens Downloads, so retain a download
                            // arrow instead of suggesting that tapping cancels.
                            Image(systemName: item?.isTransferPaused == true ? "pause.fill" : "arrow.down").font(.system(size: 11, weight: .semibold))
                        }.accessibilityHidden(true)
                    }
                    else { Image(systemName: symbol).font(compact ? .title3 : .body) }
                    if !iconOnly { Text(label).lineLimit(2).multilineTextAlignment(.center) }
                }
                .font(.subheadline.weight(.semibold)).foregroundStyle(AppTheme.foreground)
                .frame(maxWidth: iconOnly ? nil : .infinity, minHeight: iconOnly ? 44 : 50)
                .frame(width: iconOnly ? 44 : nil)
                .background(iconOnly ? Color.clear : AppTheme.controlFill, in: RoundedRectangle(cornerRadius: AppTheme.buttonCornerRadius))
                .overlay { RoundedRectangle(cornerRadius: AppTheme.buttonCornerRadius).strokeBorder(iconOnly ? Color.clear : AppTheme.border, lineWidth: 1) }
                .contentShape(Rectangle())
            }
            .buttonStyle(HapticPlainButtonStyle())
            .accessibilityLabel(compact ? "\(label) · Episode \(episode)" : label)
            .accessibilityValue(item?.status == .downloading
                ? item?.progress.map { "\(Int($0 * 100)) percent" } ?? "\(item?.isTransferPaused == true ? "Paused" : "Downloading"). Total size unknown"
                : "")
            .accessibilityIdentifier("download-\(DownloadStore.catalogKey(media: media, season: season, episode: episode))")
            .sheet(isPresented: $showOptions) {
                NavigationStack {
                    MediaDownloadSheet(media: media, season: season, episode: episode, episodeTitle: episodeTitle,
                        previousError: item?.status == .failed ? item?.error : nil)
                }
            }
            .sheet(isPresented: $showDownloads) { NavigationStack { DownloadsView() } }
            .onChange(of: showOptions || showDownloads) { _, visible in onPresentationChanged?(visible) }
        }
    }
}

struct MediaDownloadSheet: View {
    private enum Source: String, CaseIterable {
        case streamify = "Streamify"
        case cinejoy = "Cinejoy"
    }

    private enum CinejoyCatalog {
        case loading
        case available([CinejoyDownloadOption])
        case unavailable(String)
    }

    let media: MediaItem
    let season: Int
    let episode: Int
    let episodeTitle: String?
    /// Explicit recovery keeps the previous file until its replacement is verified.
    var replacingDownloadID: UUID? = nil
    var previousError: String? = nil
    @EnvironmentObject private var downloads: DownloadStore
    @EnvironmentObject private var settings: SettingsStore
    @Environment(\.dismiss) private var dismiss
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @AppStorage("streamify.ios.downloadQuality") private var quality = 1080
    @State private var resolving = false
    @State private var added = false
    @State private var error: String?
    @State private var task: Task<Void, Never>?
    @State private var source = Source.streamify
    @State private var cinejoyCatalog = CinejoyCatalog.loading
    @State private var cinejoySelection: CinejoyDownloadOption?
    @State private var preparationProgress: CinejoyDownloadResolver.PreparationProgress?
    @State private var catalogRequest = 0
    private let qualities = [1080, 720, 480, 360]
    private var cinejoyAvailable: Bool { media.kind != .anime && CinejoyDownloadResolver.previewOrigin != nil }
    private var cinejoyChoices: [CinejoyDownloadOption] {
        guard case .available(let options) = cinejoyCatalog else { return [] }
        return [1080, 2160].compactMap { quality in
            let files = options.filter { $0.quality == quality }
            if let cinejoySelection, files.contains(cinejoySelection) { return cinejoySelection }
            return files.min { $0.sizeBytes < $1.sizeBytes }
        }
    }
    private var selectedCinejoyFile: CinejoyDownloadOption? {
        if let cinejoySelection { return cinejoyChoices.first { $0 == cinejoySelection } }
        return cinejoyChoices.first { $0.quality == 1080 }
    }
    private var canStart: Bool { !resolving && (source == .streamify || selectedCinejoyFile != nil) }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 24) {
                HStack(alignment: .top, spacing: 16) {
                    RemoteArtwork(url: media.posterURL).frame(width: 68, height: 102)
                        .clipShape(RoundedRectangle(cornerRadius: 8))
                    VStack(alignment: .leading, spacing: 8) {
                        Text(media.title).font(.title3.bold())
                        Text(media.kind == .movie ? "Movie" : media.kind == .anime ? "Episode \(episode)" : "Season \(season) · Episode \(episode)")
                            .font(.subheadline).foregroundStyle(AppTheme.muted)
                        if let episodeTitle, !episodeTitle.isEmpty { Text(episodeTitle).font(.caption).foregroundStyle(AppTheme.muted) }
                    }.frame(maxWidth: .infinity, alignment: .leading)
                }
                if added {
                    Label("Added to downloads", systemImage: "checkmark.circle.fill").font(.headline).foregroundStyle(AppTheme.foreground)
                    Text("Your video is downloading. You can follow its progress and play it offline in Downloads.")
                        .font(.subheadline).foregroundStyle(AppTheme.muted)
                    NavigationLink { DownloadsView() } label: { Label("View downloads", systemImage: "arrow.down.circle").frame(maxWidth: .infinity) }
                        .buttonStyle(SecondaryButtonStyle()).accessibilityIdentifier("view-downloads")
                } else {
                    if let previousError, !previousError.isEmpty, error == nil, !resolving {
                        VStack(alignment: .leading, spacing: 6) {
                            Label("Last download couldn’t finish", systemImage: "exclamationmark.circle").font(.subheadline.weight(.semibold))
                            Text(previousError).font(.caption).foregroundStyle(AppTheme.muted)
                        }.accessibilityElement(children: .combine).accessibilityIdentifier("download-previous-error")
                    }
                    if cinejoyAvailable {
                        Picker("Download provider", selection: $source) {
                            ForEach(Source.allCases, id: \.self) { provider in Text(provider.rawValue).tag(provider) }
                        }.pickerStyle(.segmented).disabled(resolving).accessibilityIdentifier("download-provider")
                    }
                    if source == .cinejoy { cinejoyFiles } else { streamifyQualities }
                    if let error { Text(error).font(.subheadline).foregroundStyle(AppTheme.accent).accessibilityIdentifier("download-error") }
                    if resolving, let fraction = preparationProgress?.fraction {
                        ProgressView(value: fraction).accessibilityLabel(preparationProgress?.label ?? "Preparing offline file")
                    }
                    Button(action: start) {
                        HStack(spacing: 10) {
                            if resolving {
                                ProgressView().tint(.white)
                                Text(source == .cinejoy ? preparationProgress?.label ?? "Preparing offline file…" : "Finding download…")
                            } else {
                                Image(systemName: "arrow.down.circle.fill")
                                Text(source == .cinejoy && error != nil ? "Retry download" : "Download")
                            }
                        }
                    }.buttonStyle(PrimaryButtonStyle()).disabled(!canStart).accessibilityIdentifier("start-media-download")
                }
            }.padding(20).streamifyReadableWidth()
        }
        .background(AppTheme.canvas).foregroundStyle(AppTheme.foreground)
        .navigationTitle("Download").navigationBarTitleDisplayMode(.inline)
        .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Close") { dismiss() } } }
        .onAppear { if !qualities.contains(quality) { quality = 1080 } }
        .onChange(of: source) { _, _ in error = nil }
        .task(id: source == .cinejoy ? catalogRequest : nil) {
            guard source == .cinejoy, let origin = CinejoyDownloadResolver.previewOrigin else { return }
            cinejoyCatalog = .loading
            do {
                let options = try await CinejoyDownloadResolver(origin: origin).options(media: media, season: season, episode: episode)
                try Task.checkCancellation()
                cinejoyCatalog = .available(options)
            } catch {
                guard !Task.isCancelled else { return }
                cinejoyCatalog = .unavailable(error.localizedDescription)
            }
        }
        .onDisappear { task?.cancel() }
    }

    private var streamifyQualities: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text(media.kind == .anime ? "Maximum download quality" : "Download quality").font(.headline)
            if dynamicTypeSize.isAccessibilitySize {
                VStack(spacing: 8) { streamifyQualityTiles }
            } else {
                ViewThatFits(in: .horizontal) {
                    HStack(spacing: 8) { streamifyQualityTiles }
                    LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 8), count: 2), spacing: 8) {
                        streamifyQualityTiles
                    }
                }
            }
            Text(media.kind == .anime ? "Streamify may save a lower resolution if needed for this episode or device." :
                "Downloads the resolution you choose. If that quality is unavailable or incompatible, choose another resolution. Some titles are available for streaming only.")
                .font(.footnote).foregroundStyle(AppTheme.muted)
        }
    }

    private var streamifyQualityTiles: some View {
        ForEach(qualities, id: \.self) { value in
            qualityTile(value, selected: quality == value) { quality = value }
        }
    }

    private func qualityTile(_ resolution: Int, selected: Bool, sourceSize: String? = nil,
                             action: @escaping () -> Void) -> some View {
        let label = resolution == 2160 ? "4K" : "\(resolution)p"
        let detail = [2160: "Ultra HD", 1080: "Full HD", 720: "HD", 480: "SD", 360: "Compact"][resolution] ?? ""
        let shape = RoundedRectangle(cornerRadius: AppTheme.buttonCornerRadius)
        return Button(action: action) {
            VStack(spacing: 4) {
                Text(label).font(.headline).foregroundStyle(selected ? AppTheme.canvas : AppTheme.foreground)
                Text(detail).font(.caption).foregroundStyle(selected ? AppTheme.canvas.opacity(0.78) : AppTheme.muted)
                if let sourceSize {
                    Text("~\(sourceSize)").font(.caption).monospacedDigit()
                        .foregroundStyle(selected ? AppTheme.canvas.opacity(0.78) : AppTheme.muted)
                }
            }
            .multilineTextAlignment(.center)
            .fixedSize(horizontal: false, vertical: true)
            .padding(.horizontal, 8)
            .padding(.vertical, 10)
            .frame(minWidth: 88, maxWidth: .infinity, minHeight: 76)
            .background(selected ? AppTheme.foreground : AppTheme.controlFill, in: shape)
            .overlay { shape.strokeBorder(selected ? AppTheme.foreground : AppTheme.border, lineWidth: 1).allowsHitTesting(false) }
            .contentShape(shape)
        }
        .buttonStyle(HapticPlainButtonStyle()).disabled(resolving)
        .accessibilityLabel("\(label) download quality")
        .accessibilityValue(sourceSize.map { "Estimated source size \($0)" } ?? "")
        .accessibilityAddTraits(selected ? .isSelected : [])
    }

    @ViewBuilder private var cinejoyFiles: some View {
        switch cinejoyCatalog {
        case .loading:
            ProgressView("Looking for Cinejoy files…")
        case .available(let options) where options.isEmpty:
            Text("Cinejoy has no 4K or 1080p files for this title.").font(.subheadline).foregroundStyle(AppTheme.muted)
        case .available:
            VStack(alignment: .leading, spacing: 12) {
                Text("Download quality").font(.headline)
                let columnCount = dynamicTypeSize.isAccessibilitySize ? 1 : max(1, cinejoyChoices.count)
                LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 8), count: columnCount), spacing: 8) {
                    ForEach(cinejoyChoices) { option in
                        let isSelected = selectedCinejoyFile == option
                        qualityTile(option.quality, selected: isSelected,
                                    sourceSize: ByteCountFormatter.string(fromByteCount: option.sizeBytes, countStyle: .file)) {
                            if !isSelected { error = nil }
                            cinejoySelection = option
                        }
                    }
                }
                Text("Cinejoy lists estimated source sizes. Saved MP4 sizes vary.")
                    .font(.footnote).foregroundStyle(AppTheme.muted)
                if cinejoySelection != nil && selectedCinejoyFile == nil {
                    Text("The selected file is no longer available. Choose a download quality again.")
                        .font(.subheadline).foregroundStyle(AppTheme.accent)
                }
            }
        case .unavailable(let message):
            VStack(alignment: .leading, spacing: 8) {
                Text(message).font(.subheadline).foregroundStyle(AppTheme.muted)
                Button("Try again") { catalogRequest += 1 }.buttonStyle(SecondaryButtonStyle())
            }
        }
    }

    private func start() {
        guard canStart else { return }
        resolving = true; error = nil; preparationProgress = nil
        let selectedSource = source
        let option = selectedCinejoyFile
        if selectedSource == .cinejoy { cinejoySelection = option }
        task = Task { @MainActor in
            defer { resolving = false }
            do {
                let resolved: ResolvedMediaDownload
                if selectedSource == .cinejoy {
                    guard let origin = CinejoyDownloadResolver.previewOrigin, let option else {
                        throw MediaDownloadResolutionError.unavailable
                    }
                    resolved = try await CinejoyDownloadResolver(origin: origin).resolve(media: media,
                        season: season, episode: episode, quality: option.quality, optionID: option.id) { progress in
                        preparationProgress = progress
                    }
                } else {
                    resolved = try await CatalogDownloadResolver(catalog: media.kind == .anime ? settings.client : nil)
                        .resolve(media: media, season: season, episode: episode, maximumQuality: quality)
                }
                try Task.checkCancellation()
                try downloads.add(resolved: resolved, media: media, season: season, episode: episode,
                    episodeTitle: episodeTitle, replacingDownloadID: replacingDownloadID)
                added = true
            } catch is CancellationError { }
            catch { if !Task.isCancelled { self.error = error.localizedDescription } }
        }
    }
}
