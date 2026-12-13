import Testing

@testable import DesignSystem

@Suite("Design tokens")
struct TokensTests {
    @Test func decodesRGBAComponents() {
        let rgba = RGBA(0x3366_99CC)
        #expect(rgba.red == 0x33 / 255.0)
        #expect(rgba.green == 0x66 / 255.0)
        #expect(rgba.blue == 0x99 / 255.0)
        #expect(rgba.alpha == 0xCC / 255.0)
    }

    @Test func contrastRatioMatchesWCAGReferenceValues() {
        let white = RGBA(0xFFFF_FFFF)
        let black = RGBA(0x0000_00FF)
        #expect(abs(RGBA.contrastRatio(white, black) - 21) < 0.01)
        #expect(abs(RGBA.contrastRatio(white, white) - 1) < 0.000_1)
    }

    @Test(arguments: [
        (Tokens.Color.textPrimary, Tokens.Color.background),
        (Tokens.Color.textSecondary, Tokens.Color.background),
        (Tokens.Color.textPrimary, Tokens.Color.surface),
        (Tokens.Color.textSecondary, Tokens.Color.surface),
        (Tokens.Color.onAccent, Tokens.Color.accent),
        (Tokens.Color.onAccent, Tokens.Color.danger),
        (Tokens.Color.accent, Tokens.Color.background),
        (Tokens.Color.accent, Tokens.Color.surfaceElevated),
        (Tokens.Color.textPrimary, Tokens.Color.remoteButton),
        (Tokens.Color.textPrimary, Tokens.Color.remoteButtonPressed),
        (Tokens.Color.textSecondary, Tokens.Color.remoteButton),
    ])
    func textColorsMeetWCAGAA(foreground: ColorToken, background: ColorToken) {
        #expect(RGBA.contrastRatio(foreground.lightRGBA, background.lightRGBA) >= 4.5)
        #expect(RGBA.contrastRatio(foreground.darkRGBA, background.darkRGBA) >= 4.5)
    }

    /// Icons, status dots and rings are non-text UI: WCAG 2.1 asks for 3:1 (1.4.11).
    @Test(arguments: [
        (Tokens.Color.danger, Tokens.Color.remoteButton),
        (Tokens.Color.dpadRing, Tokens.Color.remoteButton),
        (Tokens.Color.dpadRing, Tokens.Color.background),
        (Tokens.Color.success, Tokens.Color.surfaceElevated),
        (Tokens.Color.warning, Tokens.Color.surfaceElevated),
        (Tokens.Color.danger, Tokens.Color.surfaceElevated),
        (Tokens.Color.tvStandbyLight, Tokens.Color.tvBezel),
    ])
    func controlColorsMeetNonTextContrast(foreground: ColorToken, background: ColorToken) {
        #expect(RGBA.contrastRatio(foreground.lightRGBA, background.lightRGBA) >= 3)
        #expect(RGBA.contrastRatio(foreground.darkRGBA, background.darkRGBA) >= 3)
    }

    @Test func remoteKeysAreLargerThanTheMinimumTouchTarget() {
        #expect(Tokens.Size.remoteButton >= Tokens.Size.minTouchTarget)
        #expect(Tokens.Size.dpadDiameter >= DPadGeometry.minimumDiameter)
    }

    @Test func touchTargetsAreAtLeastFortyFourPoints() {
        #expect(Tokens.Size.minTouchTarget >= 44)
    }
}
