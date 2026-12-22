import SwiftUI

private struct GridMediaRoute: EnvironmentKey {
    static let defaultValue: GridMediaRoute? = nil
    let namespace: Namespace.ID
    let activeKey: String?
    let open: (MediaItem, MediaPlaybackOrigin?) -> Void
}

private extension EnvironmentValues {
    var gridMediaRoute: GridMediaRoute? {
        get { self[GridMediaRoute.self] }
        set { self[GridMediaRoute.self] = newValue }
    }
}

/// A rotation can recycle the tapped cell while details or its player is still visible.
/// Own both presentations and the zoom namespace on the grid, outside the lazy cells.
struct GridMediaPresenter: ViewModifier {
    @Namespace private var transition
    @State private var details: MediaItem?
    @State private var watch: Watch?
    @EnvironmentObject private var library: LibraryStore
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    private struct Watch: Identifiable {
        let media: MediaItem
        let origin: MediaPlaybackOrigin
        var id: String { media.key }
    }

    func body(content: Content) -> some View {
        let route = GridMediaRoute(namespace: transition, activeKey: details?.key ?? watch?.id) { media, origin in
            if let origin { watch = Watch(media: media, origin: origin) }
            else { details = media }
        }
        let grid = content.environment(\.gridMediaRoute, route)
            .fullScreenCover(item: $watch) { choice in
                let entry = library.history.first { $0.media.key == choice.media.key }
                MediaPlayerView(media: choice.media, season: entry?.season ?? 1, episode: entry?.episode ?? 1, origin: choice.origin)
            }
        if #available(iOS 18, *) {
            grid.fullScreenCover(item: $details) { media in
                if reduceMotion { destination(media) }
                else { destination(media).navigationTransition(.zoom(sourceID: media.key, in: transition)) }
            }
        } else {
            grid.sheet(item: $details) { media in
                destination(media).presentationDetents([.large])
                    .presentationDragIndicator(.visible).presentationCornerRadius(24)
            }
        }
    }

    private func destination(_ media: MediaItem) -> some View {
        NavigationStack { MediaDetailView(media: media) }.presentationBackground(AppTheme.canvas)
    }
}

/// A distinct namespace per card returns dismissal to the exact tapped card,
/// including when the same title appears in several shelves.
struct MediaDetailLink<Label: View>: View {
    let media: MediaItem
    var onPresentationChanged: ((Bool) -> Void)? = nil
    var cardCornerRadius: CGFloat? = nil
    var includesCardMenu = false
    @ViewBuilder let label: () -> Label
    @Namespace private var transition
    @State private var presented = false
    @State private var watching = false
    @State private var menuVisible = false
    @Environment(\.gridMediaRoute) private var grid
    @StateObject private var playbackOrigin = MediaPlaybackOrigin()
    @EnvironmentObject private var library: LibraryStore
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        Group {
        if #available(iOS 18, *) {
            withCardMenu(styled(Button(action: openDetails) {
                label().contentShape(Rectangle()).matchedTransitionSource(id: media.key, in: grid?.namespace ?? transition)
            }))
            .accessibilityIdentifier("media-link-\(media.key)")
            .fullScreenCover(isPresented: $presented) {
                if reduceMotion {
                    destination
                } else {
                    destination.navigationTransition(.zoom(sourceID: media.key, in: transition))
                }
            }
            .fullScreenCover(isPresented: $watching) { watchDestination }
            .onChange(of: presenting) { _, visible in onPresentationChanged?(visible) }
        } else {
            withCardMenu(styled(Button(action: openDetails) { label().contentShape(Rectangle()) }))
                .accessibilityIdentifier("media-link-\(media.key)")
                .sheet(isPresented: $presented) {
                    destination.presentationDetents([.large])
                        .presentationDragIndicator(.visible).presentationCornerRadius(24)
                }
                .fullScreenCover(isPresented: $watching) { watchDestination }
                .onChange(of: presenting) { _, visible in onPresentationChanged?(visible) }
        }
        }.sportsPlaybackOrigin(playbackOrigin)
    }

    @ViewBuilder private func styled<Content: View>(_ content: Content) -> some View {
        if let cardCornerRadius {
            content.buttonStyle(CardPressedButtonStyle(cornerRadius: cardCornerRadius,
                preservesContextMenuSource: includesCardMenu))
                .contentShape(.contextMenuPreview, RoundedRectangle(cornerRadius: cardCornerRadius))
        } else { content.buttonStyle(HapticPlainButtonStyle()) }
    }

    private var presenting: Bool { presented || watching || menuVisible || grid?.activeKey == media.key }

    private func presentDetails() {
        if let grid { grid.open(media, nil) } else { presented = true }
    }

    private func presentPlayer() {
        if let grid { grid.open(media, playbackOrigin) } else { watching = true }
    }

    private func openDetails() {
        // Card menus and their primary activation must share one native Button.
        // Non-card links retain the haptic behavior of their existing plain style.
        if cardCornerRadius != nil { AppHaptics.tap() }
        presentDetails()
    }

    @ViewBuilder private func withCardMenu<Content: View>(_ content: Content) -> some View {
        if includesCardMenu {
            content.contextMenu { cardMenu } preview: {
                // This preview has no transition source. The original tapped
                // card remains the sole native zoom anchor.
                CatalogLandscapePreview(media: media)
                    .fixedSize(horizontal: false, vertical: true)
                    .frame(width: 300).padding(12)
                    .background(AppTheme.canvas, in: RoundedRectangle(cornerRadius: 16))
                    .clipShape(RoundedRectangle(cornerRadius: 16))
                    .onAppear { menuVisible = true }
                    .onDisappear { menuVisible = false }
            }
        } else { content }
    }

    @ViewBuilder private var cardMenu: some View {
        if includesCardMenu {
            Button("Details", systemImage: "info.circle") { presentDetails() }
            if CatalogReleasePolicy.isReleased(media) {
                Button("Watch", systemImage: "play.fill") { presentPlayer() }
            }
            if !library.isSaved(media) {
                Button("Add to My list", systemImage: "plus") { library.toggleSaved(media) }
            }
            ShareLink(item: URL(string: media.kind == .anime
                ? "https://anilist.co/anime/\(media.id)" : "https://www.themoviedb.org/\(media.kind.rawValue)/\(media.id)")!)
            if library.isSaved(media) {
                Button("Remove from My list", systemImage: "bookmark.slash", role: .destructive) { library.toggleSaved(media) }
            }
        }
    }

    private var watchDestination: some View {
        let entry = library.history.first { $0.media.key == media.key }
        return MediaPlayerView(media: media, season: entry?.season ?? 1, episode: entry?.episode ?? 1, origin: playbackOrigin)
    }

    private var destination: some View {
        NavigationStack { MediaDetailView(media: media) }
            .presentationBackground(AppTheme.canvas)
    }
}
