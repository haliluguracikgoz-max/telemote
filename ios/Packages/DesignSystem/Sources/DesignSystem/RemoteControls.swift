#if canImport(SwiftUI)
import SwiftUI

/// One pressable remote control: what VoiceOver calls it, how it feels, and who hears about it.
///
/// A control plays `haptic` and shows its pressed state the moment a finger lands, then calls
/// `onPressChange(true)`; `onPressChange(false)` follows when the finger lifts or slides away.
/// `onActivate` runs for a completed tap and for assistive activation (VoiceOver, Switch Control,
/// a hardware keyboard), which arrives without press changes. Both run on the main actor,
/// synchronously, so the haptic and the press state never wait for an `await`.
public struct RemoteControlAction {
    /// The VoiceOver label; nil uses the visible text (number pad digits).
    public var label: LocalizedStringResource?
    /// The accessibility identifier for UI tests, such as `remote.key.volumeUp`.
    public var identifier: String?
    public var haptic: HapticPattern
    public var onPressChange: @MainActor (Bool) -> Void
    public var onActivate: @MainActor () -> Void

    public init(
        label: LocalizedStringResource? = nil,
        identifier: String? = nil,
        haptic: HapticPattern = .keyPress,
        onPressChange: @escaping @MainActor (Bool) -> Void = { _ in },
        onActivate: @escaping @MainActor () -> Void
    ) {
        self.label = label
        self.identifier = identifier
        self.haptic = haptic
        self.onPressChange = onPressChange
        self.onActivate = onActivate
    }
}

/// How a remote key is filled.
public enum RemoteKeyProminence: Hashable, Sendable {
    /// The standard key fill with a primary-text symbol.
    case standard
    /// The accent fill (OK).
    case accent
    /// The standard fill with a danger-colored symbol (power).
    case destructive
}

/// The outline of a remote key.
public enum RemoteKeyShape {
    case circle
    case capsule
    case roundedRectangle(cornerRadius: Double)
    /// Rounded top corners and square bottom corners (or the reverse), for the halves of a rocker.
    case rounded(top: Double, bottom: Double)
    /// A polygon with points from 0 to 1 within the key's frame (D-pad segments).
    case polygon([CGPoint])

    var shape: AnyShape {
        switch self {
        case .circle:
            AnyShape(Circle())
        case .capsule:
            AnyShape(Capsule())
        case .roundedRectangle(let cornerRadius):
            AnyShape(RoundedRectangle(cornerRadius: cornerRadius, style: .continuous))
        case .rounded(let top, let bottom):
            AnyShape(
                UnevenRoundedRectangle(
                    topLeadingRadius: top,
                    bottomLeadingRadius: bottom,
                    bottomTrailingRadius: bottom,
                    topTrailingRadius: top,
                    style: .continuous
                )
            )
        case .polygon(let points):
            AnyShape(PolygonShape(points: points))
        }
    }
}

// MARK: - Key

/// A remote key: a symbol or a short text on a key with an immediate press state and haptic. The
/// caller sets its frame (at least 44 points).
public struct RemoteButton<Label: View>: View {
    private let action: RemoteControlAction
    private let shape: RemoteKeyShape
    private let prominence: RemoteKeyProminence
    private let label: Label

    public init(
        action: RemoteControlAction,
        shape: RemoteKeyShape = .circle,
        prominence: RemoteKeyProminence = .standard,
        @ViewBuilder label: () -> Label
    ) {
        self.action = action
        self.shape = shape
        self.prominence = prominence
        self.label = label()
    }

    public var body: some View {
        Button {
            action.onActivate()
        } label: {
            label
        }
        .buttonStyle(
            RemoteKeyButtonStyle(
                shape: shape.shape,
                prominence: prominence,
                haptic: action.haptic,
                onPressChange: action.onPressChange
            )
        )
        .modifier(RemoteAccessibility(label: action.label, identifier: action.identifier))
    }
}

extension RemoteButton where Label == RemoteSymbol {
    /// A key that shows an SF Symbol. `action.label` must name it for VoiceOver.
    public init(
        systemImage: String,
        action: RemoteControlAction,
        shape: RemoteKeyShape = .circle,
        prominence: RemoteKeyProminence = .standard
    ) {
        self.init(action: action, shape: shape, prominence: prominence) {
            RemoteSymbol(systemName: systemImage)
        }
    }
}

