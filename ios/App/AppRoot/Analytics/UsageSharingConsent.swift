import Foundation
import Observation

/// The answer to "Share usage and diagnostics" (ADR 0004): asked once during onboarding in every
/// storefront, off until the user agrees, changed later with the Settings switch. Nothing is
/// recorded or sent before a yes. `UsageAnalytics` owns it and acts on a change.
@MainActor
@Observable
final class UsageSharingConsent {
    enum Answer: String, Sendable {
        case shared
        case declined
    }

    /// nil until the user answers.
    private(set) var answer: Answer?
    @ObservationIgnored private let store: any UsageSharingChoiceStoring

    init(store: any UsageSharingChoiceStoring) {
        self.store = store
        answer = store.load()
    }

    /// True only after a yes.
    var isSharing: Bool { answer == .shared }

    /// Stores the answer. Only `UsageAnalytics.setSharing(_:)` calls it, so that turning sharing
    /// off also deletes the queue and stops MetricKit forwarding.
    func record(_ isOn: Bool) {
        let answer: Answer = isOn ? .shared : .declined
        self.answer = answer
        store.save(answer)
    }
}

/// Keeps the usage-sharing answer on this device; it never goes to our backend.
@MainActor
protocol UsageSharingChoiceStoring {
    func load() -> UsageSharingConsent.Answer?
    func save(_ answer: UsageSharingConsent.Answer)
}

/// Keeps the answer under one `UserDefaults` key as its raw value; a missing or unknown value reads
/// as no answer.
@MainActor
final class UserDefaultsUsageSharingChoiceStore: UsageSharingChoiceStoring {
    nonisolated static let defaultKey = "app.telemote.usageSharing.answer"
    private let defaults: UserDefaults
    private let key: String

    init(defaults: UserDefaults = .standard, key: String = UserDefaultsUsageSharingChoiceStore.defaultKey) {
        self.defaults = defaults
        self.key = key
    }

    func load() -> UsageSharingConsent.Answer? {
        defaults.string(forKey: key).flatMap { UsageSharingConsent.Answer(rawValue: $0) }
    }

    func save(_ answer: UsageSharingConsent.Answer) {
        defaults.set(answer.rawValue, forKey: key)
    }
}

/// Keeps the answer in memory: unit tests and UI tests that start fresh.
@MainActor
final class InMemoryUsageSharingChoiceStore: UsageSharingChoiceStoring {
    private var answer: UsageSharingConsent.Answer?

    init(_ answer: UsageSharingConsent.Answer? = nil) {
        self.answer = answer
    }

    func load() -> UsageSharingConsent.Answer? { answer }

    func save(_ answer: UsageSharingConsent.Answer) {
        self.answer = answer
    }
}
