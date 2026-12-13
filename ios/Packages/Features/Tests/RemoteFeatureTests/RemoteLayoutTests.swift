import RemoteCore
import Testing

@testable import RemoteFeature

@Suite("Remote layout")
struct RemoteLayoutTests {
    /// The design tokens' sizes.
    static let metrics = RemoteMetrics(
        keySize: 64,
        dpadDiameter: 248,
        spacing: 24,
        minimumKeySize: 44,
        minimumDPadDiameter: 160
    )
    static let controls = RemoteControls(supportedKeys: Fixtures.typicalKeys)

    private func makeLayout(_ input: RemoteLayoutInput, controls: RemoteControls = Self.controls) -> RemoteLayout {
        RemoteLayout(input, controls: controls, metrics: Self.metrics)
    }

    private func isClose(_ value: Double, _ expected: Double) -> Bool {
        abs(value - expected) < 0.001
    }

    @Test func aTallPortraitPhoneStacksAtFullSize() {
        let layout = makeLayout(RemoteLayoutInput(width: 361, height: 800))
        #expect(layout.arrangement == .column)
        #expect(layout.keySize == 64)
        #expect(layout.dpadDiameter == 248)
        #expect(!layout.scrolls)
        #expect(layout.companion == .hidden)
        #expect(layout.numberPad == .swapsWithDPad)
        #expect(layout.centerKeys == [.mute, .numberPadToggle])
        // The number pad fits in the D-pad's place: four rows of 53 points.
        #expect(isClose(layout.numberPadKeySize, 53))
        #expect(isClose(layout.secondaryKeySize, 51.2))
    }

    @Test func aShorterPortraitPhoneShrinksInsteadOfScrolling() {
        let layout = makeLayout(RemoteLayoutInput(width: 361, height: 700))
        #expect(layout.arrangement == .column)
        #expect(layout.keySize < 64)
        #expect(layout.keySize >= 44)
        #expect(!layout.scrolls)
        // Keys, the D-pad and the gaps scale, the rockers' 26-point caption does not:
        // 758.4 x scale + 26 = 700.
        #expect(isClose(layout.keySize, 64 * 674 / 758.4))
    }

    @Test func aLandscapePhoneUsesTwoColumns() {
        let layout = makeLayout(RemoteLayoutInput(width: 760, height: 330))
        #expect(layout.arrangement == .twoColumns)
        #expect(!layout.scrolls)
        #expect(layout.keySize >= 44)
        #expect(layout.dpadDiameter >= 160)
    }

    @Test func anIPadShowsTheNumberPadInlineAtALargerSize() {
        let iPad = RemoteLayoutInput(width: 800, height: 1050, isRegularWidth: true, isRegularHeight: true)
        let layout = makeLayout(iPad)
        #expect(layout.arrangement == .twoColumns)
        #expect(layout.numberPad == .inline)
        #expect(layout.centerKeys == [.mute])
        #expect(isClose(layout.keySize, 64 * RemoteLayout.largestScale))
        #expect(layout.numberPadKeySize == layout.keySize)
    }

    @Test func accessibilityTextSizesStackAndScroll() {
        let input = RemoteLayoutInput(
            width: 800,
            height: 1050,
            isRegularWidth: true,
            isRegularHeight: true,
            isAccessibilityTextSize: true
        )
        let layout = makeLayout(input)
        #expect(layout.arrangement == .column)
        #expect(layout.scrolls)
        #expect(layout.numberPad == .swapsWithDPad)
    }

    @Test func theDemoTVGoesAboveInPortraitAndBesideInLandscape() {
        let portrait = makeLayout(RemoteLayoutInput(width: 393, height: 759, hasCompanion: true))
        #expect(portrait.companion == .above)
        #expect(portrait.companionFraction == 0.36)
        #expect(!portrait.scrolls)
        let landscape = makeLayout(RemoteLayoutInput(width: 844, height: 360, hasCompanion: true))
        #expect(landscape.companion == .leading)
        #expect(landscape.companionFraction == 0.5)
        #expect(landscape.arrangement == .twoColumns)
        #expect(!landscape.scrolls)
    }

    @Test func aTinySpaceScrollsAtTheSmallestSizes() {
        let layout = makeLayout(RemoteLayoutInput(width: 300, height: 300))
        #expect(layout.scrolls)
        #expect(layout.arrangement == .column)
        #expect(layout.keySize == 44)
        #expect(layout.secondaryKeySize == 44)
        #expect(layout.dpadDiameter == 170.5)
        #expect(layout.numberPadKeySize == 44)
    }