/// An SF Symbol sized for remote keys. It grows with Dynamic Type, up to a limit.
public struct RemoteSymbol: View {
    private let systemName: String
    @ScaledMetric(relativeTo: .title3) private var size: CGFloat = 21

    public init(systemName: String) {
        self.systemName = systemName
    }

    public var body: some View {
        Image(systemName: systemName)
            .font(.system(size: min(size, 34), weight: .semibold))
            .accessibilityHidden(true)
    }
}

// MARK: - D-pad

/// The direction pad: four arrow segments around an OK button. It stays left-to-right in every
/// language (physical direction). Pass nil for `select` on a TV without an OK key.
///
/// ```swift
/// RemoteDPad(select: action(for: .select), selectTitle: L10n.Remote.Key.ok) { direction in
///     action(for: direction)
/// }
/// ```
public struct RemoteDPad: View {
    private let diameter: CGFloat
    private let select: RemoteControlAction?
    private let selectTitle: LocalizedStringResource
    private let direction: @MainActor (DPadDirection) -> RemoteControlAction

    public init(
        diameter: CGFloat = Tokens.Size.dpadDiameter,
        select: RemoteControlAction?,
        selectTitle: LocalizedStringResource,
        direction: @escaping @MainActor (DPadDirection) -> RemoteControlAction
    ) {
        self.diameter = diameter
        self.select = select
        self.selectTitle = selectTitle
        self.direction = direction
    }

    public var body: some View {
        let geometry = DPadGeometry(diameter: Double(diameter))
        ZStack {
            Circle()
                .fill(Tokens.Color.remoteButton.color)
                .shadow(color: Tokens.Color.shadow.color, radius: 12, y: 5)
            ForEach(DPadDirection.allCases, id: \.self) { direction in
                segment(direction, geometry: geometry)
            }
            Circle()
                .stroke(Tokens.Color.dpadRing.color.opacity(0.5), lineWidth: 1.5)
                .allowsHitTesting(false)
            if let select {
                RemoteButton(action: select, shape: .circle, prominence: .accent) {
                    // The OK key does not grow with the text, so its word stops at xxxLarge, where
                    // every language still fits; VoiceOver says it at any size.
                    Text(selectTitle)
                        .font(Tokens.Typography.headline.font)
                        .lineLimit(1)
                        .minimumScaleFactor(0.6)
                        .dynamicTypeSize(...DynamicTypeSize.xxxLarge)
                        .padding(Tokens.Spacing.sm)
                }
                .frame(width: geometry.centerDiameter, height: geometry.centerDiameter)
            }
        }
        .frame(width: diameter, height: diameter)
        .physicalDirection()
    }

    private func segment(_ direction: DPadDirection, geometry: DPadGeometry) -> some View {
        let frame = geometry.frame(for: direction)
        let offset = geometry.labelOffset(for: direction)
        let outline = geometry.normalizedOutline(for: direction)
        return RemoteButton(action: self.direction(direction), shape: .polygon(outline)) {
            RemoteSymbol(systemName: direction.systemImage)
                .offset(x: offset.width, y: offset.height)
        }
        .frame(width: frame.width, height: frame.height)
        .position(x: frame.midX, y: frame.midY)
    }
}

// MARK: - Rocker

/// A vertical rocker for volume or channels: increase on top, decrease at the bottom, and a short
/// caption between them ("VOL", "CH"). VoiceOver skips the caption; each half has its own label.
public struct RemoteRocker: View {
    private let caption: LocalizedStringResource
    private let increase: RemoteControlAction
    private let decrease: RemoteControlAction
    private let increaseSystemImage: String
    private let decreaseSystemImage: String
    private let width: CGFloat
    private let segmentHeight: CGFloat

    public init(
        caption: LocalizedStringResource,
        increase: RemoteControlAction,
        decrease: RemoteControlAction,
        increaseSystemImage: String = "plus",
        decreaseSystemImage: String = "minus",
        width: CGFloat = Tokens.Size.remoteButton,
        segmentHeight: CGFloat = Tokens.Size.remoteButton * 1.15
    ) {
        self.caption = caption
        self.increase = increase
        self.decrease = decrease
        self.increaseSystemImage = increaseSystemImage
        self.decreaseSystemImage = decreaseSystemImage
        self.width = width
        self.segmentHeight = segmentHeight
    }

