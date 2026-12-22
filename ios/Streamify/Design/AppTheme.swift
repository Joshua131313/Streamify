import SwiftUI
import UIKit

enum AppTheme {
    static let buttonCornerRadius: CGFloat = 12
    static let accent = Color(uiColor: UIColor { $0.userInterfaceStyle == .dark
        ? UIColor(red: 1, green: 69.0 / 255, blue: 79.0 / 255, alpha: 1)
        : UIColor(red: 190.0 / 255, green: 38.0 / 255, blue: 53.0 / 255, alpha: 1) })
    static let canvas = Color(uiColor: UIColor { $0.userInterfaceStyle == .dark
        ? UIColor(red: 0.043, green: 0.051, blue: 0.063, alpha: 1)
        : UIColor(red: 0.965, green: 0.969, blue: 0.98, alpha: 1) })
    static let panel = Color(uiColor: UIColor { $0.userInterfaceStyle == .dark
        ? UIColor(red: 0.10, green: 0.10, blue: 0.12, alpha: 1) : .white })
    static let foreground = Color(uiColor: UIColor { $0.userInterfaceStyle == .dark
        ? UIColor(white: 245.0 / 255, alpha: 1) : UIColor(red: 28.0 / 255, green: 27.0 / 255, blue: 31.0 / 255, alpha: 1) })
    static let muted = Color(uiColor: UIColor { $0.userInterfaceStyle == .dark
        ? UIColor(red: 166.0 / 255, green: 166.0 / 255, blue: 174.0 / 255, alpha: 1)
        : UIColor(red: 87.0 / 255, green: 97.0 / 255, blue: 114.0 / 255, alpha: 1) })
    static let controlFill = foreground.opacity(0.06)
    static let border = Color.primary.opacity(0.10)
    static let rootTopTint = Color(uiColor: UIColor { $0.userInterfaceStyle == .dark
        ? UIColor(red: 48.0 / 255, green: 39.0 / 255, blue: 53.0 / 255, alpha: 1)
        : UIColor(red: 231.0 / 255, green: 223.0 / 255, blue: 236.0 / 255, alpha: 1) })
}

/// The Android root backdrop fades from its plum tint to canvas over 420 dp.
/// A single stationary surface spans the root header, scrolling content and insets.
struct StreamifyRootBackdrop: View {
    var body: some View {
        AppTheme.canvas
            .overlay(alignment: .top) {
                LinearGradient(colors: [AppTheme.rootTopTint, AppTheme.canvas], startPoint: .top, endPoint: .bottom)
                    .frame(height: 420)
            }
        .clipped()
        .ignoresSafeArea()
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }
}

extension View {
    func streamifyControlSurface(cornerRadius: CGFloat = AppTheme.buttonCornerRadius) -> some View {
        background(AppTheme.controlFill, in: RoundedRectangle(cornerRadius: cornerRadius))
            .overlay { RoundedRectangle(cornerRadius: cornerRadius).strokeBorder(AppTheme.border, lineWidth: 1) }
    }
}

struct StreamifySelectLabel: View {
    let title: String
    var symbol: String? = nil
    var body: some View {
        HStack(spacing: 8) {
            if let symbol { Image(systemName: symbol).foregroundStyle(AppTheme.muted) }
            Text(title).lineLimit(1)
            Image(systemName: "chevron.down").font(.caption2.weight(.semibold)).foregroundStyle(AppTheme.muted)
        }
        .font(.subheadline.weight(.medium)).foregroundStyle(AppTheme.foreground)
        .padding(.horizontal, 14).frame(minHeight: 44)
        .streamifyControlSurface()
        .contentShape(RoundedRectangle(cornerRadius: AppTheme.buttonCornerRadius))
    }
}

struct RemoteArtwork: View {
    let url: URL?
    var contentMode: ContentMode = .fill
    var fallbackURLs: [URL] = []
    var onFailure: (() -> Void)? = nil

