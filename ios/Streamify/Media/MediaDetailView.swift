import SwiftUI

struct MediaDetailView: View {
    let media: MediaItem
    @EnvironmentObject private var settings: SettingsStore
    @EnvironmentObject private var library: LibraryStore
    @EnvironmentObject private var downloads: DownloadStore
    @Environment(\.dismiss) private var dismiss
    @Environment(\.horizontalSizeClass) private var sizeClass
    @Environment(\.dynamicTypeSize) private var typeSize
    @State private var details: MediaDetails?
    @State private var error: String?
    @State private var loading = false
    @State private var revision = 0
    @State private var season = 1
    @State private var episodes: [MediaEpisode] = []
    @State private var episodeError: String?
    @State private var loadingEpisodes = false
    @State private var episodeRevision = 0
    @State private var selection: PlaybackSelection?
    @State private var playbackOrigin: MediaPlaybackOrigin?
    @State private var selectedCast: CastMember?
    @State private var previewVisible = true
    @State private var pageVisible = false
    @State private var downloadSelection: DetailDownloadSelection?
    @State private var downloadsOpen = false
    @State private var overviewExpanded = false

    private var title: MediaItem { details?.media ?? media }
    private var previous: WatchEntry? { library.history.first { $0.media.key == media.key } }
    private var releaseNotice: String? { CatalogReleasePolicy.upcomingLabel(title, fallback: media) }
    private var canPlay: Bool { releaseNotice == nil }
    private var preferredSeason: Int { previous?.season ?? season }
    private var preferredEpisode: Int { previous?.episode ?? 1 }
    private var downloadPresented: Bool { downloadSelection != nil || downloadsOpen }
    private var studioTrailer: URL? {
        guard title.kind == .movie, title.id == 940009 else { return nil }
        return URL(string: "https://www.netflix.com/tudum/articles/ray-gunn-trailer")
    }
    private var previewTrailer: URL? {
        if studioTrailer != nil { return URL(string: "https://www.youtube.com/watch?v=VL-xjzQFWsY") }
        return details?.trailer
    }

