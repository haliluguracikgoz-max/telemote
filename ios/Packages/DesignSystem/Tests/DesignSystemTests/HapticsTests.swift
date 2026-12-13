import Testing

@testable import DesignSystem

@Suite("Haptics")
struct HapticsTests {
    @Test func keyPressesAreCrispImpactsAtTokenIntensities() {
        #expect(HapticPattern.keyPress.feedback == .impact(.rigid, intensity: Tokens.Haptics.medium))
        #expect(HapticPattern.firmPress.feedback == .impact(.medium, intensity: Tokens.Haptics.strong))
    }

    @Test func outcomesUseNotificationFeedback() {
        #expect(HapticPattern.error.feedback == .notification(.error))
        #expect(HapticPattern.warning.feedback == .notification(.warning))
        #expect(HapticPattern.success.feedback == .notification(.success))
        #expect(HapticPattern.selection.feedback == .selection)
    }

    @Test(arguments: HapticPattern.allCases)
    func impactIntensitiesStayInRange(pattern: HapticPattern) {
        if case .impact(_, let intensity) = pattern.feedback {
            #expect((0...1).contains(intensity))
        }
    }

    @MainActor
    @Test func engineRecordsWhatItPlays() {
        let engine = HapticEngine()
        engine.prepare()
        engine.play(.keyPress)
        #expect(engine.lastPattern == .keyPress)
        engine.play(.error)
        #expect(engine.lastPattern == .error)
    }

    @MainActor
    @Test func disabledEnginePlaysNothing() {
        let engine = HapticEngine()
        engine.isEnabled = false
        engine.play(.firmPress)
        #expect(engine.lastPattern == nil)
    }

    @MainActor
    @Test func intensityScaleIsClamped() {
        let engine = HapticEngine()
        engine.intensityScale = 3
        #expect(engine.intensityScale == 1)
        engine.intensityScale = -1
        #expect(engine.intensityScale == 0)
        engine.intensityScale = 0.5
        #expect(engine.intensityScale == 0.5)
    }
}