    private var candidates: [URL] {
        var seen = Set<URL>()
        return ([url].compactMap { $0 } + fallbackURLs).filter { seen.insert($0).inserted }
    }

    var body: some View {
        GeometryReader { geometry in
            // The transparent surface owns layout and hit bounds. A fill image
            // can draw wider than this surface before clipping; it must never
            // contribute that larger frame to a parent button or accessibility.
            Color.clear
                .overlay {
                    ArtworkCandidates(urls: candidates, contentMode: contentMode, onFailure: onFailure)
                    .id(candidates)
                    .frame(width: geometry.size.width, height: geometry.size.height)
                    .clipped()
                    .allowsHitTesting(false)
                    .accessibilityHidden(true)
                }
                .frame(width: geometry.size.width, height: geometry.size.height)
                .contentShape(Rectangle())
        }
        .clipped()
        .contentShape(Rectangle())
        .accessibilityHidden(true)
    }
}

private struct ArtworkCandidates: View {
    let urls: [URL]
    let contentMode: ContentMode
    let onFailure: (() -> Void)?
    @State private var attempt = 0

    var body: some View {
        let index = attempt
        if urls.indices.contains(index) {
            AsyncImage(url: urls[index]) { phase in
                if let image = phase.image {
                    image.resizable().aspectRatio(contentMode: contentMode)
                } else if phase.error != nil {
                    placeholder.task(id: urls[index]) {
                        guard !Task.isCancelled, attempt == index else { return }
                        if index + 1 < urls.count { attempt += 1 }
                        else { onFailure?() }
                    }
                } else { placeholder }
            }.id(urls[index])
        } else {
            placeholder
        }
    }
    private var placeholder: some View {
        Rectangle().fill(AppTheme.panel)
            .overlay { Image(systemName: "photo").font(.system(size: 22, weight: .light)).foregroundStyle(.tertiary) }
    }
}

struct StateMessage: View {
    let symbol: String
    let title: String
    let message: String
    var actionTitle: String? = nil
    var action: (() -> Void)? = nil

    var body: some View {
        VStack(spacing: 14) {
            Image(systemName: symbol).font(.system(size: 34, weight: .light)).foregroundStyle(AppTheme.muted)
            Text(title).font(.title3.bold()).multilineTextAlignment(.center)
            Text(message).font(.subheadline).foregroundStyle(AppTheme.muted).multilineTextAlignment(.center)
            if let actionTitle, let action {
                Button(actionTitle, action: action).buttonStyle(PrimaryButtonStyle())
            }
        }
        .frame(maxWidth: .infinity).padding(26)
        .background(AppTheme.panel, in: RoundedRectangle(cornerRadius: 20))
    }
}

struct SectionHeading: View {
    let title: String
    var subtitle: String? = nil
    @ScaledMetric(relativeTo: .headline) private var titleSize: CGFloat = 18

