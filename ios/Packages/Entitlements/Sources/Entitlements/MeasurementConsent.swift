import Foundation
import Observation

/// Keeps the measurement choice on this device; it never goes to our backend. The app reads it
/// synchronously at launch.
@MainActor
public protocol MeasurementChoiceStoring {
    func load() -> MeasurementChoice
    func save(_ choice: MeasurementChoice)
}

/// Keeps the choice under one `UserDefaults` key, as the raw value ("notAsked", "granted",
/// "declined"). A missing or unknown value reads as `notAsked`.
@MainActor
public final class UserDefaultsMeasurementChoiceStore: MeasurementChoiceStoring {
    public nonisolated static let defaultKey = "app.telemote.measurement.choice"

    private let defaults: UserDefaults
    private let key: String

    public init(defaults: UserDefaults = .standard, key: String = UserDefaultsMeasurementChoiceStore.defaultKey) {
        self.defaults = defaults
        self.key = key
    }

    public func load() -> MeasurementChoice {
        defaults.string(forKey: key).flatMap(MeasurementChoice.init(rawValue:)) ?? .notAsked
    }

    public func save(_ choice: MeasurementChoice) {
        defaults.set(choice.rawValue, forKey: key)
    }
}

/// Keeps the choice in memory: tests, previews and UI tests that start fresh.
@MainActor
public final class InMemoryMeasurementChoiceStore: MeasurementChoiceStoring {
    public private(set) var choice: MeasurementChoice

    public init(_ choice: MeasurementChoice = .notAsked) {
        self.choice = choice
    }

    public func load() -> MeasurementChoice {
        choice
    }

    public func save(_ choice: MeasurementChoice) {
        self.choice = choice
    }
}

/// Apple Ads measurement on this device (#23): the user's choice, the App Store storefront's country
/// and what they allow. The app makes one at launch and shares it:
/// - the onboarding consent step asks while `needsPrompt` is true and calls `record(_:)`;
/// - the Settings toggle shows `mayCollect` and calls `setAllowed(_:)`;
/// - the purchase service collects the attribution token while `mayCollect` is true
///   (`mayCollectUpdates()`).
@MainActor
@Observable
public final class MeasurementConsent {
    /// The user's answer, as the store keeps it.
    public private(set) var choice: MeasurementChoice
    /// The App Store storefront's country (ISO 3166-1 alpha-3, upper case), or nil while unknown.
    public private(set) var storefrontCountry: String?

    @ObservationIgnored private let store: any MeasurementChoiceStoring
    @ObservationIgnored private let policy: MeasurementPolicy
    @ObservationIgnored private var subscribers: [Int: AsyncStream<Bool>.Continuation] = [:]
    @ObservationIgnored private var nextSubscriberID = 0

    /// Starts from the stored choice. Pass the storefront's country when it is already known;
    /// otherwise give it to `updateStorefront(country:)` once StoreKit reports it.
    public init(
        store: any MeasurementChoiceStoring,
        storefrontCountry: String? = nil,
        policy: MeasurementPolicy = MeasurementPolicy()
    ) {
        self.store = store
        self.policy = policy
        choice = store.load()
        self.storefrontCountry = MeasurementPolicy.normalizedCountry(storefrontCountry)
    }

    /// True when the storefront needs consent before collecting, which is also the case while it is
    /// unknown.
    public var requiresConsent: Bool {
        policy.requiresConsent(storefrontCountry: storefrontCountry)
    }

    /// True when the attribution token may be collected now.
    public var mayCollect: Bool {
        policy.mayCollect(storefrontCountry: storefrontCountry, choice: choice)
    }

    /// True when the onboarding consent step should ask: consent is needed and not answered yet.
    public var needsPrompt: Bool {
        policy.needsPrompt(storefrontCountry: storefrontCountry, choice: choice)
    }

    /// Records the user's answer (the onboarding consent step) and keeps it.
    public func record(_ choice: MeasurementChoice) {
        let couldCollect = mayCollect
        self.choice = choice
        store.save(choice)
        publish(ifChangedFrom: couldCollect)
    }

    /// The Settings toggle: on records `granted`, off records `declined`.
    public func setAllowed(_ allowed: Bool) {
        record(allowed ? .granted : .declined)
    }

    /// Takes the storefront's country from StoreKit (ISO 3166-1 alpha-3), or nil when it is unknown.
    public func updateStorefront(country: String?) {
        let couldCollect = mayCollect
        storefrontCountry = MeasurementPolicy.normalizedCountry(country)
        publish(ifChangedFrom: couldCollect)
    }

    /// `mayCollect` now, then each time it changes, for as long as the stream is kept.
    public func mayCollectUpdates() -> AsyncStream<Bool> {
        let (stream, continuation) = AsyncStream.makeStream(of: Bool.self)
        nextSubscriberID += 1
        let id = nextSubscriberID
        subscribers[id] = continuation
        continuation.onTermination = { [weak self] _ in
            guard let self else { return }
            Task { @MainActor in self.removeSubscriber(id) }
        }
        continuation.yield(mayCollect)
        return stream
    }

    /// The number of `mayCollectUpdates()` streams still kept (tests).
    var subscriberCount: Int { subscribers.count }

    private func publish(ifChangedFrom couldCollect: Bool) {
        let canCollect = mayCollect
        guard canCollect != couldCollect else { return }
        for subscriber in subscribers.values {
            subscriber.yield(canCollect)
        }
    }

    private func removeSubscriber(_ id: Int) {
        subscribers[id] = nil
    }
}
