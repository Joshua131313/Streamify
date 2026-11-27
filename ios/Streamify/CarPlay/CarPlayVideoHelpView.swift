import SwiftUI

/// The route picker is the system's capability check. A car's audio route is
/// never treated as evidence that its display accepts AirPlay video.
struct CarPlayVideoHelpView: View {
    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 24) {
                Image(systemName: "car.side").font(.system(size: 40)).accessibilityHidden(true)
                Text("Watch while parked").font(.title2.bold())
                Text("Connect your iPhone to CarPlay, park your car, and start a video in Streamify. Tap AirPlay in the player and choose your car’s display.")
                    .foregroundStyle(AppTheme.muted)
                HStack(spacing: 16) {
                    VStack(alignment: .leading, spacing: 4) {
                        Text("Choose a display").font(.headline)
                        Text("Use the video display, not just the car’s audio output.").font(.subheadline).foregroundStyle(AppTheme.muted)
                    }
                    Spacer(minLength: 0)
                    AirPlayButton().frame(width: 48, height: 48).accessibilityLabel("Choose AirPlay video display")
                }.padding(16).background(AppTheme.panel, in: RoundedRectangle(cornerRadius: 16))
                VStack(alignment: .leading, spacing: 12) {
                    Text("Only hearing audio?").font(.headline)
                    Text("Your car must support AirPlay video in CarPlay. If its display isn’t listed, check your vehicle’s software and manufacturer support. Streamify can’t turn an audio-only connection into a video display.")
                    Text("Some video providers don’t support AirPlay. Try another source or a downloaded video. The car controls when video is available and can switch playback to audio only.")
                }.font(.subheadline).foregroundStyle(AppTheme.muted)
            }.padding(24).frame(maxWidth: 620, alignment: .leading).frame(maxWidth: .infinity)
        }
        .background(AppTheme.canvas).foregroundStyle(AppTheme.foreground)
        .navigationTitle("CarPlay video").navigationBarTitleDisplayMode(.inline)
        .accessibilityIdentifier("carplay-video-help")
    }
}