    var body: some View {
        VStack(alignment: .leading, spacing: 5) {
            Text(title).font(.system(size: titleSize, weight: .bold))
            if let subtitle { Text(subtitle).font(.subheadline).foregroundStyle(AppTheme.muted) }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

struct Pill: View {
    let title: String
    let selected: Bool
    let action: () -> Void
    @ScaledMetric(relativeTo: .caption) private var labelSize: CGFloat = 13

    var body: some View {
        Button(action: action) {
            Text(title).font(.system(size: labelSize, weight: .medium)).fixedSize(horizontal: true, vertical: false)
                .padding(.horizontal, 12).frame(minHeight: 32)
                .foregroundStyle(selected ? AppTheme.canvas : AppTheme.muted)
                .background(selected ? AppTheme.foreground : AppTheme.controlFill, in: RoundedRectangle(cornerRadius: 12))
                .overlay { RoundedRectangle(cornerRadius: 12).strokeBorder(selected ? Color.clear : AppTheme.border, lineWidth: 1) }
                .frame(minHeight: 44).contentShape(Rectangle())
        }
        .buttonStyle(HapticPlainButtonStyle())
        .accessibilityAddTraits(selected ? .isSelected : [])
    }
}

struct PrimaryButtonStyle: PrimitiveButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        Button(role: configuration.role) {
            AppHaptics.tap(.primary)
            configuration.trigger()
        } label: { configuration.label }
            .buttonStyle(PrimaryButtonAppearance())
    }
}

private struct PrimaryButtonAppearance: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label.font(.subheadline.bold())
            .padding(.horizontal, 20).frame(minHeight: 48)
            .frame(maxWidth: .infinity)
            .foregroundStyle(AppTheme.canvas)
            .background(AppTheme.foreground, in: RoundedRectangle(cornerRadius: AppTheme.buttonCornerRadius))
            .modifier(ControlInteractionFeedback(pressed: configuration.isPressed, cornerRadius: AppTheme.buttonCornerRadius))
    }
}

struct SecondaryButtonStyle: PrimitiveButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        Button(role: configuration.role) {
            AppHaptics.tap()
            configuration.trigger()
        } label: { configuration.label }
            .buttonStyle(SecondaryButtonAppearance())
    }
}

private struct SecondaryButtonAppearance: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label.font(.subheadline.weight(.semibold))
            .padding(.horizontal, 16).frame(minHeight: 48)
            .frame(maxWidth: .infinity)
            .foregroundStyle(AppTheme.foreground)
            .background(AppTheme.foreground.opacity(configuration.isPressed ? 0.13 : 0.06), in: RoundedRectangle(cornerRadius: AppTheme.buttonCornerRadius))
            .overlay { RoundedRectangle(cornerRadius: AppTheme.buttonCornerRadius).strokeBorder(AppTheme.border, lineWidth: 1) }
            .modifier(ControlInteractionFeedback(pressed: configuration.isPressed, cornerRadius: AppTheme.buttonCornerRadius))
    }
}

struct PosterCard: View {
    let media: MediaItem
    var rank: Int? = nil
    var roomy = false
    @State private var presenting = false

    var body: some View {
        MediaDetailLink(media: media, onPresentationChanged: { presenting = $0 }, cardCornerRadius: roomy ? 12 : 8, includesCardMenu: true) {
            PosterContent(media: media, rank: rank, roomy: roomy)
                .contentShape(Rectangle())
        }
        .catalogPointerPreview(for: media, enabled: !presenting)
    }
}

/// An explicit layout surface keeps portrait, landscape, missing and loading
/// artwork the same size. The source image never contributes its intrinsic size.
struct PosterArtwork: View {
    let url: URL?
    var cornerRadius: CGFloat = 8
    var landscape = false
    var body: some View {
        Rectangle().fill(AppTheme.panel).aspectRatio(landscape ? 16.0 / 9.0 : 2.0 / 3.0, contentMode: .fit)
            .overlay { RemoteArtwork(url: url).allowsHitTesting(false) }
            .clipShape(RoundedRectangle(cornerRadius: cornerRadius))
            .contentShape(RoundedRectangle(cornerRadius: cornerRadius))
    }
}

