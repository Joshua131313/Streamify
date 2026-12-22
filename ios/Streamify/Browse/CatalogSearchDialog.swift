import SwiftUI

@MainActor
struct CatalogSearchDialog: View {
    @EnvironmentObject private var settings: SettingsStore
    @EnvironmentObject private var library: LibraryStore
    @Environment(\.dismiss) private var dismiss
    @Environment(\.horizontalSizeClass) private var sizeClass
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @StateObject private var model = BrowseModel()
    @State private var kind: MediaKind?
    @State private var query = ""
    @State private var suggestionGenre: Int = 0
    @State private var suggestionProvider: Int = 0
    @State private var revision = 0
    @State private var waiting = false
    @State private var hasFocused = false
    @State private var handledRevision = 0
    @State private var selected: MediaItem?
    @FocusState private var focused: Bool
    @Namespace private var transition
    @ScaledMetric(relativeTo: .body) private var posterWidth: CGFloat = 104

    init(initialKind: MediaKind? = nil) { _kind = State(initialValue: initialKind) }
    private var cleanQuery: String { query.trimmingCharacters(in: .whitespacesAndNewlines) }
    private var requestKey: String { "\(kind?.rawValue ?? "all")|\(cleanQuery)|\(suggestionGenre)|\(suggestionProvider)|\(settings.tmdbToken)|\(revision)" }
    private var suggestionGenres: [(name: String, id: Int)] {
        [("Action", kind == .tv ? 10759 : 28), ("Comedy", 35), ("Drama", 18),
         ("Sci-Fi", kind == .tv ? 10765 : 878), ("Mystery", 9648)]
    }
    private let suggestionProviders = [("Netflix", 8), ("Prime Video", 9), ("Disney+", 337),
                                       ("Apple TV+", 350), ("Max", 1899), ("Hulu", 15)]

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                searchField.padding(.horizontal, 16).padding(.top, 8)
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 8) {
                        typeFilter("All", kind: nil)
                        typeFilter("Movies", kind: .movie)
                        typeFilter("Series", kind: .tv)
                        typeFilter("Anime", kind: .anime)
                    }.padding(.horizontal, 16)
                }.padding(.vertical, 10)
                Rectangle().fill(AppTheme.border).frame(height: 0.5)
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: 20) {
                        if cleanQuery.isEmpty {
                            recentSearches
                            suggestions
                        }
                        else {
                            SectionHeading(title: "Search results", subtitle: "Matching “\(cleanQuery)”")
                            if (waiting || model.loading) && model.items.isEmpty {
                                ProgressView("Searching titles…").frame(maxWidth: .infinity).padding(.vertical, 28)
                                    .accessibilityIdentifier("catalog-search-loading")
                            }
                            LazyVGrid(columns: CatalogCardLayout.gridColumns(sizeClass, scaledMinimum: posterWidth), alignment: .leading, spacing: 20) {
                                ForEach(model.items, id: \.key) { media in result(media) }
                            }
                            if let error = model.error { InlineError(message: error) { revision += 1 } }
                            if !waiting && !model.loading && model.error == nil && model.items.isEmpty {
                                StateMessage(symbol: "magnifyingglass", title: "No titles found", message: "Try a different title or choose another media type.")
                            }
                        }
                        if !waiting { loadMoreResults }
                    }.padding(16).padding(.bottom, 24)
                }.scrollDismissesKeyboard(.interactively).accessibilityIdentifier("catalog-search-results")
            }
            .background(AppTheme.canvas).foregroundStyle(AppTheme.foreground)
            .accessibilityElement(children: .contain).accessibilityIdentifier("catalog-search-screen")
            .accessibilityAction(.escape) { focused = false; dismiss() }
            .navigationTitle("Search").navigationBarTitleDisplayMode(.inline)
            .toolbar(.visible, for: .navigationBar)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { focused = false; dismiss() }.accessibilityIdentifier("cancel-catalog-search") } }
            .searchPresentationReady {
                guard !hasFocused else { return }
                hasFocused = true
                focused = true
            }
            .task(id: requestKey) {
                let request = requestKey
                waiting = true
                defer { if request == requestKey { waiting = false } }
                // Leave the text field's editing transaction alone during a
                // typing burst. Restoring/publishing cached grids before this
                // pause can interrupt UIKit's pending text input.
                do { if !cleanQuery.isEmpty { try await Task.sleep(for: .milliseconds(350)) }; try Task.checkCancellation() }
                catch { return }
                let reload = revision != handledRevision
                handledRevision = revision
                await load(first: true, forceReload: reload)
            }
            .onChange(of: focused) { _, value in if !value { library.rememberSearch(cleanQuery) } }
            .onDisappear { library.rememberSearch(cleanQuery) }
            .fullScreenCover(item: $selected) { media in
                if #available(iOS 18, *), !reduceMotion {
                    NavigationStack { MediaDetailView(media: media) }
                        .navigationTransition(.zoom(sourceID: media.key, in: transition))
                        .presentationBackground(AppTheme.canvas)
                } else {
                    NavigationStack { MediaDetailView(media: media) }.presentationBackground(AppTheme.canvas)
                }
            }
        }
    }

    private var searchField: some View {
        HStack(spacing: 10) {
            Image(systemName: "magnifyingglass").foregroundStyle(AppTheme.muted)
            TextField("Movies, series & anime", text: $query)
                .font(.subheadline).focused($focused).textInputAutocapitalization(.never).autocorrectionDisabled().submitLabel(.search)
                .accessibilityIdentifier("browse-search")
                .onSubmit { library.rememberSearch(cleanQuery); focused = false }
            Button { query = ""; focused = true } label: { Image(systemName: "xmark.circle.fill").frame(width: 44, height: 44) }
                .buttonStyle(HapticPlainButtonStyle()).foregroundStyle(AppTheme.muted).accessibilityLabel("Clear search").accessibilityIdentifier("clear-catalog-search")
                .opacity(query.isEmpty ? 0 : 1).disabled(query.isEmpty).accessibilityHidden(query.isEmpty)
        }.padding(.leading, 14).frame(minHeight: 52).streamifyControlSurface()
    }

    private func typeFilter(_ title: String, kind value: MediaKind?) -> some View {
        Pill(title: title, selected: kind == value) {
            if kind != value { kind = value; suggestionGenre = 0; suggestionProvider = 0 }
        }
            .accessibilityIdentifier("catalog-search-kind-\(value?.rawValue ?? "all")")
    }

    @ViewBuilder private var recentSearches: some View {
        if !library.recentSearches.isEmpty {
            HStack {
                Text("Recent searches").font(.headline).frame(maxWidth: .infinity, alignment: .leading)
                Button("Clear") { library.clearSearches() }.font(.caption.weight(.semibold)).frame(minWidth: 44, minHeight: 44)
                    .accessibilityIdentifier("clear-catalog-recents")
            }
            ForEach(Array(library.recentSearches.prefix(4)), id: \.self) { recent in
                Button { query = recent; library.rememberSearch(recent); focused = false } label: {
                    HStack(spacing: 12) {
                        Image(systemName: "clock.arrow.circlepath").foregroundStyle(AppTheme.muted)
                        Text(recent).font(.subheadline).frame(maxWidth: .infinity, alignment: .leading).lineLimit(2)
                        Image(systemName: "arrow.up.left").font(.caption).foregroundStyle(AppTheme.muted)
                    }.frame(minHeight: 48).contentShape(Rectangle())
                }.buttonStyle(HapticPlainButtonStyle())
                    .contextMenu { Button("Remove search", role: .destructive) { library.removeSearch(recent) } }
                    .accessibilityAction(named: Text("Remove search")) { library.removeSearch(recent) }
            }
        }
    }

    private var suggestions: some View {
        VStack(alignment: .leading, spacing: 8) {
            if kind != .anime {
                Text("Genres").font(.caption.weight(.semibold)).foregroundStyle(AppTheme.muted)
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 6) {
                        ForEach(suggestionGenres, id: \.id) { option in
                            Pill(title: option.name, selected: suggestionGenre == option.id) {
                                if kind == nil { kind = .movie }
                                suggestionGenre = suggestionGenre == option.id ? 0 : option.id
                                focused = false
                            }
                        }
                    }
                }
                Text("Providers").font(.caption.weight(.semibold)).foregroundStyle(AppTheme.muted)
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 6) {
                        ForEach(suggestionProviders, id: \.1) { option in
                            Pill(title: option.0, selected: suggestionProvider == option.1) {
                                if kind == nil { kind = .movie }
                                suggestionProvider = suggestionProvider == option.1 ? 0 : option.1
                                focused = false
                            }
                        }
                    }
                }
            }
            Text(suggestionGenre == 0 && suggestionProvider == 0 ? "Popular right now" : "Matches").font(.headline)
            if waiting || (model.loading && model.items.isEmpty) {
                ProgressView().frame(maxWidth: .infinity).padding(.vertical, 8)
            } else {
                LazyVGrid(columns: [GridItem(.adaptive(minimum: 140), spacing: 8)], alignment: .leading, spacing: 8) {
                    ForEach(model.items, id: \.key) { media in
                        Button {
                            focused = false
                            selected = media
                        } label: {
                            HStack(spacing: 8) {
                                RemoteArtwork(url: media.posterURL).frame(width: 32, height: 46).clipShape(RoundedRectangle(cornerRadius: 5))
                                Text(media.title).font(.subheadline.weight(.medium)).lineLimit(2)
                                    .frame(maxWidth: .infinity, alignment: .leading)
                            }.padding(4).contentShape(Rectangle())
                        }.buttonStyle(HapticPlainButtonStyle())
                    }
                }
                if let error = model.error {
                    InlineError(message: error) { revision += 1 }
                } else if model.items.isEmpty {
                    Text("No titles match these filters.").font(.subheadline).foregroundStyle(AppTheme.muted)
                }
            }
        }
    }

    @ViewBuilder private var loadMoreResults: some View {
        if model.page < model.totalPages && !model.items.isEmpty {
            Button { Task { await load(first: false) } } label: {
                HStack(spacing: 10) {
                    if model.loading { ProgressView().tint(AppTheme.foreground) }
                    Text(model.loading ? "Loading more…" : "Load more")
                }
            }.buttonStyle(SecondaryButtonStyle()).disabled(model.loading)
        }
    }

    @ViewBuilder private func result(_ media: MediaItem) -> some View {
        Group {
            if #available(iOS 18, *) {
                resultButton(media).matchedTransitionSource(id: media.key, in: transition)
            } else { resultButton(media) }
        }
        .catalogPointerPreview(for: media, enabled: selected == nil)
    }
    private func resultButton(_ media: MediaItem) -> some View {
        Button {
            focused = false
            library.rememberSearch(cleanQuery)
            selected = media
        } label: { PosterContent(media: media, roomy: true).contentShape(Rectangle()) }
            .buttonStyle(HapticCardButtonStyle(cornerRadius: 12)).accessibilityIdentifier("media-link-\(media.key)")
    }

    private func load(first: Bool, forceReload: Bool = false) async {
        await model.load(client: settings.client, kind: kind, query: cleanQuery,
                         genre: cleanQuery.isEmpty ? suggestionGenre : 0, animeGenre: "",
                         provider: cleanQuery.isEmpty ? suggestionProvider : 0, topRated: false,
                         first: first, includeAnimeSearch: true, forceReload: forceReload)
    }
}
