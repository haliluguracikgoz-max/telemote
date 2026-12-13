import DesignSystem
import SwiftUI

/// A drawn TV whose screen shows what happens at each pairing step, from shapes and SF Symbols
/// only, with no brand marks. Decorative: VoiceOver skips it, the step's text says the same.
struct PairingIllustration: View {
    enum Scene: Hashable {
        /// Waves while the phone reaches the TV.
        case connecting
        /// A dialog with its accept button highlighted, and the TV remote.
        case prompt
        /// A code of `length` characters on the screen.
        case code(length: Int)
        case success
        case problem
        /// A settings gear and the TV remote: the fix is a setting on the TV (Roku Limited mode).
        case settings
        /// A screen that is off.
        case stopped
    }

    private let scene: Scene

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    init(scene: Scene) {
        self.scene = scene
    }

    var body: some View {
        let width: CGFloat = dynamicTypeSize.isAccessibilitySize ? 168 : 232
        VStack(spacing: 0) {
            screen
                .frame(width: width, height: width * 9 / 16)
            stand(width: width)
        }
        .overlay(alignment: .bottomTrailing) {
            if showsRemote {
                remote
            }
        }
        .padding(.top, Tokens.Spacing.sm)
        .animation(reduceMotion ? nil : .easeInOut(duration: Tokens.Motion.normal), value: scene)
        .accessibilityHidden(true)
    }

    // MARK: - TV

    /// The bezel and the screen. A TV screen is dark in any appearance, so the screen uses the
    /// bright dark-mode colors.
    @ViewBuilder
    private var screen: some View {
        let bezel = RoundedRectangle(cornerRadius: 12, style: .continuous)
        let panel = RoundedRectangle(cornerRadius: 7, style: .continuous)
        bezel
            .fill(Tokens.Color.tvBezel.color)
            .overlay {
                panel
                    .fill(screenFill)
                    .overlay {
                        screenContent
                            .padding(Tokens.Spacing.md)
                    }
                    .clipShape(panel)
                    .environment(\.colorScheme, .dark)
                    .padding(6)
            }
            .shadow(color: Tokens.Color.shadow.color, radius: 16, y: 8)
    }

    private var screenFill: AnyShapeStyle {
        if scene == .stopped {
            return AnyShapeStyle(Tokens.Color.tvScreenOff.color)
        }
        return AnyShapeStyle(
            LinearGradient(
                colors: [Tokens.Color.brandIndigo.color, Tokens.Color.brandMidnight.color],
                startPoint: .topLeading,
                endPoint: .bottomTrailing
            )
        )
    }

    private func stand(width: CGFloat) -> some View {
        VStack(spacing: 0) {
            Rectangle()
                .fill(Tokens.Color.tvBezel.color)
                .frame(width: width * 0.06, height: width * 0.07)
            Capsule()
                .fill(Tokens.Color.tvBezel.color)
                .frame(width: width * 0.36, height: max(4, width * 0.025))
        }
    }

    // MARK: - Screen content

    @ViewBuilder
    private var screenContent: some View {
        switch scene {
        case .connecting:
            Image(systemName: "wifi")
                .font(.system(size: 34, weight: .semibold))
                .foregroundStyle(Tokens.Color.brandTeal.color)
                .symbolEffect(.variableColor.iterative, options: .repeating, isActive: !reduceMotion)
                .accessibilityHidden(true)
        case .prompt:
            promptDialog
        case .code(let length):
            codeBoxes(length: length)
        case .success:
            symbol("checkmark.circle.fill", color: Tokens.Color.success.color)
        case .problem:
            symbol("exclamationmark.triangle.fill", color: Tokens.Color.warning.color)
        case .settings:
            symbol("gearshape.fill", color: Tokens.Color.textPrimary.color)
        case .stopped:
            Circle()
                .fill(Tokens.Color.tvStandbyLight.color)
                .frame(width: 5, height: 5)
                .frame(maxHeight: .infinity, alignment: .bottom)
        }
    }

    /// A TV dialog: a title, a line of text, the highlighted button to accept and another button.
    private var promptDialog: some View {
        VStack(spacing: 6) {
            Capsule()
                .fill(Tokens.Color.textPrimary.color.opacity(0.9))
                .frame(width: 64, height: 6)
            Capsule()
                .fill(Tokens.Color.textPrimary.color.opacity(0.4))
                .frame(width: 92, height: 4)
            HStack(spacing: 8) {
                Capsule()
                    .fill(Tokens.Color.brandTeal.color)
                    .frame(width: 40, height: 14)
                    .padding(3)
                    .overlay {
                        Capsule()
                            .stroke(Tokens.Color.textPrimary.color, lineWidth: 1.5)
                    }
                Capsule()
                    .fill(Tokens.Color.textPrimary.color.opacity(0.25))
                    .frame(width: 40, height: 14)
            }
            .padding(.top, 4)
        }
        .padding(10)
        .background(
            Tokens.Color.textPrimary.color.opacity(0.1),
            in: RoundedRectangle(cornerRadius: 8, style: .continuous)
        )
    }

    /// The code's boxes, left to right as the TV shows them.
    private func codeBoxes(length: Int) -> some View {
        HStack(spacing: 4) {
            ForEach(0..<length, id: \.self) { _ in
                RoundedRectangle(cornerRadius: 3, style: .continuous)
                    .fill(Tokens.Color.textPrimary.color.opacity(0.92))
                    .frame(width: 13, height: 18)
                    .overlay {
                        Circle()
                            .fill(Tokens.Color.brandIndigo.color)
                            .frame(width: 4, height: 4)
                    }
            }
        }
        .physicalDirection()
    }

    private func symbol(_ name: String, color: Color) -> some View {
        Image(systemName: name)
            .font(.system(size: 36, weight: .semibold))
            .foregroundStyle(color)
            .transition(.scale.combined(with: .opacity))
            .accessibilityHidden(true)
    }

    // MARK: - Remote

    private var showsRemote: Bool {
        switch scene {
        case .prompt, .settings: true
        case .connecting, .code, .success, .problem, .stopped: false
        }
    }

    /// The TV remote beside the stand: the user answers on the TV with it.
    private var remote: some View {
        Image(systemName: "av.remote.fill")
            .font(.system(size: 30))
            .foregroundStyle(Tokens.Color.accent.color)
            .rotationEffect(.degrees(-14))
            .symbolEffect(.pulse, options: .repeating, isActive: !reduceMotion)
            .transition(.opacity)
            .accessibilityHidden(true)
    }
}
