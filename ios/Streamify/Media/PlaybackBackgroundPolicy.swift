/// Losing foreground focus is not the same as leaving the app. Route pickers
/// and other system presentations may make the scene inactive during handoff.
/// Once backgrounded, only an active external video route or an app-owned
/// background session (for example PiP) should keep this player running.
enum PlaybackBackgroundPolicy {
    static func shouldPause(isInBackground: Bool, externalVideoActive: Bool,
                            preservingPlayback: Bool = false) -> Bool {
        isInBackground && !externalVideoActive && !preservingPlayback
    }
}
