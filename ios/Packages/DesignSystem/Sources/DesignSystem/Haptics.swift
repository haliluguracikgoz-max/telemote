import Foundation

#if os(iOS)
import UIKit
#endif

/// The feel of a press or of an outcome. Pure data, unit tested on Linux; `HapticEngine` plays it.
public enum HapticPattern: Hashable, Sendable, CaseIterable {
    /// An ordinary remote key or button: a crisp, light tap.
    case keyPress
    /// A prominent key (power, OK) or a primary button: a firmer tap.
    case firmPress
    /// A choice changed (a toggle, the number pad switch).
    case selection
    /// Something the user waited for worked (paired, the TV woke up).
    case success
    /// Attention without a failure (reconnecting, limited mode).
    case warning
    /// A command failed. Always paired with an inline toast that says what happened.
    case error

    /// How the pattern is produced.
    public var feedback: HapticFeedback {
        switch self {
        case .keyPress: .impact(.rigid, intensity: Tokens.Haptics.medium)
        case .firmPress: .impact(.medium, intensity: Tokens.Haptics.strong)
        case .selection: .selection
        case .success: .notification(.success)
        case .warning: .notification(.warning)
        case .error: .notification(.error)
        }
    }
}

/// One haptic event, independent of the platform.
public enum HapticFeedback: Hashable, Sendable {
    /// An impact with a style and an intensity from 0 to 1.
    case impact(HapticImpactStyle, intensity: Double)
    /// A selection tick.
    case selection
    /// A success, warning or error notification.
    case notification(HapticNotificationType)
}

/// Impact styles (the same names as `UIImpactFeedbackGenerator.FeedbackStyle`).
public enum HapticImpactStyle: Hashable, Sendable, CaseIterable {
    case light
    case medium
    case heavy
    case soft
    case rigid
}

/// Notification types (the same names as `UINotificationFeedbackGenerator.FeedbackType`).
public enum HapticNotificationType: Hashable, Sendable, CaseIterable {
    case success
    case warning
    case error
}

/// Plays `HapticPattern`s with prepared generators, so a press is felt the moment a finger lands.
///
/// Call `prepare()` when a screen with controls appears; every `play(_:)` prepares its generator
/// again for the next press. Errors use `UINotificationFeedbackGenerator`. Where there is no
/// Taptic Engine (Linux, macOS) playing does nothing.
@MainActor
public final class HapticEngine {
    /// The engine every control uses.
    public static let shared = HapticEngine()

    /// Turns every haptic off (a later user setting). The system "System Haptics" switch also applies.
    public var isEnabled = true

    /// Scales impact intensities, from 0 to 1 (a later haptic-strength setting).
    public var intensityScale: Double = 1 {
        didSet { intensityScale = min(max(intensityScale, 0), 1) }
    }

    /// The last pattern played, for tests and diagnostics.
    public private(set) var lastPattern: HapticPattern?

    #if os(iOS)
    private var impactGenerators: [HapticImpactStyle: UIImpactFeedbackGenerator] = [:]
    private let selectionGenerator = UISelectionFeedbackGenerator()
    private let notificationGenerator = UINotificationFeedbackGenerator()
    #endif

    public init() {}

    /// Wakes the Taptic Engine for the patterns controls use most: key presses and errors.
    public func prepare() {
        #if os(iOS)
        for case .impact(let style, _) in [HapticPattern.keyPress, .firmPress].map(\.feedback) {
            impactGenerator(for: style).prepare()
        }
        selectionGenerator.prepare()
        notificationGenerator.prepare()
        #endif
    }

    /// Plays `pattern` now. Call it synchronously in the touch handler, before any `await`.
    public func play(_ pattern: HapticPattern) {
        guard isEnabled else { return }
        lastPattern = pattern
        #if os(iOS)
        switch pattern.feedback {
        case .impact(let style, let intensity):
            let generator = impactGenerator(for: style)
            generator.impactOccurred(intensity: CGFloat(min(max(intensity * intensityScale, 0), 1)))
            generator.prepare()
        case .selection:
            selectionGenerator.selectionChanged()
            selectionGenerator.prepare()
        case .notification(let type):
            notificationGenerator.notificationOccurred(type.feedbackType)
            notificationGenerator.prepare()
        }
        #endif
    }

    #if os(iOS)
    private func impactGenerator(for style: HapticImpactStyle) -> UIImpactFeedbackGenerator {
        if let generator = impactGenerators[style] {
            return generator
        }
        let generator = UIImpactFeedbackGenerator(style: style.feedbackStyle)
        impactGenerators[style] = generator
        return generator
    }
    #endif
}

#if os(iOS)
private extension HapticImpactStyle {
    var feedbackStyle: UIImpactFeedbackGenerator.FeedbackStyle {
        switch self {
        case .light: .light
        case .medium: .medium
        case .heavy: .heavy
        case .soft: .soft
        case .rigid: .rigid
        }
    }
}

private extension HapticNotificationType {
    var feedbackType: UINotificationFeedbackGenerator.FeedbackType {
        switch self {
        case .success: .success
        case .warning: .warning
        case .error: .error
        }
    }
}
#endif