    public var body: some View {
        let radius = Double(width / 2)
        VStack(spacing: 0) {
            RemoteButton(systemImage: increaseSystemImage, action: increase, shape: .rounded(top: radius, bottom: 0))
                .frame(height: segmentHeight)
            // As narrow as a key: the caption stops growing at xxxLarge, like the OK key's word.
            Text(caption)
                .font(Tokens.Typography.caption.font)
                .foregroundStyle(Tokens.Color.textSecondary.color)
                .lineLimit(1)
                .minimumScaleFactor(0.6)
                .dynamicTypeSize(...DynamicTypeSize.xxxLarge)
                .padding(.horizontal, Tokens.Spacing.xs)
                .frame(maxWidth: .infinity, minHeight: 26)
                .accessibilityHidden(true)
            RemoteButton(systemImage: decreaseSystemImage, action: decrease, shape: .rounded(top: 0, bottom: radius))
                .frame(height: segmentHeight)
        }
        .frame(width: width)
        .background {
            Capsule()
                .fill(Tokens.Color.remoteButton.color)
                .shadow(color: Tokens.Color.shadow.color, radius: 6, y: 3)
        }
    }
}

// MARK: - Number pad

/// An extra key in the bottom corners of the number pad, such as "previous channel".
public struct RemoteNumberPadAccessory {
    public let systemImage: String
    public let action: RemoteControlAction

    public init(systemImage: String, action: RemoteControlAction) {
        self.systemImage = systemImage
        self.action = action
    }
}

/// The 3 x 4 number pad: 1 to 9, then an optional accessory, 0 and another optional accessory.
/// Digits are written in the user's numbering system; the layout stays left-to-right in every
/// language (physical direction).
public struct RemoteNumberPad: View {
    private let keySize: CGFloat
    private let spacing: CGFloat
    private let digit: @MainActor (Int) -> RemoteControlAction
    private let bottomLeading: RemoteNumberPadAccessory?
    private let bottomTrailing: RemoteNumberPadAccessory?

    public init(
        keySize: CGFloat = Tokens.Size.remoteButton,
        spacing: CGFloat = Tokens.Spacing.lg,
        bottomLeading: RemoteNumberPadAccessory? = nil,
        bottomTrailing: RemoteNumberPadAccessory? = nil,
        digit: @escaping @MainActor (Int) -> RemoteControlAction
    ) {
        self.keySize = keySize
        self.spacing = spacing
        self.digit = digit
        self.bottomLeading = bottomLeading
        self.bottomTrailing = bottomTrailing
    }

    public var body: some View {
        Grid(horizontalSpacing: spacing, verticalSpacing: spacing) {
            ForEach(0..<3, id: \.self) { row in
                GridRow {
                    ForEach(1...3, id: \.self) { column in
                        digitKey(row * 3 + column)
                    }
                }
            }
            GridRow {
                accessoryKey(bottomLeading)
                digitKey(0)
                accessoryKey(bottomTrailing)
            }
        }
        .physicalDirection()
    }

    private func digitKey(_ value: Int) -> some View {
        RemoteButton(action: digit(value), shape: .circle) {
            Text(value, format: .number)
                .font(Tokens.Typography.title2.font)
                .monospacedDigit()
        }
        .frame(width: keySize, height: keySize)
    }

    @ViewBuilder
    private func accessoryKey(_ accessory: RemoteNumberPadAccessory?) -> some View {
        if let accessory {
            RemoteButton(systemImage: accessory.systemImage, action: accessory.action, shape: .circle)
                .frame(width: keySize, height: keySize)
        } else {
            Color.clear
                .frame(width: keySize, height: keySize)
                .accessibilityHidden(true)
        }
    }
}

// MARK: - Key row

/// A key in a `RemoteKeyRow`.
public struct RemoteKeyItem: Identifiable {
    public let id: String
    public let systemImage: String
    public let action: RemoteControlAction
    public let prominence: RemoteKeyProminence

    public init(
        id: String,
        systemImage: String,
        action: RemoteControlAction,
        prominence: RemoteKeyProminence = .standard
    ) {
        self.id = id
        self.systemImage = systemImage
        self.action = action
        self.prominence = prominence
    }
}