struct PosterContent: View {
    let media: MediaItem
    var rank: Int? = nil
    var roomy = false
    @ScaledMetric(relativeTo: .caption) private var roomyTitleSize: CGFloat = 13
    var body: some View {
            VStack(alignment: .leading, spacing: roomy ? 8 : 6) {
                PosterArtwork(url: media.posterURL, cornerRadius: roomy ? 12 : 8)
                    .overlay(alignment: .topTrailing) {
                        if media.rating > 0 {
                            Label(String(format: "%.1f", media.rating), systemImage: "star.fill")
                                .font(.caption2.bold()).padding(6)
                                .foregroundStyle(.white).background(.black.opacity(0.75), in: RoundedRectangle(cornerRadius: 6))
                                .padding(6)
                                .accessibilityHidden(true)
                        }
                    }
                    .overlay(alignment: .bottomLeading) {
                        if let rank {
                            Text(String(rank)).font(.system(size: 46, weight: .black, design: .rounded))
                                .foregroundStyle(.white).shadow(color: .black, radius: 4).padding(.leading, 8)
                                .accessibilityHidden(true)
                        }
                    }
                    .clipShape(RoundedRectangle(cornerRadius: roomy ? 12 : 8))
                    .contentShape(Rectangle())
                    .accessibilityElement(children: .ignore)
                    .accessibilityLabel("\(media.title) poster\(rank.map { ", number \($0)" } ?? "")")
                    .accessibilityAddTraits(.isImage)
                    .accessibilityIdentifier("poster-artwork-\(media.key)")
                Text(media.title).font(roomy ? .system(size: roomyTitleSize, weight: .medium) : .caption.weight(.medium))
                    .lineLimit(roomy ? 2 : 1, reservesSpace: true).multilineTextAlignment(.leading)
                Text([media.year, media.kind.singular].filter { !$0.isEmpty }.joined(separator: " · "))
                    .font(.caption2).foregroundStyle(AppTheme.muted).lineLimit(1)
            }.frame(maxWidth: .infinity, alignment: .leading)
                .contentShape(Rectangle())
    }
}

extension View {
    func catalogPointerPreview(for media: MediaItem, enabled: Bool = true) -> some View {
        modifier(CatalogPointerPreview(media: media, enabled: enabled))
    }
}

/// Keep the floating preview outside the native button and its context-menu
/// snapshot so UIKit always lifts the original portrait bounds.
private struct CatalogPointerPreview: ViewModifier {
    let media: MediaItem
    let enabled: Bool
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.scenePhase) private var scenePhase
    @State private var hovering = false

    private var visible: Bool { enabled && hovering && scenePhase == .active }

    func body(content: Content) -> some View {
        content
            .onHover { hovering = $0 }
            .onChange(of: enabled) { _, enabled in if !enabled { hovering = false } }
            .onDisappear { hovering = false }
            .overlay(alignment: .top) {
                if visible {
                    CatalogLandscapePreview(media: media, playsTrailer: !reduceMotion)
                        .frame(width: 300)
                        .shadow(color: .black.opacity(0.4), radius: 18, y: 8)
                        .allowsHitTesting(false).accessibilityHidden(true)
                        .transition(.opacity)
                }
            }
            .zIndex(visible ? 2 : 0)
            .animation(reduceMotion ? nil : .easeOut(duration: 0.18), value: visible)
    }
}

/// Landscape details appear on pointer hover and in the native touch menu;
/// the underlying portrait cell never changes size or shifts its neighbors.
struct CatalogLandscapePreview: View {
    let media: MediaItem
    var playsTrailer = false

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            if playsTrailer {
                CatalogHoverTrailer(media: media).clipShape(UnevenRoundedRectangle(topLeadingRadius: 12, topTrailingRadius: 12))
            } else {
                PosterArtwork(url: media.backdropURL, cornerRadius: 10, landscape: true)
            }
            VStack(alignment: .leading, spacing: 5) {
                Text(media.title).font(.subheadline.bold()).lineLimit(2)
                Text([media.year, media.kind.singular, media.rating > 0 ? String(format: "★ %.1f", media.rating) : ""]
                    .filter { !$0.isEmpty }.joined(separator: " · "))
                    .font(.caption2).foregroundStyle(AppTheme.muted)
                if !media.overview.isEmpty { Text(media.overview).font(.caption).foregroundStyle(AppTheme.muted).lineLimit(2) }
            }.padding(.horizontal, 12).padding(.bottom, 12)
        }
        .foregroundStyle(AppTheme.foreground).background(AppTheme.panel, in: RoundedRectangle(cornerRadius: 12))
        .overlay { RoundedRectangle(cornerRadius: 12).strokeBorder(AppTheme.border, lineWidth: 1) }
        .accessibilityIdentifier("landscape-preview-\(media.key)")
    }
}

