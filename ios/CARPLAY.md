# Parked video and CarPlay

Streamify supports two different paths. Neither overrides the vehicle's video policy.

- **AirPlay from iPhone:** Start a compatible source or downloaded video, tap AirPlay, and select the vehicle's video display. This does not require a CarPlay app entitlement. An audio-only CarPlay connection is not a video display. Embedded providers control whether their video can use AirPlay.
- **CarPlay interface:** System templates show the currently open native video, Play/Pause, and Now Playing. Choose content on the phone first. This is not a catalog browser, and embedded web players are not registered as native videos. Apple must approve the CarPlay video entitlement before the icon appears.

Native movie and offline players retain active external video when the phone backgrounds; ordinary local playback still pauses. Temporary inactive transitions (including the route picker) do not pause. Explicitly closing the player still stops playback. Car-controlled playback respects system audio-only fallback and stops on car disconnection. Ownership checks prevent stale players or commands from controlling a replacement session.

## Enable the CarPlay icon after Apple approval

1. Request the **CarPlay video** entitlement at https://developer.apple.com/contact/carplay for app `com.streamify.app`, Apple Developer team `FFKVRZ37V7`.
2. After approval, enable the capability on that App ID and regenerate its App Store distribution provisioning profile using the existing distribution certificate. The widget does not need this capability.
3. Replace only the encrypted `IOS_PROFILE_BASE64` secret with the new main app profile. Keep signing material out of source control.
4. Run the existing TestFlight workflow with a new build number. `testflight_signing.py` adds the committed video-only entitlements only when the validated app profile grants boolean `com.apple.developer.carplay-video = true`. Missing approval leaves the ordinary iPhone/iPad build installable.

The scene checks `CPSessionConfiguration.supportsVideoPlayback`; this identifies capability, not permission to render video at that moment. iOS and the vehicle enforce parked-video availability. No private APIs, mirroring windows, or alternate navigation entitlements are used.

The existing distribution profile was checked on November 26, 2026 and **does not grant CarPlay video**. Thus the interface cannot yet be enabled in the signed build. Apple's approval is an external prerequisite, not something the app can grant itself.

## Entitlement request draft

App: Streamify Movies & Sports (installed name Streamify), App Store Connect ID 6836655981.

Category: Video. Streamify is an iPhone/iPad media player. The proposed CarPlay interface presents the currently selected native video using Apple's list and Now Playing templates, with play/pause controls and AirPlay video presentation. Users select content on their iPhone; the app does not display arbitrary web pages on the vehicle screen. The system and vehicle determine when video is allowed and may switch to audio-only playback. The app does not bypass these restrictions.

Complete any organization, distribution, or content-rights questions from the account holder's actual information. This draft has not been submitted to Apple.

## Verification

Run the `ios-check.yml` workflow with `scope=carplay-video` for simulator compilation, coordinator ownership tests, background policy tests, native offline playback and phone player flow checks. The signing script also has a dedicated Python test suite covering approval gating.

After approval, use Apple's CarPlay Simulator with video support enabled, then a supported physical vehicle: verify phone-selected video, play/pause, lock/unlock, stream changes, closing the player, disconnection, and the system's audio-only transition. Repeat with a vehicle that does not support video; Streamify must not claim it can display video there. A simulator pass alone does not establish Mercedes compatibility.

Official references: [CarPlay setup](https://developer.apple.com/documentation/carplay/preparing-your-ios-app-for-carplay-development), [Apple's video introduction](https://developer.apple.com/videos/play/wwdc2026/212/), [vehicle capability](https://developer.apple.com/documentation/carplay/cpsessionconfiguration/supportsvideoplayback).