    var body: some View {
        GeometryReader { viewport in
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 28) {
                if AdaptiveLayout.usesDetailColumns(width: viewport.size.width, accessibility: typeSize.isAccessibilitySize) {
                    HStack(alignment: .top, spacing: 8) {
                        trackedHero(height: min(480, viewport.size.width * 0.55 * 0.66), overlaysTitle: false)
                            .frame(width: viewport.size.width * 0.55 - 24)
                            .clipShape(RoundedRectangle(cornerRadius: 20))
                        summary(titleInHero: false).frame(maxWidth: .infinity)
                    }.padding(.horizontal, 20).padding(.top, 20)
                } else {
                    let heroHeight = min(460, max(255, viewport.size.width * 0.76))
                    trackedHero(height: heroHeight, overlaysTitle: !typeSize.isAccessibilitySize)
                    summary(titleInHero: !typeSize.isAccessibilitySize)
                }

                if loading { ProgressView("Loading details…").frame(maxWidth: .infinity).padding() }
                if let error {
                    StateMessage(symbol: "wifi.exclamationmark", title: "Couldn’t load details", message: error, actionTitle: "Retry") { revision += 1 }
                        .padding(.horizontal, 20)
                }
                if media.kind != .movie && canPlay { episodeSection }
                if let cast = details?.cast, !cast.isEmpty { castSection(cast) }
                if let related = details?.related, !related.isEmpty {
                    DetailMediaRail(title: "More like this", items: related)
                }
            }
            .padding(.bottom, 32)
        }
        .coordinateSpace(name: "detail-scroll")
        // The header is intentionally absent. Clip the scrolling content to
        // its safe-area viewport so it cannot paint over the clock and icons.
        .clipped()
        .onPreferenceChange(DetailHeroPositionKey.self) { frame in
            // SwiftUI emits an empty preference while the poster becomes a player.
            // It is not a visibility change and must not suspend a ready trailer.
            guard frame.width > 0, frame.height > 0, frame.minX.isFinite, frame.minY.isFinite,
                  frame.width.isFinite, frame.height.isFinite else { return }
            let intersection = frame.intersection(viewport.frame(in: .global))
            previewVisible = !intersection.isNull && intersection.height > frame.height / 2
        }
        }
        .background(AppTheme.canvas)
        .foregroundStyle(AppTheme.foreground)
        .accessibilityIdentifier("media-detail-page")
        .navigationTitle("")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar(.hidden, for: .navigationBar)
        .overlay(alignment: .topLeading) {
            Button { dismiss() } label: {
                ZStack {
                    Circle().fill(.ultraThinMaterial).environment(\.colorScheme, .dark)
                    Circle().fill(.black.opacity(0.22))
                    Image(systemName: "chevron.left").font(.system(size: 15, weight: .semibold))
                        .foregroundStyle(.white.opacity(0.9))
                }
                .frame(width: 32, height: 32)
                .frame(width: 44, height: 44).contentShape(Rectangle())
            }
            .buttonStyle(HapticPlainButtonStyle()).accessibilityLabel("Close details")
            .accessibilityIdentifier("close-media-details")
            .padding(.leading, 12).padding(.top, 6)
        }
        .accessibilityAction(.escape) { dismiss() }
        .onAppear { pageVisible = true }
        .onDisappear { pageVisible = false }
        .task(id: "\(media.key):\(revision):\(settings.tmdbToken)") { await load() }
        .task(id: "\(media.key):\(season):\(episodeRevision):\(settings.tmdbToken):\(canPlay)") { await loadEpisodes() }
        .fullScreenCover(item: $selection) { choice in
            MediaPlayerView(media: title, season: choice.season, episode: choice.episode, origin: playbackOrigin)
        }
        // Episode rows live in a lazy stack. Their sheet presenter must remain at
        // screen scope when iOS adjusts the underlying scroll view for a modal.
        .sheet(item: $downloadSelection) { request in
            NavigationStack { MediaDownloadSheet(media: title, season: request.season, episode: request.episode, episodeTitle: request.title) }
        }
        .sheet(isPresented: $downloadsOpen) { NavigationStack { DownloadsView() }.streamifyPageSheet() }
        .sheet(item: $selectedCast) { person in
            NavigationStack {
                PersonDetailView(id: person.id)
                    .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Close") { selectedCast = nil } } }
            }
            .streamifyPageSheet().presentationDetents([.medium, .large]).presentationDragIndicator(.visible)
            .presentationCornerRadius(24).presentationBackground(AppTheme.canvas)
        }
    }

    private func summary(titleInHero: Bool) -> some View {
                VStack(alignment: .leading, spacing: 20) {
                    VStack(alignment: .leading, spacing: 10) {
                        if !titleInHero {
                            Text(title.title).font(.largeTitle.bold()).fixedSize(horizontal: false, vertical: true)
                                .accessibilityAddTraits(.isHeader)
                        }
                        Text(metadata).font(.subheadline).foregroundStyle(AppTheme.muted)
                        if let genres = details?.genres, !genres.isEmpty {
                            DetailTagFlow(spacing: 8) {
                                ForEach(genres) { genre in
                                    Text(genre.name).font(.caption.weight(.medium)).foregroundStyle(.white)
                                        .lineLimit(1).padding(.horizontal, 12).padding(.vertical, 7)
                                        .background(Color(red: 0.16, green: 0.16, blue: 0.18), in: Capsule())
                                        .overlay { Capsule().strokeBorder(.white.opacity(0.08), lineWidth: 0.5) }
                                        .accessibilityIdentifier("detail-genre-\(genre.id)")
                                }
                            }.padding(.top, 2).accessibilityElement(children: .contain).accessibilityIdentifier("detail-genre-bubbles")
                        }
                    }
                    if !title.overview.isEmpty {
                        Text(title.overview).font(.body).foregroundStyle(AppTheme.foreground)
                            .lineLimit(overviewExpanded || typeSize.isAccessibilitySize ? nil : 3)
                            .textSelection(.enabled)
                        if title.overview.count > 160 && !typeSize.isAccessibilitySize {
                            Button(overviewExpanded ? "Read less" : "Read more") { overviewExpanded.toggle() }
                                .buttonStyle(HapticPlainButtonStyle()).font(.subheadline.weight(.medium))
                                .foregroundStyle(AppTheme.foreground)
                        }
                    }
                    detailActions
                    if let trailer = details?.trailer, studioTrailer == nil {
                        Link(destination: trailer) {
                            Label("Trailer", systemImage: "play.rectangle")
                                .font(.subheadline.weight(.semibold)).frame(minHeight: 44)
                        }.buttonStyle(HapticPlainButtonStyle()).foregroundStyle(AppTheme.muted)
                    }
                }
                .padding(.horizontal, 20)
    }

    @ViewBuilder private var detailActions: some View {
        if canPlay && episodeReleaseNotice(season: preferredSeason, episode: preferredEpisode) == nil {
            MediaPlaybackOriginCard { origin in
                if typeSize.isAccessibilitySize {
                    stackedActions(origin: origin)
                } else {
                    ViewThatFits(in: .horizontal) {
                        HStack(spacing: 10) {
                            playButton(origin: origin).fixedSize(horizontal: true, vertical: false)
                            saveButton.fixedSize(horizontal: true, vertical: false)
                            detailDownloadButton.frame(minWidth: 132).fixedSize(horizontal: true, vertical: false)
                        }
                        stackedActions(origin: origin)
                    }
                }
            }
        } else {
            saveButton
        }
    }

    private func stackedActions(origin: MediaPlaybackOrigin) -> some View {
        VStack(spacing: 10) {
            playButton(origin: origin)
            saveButton
            detailDownloadButton
        }
    }

    private func playButton(origin: MediaPlaybackOrigin) -> some View {
        Button { play(season: preferredSeason, episode: preferredEpisode, origin: origin) } label: {
            Label(watchTitle, systemImage: "play.fill")
                .font(.headline).padding(.horizontal, 16).frame(maxWidth: .infinity, minHeight: 50)
                .foregroundStyle(.black)
                .background(.white, in: RoundedRectangle(cornerRadius: AppTheme.buttonCornerRadius))
                .contentShape(Rectangle())
        }
        .buttonStyle(HapticPlainButtonStyle())
        .accessibilityIdentifier("detail-watch-\(media.key)")
    }

    private var saveButton: some View {
        Button { library.toggleSaved(title) } label: {
            Label(library.isSaved(title) ? "Saved" : "Add to List", systemImage: library.isSaved(title) ? "checkmark" : "plus")
                .padding(.horizontal, 4).frame(maxWidth: .infinity, minHeight: 48)
        }.buttonStyle(SecondaryButtonStyle())
    }

    private var detailDownloadButton: some View {
        MediaDownloadButton(media: title, season: preferredSeason, episode: preferredEpisode,
            onRequestDownload: { presentDownload(season: preferredSeason, episode: preferredEpisode) })
    }

    private func trackedHero(height: CGFloat, overlaysTitle: Bool) -> some View {
        hero(height: height, overlaysTitle: overlaysTitle).background { GeometryReader { geometry in
            Color.clear.preference(key: DetailHeroPositionKey.self, value: geometry.frame(in: .global))
        } }
    }

    private func hero(height: CGFloat, overlaysTitle: Bool) -> some View {
        TrailerPreview(url: previewTrailer, poster: title.backdropURL ?? title.posterURL,
            active: pageVisible && previewVisible && selection == nil && selectedCast == nil && !downloadPresented,
            height: height, autoplayDelay: .seconds(3), showAudioControl: true, fallbackURL: studioTrailer ?? previewTrailer)
            .overlay(alignment: .bottomLeading) {
                if overlaysTitle {
                    LinearGradient(colors: [.clear, .black.opacity(0.86)], startPoint: .top, endPoint: .bottom)
                        .frame(height: height * 0.52).allowsHitTesting(false)
                    Text(title.title).font(.largeTitle.bold()).foregroundStyle(.white)
                        .lineLimit(2).padding(.horizontal, 20)
                        .padding(.bottom, 16)
                        .accessibilityAddTraits(.isHeader)
                }
            }
            .contentShape(Rectangle())
    }

    private var metadata: String {
        [releaseNotice ?? title.year, title.kind.singular, title.rating > 0 ? "★ \(title.rating.formatted(.number.precision(.fractionLength(1))))" : "", details?.runtime ?? ""]
            .filter { !$0.isEmpty }.joined(separator: " · ")
    }
    private var watchTitle: String {
        guard let previous, media.kind != .movie else { return "Watch" }
        return media.kind == .anime ? "Watch episode \(previous.episode)" : "Watch S\(previous.season) E\(previous.episode)"
    }

    private var episodeSection: some View {
        VStack(alignment: .leading, spacing: 16) {
            HStack {
                Text("Episodes").font(.title2.bold())
                Spacer()
                if let seasons = details?.seasons, !seasons.isEmpty {
                    Menu {
                        ForEach(seasons) { item in
                            Button { season = item.number } label: {
                                if season == item.number { Label(item.name, systemImage: "checkmark") }
                                else { Text(item.name) }
                            }
                        }
                    } label: {
                        StreamifySelectLabel(title: media.kind == .anime ? "All episodes" : "Season \(season)")
                    }.buttonStyle(HapticPlainButtonStyle()).accessibilityIdentifier("detail-season-picker-\(media.key)")
                }
            }
            if loadingEpisodes { ProgressView().frame(maxWidth: .infinity).padding() }
            if let episodeError {
                StateMessage(symbol: "exclamationmark.circle", title: "Episodes unavailable", message: episodeError, actionTitle: "Retry") { episodeRevision += 1 }
            }
            if !loadingEpisodes && episodeError == nil && episodes.isEmpty {
                Text("Episodes for this season will appear when available.").foregroundStyle(AppTheme.muted)
            }
            LazyVGrid(columns: sizeClass == .regular ? [GridItem(.adaptive(minimum: 380), spacing: 24, alignment: .top)] : [GridItem(.flexible())], alignment: .leading, spacing: 18) {
            ForEach(episodes) { episode in
                let releaseLabel = CatalogReleasePolicy.upcomingDateLabel(episode.airDate)
                MediaPlaybackOriginCard { origin in
                VStack(alignment: .leading, spacing: 12) {
                    HStack(spacing: 8) {
                        if let releaseLabel {
                            episodeRow(episode, upcoming: releaseLabel)
                        } else {
                            Button { play(season: season, episode: episode.number, origin: origin) } label: {
                                episodeRow(episode, upcoming: nil)
                            }.buttonStyle(HapticPlainButtonStyle())
                                .accessibilityIdentifier("detail-play-\(media.key):\(season):\(episode.number)")
                            if media.kind == .tv {
                                MediaDownloadButton(media: title, season: season, episode: episode.number, episodeTitle: episode.title,
                                    compact: true, onRequestDownload: { presentDownload(season: season, episode: episode.number, title: episode.title) })
                            }
                        }
                    }
                    if !episode.overview.isEmpty {
                        Text(episode.overview).font(.subheadline).foregroundStyle(AppTheme.muted).lineLimit(4)
                    }
                }
                }
                if sizeClass != .regular && episode.number != episodes.last?.number { Divider().overlay(AppTheme.muted.opacity(0.1)) }
            }
            }
        }.padding(.horizontal, 20).streamifyReadableWidth(1100)
    }

    private func episodeRow(_ episode: MediaEpisode, upcoming: String?) -> some View {
        HStack(spacing: 14) {
            ZStack {
                RemoteArtwork(url: episode.stillURL ?? title.backdropURL)
                    .frame(width: 128, height: 76).clipped()
                if upcoming == nil {
                    Image(systemName: "play.fill").font(.body).foregroundStyle(.white)
                        .padding(10).background(.black.opacity(0.6), in: Circle())
                }
            }.clipShape(RoundedRectangle(cornerRadius: 8))
            VStack(alignment: .leading, spacing: 6) {
                Text("\(episode.number). \(episode.title)").font(.subheadline.weight(.semibold)).lineLimit(3)
                Text(upcoming ?? (episode.runtime > 0 ? "\(episode.runtime) min" : episode.airDate))
                    .font(.caption).foregroundStyle(AppTheme.muted)
                if upcoming == nil && previous?.season == season && previous?.episode == episode.number {
                    Text("Last opened").font(.caption2.weight(.semibold)).foregroundStyle(AppTheme.muted)
                }
            }.frame(maxWidth: .infinity, alignment: .leading)
        }.contentShape(Rectangle())
    }

    private func castSection(_ cast: [CastMember]) -> some View {
        VStack(alignment: .leading, spacing: 16) {
            Text("Cast").font(.title2.bold()).padding(.horizontal, 20)
            ScrollView(.horizontal) {
                HStack(alignment: .top, spacing: 12) {
                    ForEach(cast) { person in
                        Button { selectedCast = person } label: {
                            VStack(alignment: .leading, spacing: 8) {
                                RemoteArtwork(url: person.profileURL).frame(width: 104, height: 136)
                                    .clipped().clipShape(RoundedRectangle(cornerRadius: 12))
                                Text(person.name).font(.caption.weight(.semibold)).lineLimit(2)
                                Text(person.character).font(.caption2).foregroundStyle(AppTheme.muted).lineLimit(2)
                            }.frame(width: 104, alignment: .leading)
                        }.buttonStyle(HapticPlainButtonStyle()).disabled(person.id <= 0).accessibilityIdentifier("cast-\(person.id)")
                    }
                }.padding(.horizontal, 20)
            }.scrollIndicators(.hidden)
        }
    }

    @MainActor private func load() async {
        loading = true; error = nil
        do {
            let value = try await settings.client.details(media)
            try Task.checkCancellation()
            details = value
            if season == 1, let previous, value.seasons.contains(where: { $0.number == previous.season }) { season = previous.season }
        } catch is CancellationError { return }
        catch { if !Task.isCancelled { self.error = error.localizedDescription } }
        if !Task.isCancelled { loading = false }
    }
    @MainActor private func loadEpisodes() async {
        guard media.kind != .movie && canPlay else { episodes = []; loadingEpisodes = false; episodeError = nil; return }
        loadingEpisodes = true; episodeError = nil; episodes = []
        do {
            let value = try await settings.client.episodes(media: media, season: season)
            try Task.checkCancellation(); episodes = value
        } catch is CancellationError { return }
        catch { if !Task.isCancelled { episodeError = error.localizedDescription } }
        if !Task.isCancelled { loadingEpisodes = false }
    }

    private func episodeReleaseNotice(season: Int, episode: Int) -> String? {
        guard season == self.season, let match = episodes.first(where: { $0.number == episode }) else { return nil }
        return CatalogReleasePolicy.upcomingDateLabel(match.airDate)
    }

    private func play(season: Int, episode: Int, origin: MediaPlaybackOrigin) {
        guard canPlay && episodeReleaseNotice(season: season, episode: episode) == nil else { return }
        playbackOrigin = origin
        selection = PlaybackSelection(season: season, episode: episode)
    }
    private func presentDownload(season: Int, episode: Int, title: String? = nil) {
        guard canPlay && episodeReleaseNotice(season: season, episode: episode) == nil else { return }
        let existing = downloads.item(media: self.title, season: season, episode: episode)
        if existing?.status == .downloading || existing?.status == .completed { downloadsOpen = true }
        else { downloadSelection = DetailDownloadSelection(season: season, episode: episode, title: title) }
    }
}

private struct DetailDownloadSelection: Identifiable {
    let id = UUID()
    let season: Int
    let episode: Int
    let title: String?
}

private struct PlaybackSelection: Identifiable {
    let id = UUID()
    let season: Int
    let episode: Int
}

private struct DetailHeroPositionKey: PreferenceKey {
    static var defaultValue: CGRect = .zero
    static func reduce(value: inout CGRect, nextValue: () -> CGRect) { value = nextValue() }
}

struct DetailMediaRail: View {
    let title: String
    let items: [MediaItem]
    var body: some View {
        PosterRail(title: title, items: items)
    }
}

struct DetailPoster: View {
    let media: MediaItem
    var width: CGFloat = 112
    var body: some View {
        PosterContent(media: media).frame(width: width, alignment: .leading)
    }
}
