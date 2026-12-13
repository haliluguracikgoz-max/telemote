import Foundation

/// Base sizes the layout scales from. Pass the design tokens: `Tokens.Size.remoteButton`,
/// `Tokens.Size.dpadDiameter`, `Tokens.Spacing.xl`, `Tokens.Size.minTouchTarget` and
/// `DPadGeometry.minimumDiameter`.
public struct RemoteMetrics: Hashable, Sendable {
    public var keySize: Double
    public var dpadDiameter: Double
    public var spacing: Double
    public var minimumKeySize: Double
    public var minimumDPadDiameter: Double

    public init(
        keySize: Double,
        dpadDiameter: Double,
        spacing: Double,
        minimumKeySize: Double,
        minimumDPadDiameter: Double
    ) {
        self.keySize = keySize
        self.dpadDiameter = dpadDiameter
        self.spacing = spacing
        self.minimumKeySize = minimumKeySize
        self.minimumDPadDiameter = minimumDPadDiameter
    }
}

/// What the remote's layout depends on.
public struct RemoteLayoutInput: Hashable, Sendable {
    /// The space for the remote, and for the Demo TV screen when it is shown, inside the margins.
    public var width: Double
    public var height: Double
    /// Regular horizontal size class (iPad, large split view).
    public var isRegularWidth: Bool
    /// Regular vertical size class.
    public var isRegularHeight: Bool
    /// An accessibility text size is selected: the remote stacks in one column and scrolls.
    public var isAccessibilityTextSize: Bool
    /// The Demo TV screen shares the space.
    public var hasCompanion: Bool

    public init(
        width: Double,
        height: Double,
        isRegularWidth: Bool = false,
        isRegularHeight: Bool = false,
        isAccessibilityTextSize: Bool = false,
        hasCompanion: Bool = false
    ) {
        self.width = width
        self.height = height
        self.isRegularWidth = isRegularWidth
        self.isRegularHeight = isRegularHeight
        self.isAccessibilityTextSize = isAccessibilityTextSize
        self.hasCompanion = hasCompanion
    }
}

/// A key in the column between the volume and channel rockers.
public enum RemoteCenterKey: Hashable, Sendable {
    case mute
    /// Shows the number pad in place of the D-pad.
    case numberPadToggle
    /// Only when there is no number pad; otherwise it sits next to 0.
    case previousChannel
}

/// How the remote screen arranges and sizes its controls for portrait and landscape phones and
/// for iPad, with or without the Demo TV screen. Sizes scale together, never below the touch
/// target (keys) and the D-pad's minimum; the remote scrolls when even that does not fit, in an
/// arrangement no wider than the space.
public struct RemoteLayout: Hashable, Sendable {
    public enum Arrangement: Hashable, Sendable {
        /// One column: the header, D-pad, navigation keys, rockers, then transport (phones in
        /// portrait, accessibility text sizes).
        case column
        /// The header above two columns: D-pad and navigation keys | rockers, number pad and
        /// transport (landscape, iPad).
        case twoColumns
    }

    /// Where the Demo TV screen goes.
    public enum CompanionPlacement: Hashable, Sendable {
        case hidden
        case above
        case leading
    }

    public enum NumberPadPlacement: Hashable, Sendable {
        /// Always shown with the other controls (iPad).
        case inline
        /// Behind a key between the rockers; while shown it takes the D-pad's place.
        case swapsWithDPad
    }

    /// Rocker height in keys: two segments of 1.15 keys (the design system's `RemoteRocker`).
    public static let rockerHeightInKeys = 2.3
    /// The rocker's caption between its segments, in points (it does not scale with the keys).
    public static let rockerCaptionHeight = 26.0
    /// The second transport row's keys (skip, stop, record) are this much smaller, down to the
    /// touch target.
    public static let secondaryKeyScale = 0.8
    /// The largest scale, on iPad (phones stay at the token sizes).
    public static let largestScale = 1.2

    public let arrangement: Arrangement
    public let companion: CompanionPlacement
    /// The companion's share of the width (leading) or of the height (above).
    public let companionFraction: Double
    public let numberPad: NumberPadPlacement
    /// The keys between the rockers, top to bottom.
    public let centerKeys: [RemoteCenterKey]
    public let keySize: Double
    /// The second transport row's keys: smaller than the others, never below the touch target.
    public let secondaryKeySize: Double
    public let dpadDiameter: Double
    public let spacing: Double
    /// Number pad key size: smaller when it takes the D-pad's place.
    public let numberPadKeySize: Double
    public let numberPadSpacing: Double
    /// The controls do not fit even at their smallest: put them in a scroll view.
    public let scrolls: Bool

