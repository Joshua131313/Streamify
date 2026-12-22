import SwiftUI

private enum CatalogPlayerMode: String, CaseIterable {
    case streamify, original
    var title: String { self == .streamify ? "Streamify player" : "Original player" }
    var providerPreference: String { "provider.\(rawValue)" }
    static let providers = StreamifyPlayerAPI.providers

    func providerWhenSwitching(current: String, remembered: String?, lastNative: String?) -> String {
        if self == .original { return remembered ?? current }
        return [remembered, current, lastNative].compactMap { $0 }.first(where: Self.providers.contains) ?? "framex"
    }
}

struct MediaPlayerView: View {
    let media: MediaItem
    private let origin: MediaPlaybackOrigin?
    @EnvironmentObject private var settings: SettingsStore
    @EnvironmentObject private var library: LibraryStore
    @Environment(\.dismiss) private var dismiss
    @Environment(\.openURL) private var openURL
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.verticalSizeClass) private var verticalSize
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.accessibilityVoiceOverEnabled) private var voiceOver
    @StateObject private var interactionScope = CatalogPlayerInteractionScope()
    @State private var season: Int
    @State private var episode: Int
    @State private var serverID = ""
    @State private var selectedMode: CatalogPlayerMode?
    @State private var unavailableSource: (request: String, index: Int)?
    @AppStorage("streamify.ios.animeSource") private var animeSourceID = "323-sub"
    @State private var direct = false
    @State private var reload = 0
    @State private var loaded: LoadedSource?
    @State private var handoff = PlaybackHandoff()
    @State private var error: String?
    @State private var details: MediaDetails?
    @State private var showEpisodes = false
    @State private var autoAdvanceCancelled = false
    @State private var chromeVisible = true
    @State private var playbackPlaying: Bool?
    @State private var interacting = false
    @State private var chromeHideTask: Task<Void, Never>?

    private struct LoadedSource {
        let request: String
        let url: URL
        var referer: URL? = nil
        var native: StreamifyPlayerAPI.Source?
        var nativeProvider: String? { native?.provider }
        var providerIndex = 0
    }

    init(media: MediaItem, season: Int = 1, episode: Int = 1, origin: MediaPlaybackOrigin? = nil) {
        self.media = media
        self.origin = origin
        _season = State(initialValue: max(1, season))
        _episode = State(initialValue: max(1, episode))
        #if DEBUG
        // A previous fixture may have selected Original or StreamEx. Exercise
        // the complete provider order on each independent native test launch.
        if PreviewFixtures.enabled && ProcessInfo.processInfo.arguments.contains("--ui-native-catalog") {
            _serverID = State(initialValue: "framex")
            _selectedMode = State(initialValue: .streamify)
        }
        #endif
    }
    private var mode: CatalogPlayerMode {
        selectedMode ?? settings.catalogPlaybackPreference("mode").flatMap(CatalogPlayerMode.init(rawValue:)) ?? .streamify
    }
    private var activeServer: MediaServer? {
        let defaultID = settings.serverID == "vidy" && mode == .streamify ? "framex" : settings.serverID
        let id = serverID.isEmpty ? (settings.catalogPlaybackPreference("provider") ?? defaultID) : serverID
        return settings.servers.first { $0.id == id } ?? settings.servers.first
    }
    private var animeSource: AnimePlaybackSource {
        AnimePlaybackSource.all.first { $0.id == animeSourceID } ?? AnimePlaybackSource.all[0]
    }
    private var current: LoadedSource? { loaded?.request == loadID ? loaded : nil }
    private var sourceLabel: String {
        if media.kind == .anime { return animeSource.label }
        let id = current?.nativeProvider ?? activeServer?.id
        return settings.servers.first { $0.id == id }?.label ?? "Choose source"
    }
    private var requestID: String {
        let intent = media.kind == .anime ? "\(animeSourceID):\(direct)" : "\(mode.rawValue):\(activeServer?.id ?? "")"
        return "\(media.key):\(season):\(episode):\(intent):\(reload)"
    }
    private var firstProviderIndex: Int { unavailableSource?.request == requestID ? (unavailableSource?.index ?? 0) : 0 }
    private var loadID: String { "\(requestID):\(firstProviderIndex)" }

    private func setMode(_ newMode: CatalogPlayerMode) {
        if let provider = activeServer?.id,
           newMode != mode || (newMode == .streamify && !CatalogPlayerMode.providers.contains(provider)) {
            if settings.catalogPlaybackPreference(mode.providerPreference) == nil,
               mode == .original || CatalogPlayerMode.providers.contains(provider) {
                settings.setCatalogPlaybackPreference(provider, for: mode.providerPreference)
            }
            let remembered = settings.catalogPlaybackPreference(newMode.providerPreference)
                .flatMap { id in settings.servers.contains(where: { $0.id == id }) ? id : nil }
            let source = newMode.providerWhenSwitching(current: provider, remembered: remembered,
                lastNative: settings.catalogPlaybackPreference("lastNative"))
            chooseProvider(source, mode: newMode)
            return
        }
        if newMode == mode && newMode == .streamify && current?.native == nil {
            // Retry from the first supported provider after an automatic fallback.
            reload += 1
        }
        selectedMode = newMode
        settings.setCatalogPlaybackPreference(newMode.rawValue, for: "mode")
    }
    private var next: (season: Int, episode: Int)? {
        guard media.kind != .movie, let details,
              let current = details.seasons.first(where: { $0.number == season }) else { return nil }
        if episode < current.count { return (season, episode + 1) }
        if let following = details.seasons.filter({ $0.number > season && $0.count > 0 }).sorted(by: { $0.number < $1.number }).first {
            return (following.number, 1)
        }
        return nil
    }

    private var displayedMode: CatalogPlayerMode {
        if current != nil && current?.native == nil { return .original }
        return mode
    }

    private var chromeHeader: some View {
            HStack(spacing: 10) {
                Button { dismiss() } label: { Image(systemName: "xmark").frame(width: 44, height: 44) }
                    .accessibilityLabel("Close player")
                VStack(alignment: .leading, spacing: 3) {
                    Text(media.title).font(.headline).lineLimit(1)
                    if media.kind != .movie {
                        Text(media.kind == .anime ? "Episode \(episode)" : "Season \(season) · Episode \(episode)")
                            .font(.caption).foregroundStyle(.white.opacity(0.6))
                    }
                }.frame(maxWidth: .infinity, alignment: .leading)
                AirPlayButton().frame(width: 44, height: 44).accessibilityLabel("AirPlay")
            }.padding(.horizontal, 8).frame(minHeight: 58)
    }

    private var playbackSurface: some View {
            ZStack {
                Color.black
                if let current {
                    let identity = PlaybackIdentity(mediaKey: media.key, season: season, episode: episode)
                    let session = loadID
                    let resume = identity.resumeSeconds(from: library.history.first { $0.id == media.key })
                    let intent = requestID
                    let progress: (Double, Double) -> Void = { position, duration in
                        guard session == loadID, identity.season == season, identity.episode == episode else { return }
                        library.record(media, season: identity.season, episode: identity.episode,
                            positionSeconds: position, durationSeconds: duration)
                    }
                    if let native = current.native {
                        StreamifyVideoPlayer(online: CatalogPlayback(
                            source: native, media: media, season: season, episode: episode,
                            resume: resume, providerLabel: sourceLabel, episodesOpen: showEpisodes,
                            onProgress: progress,
                            onFailure: {
                                guard session == loadID else { return }
                                unavailableSource = (intent, current.providerIndex + 1)
                            },
                            onStarted: {
                                guard session == loadID, native.provider == activeServer?.id else { return }
                                settings.setCatalogPlaybackPreference(native.provider, for: "lastNative")
                            },
                            onSwitch: { provider, original in
                                guard session == loadID else { return }
                                chooseProvider(provider, mode: original ? .original : .streamify)
                            },
                            onEpisodes: { showEpisodes = true },
                            onNext: next.map { target in
                                { guard session == loadID else { return }
                                  season = target.season
                                  episode = target.episode }
                            }
                        ), cancelled: $autoAdvanceCancelled)
                        .id(session)
                    } else {
                        ProviderPlaybackSurface(url: current.url, playbackTitle: media.title, reload: reload,
                            direct: direct, referer: current.referer,
                            resumeSeconds: resume, onProgress: progress, onPlayhead: { sample in
                                guard session == loadID else { return }
                                handoff.observe(sample, for: identity)
                            }, autoplay: true, onPlaybackState: { playing in
                                guard session == loadID, playbackPlaying != playing else { return }
                                playbackPlaying = playing
                                if playing { scheduleChromeHide() } else { revealChrome() }
                            }).id(session)
                    }
                } else if let error {
                    VStack(spacing: 16) {
                        Image(systemName: "play.slash").font(.largeTitle)
                        Text("Source unavailable").font(.title3.bold())
                        Text(error).font(.subheadline).multilineTextAlignment(.center).foregroundStyle(.white.opacity(0.7))
                        Button("Retry") { reload += 1 }.buttonStyle(PrimaryButtonStyle())
                    }.padding(28).frame(maxWidth: 440)
                } else {
                    VStack(spacing: 14) { ProgressView().tint(.white); Text("Finding your source…").font(.subheadline) }
                }
            }.frame(maxWidth: .infinity, maxHeight: .infinity)
    }

    private var compactFooter: Bool { verticalSize == .compact || error != nil }

    private var chromeFooter: some View {
            VStack(spacing: 12) {
                HStack(spacing: 12) {
                    Menu {
                        if media.kind == .anime {
                            ForEach(AnimePlaybackSource.all) { source in
                                Button { animeSourceID = source.id } label: {
                                    if animeSourceID == source.id { Label(source.label, systemImage: "checkmark") }
                                    else { Text(source.label) }
                                }
                            }
                        } else {
                            Section("Streamify player sources") {
                                ForEach(settings.servers.filter { CatalogPlayerMode.providers.contains($0.id) }) { source in
                                    providerOption(source)
                                }
                            }
                            Section("Other providers · Original player") {
                                ForEach(settings.servers.filter { !CatalogPlayerMode.providers.contains($0.id) }) { source in
                                    providerOption(source)
                                }
                            }
                        }
                    } label: {
                        HStack(spacing: 8) {
                            Text(sourceLabel).lineLimit(1)
                            Spacer(minLength: 0)
                            Image(systemName: "chevron.down").font(.caption2)
                        }.padding(.horizontal, 12).frame(maxWidth: .infinity, minHeight: 44).streamifyControlSurface()
                    }.buttonStyle(HapticPlainButtonStyle())
                        .accessibilityIdentifier("catalog-provider")
                    Button { reload += 1 } label: { Image(systemName: "arrow.clockwise").frame(width: 44, height: 44).streamifyControlSurface() }.accessibilityLabel("Reload player")
                    if media.kind == .anime {
                        Button { direct.toggle() } label: { Image(systemName: direct ? "rectangle.inset.filled" : "rectangle.on.rectangle").frame(width: 44, height: 44).streamifyControlSurface() }
                            .accessibilityLabel(direct ? "Switch to embed mode" : "Switch to direct mode")
                    } else {
                        Menu {
                            ForEach(CatalogPlayerMode.allCases, id: \.self) { choice in
                                Button { setMode(choice) } label: {
                                    if displayedMode == choice { Label(choice.title, systemImage: "checkmark") }
                                    else { Text(choice.title) }
                                }
                            }
                            if displayedMode == .original {
                                Divider()
                                Button(direct ? "Use embedded provider" : "Open provider directly") {
                                    direct.toggle()
                                }
                            }
                        } label: {
                            ViewThatFits(in: .horizontal) {
                                Label(displayedMode.title, systemImage: "play.rectangle").fixedSize()
                                Label(displayedMode == .original ? "Original" : "Streamify", systemImage: "play.rectangle").fixedSize()
                                Image(systemName: "play.rectangle")
                            }
                            .padding(.horizontal, 12).frame(minWidth: 44, minHeight: 44)
                            .streamifyControlSurface().accessibilityLabel(displayedMode.title)
                        }.buttonStyle(HapticPlainButtonStyle()).accessibilityIdentifier("catalog-player-mode")
                    }
                    if let current, current.nativeProvider == nil {
                        Button { openURL(current.url) } label: { Image(systemName: "safari").frame(width: 44, height: 44).streamifyControlSurface() }.accessibilityLabel("Open source in Safari")
                    }
                    if compactFooter && error == nil {
                        MediaDownloadButton(media: media, season: season, episode: episode, compact: true)
                        if media.kind != .movie {
                            Button { showEpisodes = true } label: {
                                Image(systemName: "rectangle.stack").frame(width: 44, height: 44).streamifyControlSurface()
                            }.accessibilityLabel("Episodes")
                            if let next {
                                Button { season = next.season; episode = next.episode } label: {
                                    Image(systemName: "forward.end.fill").frame(width: 44, height: 44).streamifyControlSurface()
                                }.accessibilityLabel("Next episode")
                            }
                        }
                    }
                }
                if !compactFooter { extendedFooter }
            }.font(.subheadline.weight(.medium)).padding(.horizontal, 16).padding(.bottom, 12)
    }

    @ViewBuilder private var extendedFooter: some View {
        MediaDownloadButton(media: media, season: season, episode: episode)
        if media.kind != .movie {
            HStack(spacing: 12) {
                Button { showEpisodes = true } label: {
                    Label("Episodes", systemImage: "list.bullet").frame(maxWidth: .infinity).frame(minHeight: 44)
                }.buttonStyle(SecondaryButtonStyle())
                if let next {
                    Button { season = next.season; episode = next.episode } label: {
                        Label("Next episode", systemImage: "forward.end.fill").frame(maxWidth: .infinity).frame(minHeight: 44)
                    }.buttonStyle(PrimaryButtonStyle())
                }
            }
        }
        if media.kind == .anime {
            Text("\(direct ? "Direct" : "Embed") mode · Source availability varies. AirPlay depends on the source.")
                .font(.caption2).foregroundStyle(.white.opacity(0.5)).frame(maxWidth: .infinity, alignment: .leading)
        } else if mode == .streamify, let current, current.nativeProvider == nil {
            Text("Using the original player for \(sourceLabel)")
                .font(.caption).foregroundStyle(.white.opacity(0.7)).frame(maxWidth: .infinity, alignment: .leading)
        }
    }

    var body: some View {
        VStack(spacing: 0) {
            // Keep the provider controls inside the video viewport, below the app header.
            if current?.native == nil && chromeVisible {
                chromeHeader.transition(.opacity)
            }
            playbackSurface
            if current?.native == nil && chromeVisible {
                chromeFooter.padding(.top, 8)
                    .transition(.opacity)
                    .accessibilityElement(children: .contain)
                    .accessibilityIdentifier("catalog-player-chrome")
            }
        }
        .background(.black).foregroundStyle(.white).preferredColorScheme(.dark)
        .background {
            if current?.native == nil {
                CatalogPlayerInteractionObserver(scope: interactionScope) { active in
                    interacting = active
                    revealChrome()
                }.allowsHitTesting(false).accessibilityHidden(true)
            }
        }
        .onContinuousHover { phase in
            switch phase {
            case .active: revealChrome()
            case .ended: scheduleChromeHide()
            }
        }
        .mediaPlayerCardDismissal(origin: origin, sessionKey: loadID, enabled: !showEpisodes && current?.native == nil) { dismiss() }
        .presentationBackground(.clear)
        .task(id: loadID) {
            playbackPlaying = nil; revealChrome()
            await loadSource()
        }
        .onChange(of: scenePhase) { _, phase in
            if phase == .active { revealChrome() } else { chromeHideTask?.cancel() }
        }
        .onChange(of: voiceOver) { _, _ in revealChrome() }
        .onChange(of: "\(season):\(episode)") { _, _ in autoAdvanceCancelled = false }
        .onChange(of: showEpisodes) { _, _ in revealChrome() }
        .onChange(of: error) { _, error in if error != nil { revealChrome() } }
        .onDisappear { chromeHideTask?.cancel() }
        .task {
            do { details = try await settings.client.details(media) } catch { /* Playback can still use the chosen source. */ }
        }
        .sheet(isPresented: $showEpisodes) {
            PlayerEpisodePicker(media: media, seasons: details?.seasons ?? [], selectedSeason: season, selectedEpisode: episode) { selectedSeason, selectedEpisode in
                season = selectedSeason; episode = selectedEpisode; showEpisodes = false
            }
        }
    }

    private var canHideChrome: Bool {
        CatalogPlayerChromePolicy.canHide(playing: playbackPlaying, loaded: current != nil, error: error != nil,
            interacting: interacting, panelOpen: showEpisodes, voiceOver: voiceOver, sceneActive: scenePhase == .active)
    }

    private func revealChrome() {
        chromeHideTask?.cancel()
        if !chromeVisible {
            withAnimation(reduceMotion ? nil : .easeOut(duration: 0.2)) { chromeVisible = true }
        }
        scheduleChromeHide()
    }

    private func scheduleChromeHide() {
        chromeHideTask?.cancel()
        guard canHideChrome else { return }
        let request = loadID
        chromeHideTask = Task { @MainActor in
            do { try await Task.sleep(for: .seconds(CatalogPlayerChromePolicy.idleSeconds)) } catch { return }
            guard !Task.isCancelled, request == loadID, canHideChrome else { return }
            if interactionScope.hasPresentedControls { scheduleChromeHide(); return }
            withAnimation(reduceMotion ? nil : .easeOut(duration: 0.2)) { chromeVisible = false }
        }
    }

    private func providerOption(_ source: MediaServer) -> some View {
        Button {
            chooseProvider(source.id, mode: CatalogPlayerMode.providers.contains(source.id) ? mode : .original)
        } label: {
            if (current?.nativeProvider ?? activeServer?.id) == source.id { Label(source.label, systemImage: "checkmark") }
            else { Text(source.label) }
        }
    }

    private func chooseProvider(_ id: String, mode: CatalogPlayerMode) {
        serverID = id
        selectedMode = mode
        settings.rememberCatalogPlayback(mode: mode.rawValue, providerKey: mode.providerPreference, provider: id)
        reload += 1
    }

    private func resolve(_ provider: String, season: Int, episode: Int) async throws -> StreamifyPlayerAPI.Source {
        #if DEBUG
        if PreviewFixtures.enabled {
            let arguments = ProcessInfo.processInfo.arguments
            guard arguments.contains("--ui-native-catalog"),
                  let url = Bundle.main.url(forResource: "offline-player", withExtension: "mp4") else {
                throw URLError(.resourceUnavailable)
            }
            if arguments.contains("--ui-catalog-fail-first"), provider == "framex" {
                return .init(url: url.appendingPathExtension("missing"), mimeType: "video/mp4", provider: provider)
            }
            return .init(url: url, mimeType: "video/mp4", provider: provider)
        }
        #endif
        return try await StreamifyPlayerAPI.resolve(media: media, season: season, episode: episode, provider: provider)
    }

    @MainActor private func loadSource() async {
        let request = loadID
        let requestedSeason = season
        let requestedEpisode = episode
        let requestedServer = activeServer
        let startIndex = firstProviderIndex
        error = nil
        do {
            let source: LoadedSource
            if media.kind == .anime {
                let anime = try await AnikotoResolver.shared.resolve(media: media, episode: requestedEpisode, source: animeSource, client: settings.client)
                source = LoadedSource(request: request, url: anime.url, referer: anime.referer)
            } else if let requestedServer, let address = requestedServer.url(media: media, season: requestedSeason, episode: requestedEpisode) {
                let candidates = mode == .original ? [] : StreamifyPlayerAPI.candidates(for: requestedServer.id)
                var native: LoadedSource?
                for (index, provider) in candidates.enumerated().dropFirst(startIndex) {
                    if let resolved = try? await resolve(provider, season: requestedSeason, episode: requestedEpisode) {
                        native = LoadedSource(request: request, url: resolved.url, native: resolved, providerIndex: index)
                        break
                    }
                    try Task.checkCancellation()
                }
                source = native ?? LoadedSource(request: request, url: address)
            } else { throw AnimePlaybackError.unavailable("No video providers are configured.") }
            try Task.checkCancellation()
            guard request == loadID else { return }
            loaded = source
            let identity = PlaybackIdentity(mediaKey: media.key, season: requestedSeason, episode: requestedEpisode)
            let sample = handoff.take(for: identity)
            library.record(media, season: requestedSeason, episode: requestedEpisode,
                           positionSeconds: sample?.position, durationSeconds: sample?.duration)
        } catch is CancellationError { return }
        catch { if !Task.isCancelled && request == loadID { self.error = error.localizedDescription } }
    }
}