/// A row of round keys. Media transport rows keep their physical order (rewind on the left) in
/// every language; other rows, such as Back, Home and Menu, mirror in right-to-left languages.
public struct RemoteKeyRow: View {
    private let items: [RemoteKeyItem]
    private let keySize: CGFloat
    private let spacing: CGFloat
    private let keepsPhysicalDirection: Bool

    @Environment(\.layoutDirection) private var layoutDirection

    public init(
        items: [RemoteKeyItem],
        keySize: CGFloat = Tokens.Size.remoteButton,
        spacing: CGFloat = Tokens.Spacing.lg,
        keepsPhysicalDirection: Bool
    ) {
        self.items = items
        self.keySize = keySize
        self.spacing = spacing
        self.keepsPhysicalDirection = keepsPhysicalDirection
    }

    public var body: some View {
        HStack(spacing: spacing) {
            ForEach(items) { item in
                RemoteButton(systemImage: item.systemImage, action: item.action, prominence: item.prominence)
                    .frame(width: keySize, height: keySize)
            }
        }
        .environment(\.layoutDirection, keepsPhysicalDirection ? .leftToRight : layoutDirection)
    }
}

// MARK: - Internals

/// The button style of every remote key: fill, pressed glow, haptic and press reporting.
struct RemoteKeyButtonStyle: ButtonStyle {
    let shape: AnyShape
    let prominence: RemoteKeyProminence
    let haptic: HapticPattern
    let onPressChange: @MainActor (Bool) -> Void

    func makeBody(configuration: Configuration) -> some View {
        RemoteKeyBody(
            configuration: configuration,
            shape: shape,
            prominence: prominence,
            haptic: haptic,
            onPressChange: onPressChange
        )
    }
}

private struct RemoteKeyBody: View {
    let configuration: ButtonStyleConfiguration
    let shape: AnyShape
    let prominence: RemoteKeyProminence
    let haptic: HapticPattern
    let onPressChange: @MainActor (Bool) -> Void

    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        let isPressed = configuration.isPressed
        configuration.label
            .foregroundStyle(foreground)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .background {
                ZStack {
                    shape.fill(baseFill)
                    if isPressed {
                        shape.fill(pressedFill)
                    }
                }
            }
            .overlay {
                shape.stroke(
                    isPressed ? Tokens.Color.dpadRing.color : Tokens.Color.separator.color.opacity(0.6),
                    lineWidth: isPressed ? 1.5 : 0.75
                )
            }
            .contentShape(shape)
            .scaleEffect(isPressed && !reduceMotion ? 0.94 : 1)
            .animation(isPressed ? nil : .easeOut(duration: Tokens.Motion.normal), value: isPressed)
            .onChange(of: isPressed) { _, pressed in
                if pressed {
                    HapticEngine.shared.play(haptic)
                }
                onPressChange(pressed)
            }
    }

    private var foreground: Color {
        switch prominence {
        case .standard: Tokens.Color.textPrimary.color
        case .accent: Tokens.Color.onAccent.color
        case .destructive: Tokens.Color.danger.color
        }
    }

    private var baseFill: Color {
        switch prominence {
        case .standard, .destructive: Tokens.Color.remoteButton.color
        case .accent: Tokens.Color.accent.color
        }
    }

    private var pressedFill: Color {
        switch prominence {
        case .standard, .destructive: Tokens.Color.remoteButtonPressed.color
        case .accent: Tokens.Color.pressedOverlay.color
        }
    }
}

private struct RemoteAccessibility: ViewModifier {
    let label: LocalizedStringResource?
    let identifier: String?

    @ViewBuilder
    func body(content: Content) -> some View {
        if let label {
            content
                .accessibilityLabel(Text(label))
                .accessibilityIdentifier(identifier ?? "")
        } else {
            content
                .accessibilityIdentifier(identifier ?? "")
        }
    }
}

/// A closed polygon with points from 0 to 1, scaled to the rectangle it is drawn in.
private struct PolygonShape: Shape {
    let points: [CGPoint]

    func path(in rect: CGRect) -> Path {
        var path = Path()
        guard let first = points.first else { return path }
        path.move(to: scaled(first, in: rect))
        for point in points.dropFirst() {
            path.addLine(to: scaled(point, in: rect))
        }
        path.closeSubpath()
        return path
    }

    private func scaled(_ point: CGPoint, in rect: CGRect) -> CGPoint {
        CGPoint(x: rect.minX + point.x * rect.width, y: rect.minY + point.y * rect.height)
    }
}
#endif
