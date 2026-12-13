import Foundation
import Testing

@testable import OnboardingFeature

/// A private `UserDefaults` suite, removed when the test ends.
@MainActor
private final class TemporaryDefaults {
    let name: String
    let defaults: UserDefaults?

    init() {
        let name = "app.telemote.tests.\(UUID().uuidString)"
        self.name = name
        defaults = UserDefaults(suiteName: name)
    }

    func remove() {
        defaults?.removePersistentDomain(forName: name)
    }
}

@MainActor
@Suite("Onboarding progress store")
struct OnboardingProgressStoreTests {
    @Test func theMemoryStoreKeepsTheLastSave() {
        let store = InMemoryOnboardingProgressStore()
        #expect(store.load() == OnboardingProgress())
        let progress = OnboardingProgress(hasSeenWelcome: true)
        store.save(progress)
        #expect(store.load() == progress)
    }

    @Test func userDefaultsKeepTheProgressAcrossLaunches() throws {
        let temporary = TemporaryDefaults()
        defer { temporary.remove() }
        let defaults = try #require(temporary.defaults)

        let first = UserDefaultsOnboardingProgressStore(defaults: defaults)
        #expect(first.load() == OnboardingProgress())
        let progress = OnboardingProgress(hasSeenWelcome: true, hasSeenLocalNetworkExplainer: true)
        first.save(progress)

        let relaunched = UserDefaultsOnboardingProgressStore(defaults: defaults)
        #expect(relaunched.load() == progress)
        #expect(defaults.data(forKey: UserDefaultsOnboardingProgressStore.defaultKey) != nil)
    }

    @Test func storesWithDifferentKeysAreSeparate() throws {
        let temporary = TemporaryDefaults()
        defer { temporary.remove() }
        let defaults = try #require(temporary.defaults)

        let one = UserDefaultsOnboardingProgressStore(defaults: defaults, key: "one")
        let other = UserDefaultsOnboardingProgressStore(defaults: defaults, key: "other")
        one.save(OnboardingProgress(isCompleted: true))
        #expect(other.load() == OnboardingProgress())
        #expect(one.load().isCompleted)
    }

    @Test func aDamagedRecordStartsFresh() throws {
        let temporary = TemporaryDefaults()
        defer { temporary.remove() }
        let defaults = try #require(temporary.defaults)

        defaults.set(Data("not json".utf8), forKey: UserDefaultsOnboardingProgressStore.defaultKey)
        let store = UserDefaultsOnboardingProgressStore(defaults: defaults)
        #expect(store.load() == OnboardingProgress())
    }

    @Test func missingFieldsReadAsNotSeen() throws {
        let decoder = JSONDecoder()
        let empty = try decoder.decode(OnboardingProgress.self, from: Data("{}".utf8))
        #expect(empty == OnboardingProgress())

        let partial = try decoder.decode(OnboardingProgress.self, from: Data(#"{"hasSeenWelcome":true}"#.utf8))
        #expect(partial == OnboardingProgress(hasSeenWelcome: true))
    }

    @Test func encodingRoundTrips() throws {
        let progress = OnboardingProgress(hasSeenWelcome: true, hasSeenLocalNetworkExplainer: false, isCompleted: true)
        let data = try JSONEncoder().encode(progress)
        #expect(try JSONDecoder().decode(OnboardingProgress.self, from: data) == progress)
    }
}