private struct PlayerEpisodePicker: View {
    let media: MediaItem
    let seasons: [MediaSeason]
    let selectedSeason: Int
    let selectedEpisode: Int
    let select: (Int, Int) -> Void
    @EnvironmentObject private var settings: SettingsStore
    @Environment(\.dismiss) private var dismiss
    @State private var season: Int
    @State private var episodes: [MediaEpisode] = []
    @State private var error: String?
    @State private var loading = false
    @State private var revision = 0

    init(media: MediaItem, seasons: [MediaSeason], selectedSeason: Int, selectedEpisode: Int, select: @escaping (Int, Int) -> Void) {
        self.media = media; self.seasons = seasons; self.selectedSeason = selectedSeason
        self.selectedEpisode = selectedEpisode; self.select = select
        _season = State(initialValue: selectedSeason)
    }

    private var seasonName: String {
        seasons.first { $0.number == season }?.name ?? "Season \(season)"
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 20) {
                    VStack(alignment: .leading, spacing: 12) {
                        Text(media.title).font(.title3.bold())
                            .fixedSize(horizontal: false, vertical: true)
                        if !seasons.isEmpty { seasonMenu }
                    }
                    LazyVStack(spacing: 10) {
                        if loading {
                            ProgressView("Loading episodes…")
                                .frame(maxWidth: .infinity, minHeight: 100)
                        }
                        if let error {
                            VStack(alignment: .leading, spacing: 12) {
                                Text(error).font(.subheadline).foregroundStyle(AppTheme.muted)
                                Button("Retry") { revision += 1 }.buttonStyle(SecondaryButtonStyle())
                            }.frame(maxWidth: .infinity, alignment: .leading).padding(16)
                                .background(AppTheme.panel, in: RoundedRectangle(cornerRadius: 16))
                        }
                        ForEach(episodes) { episode in episodeRow(episode) }
                        if !loading && error == nil && episodes.isEmpty {
                            Text("No episodes are available for this season.")
                                .font(.subheadline).foregroundStyle(AppTheme.muted)
                                .frame(maxWidth: .infinity, minHeight: 100)
                        }
                    }
                }.padding(.horizontal, 16).padding(.top, 16).padding(.bottom, 24).streamifyReadableWidth(820)
            }
            .background(AppTheme.canvas).foregroundStyle(AppTheme.foreground)
            .navigationTitle("Episodes").navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
            .task(id: "\(season):\(revision)") {
                loading = true; error = nil; episodes = []
                do {
                    let value = try await settings.client.episodes(media: media, season: season)
                    try Task.checkCancellation(); episodes = value
                } catch is CancellationError { return }
                catch { if !Task.isCancelled { self.error = error.localizedDescription } }
                if !Task.isCancelled { loading = false }
            }
        }.preferredColorScheme(.dark).tint(AppTheme.foreground)
            .presentationDragIndicator(.visible).presentationCornerRadius(24)
    }

    private var seasonMenu: some View {
        Menu {
            ForEach(seasons) { item in
                Button { season = item.number } label: {
                    if item.number == season { Label(item.name, systemImage: "checkmark") }
                    else { Text(item.name) }
                }
            }
        } label: {
            HStack(spacing: 12) {
                Image(systemName: "rectangle.stack").foregroundStyle(AppTheme.muted)
                Text(seasonName).font(.subheadline.weight(.semibold))
                Spacer(minLength: 8)
                if let count = seasons.first(where: { $0.number == season })?.count, count > 0 {
                    Text("\(count) episodes").font(.caption).foregroundStyle(AppTheme.muted)
                }
                Image(systemName: "chevron.down").font(.caption.weight(.semibold))
                    .foregroundStyle(AppTheme.muted)
            }.padding(.horizontal, 14).frame(maxWidth: .infinity, minHeight: 50)
                .streamifyControlSurface(cornerRadius: 12)
                .contentShape(RoundedRectangle(cornerRadius: 12))
        }.buttonStyle(HapticPlainButtonStyle())
            .accessibilityLabel(seasonName)
            .accessibilityHint("Choose a season")
            .accessibilityIdentifier("player-episode-season-picker")
    }

    private func episodeRow(_ episode: MediaEpisode) -> some View {
        let selected = selectedSeason == season && selectedEpisode == episode.number
        return Button { select(season, episode.number) } label: {
            HStack(alignment: .top, spacing: 12) {
                RemoteArtwork(url: episode.stillURL ?? media.backdropURL)
                    .frame(width: 104, height: 64)
                    .clipShape(RoundedRectangle(cornerRadius: 10))
                    .overlay {
                        if selected {
                            Image(systemName: "play.fill").font(.caption.weight(.semibold))
                                .foregroundStyle(.white).frame(width: 28, height: 28)
                                .background(.black.opacity(0.65), in: Circle())
                                .accessibilityHidden(true)
                        }
                    }
                    .accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 6) {
                    Text("\(episode.number). \(episode.title)")
                        .font(.subheadline.weight(.semibold)).foregroundStyle(AppTheme.foreground)
                        .lineLimit(2).fixedSize(horizontal: false, vertical: true)
                    if episode.runtime > 0 || !episode.airDate.isEmpty {
                        Text(episode.runtime > 0 ? "\(episode.runtime) min" : episode.airDate)
                            .font(.caption2).foregroundStyle(AppTheme.muted)
                    }
                    if !episode.overview.isEmpty {
                        Text(episode.overview).font(.caption).foregroundStyle(AppTheme.muted)
                            .lineLimit(2).fixedSize(horizontal: false, vertical: true)
                    }
                }.frame(maxWidth: .infinity, alignment: .leading)
            }.padding(12).frame(maxWidth: .infinity, minHeight: 88, alignment: .leading)
                .background(AppTheme.panel, in: RoundedRectangle(cornerRadius: 16))
                .overlay {
                    RoundedRectangle(cornerRadius: 16)
                        .strokeBorder(selected ? AppTheme.foreground.opacity(0.28) : AppTheme.border, lineWidth: 1)
                        .allowsHitTesting(false)
                }
                .contentShape(RoundedRectangle(cornerRadius: 16))
        }.buttonStyle(HapticPlainButtonStyle())
            .accessibilityValue(selected ? "Current episode" : "")
            .accessibilityIdentifier("player-episode-choice-\(season)-\(episode.number)")
    }
}
