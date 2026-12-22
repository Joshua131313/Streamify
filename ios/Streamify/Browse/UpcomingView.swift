import SwiftUI
import Combine

@MainActor
final class UpcomingModel: ObservableObject {
    @Published private(set) var items: [MediaItem] = []
    @Published private(set) var loading = false
    @Published private(set) var error: String?
    @Published private(set) var canLoadMore = false
    private var pages: [MediaKind: Int] = [:]
    private var totals: [MediaKind: Int] = [:]
    private var feeds: [MediaKind: [MediaItem]] = [:]
    private var generation = UUID()
    private var identity = ""

    func load(client: TMDBClient, kind: MediaKind?, first: Bool, forceReload: Bool = false) async {
        let key = "\(client.token):\(kind?.rawValue ?? "all"):\(CatalogReleasePolicy.dateKey(Date()))"
        if first || key != identity {
            generation = UUID(); identity = key; items = []; pages = [:]; totals = [:]; feeds = [:]; loading = false; canLoadMore = false
        }
        guard !loading else { return }
        let request = generation
        loading = true; error = nil
        defer { if generation == request { loading = false } }
        do {
            let client = client.reloading(forceReload)
            let kinds = kind.map { [$0] } ?? [.movie, .tv]
            for value in kinds {
                guard pages[value] == nil || (pages[value] ?? 0) < (totals[value] ?? 1) else { continue }
                let response = try await client.catalog(path: "discover/\(value.rawValue)", kind: value,
                    page: (pages[value] ?? 0) + 1, releaseScope: .upcoming)
                try Task.checkCancellation()
                guard generation == request else { return }
                var feed = feeds[value] ?? []
                var seen = Set(feed.map(\.key))
                feed.append(contentsOf: response.items.filter { seen.insert($0.key).inserted })
                feeds[value] = feed
                // Both upstream feeds are popularity-ranked. Alternate their
                // ranks rather than moving obscure early dates to the front.
                items = Self.interleaving(kinds.map { feeds[$0] ?? [] })
                pages[value] = response.page; totals[value] = response.totalPages
            }
            canLoadMore = kinds.contains { (pages[$0] ?? 0) < (totals[$0] ?? 1) }
        } catch is CancellationError { }
        catch {
            if generation == request && !Task.isCancelled {
                self.error = error.localizedDescription
                canLoadMore = true
            }
        }
    }

    static func interleaving(_ feeds: [[MediaItem]]) -> [MediaItem] {
        var items: [MediaItem] = []
        for index in 0..<(feeds.map(\.count).max() ?? 0) {
            for feed in feeds where feed.indices.contains(index) { items.append(feed[index]) }
        }
        return items
    }
}

@MainActor
struct UpcomingView: View {
    @EnvironmentObject private var settings: SettingsStore
    @Environment(\.horizontalSizeClass) private var sizeClass
    @ScaledMetric(relativeTo: .body) private var minimumWidth: CGFloat = 104
    @StateObject private var model = UpcomingModel()
    @State private var kind: MediaKind?

    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 20) {
                SectionHeading(title: "Coming soon", subtitle: "Movies and shows that haven’t premiered yet.")
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 10) {
                        Pill(title: "All", selected: kind == nil) { kind = nil }
                        Pill(title: "Movies", selected: kind == .movie) { kind = .movie }
                        Pill(title: "Shows", selected: kind == .tv) { kind = .tv }
                    }
                }
                LazyVGrid(columns: CatalogCardLayout.gridColumns(sizeClass, scaledMinimum: minimumWidth), alignment: .leading, spacing: 24) {
                    ForEach(model.items, id: \.key) { media in
                        VStack(alignment: .leading, spacing: 6) {
                            PosterCard(media: media, roomy: true)
                            Text(CatalogReleasePolicy.label(media)).font(.caption2).foregroundStyle(AppTheme.muted)
                        }
                    }
                }
                if model.loading { ProgressView("Loading upcoming titles…").frame(maxWidth: .infinity).padding(20) }
                if let error = model.error {
                    InlineError(message: error) { Task { await load(first: model.items.isEmpty, reload: true) } }
                }
                if model.items.isEmpty && !model.loading && model.error == nil {
                    StateMessage(symbol: "calendar", title: "No upcoming titles found", message: "Check back as new release dates are announced.")
                }
                if model.canLoadMore && model.error == nil {
                    Button("Load more") { Task { await load(first: false) } }
                        .buttonStyle(SecondaryButtonStyle()).disabled(model.loading)
                }
                Text("Film and series data by TMDB").font(.caption2).foregroundStyle(AppTheme.muted)
            }.padding(16).padding(.bottom, 100)
        }
        .background { StreamifyRootBackdrop() }.foregroundStyle(AppTheme.foreground)
        .navigationTitle("Upcoming").navigationBarTitleDisplayMode(.inline).toolbar(.visible, for: .navigationBar)
        .accessibilityIdentifier("upcoming-catalog")
        .task(id: "\(kind?.rawValue ?? "all"):\(settings.tmdbToken):\(CatalogReleasePolicy.dateKey(Date()))") { await load(first: true) }
        .refreshable { await load(first: true, reload: true) }
    }

    private func load(first: Bool, reload: Bool = false) async {
        await model.load(client: settings.client, kind: kind, first: first, forceReload: reload)
    }
}
