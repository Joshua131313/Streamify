import SwiftUI
import UIKit

enum CatalogPlayerChromePolicy {
    static let idleSeconds: TimeInterval = 3

    static func canHide(playing: Bool?, loaded: Bool, error: Bool, interacting: Bool,
                        panelOpen: Bool, voiceOver: Bool, sceneActive: Bool) -> Bool {
        playing == true && loaded && !error && !interacting && !panelOpen && !voiceOver && sceneActive
    }
}

/// This marker observes touches in its own presentation without recognizing a
/// competing gesture. WebKit and AVKit retain their original control actions.
@MainActor
final class CatalogPlayerInteractionScope: ObservableObject {
    weak var marker: UIView?

    var hasPresentedControls: Bool { owner?.presentedViewController != nil }

    private var owner: UIViewController? {
        var responder: UIResponder? = marker
        while let current = responder {
            if let controller = current as? UIViewController { return controller }
            responder = current.next
        }
        return nil
    }

    func contains(_ touch: UITouch) -> Bool {
        guard let marker, let window = marker.window, let owner, owner.presentedViewController == nil,
              touch.view?.window === window, window.isKeyWindow, !window.isHidden,
              marker.bounds.contains(touch.location(in: marker)) else { return false }
        var view: UIView? = marker
        while let current = view {
            if current.isHidden || current.alpha < 0.01 { return false }
            view = current.superview
        }
        var responder: UIResponder? = touch.view
        while let current = responder {
            if current === owner { return true }
            responder = current.next
        }
        return false
    }
}

@MainActor
struct CatalogPlayerInteractionObserver: UIViewRepresentable {
    let scope: CatalogPlayerInteractionScope
    let onInteraction: (Bool) -> Void

    func makeCoordinator() -> Coordinator { Coordinator(self) }
    func makeUIView(context: Context) -> Marker {
        let marker = Marker()
        marker.isUserInteractionEnabled = false
        scope.marker = marker
        context.coordinator.marker = marker
        marker.moved = { [weak coordinator = context.coordinator] in coordinator?.attach() }
        return marker
    }
    func updateUIView(_ marker: Marker, context: Context) {
        scope.marker = marker; context.coordinator.parent = self; context.coordinator.attach()
    }
    static func dismantleUIView(_ marker: Marker, coordinator: Coordinator) {
        marker.moved = nil; coordinator.detach(); coordinator.parent.scope.marker = nil
    }

    final class Marker: UIView {
        var moved: (() -> Void)?
        override func didMoveToWindow() { super.didMoveToWindow(); moved?() }
    }

    final class Coordinator: NSObject, UIGestureRecognizerDelegate {
        var parent: CatalogPlayerInteractionObserver
        weak var marker: Marker?
        private weak var window: UIWindow?
        lazy var observer: PassiveTouches = {
            let observer = PassiveTouches()
            observer.delegate = self
            observer.cancelsTouchesInView = false
            observer.delaysTouchesBegan = false
            observer.delaysTouchesEnded = false
            observer.onActivity = { [weak self] active in self?.parent.onInteraction(active) }
            return observer
        }()
        init(_ parent: CatalogPlayerInteractionObserver) { self.parent = parent }
        func attach() {
            let next = marker?.window
            guard window !== next else { return }
            detach(); window = next; next?.addGestureRecognizer(observer)
        }
        func detach() { window?.removeGestureRecognizer(observer); window = nil }
        func gestureRecognizer(_ gestureRecognizer: UIGestureRecognizer, shouldReceive touch: UITouch) -> Bool {
            parent.scope.contains(touch)
        }
        func gestureRecognizer(_ gestureRecognizer: UIGestureRecognizer,
                               shouldRecognizeSimultaneouslyWith otherGestureRecognizer: UIGestureRecognizer) -> Bool { true }
    }

    final class PassiveTouches: UIGestureRecognizer {
        var onActivity: ((Bool) -> Void)?
        override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent) { onActivity?(true) }
        override func touchesMoved(_ touches: Set<UITouch>, with event: UIEvent) { onActivity?(true) }
        override func touchesEnded(_ touches: Set<UITouch>, with event: UIEvent) { onActivity?(false); state = .failed }
        override func touchesCancelled(_ touches: Set<UITouch>, with event: UIEvent) { onActivity?(false); state = .failed }
        override func reset() { super.reset(); onActivity?(false) }
        override func canPrevent(_ preventedGestureRecognizer: UIGestureRecognizer) -> Bool { false }
        override func canBePrevented(by preventingGestureRecognizer: UIGestureRecognizer) -> Bool { false }
    }
}
