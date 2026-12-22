import SwiftUI

/// Native Button retains activation, cancellation, disabled and accessibility
/// behavior. Feedback happens once on activation, never while holding or scrolling.
struct HapticCardButtonStyle: PrimitiveButtonStyle {
    var cornerRadius: CGFloat = 12
    var preservesContextMenuSource = false
    func makeBody(configuration: Configuration) -> some View {
        Button(role: configuration.role) {
            AppHaptics.tap()
            configuration.trigger()
        } label: { configuration.label }
            .buttonStyle(CardPressedButtonStyle(cornerRadius: cornerRadius, preservesContextMenuSource: preservesContextMenuSource))
    }
}

/// Native menu sources stay geometrically stable while UIKit decides whether a
/// press is a tap or a hold and lifts its preview. Other cards can scale on press.
struct CardPressedButtonStyle: ButtonStyle {
    let cornerRadius: CGFloat
    var preservesContextMenuSource = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.isEnabled) private var enabled
    @State private var hovering = false
    @ViewBuilder
    func makeBody(configuration: Configuration) -> some View {
        let pressed = configuration.isPressed && enabled
        let content = configuration.label
            .overlay {
                RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                    .fill(Color.white.opacity(pressed ? 0.10 : (hovering && enabled ? 0.05 : 0)))
                    .overlay {
                        RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                            .strokeBorder(Color.white.opacity(pressed ? 0.23 : (hovering && enabled ? 0.18 : 0)), lineWidth: 1)
                    }
                    .allowsHitTesting(false).accessibilityHidden(true)
            }
            .contentShape(.hoverEffect, RoundedRectangle(cornerRadius: cornerRadius, style: .continuous))
            .hoverEffect(reduceMotion || preservesContextMenuSource ? .highlight : .lift, isEnabled: enabled)
            .onHover { hovering = $0 }
            .onDisappear { hovering = false }
            .animation(reduceMotion ? nil : .easeOut(duration: 0.16), value: hovering)
            .animation(reduceMotion ? nil : .easeOut(duration: pressed ? 0.08 : 0.18), value: pressed)
        if preservesContextMenuSource {
            // Only paint changes during the hold. Keep the source's transform,
            // compositing effects and shadow unchanged through menu dismissal.
            // The system context menu supplies the card's lift animation.
            content.shadow(color: .black.opacity(0.12), radius: 5, x: 0, y: 3)
        } else {
            content
                .scaleEffect(pressed && !reduceMotion ? 0.975 : 1)
                .brightness(pressed ? -0.025 : 0)
                .shadow(color: .black.opacity(pressed ? 0.06 : 0.12), radius: pressed ? 2 : 5, x: 0, y: pressed ? 1 : 3)
                .animation(reduceMotion ? nil : .spring(response: 0.24, dampingFraction: 0.82), value: pressed)
        }
    }
}

extension View {
    /// A paint-only edge and ambient shadow; existing sizing, clipping, touch
    /// bounds and accessibility remain owned by the card itself.
    func streamifyCardDepth(cornerRadius: CGFloat = 12) -> some View {
        overlay {
            RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                .strokeBorder(LinearGradient(colors: [.white.opacity(0.1), .black.opacity(0.06)],
                    startPoint: .top, endPoint: .bottom), lineWidth: 0.7)
                .allowsHitTesting(false).accessibilityHidden(true)
        }
        .shadow(color: .black.opacity(0.08), radius: 5, x: 0, y: 3)
    }
}

/// Shared touch feedback for custom controls. No gesture recognizer is added:
/// Button continues to own scrolling cancellation, menus and activation.
struct ControlInteractionFeedback: ViewModifier {
    let pressed: Bool
    var cornerRadius: CGFloat = 12
    @Environment(\.isEnabled) private var enabled
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    func body(content: Content) -> some View {
        content
            .contentShape(.hoverEffect, RoundedRectangle(cornerRadius: cornerRadius, style: .continuous))
            .hoverEffect(.highlight, isEnabled: enabled)
            .scaleEffect(enabled && pressed && !reduceMotion ? 0.98 : 1)
            .opacity(enabled && pressed ? 0.82 : 1)
            .animation(reduceMotion ? nil : .easeOut(duration: pressed ? 0.08 : 0.16), value: pressed)
    }
}

struct InteractivePlainButtonStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label.modifier(ControlInteractionFeedback(pressed: configuration.isPressed))
    }
}
