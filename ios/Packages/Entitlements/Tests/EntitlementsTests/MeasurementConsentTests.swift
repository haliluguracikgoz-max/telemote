import Foundation
import Testing

@testable import Entitlements

/// What a test's listener has received from `mayCollectUpdates()`.
@MainActor
private final class ReceivedValues {
    var values: [Bool] = []
}

@MainActor
struct MeasurementConsentTests {
    @Test func startsFromTheStoredChoice() {
        let consent = MeasurementConsent(store: InMemoryMeasurementChoiceStore(.declined), storefrontCountry: "USA")
        #expect(consent.choice == .declined)
        #expect(!consent.mayCollect)
        #expect(!consent.needsPrompt)
    }

    @Test func consentStepAnswerIsKept() {
        let store = InMemoryMeasurementChoiceStore()
        let consent = MeasurementConsent(store: store, storefrontCountry: "FRA")
        #expect(consent.needsPrompt)
        #expect(!consent.mayCollect)

        consent.record(.granted)

        #expect(store.choice == .granted)
        #expect(consent.mayCollect)
        #expect(!consent.needsPrompt)
    }

    @Test func settingsToggleRecordsTheAnswer() {
        let store = InMemoryMeasurementChoiceStore()
        let consent = MeasurementConsent(store: store, storefrontCountry: "USA")
        #expect(consent.mayCollect, "Outside the consent regions it is on until turned off")

        consent.setAllowed(false)
        #expect(store.choice == .declined)
        #expect(!consent.mayCollect)

        consent.setAllowed(true)
        #expect(store.choice == .granted)
        #expect(consent.mayCollect)
    }

    @Test func unknownStorefrontNeedsConsentUntilKnown() {
        let consent = MeasurementConsent(store: InMemoryMeasurementChoiceStore())
        #expect(consent.storefrontCountry == nil)
        #expect(consent.requiresConsent)
        #expect(consent.needsPrompt)
        #expect(!consent.mayCollect)

        consent.updateStorefront(country: "usa")

        #expect(consent.storefrontCountry == "USA")
        #expect(!consent.requiresConsent)
        #expect(!consent.needsPrompt)
        #expect(consent.mayCollect)
    }

    @Test func updatesStartWithTheValueAndReportChanges() async {
        let consent = MeasurementConsent(store: InMemoryMeasurementChoiceStore())
        let updates = consent.mayCollectUpdates()
        consent.updateStorefront(country: "USA")  // Elsewhere and not asked: on.
        consent.updateStorefront(country: "CAN")  // Still on: nothing new.
        consent.setAllowed(false)  // Off.
        consent.updateStorefront(country: "DEU")  // Consent region, declined: still off.
        consent.record(.granted)  // On.

        let received = ReceivedValues()
        let listener = Task {
            for await mayCollect in updates {
                received.values.append(mayCollect)
            }
        }
        defer { listener.cancel() }
        #expect(await eventually { received.values.count >= 4 })
        #expect(received.values == [false, true, false, true])
    }

    @Test func droppedUpdatesAreForgotten() async {
        let consent = MeasurementConsent(store: InMemoryMeasurementChoiceStore())
        let listener = Task {
            for await _ in consent.mayCollectUpdates() {}
        }
        #expect(await eventually { consent.subscriberCount == 1 })

        listener.cancel()

        #expect(await eventually { consent.subscriberCount == 0 })
    }

    // MARK: - Stores

    @Test func userDefaultsKeepTheChoiceAcrossLaunches() throws {
        let suite = "app.telemote.tests.\(UUID().uuidString)"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }

        #expect(UserDefaultsMeasurementChoiceStore(defaults: defaults).load() == .notAsked)
        UserDefaultsMeasurementChoiceStore(defaults: defaults).save(.declined)
        #expect(UserDefaultsMeasurementChoiceStore(defaults: defaults).load() == .declined)
        #expect(defaults.string(forKey: UserDefaultsMeasurementChoiceStore.defaultKey) == "declined")
    }

    @Test func unknownStoredValueReadsAsNotAsked() throws {
        let suite = "app.telemote.tests.\(UUID().uuidString)"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        defaults.set("maybe", forKey: UserDefaultsMeasurementChoiceStore.defaultKey)

        #expect(UserDefaultsMeasurementChoiceStore(defaults: defaults).load() == .notAsked)
    }
}