private struct CatalogHoverTrailer: View {
    let media: MediaItem
    @EnvironmentObject private var settings: SettingsStore
    @State private var trailer: URL?

    var body: some View {
        TrailerPreview(url: trailer, poster: media.backdropURL, active: true, height: 200)
            .frame(maxWidth: .infinity)
            .task(id: media.key) {
                trailer = nil
                do {
                    try await Task.sleep(for: .milliseconds(900))
                    let url = try await settings.client.trailer(media)
                    try Task.checkCancellation()
                    trailer = url
                } catch {
                    // Keep the artwork for unavailable trailers or a cancelled hover.
                }
            }
    }
}

@MainActor
enum CatalogCardLayout {
    static func isWide(_ sizeClass: UserInterfaceSizeClass?) -> Bool {
        UIDevice.current.userInterfaceIdiom == .pad && sizeClass == .regular
    }

    static func railWidth(_ sizeClass: UserInterfaceSizeClass?, media: MediaItem, ranked: Bool = false) -> CGFloat {
        if isWide(sizeClass) && media.kind != .anime { return 176 }
        return sizeClass == .regular ? 152 : 112
    }

    static func gridColumns(_ sizeClass: UserInterfaceSizeClass?, scaledMinimum: CGFloat) -> [GridItem] {
        let minimum: CGFloat = sizeClass == .regular ? 150 : 104
        let maximum: CGFloat = 220
        return [GridItem(.adaptive(minimum: max(scaledMinimum, minimum), maximum: max(maximum, scaledMinimum)), spacing: 16)]
    }
}

struct PosterRail: View {
    let title: String
    let items: [MediaItem]
    var ranked = false
    @Environment(\.horizontalSizeClass) private var sizeClass

    var body: some View {
        if !items.isEmpty {
            VStack(alignment: .leading, spacing: 10) {
                if !title.isEmpty { SectionHeading(title: title).padding(.horizontal, 16) }
                ScrollView(.horizontal) {
                    LazyHStack(alignment: .top, spacing: CatalogCardLayout.isWide(sizeClass) ? 14 : 8) {
                        ForEach(Array(items.enumerated()), id: \.element.key) { index, media in
                            PosterCard(media: media, rank: ranked ? index + 1 : nil)
                                .frame(width: CatalogCardLayout.railWidth(sizeClass, media: media, ranked: ranked))
                        }
                    }.padding(.horizontal, 16)
                }.scrollIndicators(.hidden).scrollClipDisabled()
            }
        }
    }
}

struct PosterGrid: View {
    let items: [MediaItem]
    @ScaledMetric(relativeTo: .body) private var minimumWidth: CGFloat = 104
    @Environment(\.horizontalSizeClass) private var sizeClass
    var body: some View {
        LazyVGrid(columns: CatalogCardLayout.gridColumns(sizeClass, scaledMinimum: minimumWidth), alignment: .leading, spacing: 24) {
            ForEach(items, id: \.key) { PosterCard(media: $0, roomy: true) }
        }.modifier(GridMediaPresenter())
    }
}

struct InlineError: View {
    let message: String
    let retry: () -> Void

    var body: some View {
        HStack(alignment: .top, spacing: 12) {
            Image(systemName: "exclamationmark.circle").foregroundStyle(AppTheme.accent)
            Text(message).font(.subheadline).frame(maxWidth: .infinity, alignment: .leading)
            Button("Retry", action: retry).font(.subheadline.bold()).frame(minHeight: 44)
        }
        .padding(16).background(AppTheme.panel, in: RoundedRectangle(cornerRadius: 14))
    }
}
