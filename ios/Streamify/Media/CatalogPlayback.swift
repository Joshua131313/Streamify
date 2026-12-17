import SwiftUI

/// State owned by the catalog screen. The same canvas plays either this source or a download.
struct CatalogPlayback {
    let source: StreamifyPlayerAPI.Source
    let media: MediaItem
    let season: Int
    let episode: Int
    let resume: Double
    let providerLabel: String
    let episodesOpen: Bool
    let onProgress: (Double, Double) -> Void
    let onFailure: () -> Void
    let onStarted: () -> Void
    let onSwitch: (String, Bool) -> Void
    let onEpisodes: () -> Void
    let onNext: (() -> Void)?

    var title: String {
        media.kind == .tv ? "\(media.title) · S\(season) E\(episode)" : media.title
    }
}

struct CatalogSourcePanel: View {
    let playback: CatalogPlayback
    let qualities: [Int]
    let quality: Int
    let selectQuality: (Int) -> Void
    let change: (String, Bool) -> Void
    @EnvironmentObject private var settings: SettingsStore

    var body: some View {
        List {
            Section("Quality") {
                ForEach([0] + qualities, id: \.self) { height in
                    Button { selectQuality(height) } label: {
                        option(height == 0 ? "Auto" : "\(height)p", selected: height == quality)
                    }.accessibilityIdentifier("catalog-quality-\(height)")
                }
            }
            Section("Streamify player") {
                ForEach(settings.servers.filter { StreamifyPlayerAPI.providers.contains($0.id) }) { server in
                    Button { change(server.id, false) } label: {
                        option(server.label, selected: playback.source.provider == server.id)
                    }.accessibilityIdentifier("catalog-source-\(server.id)")
                }
                Button { change(playback.source.provider, false) } label: {
                    Label("Reload player", systemImage: "arrow.clockwise").frame(minHeight: 44)
                }
            }
            Section {
                Button { change(playback.source.provider, true) } label: {
                    Label("Original player", systemImage: "play.rectangle").frame(minHeight: 44)
                }.accessibilityIdentifier("catalog-original")
                Menu("Other providers") {
                    ForEach(settings.servers.filter { !StreamifyPlayerAPI.providers.contains($0.id) }) { server in
                        Button(server.label) { change(server.id, true) }
                    }
                }.frame(minHeight: 44)
            }
            Section {
                MediaDownloadButton(media: playback.media, season: playback.season, episode: playback.episode)
            }
        }
    }

    private func option(_ title: String, selected: Bool) -> some View {
        HStack {
            Text(title)
            Spacer()
            if selected { Image(systemName: "checkmark") }
        }.frame(minHeight: 44).accessibilityAddTraits(selected ? .isSelected : [])
    }
}

/// Accumulate foreground playback time only. A suspended task cannot advance the clock.
struct EpisodeCountdown {
    static let seconds: Double = 5
    private(set) var elapsed: Double = 0
    var fraction: Double { elapsed / Self.seconds }

    mutating func tick(_ delta: Double, active: Bool) -> Bool {
        guard active, delta.isFinite, delta > 0, elapsed < Self.seconds else { return false }
        elapsed = min(Self.seconds, elapsed + delta)
        return elapsed >= Self.seconds
    }
}

struct EpisodeAdvanceButton: View {
    let running: Bool
    @Binding var cancelled: Bool
    let action: () -> Void
    @State private var clock = EpisodeCountdown()
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        Button(action: action) {
            HStack(spacing: 9) {
                Image(systemName: "forward.end.fill")
                Text("Next episode")
                if !cancelled {
                    Text("\(Int(ceil(EpisodeCountdown.seconds - clock.elapsed)))")
                        .monospacedDigit().frame(width: 13)
                }
            }
            .font(.subheadline.weight(.semibold)).foregroundStyle(.white)
            .padding(.horizontal, 16).frame(minHeight: 46)
            .background(alignment: .leading) {
                Color(white: 0.14)
                    .overlay(alignment: .leading) {
                        if !cancelled && !reduceMotion {
                            GeometryReader { geo in
                                Color.white.opacity(0.21).frame(width: geo.size.width * clock.fraction)
                            }
                        }
                    }
            }
            .clipShape(RoundedRectangle(cornerRadius: 12))
        }
        .accessibilityIdentifier("catalog-next-prompt")
        .task(id: running && !cancelled) {
            guard running, !cancelled else { return }
            var last = ProcessInfo.processInfo.systemUptime
            while !Task.isCancelled {
                do { try await Task.sleep(for: .milliseconds(100)) } catch { return }
                guard !Task.isCancelled, !cancelled else { return }
                let now = ProcessInfo.processInfo.systemUptime
                if clock.tick(min(0.25, now - last), active: running) {
                    action()
                    return
                }
                last = now
            }
        }
    }
}