    /// The height of the number pad's frame in the D-pad's place. Its keys stop at the touch
    /// target, so at the smallest sizes its four rows are taller than the D-pad. Where the remote
    /// scrolls, the frame holds all four rows: scrolling to it shows the whole pad, and the keys
    /// below keep their gap. Where the remote fits the screen, the frame keeps the D-pad's height
    /// so that no key moves when the number pad opens; the pad then reaches into the gaps around
    /// it, which are wider than what it adds on each side.
    public var numberPadFrameHeight: Double {
        let rows = 4 * numberPadKeySize + 3 * numberPadSpacing
        return scrolls ? max(dpadDiameter, rows) : dpadDiameter
    }

    public init(_ input: RemoteLayoutInput, controls: RemoteControls, metrics: RemoteMetrics) {
        let isLandscape = input.width > input.height
        let isPad = input.isRegularWidth && input.isRegularHeight
        if !input.hasCompanion {
            companion = .hidden
            companionFraction = 0
        } else if isLandscape {
            companion = .leading
            companionFraction = 0.5
        } else {
            companion = .above
            companionFraction = isPad ? 0.42 : 0.36
        }
        let width = companion == .leading ? input.width * (1 - companionFraction) : input.width
        let height = companion == .above ? input.height * (1 - companionFraction) : input.height
        let inline = isPad && controls.hasNumberPad && !input.isAccessibilityTextSize
        numberPad = inline ? .inline : .swapsWithDPad
        centerKeys = Self.centerKeys(for: controls, numberPad: numberPad)

        let plan = LayoutPlan(
            controls: controls,
            metrics: metrics,
            centerKeyCount: centerKeys.count,
            inlineNumberPad: inline
        )
        let largest = isPad ? Self.largestScale : 1
        let smallest = max(
            Self.ratio(metrics.minimumKeySize, metrics.keySize),
            Self.ratio(metrics.minimumDPadDiameter, metrics.dpadDiameter)
        )
        let columnFit = plan.scale(width: width, height: height, arrangement: .column, largest: largest)
        let splitFit = plan.scale(width: width, height: height, arrangement: .twoColumns, largest: largest)
        // Below the smallest sizes the remote scrolls, which only helps with the height: two
        // columns then still have to fit the width at the smallest sizes (an iPhone SE is too
        // narrow for them), or one column it is.
        let splitFitsScrolling = plan.fits(.twoColumns, scale: smallest, width: width, height: .infinity)
        let prefersSplit = splitFit > columnFit && (splitFit >= smallest || splitFitsScrolling)
        arrangement = !input.isAccessibilityTextSize && prefersSplit ? .twoColumns : .column
        let fit = arrangement == .column ? columnFit : splitFit
        scrolls = input.isAccessibilityTextSize || fit < smallest
        let scale = max(smallest, fit)
        keySize = metrics.keySize * scale
        secondaryKeySize = Self.secondaryKey(nextTo: keySize, metrics: metrics)
        dpadDiameter = metrics.dpadDiameter * scale
        spacing = metrics.spacing * scale
        numberPadSpacing = spacing / 2
        if inline {
            numberPadKeySize = keySize
        } else {
            let fitsInDPad = (dpadDiameter - 3 * numberPadSpacing) / 4
            numberPadKeySize = max(metrics.minimumKeySize, min(keySize, fitsInDPad))
        }
    }

    static func centerKeys(for controls: RemoteControls, numberPad: NumberPadPlacement) -> [RemoteCenterKey] {
        var keys: [RemoteCenterKey] = []
        if controls.hasMute {
            keys.append(.mute)
        }
        if controls.hasNumberPad, numberPad == .swapsWithDPad {
            keys.append(.numberPadToggle)
        }
        if controls.hasPreviousChannel, !controls.hasNumberPad {
            keys.append(.previousChannel)
        }
        return keys
    }

    /// The second transport row's key size next to keys of `keySize`.
    static func secondaryKey(nextTo keySize: Double, metrics: RemoteMetrics) -> Double {
        max(keySize * secondaryKeyScale, metrics.minimumKeySize)
    }

    private static func ratio(_ value: Double, _ base: Double) -> Double {
        base > 0 ? value / base : 1
    }
}

/// The remote's sections at a scale, to find the largest scale at which they fit. Keys, the D-pad
/// and the gaps scale; the rocker's caption keeps its height, and the second transport row's keys
/// stop at the touch target.
private struct LayoutPlan {
    struct Extent {
        var width: Double
        var height: Double
    }

    /// The sizes at one scale.
    struct Sizes {
        let key: Double
        let secondaryKey: Double
        let dpad: Double
        let gap: Double

        init(metrics: RemoteMetrics, scale: Double) {
            key = metrics.keySize * scale
            secondaryKey = RemoteLayout.secondaryKey(nextTo: key, metrics: metrics)
            dpad = metrics.dpadDiameter * scale
            gap = metrics.spacing * scale
        }
    }

