import AVFoundation
import Combine
import MediaPlayer

/// Shares only the video already open on the phone. It does not own a player,
/// resolve sources, or decide whether a vehicle currently permits video.
@MainActor
final class CarPlayPlaybackCoordinator: ObservableObject {
    struct Snapshot: Equatable {
        let owner: UUID
        let title: String
        let elapsedTime: Double
        let duration: Double
        let isPlaying: Bool
        let isReady: Bool
    }

    static let shared = CarPlayPlaybackCoordinator()
    @Published private(set) var snapshot: Snapshot?

    private weak var player: AVPlayer?
    private var owner: UUID?
    private var title = "Streamify"
    private var onPlay: (() -> Void)?
    private var onPause: (() -> Void)?
    private var timer: Timer?
    private var remoteTargets: [(MPRemoteCommand, Any)] = []
    private var carConnection: UUID?
    private var controlledFromCar = false

    func attach(player: AVPlayer, title: String, owner: UUID,
                onPlay: (() -> Void)? = nil, onPause: (() -> Void)? = nil) {
        clearRegistration()
        self.player = player
        self.owner = owner
        self.title = title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? "Streamify" : title
        self.onPlay = onPlay
        self.onPause = onPause
        controlledFromCar = false
        installRemoteCommands(owner: owner)
        let timer = Timer(timeInterval: 1, repeats: true) { [weak self] _ in
            Task { @MainActor [weak self] in self?.refresh() }
        }
        self.timer = timer
        RunLoop.main.add(timer, forMode: .common)
        refresh()
    }

    func updateTitle(_ title: String, owner: UUID) {
        guard self.owner == owner else { return }
        self.title = title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? "Streamify" : title
        refresh()
    }

    /// Call before the phone closes, changes sources, or tears down its player.
    /// A late close from an older player cannot disconnect the current video.
    func detach(owner: UUID) {
        guard self.owner == owner else { return }
        clearRegistration()
    }

    func carDidConnect(_ connection: UUID) {
        carConnection = connection
        controlledFromCar = false
        refresh()
    }

    func carDidDisconnect(_ connection: UUID) {
        guard carConnection == connection else { return }
        // Do not unexpectedly continue a car-started video through the phone's
        // speaker after disconnecting. Ordinary phone playback is unaffected.
        if controlledFromCar {
            if let onPause { onPause() } else { player?.pause() }
        }
        controlledFromCar = false
        carConnection = nil
        refresh()
    }

    /// CarPlay may suppress video while preserving its audio session. This is
    /// ownership information, not a claim that the car is parked or permits video.
    func isCarPlaybackActive(owner: UUID) -> Bool {
        self.owner == owner && carConnection != nil && controlledFromCar && player?.currentItem != nil
    }

    @discardableResult
    func play(owner: UUID, fromCar: Bool = false) -> Bool {
        guard self.owner == owner, let player, let item = player.currentItem,
              item.status == .readyToPlay else { return false }
        if fromCar { controlledFromCar = true }
        if let onPlay {
            onPlay()
        } else if item.duration.seconds.isFinite, item.duration.seconds > 0,
                  player.currentTime().seconds >= item.duration.seconds - 0.1 {
            player.seek(to: .zero) { [weak self, weak player] completed in
                Task { @MainActor [weak self, weak player] in
                    guard completed, let self, self.owner == owner, self.player === player else { return }
                    player?.play()
                    self.refresh()
                }
            }
        } else {
            player.play()
        }
        refresh()
        return true
    }

    @discardableResult
    func pause(owner: UUID, fromCar: Bool = false) -> Bool {
        guard self.owner == owner, let player, player.currentItem != nil else { return false }
        if fromCar { controlledFromCar = true }
        if let onPause { onPause() } else { player.pause() }
        refresh()
        return true
    }

    private func refresh() {
        guard let owner, let player, let item = player.currentItem else {
            clearRegistration()
            return
        }
        let position = player.currentTime().seconds
        let duration = item.duration.seconds
        let next = Snapshot(owner: owner, title: title,
                            elapsedTime: position.isFinite ? max(0, position) : 0,
                            duration: duration.isFinite ? max(0, duration) : 0,
                            isPlaying: player.timeControlStatus != .paused,
                            isReady: item.status == .readyToPlay)
        if snapshot != next { snapshot = next }
        var info: [String: Any] = [
            MPMediaItemPropertyTitle: next.title,
            MPNowPlayingInfoPropertyMediaType: MPNowPlayingInfoMediaType.video.rawValue,
            MPNowPlayingInfoPropertyElapsedPlaybackTime: next.elapsedTime,
            MPNowPlayingInfoPropertyPlaybackRate: next.isPlaying ? Double(player.rate) : 0,
            MPNowPlayingInfoPropertyDefaultPlaybackRate: 1.0,
            MPNowPlayingInfoPropertyExternalContentIdentifier: owner.uuidString
        ]
        if next.duration > 0 { info[MPMediaItemPropertyPlaybackDuration] = next.duration }
        MPNowPlayingInfoCenter.default().nowPlayingInfo = info
    }

    private func clearRegistration() {
        timer?.invalidate()
        timer = nil
        for (command, target) in remoteTargets { command.removeTarget(target) }
        remoteTargets.removeAll()
        // Never clear metadata that a different playback owner has published.
        let center = MPNowPlayingInfoCenter.default()
        if let owner, center.nowPlayingInfo?[MPNowPlayingInfoPropertyExternalContentIdentifier] as? String == owner.uuidString {
            center.nowPlayingInfo = nil
        }
        owner = nil
        player = nil
        onPlay = nil
        onPause = nil
        controlledFromCar = false
        if snapshot != nil { snapshot = nil }
    }

    private func installRemoteCommands(owner: UUID) {
        let center = MPRemoteCommandCenter.shared()
        register(center.playCommand) { [weak self] in
            self?.play(owner: owner, fromCar: self?.carConnection != nil) == true
        }
        register(center.pauseCommand) { [weak self] in
            self?.pause(owner: owner, fromCar: self?.carConnection != nil) == true
        }
        register(center.togglePlayPauseCommand) { [weak self] in
            guard let self, self.owner == owner else { return false }
            return self.player?.timeControlStatus == .paused
                ? self.play(owner: owner, fromCar: self.carConnection != nil)
                : self.pause(owner: owner, fromCar: self.carConnection != nil)
        }
    }

    private func register(_ command: MPRemoteCommand, action: @escaping @MainActor () -> Bool) {
        let token = command.addTarget { _ in
            if Thread.isMainThread {
                return MainActor.assumeIsolated { action() ? .success : .noSuchContent }
            }
            return DispatchQueue.main.sync {
                MainActor.assumeIsolated { action() ? .success : .noSuchContent }
            }
        }
        remoteTargets.append((command, token))
    }
}
