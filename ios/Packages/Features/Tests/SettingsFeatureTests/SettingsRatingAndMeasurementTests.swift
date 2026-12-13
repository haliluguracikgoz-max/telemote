import AuthFeature
import Foundation
import Observation
import Testing

@testable import SettingsFeature

/// Paywall's choice store and measurement policy as the switch sees them (#23): a stored choice,
/// or none, and the storefront's default while none is stored.
@MainActor
final class FakeMeasurementStore {
    /// The stored choice: true is granted, false is declined, nil is not asked.
    var choice: Bool?
    /// What the policy answers while no choice is stored: on outside the consent regions.
    let defaultIsOn: Bool
    /// The choices the switch stored, in order.
    private(set) var records: [Bool] = []

    init(choice: Bool? = nil, defaultIsOn: Bool) {
        self.choice = choice
        self.defaultIsOn = defaultIsOn
    }

    var setting: MeasurementSetting {
        MeasurementSetting(
            isOn: { self.choice ?? self.defaultIsOn },
            record: { isOn in
                self.records.append(isOn)
                self.choice = isOn
            }
        )
    }
}

/// A stored choice (or none), the storefront's default, and what the switch shows.
struct MeasurementCase: Sendable, CustomTestStringConvertible {
    let choice: Bool?
    let defaultIsOn: Bool
    let isOn: Bool

    var testDescription: String {
        let stored = choice.map { $0 ? "granted" : "declined" } ?? "not asked"
        return "\(stored), default \(defaultIsOn ? "on" : "off")"
    }
}

@Suite("Settings rating and measurement")
@MainActor
struct SettingsRatingAndMeasurementTests {
    nonisolated static let measurementCases: [MeasurementCase] = [
        MeasurementCase(choice: nil, defaultIsOn: true, isOn: true),
        MeasurementCase(choice: nil, defaultIsOn: false, isOn: false),
        MeasurementCase(choice: false, defaultIsOn: true, isOn: false),
        MeasurementCase(choice: true, defaultIsOn: false, isOn: true),
    ]

    private func makeModel(
        appName: String = "Telemote",
        writeReview: URL? = nil,
        measurement: MeasurementSetting? = nil
    ) -> SettingsModel {
        SettingsModel(
            session: SessionModel(auth: FakeAuthService()),
            appVersion: AppVersionInfo(name: appName, version: "1.0.0", build: "42"),
            links: SettingsLinks(writeReview: writeReview),
            measurement: measurement
        ) {}
    }

    // MARK: - Rate <app>

    @Test func theRateRowNeedsTheReviewPageAndTheAppName() throws {
        let review = try #require(URL(string: "https://apps.apple.com/app/id123456789?action=write-review"))

        #expect(makeModel(writeReview: review).writeReviewURL == review)
        #expect(makeModel().writeReviewURL == nil)
        #expect(makeModel(appName: "", writeReview: review).writeReviewURL == nil)
        #expect(AppVersionInfo(version: "1.0.0", build: "42").name.isEmpty)
        #expect(!SettingsLinks(writeReview: review).hasAny)
    }

    // MARK: - Apple Ads measurement

    @Test func withoutAStoreTheSwitchIsHiddenAndOff() {
        let settings = makeModel()

        #expect(!settings.showsMeasurement)
        #expect(!settings.isMeasurementOn)
        settings.isMeasurementOn = true
        #expect(!settings.isMeasurementOn)
    }

    @Test(arguments: SettingsRatingAndMeasurementTests.measurementCases)
    func theSwitchShowsTheStoredChoiceOrTheStorefrontDefault(_ item: MeasurementCase) {
        let store = FakeMeasurementStore(choice: item.choice, defaultIsOn: item.defaultIsOn)
        let settings = makeModel(measurement: store.setting)

        #expect(settings.showsMeasurement)
        #expect(settings.isMeasurementOn == item.isOn)
        #expect(store.records.isEmpty)
    }

    @Test func turningTheSwitchStoresTheChoice() {
        let store = FakeMeasurementStore(defaultIsOn: true)
        let settings = makeModel(measurement: store.setting)

        settings.isMeasurementOn = false
        #expect(store.records == [false])
        #expect(!settings.isMeasurementOn)

        settings.isMeasurementOn = false
        settings.isMeasurementOn = true
        #expect(store.records == [false, true])
        #expect(settings.isMeasurementOn)
    }

    /// Onboarding's consent step stores Allow after the settings model was made (the locked
    /// paywall can make it first): the switch shows the stored choice, not an old copy.
    @Test func theSwitchFollowsAChoiceStoredElsewhere() {
        let store = FakeMeasurementStore(defaultIsOn: false)
        let settings = makeModel(measurement: store.setting)
        #expect(!settings.isMeasurementOn)

        store.choice = true

        #expect(settings.isMeasurementOn)
        #expect(store.records.isEmpty)
    }

    @Test func turningTheSwitchRedrawsIt() {
        let store = FakeMeasurementStore(defaultIsOn: true)
        let settings = makeModel(measurement: store.setting)
        let redraws = CallRecorder()

        withObservationTracking {
            _ = settings.isMeasurementOn
        } onChange: {
            MainActor.assumeIsolated { redraws.record() }
        }
        settings.isMeasurementOn = false

        #expect(redraws.callCount == 1)
    }
}
