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
    }

    @Test func aShorterPortraitPhoneShrinksInsteadOfScrolling() {
        let layout = makeLayout(RemoteLayoutInput(width: 361, height: 700))
        #expect(layout.arrangement == .column)
        #expect(layout.keySize < 64)
        #expect(layout.keySize >= 44)
        #expect(!layout.scrolls)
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
        #expect(layout.keySize == 44)
        #expect(layout.dpadDiameter == 170.5)
        #expect(layout.numberPadKeySize == 44)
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
        #expect(layout.dpadDiameter >= 160)
    }
}