    /// An iPhone SE (375 x 667 points) with the free-window banner leaves about 343 x 517 for the
    /// remote: the status bar, navigation bar, banner (52) and margins take the rest. Both transport
    /// rows do not fit there with 44-point keys, and two columns of them are 357.5 points wide.
    @Test(arguments: [false, true])
    func anIPhoneSEWithTheBannerScrollsInOneColumn(hasCompanion: Bool) {
        let layout = makeLayout(RemoteLayoutInput(width: 343, height: 517, hasCompanion: hasCompanion))
        #expect(layout.arrangement == .column)
        #expect(layout.scrolls)
        #expect(layout.keySize == 44)
        #expect(layout.secondaryKeySize == 44)
    }

    @Test func oneTransportRowFitsAnIPhoneSEWithTheBanner() {
        let oneRow: Set<RemoteKey> = Fixtures.typicalKeys.subtracting([.skipBackward, .stop, .skipForward])
        let controls = RemoteControls(supportedKeys: oneRow)
        let layout = makeLayout(RemoteLayoutInput(width: 343, height: 517), controls: controls)
        #expect(layout.arrangement == .column)
        #expect(!layout.scrolls)
        #expect(layout.keySize >= 44)
    }

    @Test func twoColumnsThatFitTheWidthScrollTogether() {
        let layout = makeLayout(RemoteLayoutInput(width: 400, height: 250))
        #expect(layout.arrangement == .twoColumns)
        #expect(layout.scrolls)
        #expect(layout.keySize == 44)
    }

    /// The number pad's keys stop at 44 points, so at the smallest sizes its four rows are taller
    /// than the D-pad whose place it takes.
    @Test func theNumberPadGetsItsFullHeightWhereTheRemoteScrolls() {
        let scrolling = makeLayout(RemoteLayoutInput(width: 343, height: 517))
        #expect(scrolling.scrolls)
        #expect(scrolling.dpadDiameter == 170.5)
        // 4 x 44 + 3 x 8.25: scrolling to its frame shows the first row whole.
        #expect(isClose(scrolling.numberPadFrameHeight, 200.75))

        // Where the remote fits, the frame stays the D-pad's: opening the number pad moves no key.
        let fitting = makeLayout(RemoteLayoutInput(width: 361, height: 580))
        #expect(!fitting.scrolls)
        #expect(4 * fitting.numberPadKeySize + 3 * fitting.numberPadSpacing > fitting.dpadDiameter)
        #expect(fitting.numberPadFrameHeight == fitting.dpadDiameter)

        // Where its keys fit in the D-pad's place, it fills that place exactly, scrolling or not.
        let iPadAtAnAccessibilitySize = RemoteLayoutInput(
            width: 800,
            height: 1050,
            isRegularWidth: true,
            isRegularHeight: true,
            isAccessibilityTextSize: true
        )
        let roomy = makeLayout(iPadAtAnAccessibilitySize)
        #expect(roomy.scrolls)
        #expect(roomy.numberPadKeySize > 44)
        #expect(isClose(roomy.numberPadFrameHeight, roomy.dpadDiameter))
    }

    @Test func aRemoteWithoutControlsStillLaysOut() {
        let layout = makeLayout(RemoteLayoutInput(width: 361, height: 800), controls: .empty)
        #expect(layout.arrangement == .column)
        #expect(!layout.scrolls)
        #expect(layout.centerKeys.isEmpty)
    }

    @Test(arguments: [
        RemoteLayoutInput(width: 0, height: 0),
        RemoteLayoutInput(width: 200, height: 200),
        RemoteLayoutInput(width: 320, height: 480),
        RemoteLayoutInput(width: 568, height: 320, hasCompanion: true),
        RemoteLayoutInput(width: 1366, height: 1024, isRegularWidth: true, isRegularHeight: true),
    ])
    func keysNeverShrinkBelowTheTouchTarget(input: RemoteLayoutInput) {
        let layout = makeLayout(input)
        #expect(layout.keySize >= 44)
        #expect(layout.numberPadKeySize >= 44)
        #expect(layout.secondaryKeySize >= 44)
        #expect(layout.dpadDiameter >= 160)
    }
}
