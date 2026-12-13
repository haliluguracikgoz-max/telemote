import AuthFeature
import Foundation
import Observation
import Testing

@testable import SettingsFeature

/// The app's consent store as the usage and diagnostics switch sees it (ADR 0004): sharing is off
/// until the user agrees, and turning it off empties the event queue before `record` returns.
@MainActor
final class FakeUsageConsentStore {
    /// The user agreed to share.
    var isAllowed: Bool
    /// Events waiting on the device.
    private(set) var queuedEvents: Int
    /// The choices the switch stored, in order.
    private(set) var records: [Bool] = []

    init(isAllowed: Bool = false, queuedEvents: Int = 0) {
        self.isAllowed = isAllowed
        self.queuedEvents = queuedEvents
    }

    var setting: UsageSharingSetting {
        UsageSharingSetting(
            isOn: { self.isAllowed },
            record: { isOn in
                self.records.append(isOn)
                self.isAllowed = isOn
                if !isOn {
                    self.queuedEvents = 0
                }
            }
        )
    }
}

@Suite("Settings usage and diagnostics")
@MainActor
struct SettingsUsageSharingTests {
    private func makeModel(
        usageSharing: UsageSharingSetting? = nil,
        measurement: MeasurementSetting? = nil
    ) -> SettingsModel {
        SettingsModel(
            session: SessionModel(auth: FakeAuthService()),
            appVersion: AppVersionInfo(name: "Telemote", version: "1.0.0", build: "42"),
            usageSharing: usageSharing,
            measurement: measurement
        ) {}
    }

    @Test func withoutAStoreTheSwitchIsHiddenAndOff() {
        let settings = makeModel()

        #expect(!settings.showsUsageSharing)
        #expect(!settings.isUsageSharingOn)
        settings.isUsageSharingOn = true
        #expect(!settings.isUsageSharingOn)
    }

    @Test(arguments: [false, true])
    func theSwitchShowsTheStoredChoice(isAllowed: Bool) {
        let store = FakeUsageConsentStore(isAllowed: isAllowed)
        let settings = makeModel(usageSharing: store.setting)

        #expect(settings.showsUsageSharing)
        #expect(settings.isUsageSharingOn == isAllowed)
        #expect(store.records.isEmpty)
    }

    /// Off takes effect before the setter returns: by the next line the store has stopped sharing
    /// and emptied its queue.
    @Test func turningTheSwitchOffStopsSharingAtOnce() {
        let store = FakeUsageConsentStore(isAllowed: true, queuedEvents: 12)
        let settings = makeModel(usageSharing: store.setting)

        settings.isUsageSharingOn = false

        #expect(store.records == [false])
        #expect(!store.isAllowed)
        #expect(store.queuedEvents == 0)
        #expect(!settings.isUsageSharingOn)
    }

    @Test func turningTheSwitchOnStoresTheChoiceOnce() {
        let store = FakeUsageConsentStore()
        let settings = makeModel(usageSharing: store.setting)

        settings.isUsageSharingOn = true
        settings.isUsageSharingOn = true

        #expect(store.records == [true])
        #expect(settings.isUsageSharingOn)
    }

    /// Onboarding's consent step stores Share after the settings model was made: the switch shows
    /// the stored choice, not an old copy.
    @Test func theSwitchFollowsAChoiceStoredElsewhere() {
        let store = FakeUsageConsentStore()
        let settings = makeModel(usageSharing: store.setting)
        #expect(!settings.isUsageSharingOn)

        store.isAllowed = true

        #expect(settings.isUsageSharingOn)
        #expect(store.records.isEmpty)
    }

    @Test func turningTheSwitchRedrawsIt() {
        let store = FakeUsageConsentStore(isAllowed: true)
        let settings = makeModel(usageSharing: store.setting)
        let redraws = CallRecorder()

        withObservationTracking {
            _ = settings.isUsageSharingOn
        } onChange: {
            MainActor.assumeIsolated { redraws.record() }
        }
        settings.isUsageSharingOn = false

        #expect(redraws.callCount == 1)
    }

    /// The two privacy switches are independent: each reads and writes its own store.
    @Test func eachPrivacySwitchKeepsItsOwnChoice() {
        let usage = FakeUsageConsentStore(isAllowed: true)
        let measurement = FakeMeasurementStore(defaultIsOn: true)
        let settings = makeModel(usageSharing: usage.setting, measurement: measurement.setting)
        #expect(settings.showsUsageSharing)
        #expect(settings.showsMeasurement)

        settings.isMeasurementOn = false

        #expect(usage.records.isEmpty)
        #expect(settings.isUsageSharingOn)
        #expect(measurement.records == [false])

        settings.isUsageSharingOn = false

        #expect(usage.records == [false])
        #expect(measurement.records == [false])
        #expect(!settings.isMeasurementOn)
    }
}
