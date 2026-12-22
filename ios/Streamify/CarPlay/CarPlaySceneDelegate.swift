import CarPlay
import Combine
import CoreMedia
import UIKit

/// A small, system-rendered interface for the video already open on iPhone.
/// Apple grants access through the CarPlay video entitlement and vehicle policy.
@MainActor
final class CarPlaySceneDelegate: NSObject, CPTemplateApplicationSceneDelegate, CPSessionConfigurationDelegate {
    private var interfaceController: CPInterfaceController?
    private var sessionConfiguration: CPSessionConfiguration?
    private var subscription: AnyCancellable?
    private var connection: UUID?
    private var listTemplate: CPListTemplate?
    private var currentItem: CPListItem?
    private var controlItem: CPListItem?
    private var displayedOwner: UUID?
    private let playback = CarPlayPlaybackCoordinator.shared

    func templateApplicationScene(_ templateApplicationScene: CPTemplateApplicationScene,
                                  didConnect interfaceController: CPInterfaceController) {
        self.interfaceController = interfaceController
        sessionConfiguration = CPSessionConfiguration(delegate: self)
        let connection = UUID()
        self.connection = connection
        playback.carDidConnect(connection)
        let template = CPListTemplate(title: "Streamify", sections: [])
        listTemplate = template
        interfaceController.setRootTemplate(template, animated: false, completion: nil)
        subscription = playback.$snapshot.sink { [weak self] snapshot in
            self?.update(snapshot)
        }
    }

    func templateApplicationScene(_ templateApplicationScene: CPTemplateApplicationScene,
                                  didDisconnectInterfaceController interfaceController: CPInterfaceController) {
        guard self.interfaceController === interfaceController else { return }
        subscription?.cancel()
        subscription = nil
        if let connection { playback.carDidDisconnect(connection) }
        connection = nil
        self.interfaceController = nil
        sessionConfiguration = nil
        listTemplate = nil
        currentItem = nil
        controlItem = nil
        displayedOwner = nil
    }

    private var supportsVideo: Bool {
        #if compiler(>=6.3)
        if #available(iOS 26.4, *) { return sessionConfiguration?.supportsVideoPlayback == true }
        #endif
        return false
    }

    private func update(_ snapshot: CarPlayPlaybackCoordinator.Snapshot?) {
        guard let listTemplate else { return }
        guard supportsVideo else {
            showInformation("Video unavailable in this car",
                            detail: "This vehicle does not support CarPlay video.")
            return
        }
        guard let snapshot else {
            showInformation("Start a video on your iPhone",
                            detail: "Your current Streamify video will appear here. Video is available while parked in supported cars.")
            return
        }
        if displayedOwner != snapshot.owner || currentItem == nil {
            displayedOwner = snapshot.owner
            let owner = snapshot.owner
            let item = CPListItem(text: snapshot.title, detailText: "Watch current video",
                                  image: UIImage(systemName: "play.rectangle"))
            item.handler = { [weak self] _, completion in
                defer { completion() }
                guard let self, self.supportsVideo else { return }
                self.playback.play(owner: owner, fromCar: true)
            }
            let control = CPListItem(text: "Pause", detailText: nil, image: UIImage(systemName: "pause.fill"))
            control.handler = { [weak self] _, completion in
                defer { completion() }
                guard let self, let current = self.playback.snapshot, current.owner == owner else { return }
                if current.isPlaying { self.playback.pause(owner: owner, fromCar: true) }
                else { self.playback.play(owner: owner, fromCar: true) }
            }
            let nowPlaying = CPListItem(text: "Now playing", detailText: "Playback controls",
                                        image: UIImage(systemName: "playpause"))
            nowPlaying.handler = { [weak self] _, completion in
                self?.interfaceController?.pushTemplate(CPNowPlayingTemplate.shared, animated: true, completion: nil)
                completion()
            }
            currentItem = item
            controlItem = control
            listTemplate.updateSections([CPListSection(items: [item, control, nowPlaying])])
        }
        currentItem?.setText(snapshot.title)
        currentItem?.setDetailText(snapshot.isReady ? "Watch current video" : "Loading on iPhone…")
        currentItem?.isEnabled = snapshot.isReady
        controlItem?.setText(snapshot.isPlaying ? "Pause" : "Play")
        controlItem?.setImage(UIImage(systemName: snapshot.isPlaying ? "pause.fill" : "play.fill"))
        controlItem?.isEnabled = snapshot.isReady
        #if compiler(>=6.3)
        if #available(iOS 26.4, *) {
            // The system owns video availability (including driving lockout).
            // The handler controls our existing player; do not also issue an
            // automatic playback action or a second player could be started.
            currentItem?.playbackConfiguration = CPPlaybackConfiguration(
                preferredPresentation: .video, playbackAction: .none,
                elapsedTime: CMTime(seconds: snapshot.elapsedTime, preferredTimescale: 600),
                duration: CMTime(seconds: snapshot.duration, preferredTimescale: 600))
        }
        #endif
    }

    private func showInformation(_ text: String, detail: String) {
        displayedOwner = nil
        currentItem = nil
        controlItem = nil
        let item = CPListItem(text: text, detailText: detail)
        item.isEnabled = false
        listTemplate?.updateSections([CPListSection(items: [item])])
    }
}