    let controls: RemoteControls
    let metrics: RemoteMetrics
    let centerKeyCount: Int
    let inlineNumberPad: Bool

    /// The largest scale (up to `largest`) at which `arrangement` fits; 0 when it does not apply.
    func scale(width: Double, height: Double, arrangement: RemoteLayout.Arrangement, largest: Double) -> Double {
        guard extent(of: arrangement, scale: largest) != nil else { return 0 }
        if fits(arrangement, scale: largest, width: width, height: height) {
            return largest
        }
        // Every section grows with the scale: halve the interval around the largest scale that fits.
        var fitting = 0.0
        var tooLarge = largest
        for _ in 0..<32 {
            let middle = (fitting + tooLarge) / 2
            if fits(arrangement, scale: middle, width: width, height: height) {
                fitting = middle
            } else {
                tooLarge = middle
            }
        }
        return fitting
    }

    /// Whether `arrangement` at `scale` takes no more than `width` by `height`.
    func fits(_ arrangement: RemoteLayout.Arrangement, scale: Double, width: Double, height: Double) -> Bool {
        guard let extent = extent(of: arrangement, scale: scale) else { return false }
        return extent.width <= width && extent.height <= height
    }

    private func extent(of arrangement: RemoteLayout.Arrangement, scale: Double) -> Extent? {
        let sizes = Sizes(metrics: metrics, scale: scale)
        // The header: the connection chip, the Source key and the power key, one key high.
        let header = Extent(width: sizes.key, height: sizes.key)
        switch arrangement {
        case .column:
            return stack([header] + navigation(sizes) + playback(sizes), gap: sizes.gap)
        case .twoColumns:
            let left = stack(navigation(sizes), gap: sizes.gap)
            let right = stack(playback(sizes), gap: sizes.gap)
            guard left.height > 0, right.height > 0 else { return nil }
            let columnWidth = max(left.width, right.width)
            return Extent(
                width: columnWidth * 2 + sizes.gap,
                height: header.height + sizes.gap + max(left.height, right.height)
            )
        }
    }

    /// The D-pad (or OK alone) and the Back, Home and Menu row.
    private func navigation(_ sizes: Sizes) -> [Extent] {
        var sections: [Extent] = []
        if controls.hasDPad {
            sections.append(Extent(width: sizes.dpad, height: sizes.dpad))
        } else if controls.hasSelect {
            sections.append(Extent(width: sizes.key, height: sizes.key))
        }
        if !controls.navigationKeys.isEmpty {
            sections.append(row(controls.navigationKeys.count, keySize: sizes.key, gap: sizes.gap))
        }
        return sections
    }

    /// The rockers with the center keys between them, the inline number pad, and the transport
    /// rows (the second one with smaller keys).
    private func playback(_ sizes: Sizes) -> [Extent] {
        var sections: [Extent] = []
        let rockers = (controls.hasVolume ? 1 : 0) + (controls.hasChannel ? 1 : 0)
        if rockers > 0 {
            let rockerHeight = sizes.key * RemoteLayout.rockerHeightInKeys + RemoteLayout.rockerCaptionHeight
            let centerHeight = Double(centerKeyCount) * sizes.key + sizes.gap * Double(max(centerKeyCount - 1, 0))
            let width = row(rockers + (centerKeyCount > 0 ? 1 : 0), keySize: sizes.key, gap: sizes.gap).width
            sections.append(Extent(width: width, height: max(rockerHeight, centerHeight)))
        } else if centerKeyCount > 0 {
            sections.append(row(centerKeyCount, keySize: sizes.key, gap: sizes.gap))
        }
        if inlineNumberPad {
            let padGap = sizes.gap / 2
            sections.append(Extent(width: 3 * sizes.key + 2 * padGap, height: 4 * sizes.key + 3 * padGap))
        }
        if !controls.transportKeys.isEmpty {
            sections.append(row(controls.transportKeys.count, keySize: sizes.key, gap: sizes.gap))
        }
        if !controls.secondaryTransportKeys.isEmpty {
            sections.append(row(controls.secondaryTransportKeys.count, keySize: sizes.secondaryKey, gap: sizes.gap))
        }
        return sections
    }

    private func stack(_ sections: [Extent], gap: Double) -> Extent {
        let gaps = gap * Double(max(sections.count - 1, 0))
        return Extent(
            width: sections.map(\.width).max() ?? 0,
            height: sections.reduce(0) { $0 + $1.height } + gaps
        )
    }

    private func row(_ count: Int, keySize: Double, gap: Double) -> Extent {
        Extent(width: Double(count) * keySize + gap * Double(max(count - 1, 0)), height: keySize)
    }
}
