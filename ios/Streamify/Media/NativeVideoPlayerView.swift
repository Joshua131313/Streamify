import SwiftUI
import AVKit
import AVFoundation

/// AVKit owns the standard video controls; the shared playback coordinator
/// owns Now Playing metadata and remote commands for this same player.
@MainActor
struct NativeVideoPlayerView: UIViewControllerRepresentable {
    let player: AVPlayer?

    func makeUIViewController(context: Context) -> AVPlayerViewController {
        let controller = AVPlayerViewController()
        controller.updatesNowPlayingInfoCenter = false
        controller.showsPlaybackControls = true
        controller.allowsPictureInPicturePlayback = true
        controller.player = player
        return controller
    }

    func updateUIViewController(_ controller: AVPlayerViewController, context: Context) {
        if controller.player !== player { controller.player = player }
    }

    static func dismantleUIViewController(_ controller: AVPlayerViewController, coordinator: ()) {
        // The playback model controls pause/teardown. Detaching the surface
        // must not create a second owner or unexpectedly resume playback.
        controller.player = nil
    }
}
