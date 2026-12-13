import Foundation

/// What the first-run flow has already shown, so each step appears once.
public struct OnboardingProgress: Hashable, Codable, Sendable {
    /// The value screen was shown and the user went on.
    public var hasSeenWelcome: Bool
    /// The local network explainer was shown and discovery (with the iOS prompt) started.
    public var hasSeenLocalNetworkExplainer: Bool
    /// Onboarding ended with a paired TV (`OnboardingModel.complete()`).
    public var isCompleted: Bool

    private enum CodingKeys: String, CodingKey {
        case hasSeenWelcome
        case hasSeenLocalNetworkExplainer
        case isCompleted
    }

    public init(hasSeenWelcome: Bool = false, hasSeenLocalNetworkExplainer: Bool = false, isCompleted: Bool = false) {
        self.hasSeenWelcome = hasSeenWelcome
        self.hasSeenLocalNetworkExplainer = hasSeenLocalNetworkExplainer
        self.isCompleted = isCompleted
    }

    /// Missing keys read as false, so a record from an older version still loads.
    public init(from decoder: any Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        hasSeenWelcome = try container.decodeIfPresent(Bool.self, forKey: .hasSeenWelcome) ?? false
        hasSeenLocalNetworkExplainer =
            try container.decodeIfPresent(Bool.self, forKey: .hasSeenLocalNetworkExplainer) ?? false
        isCompleted = try container.decodeIfPresent(Bool.self, forKey: .isCompleted) ?? false
    }
}

/// Keeps `OnboardingProgress` between launches.
@MainActor
public protocol OnboardingProgressStore {
    func load() -> OnboardingProgress
    func save(_ progress: OnboardingProgress)
}

/// Keeps the progress as JSON under one `UserDefaults` key. A damaged record reads as a fresh
/// start, which only shows the first-run screens again.
@MainActor
public final class UserDefaultsOnboardingProgressStore: OnboardingProgressStore {
    public nonisolated static let defaultKey = "app.telemote.onboarding.progress"

    private let defaults: UserDefaults
    private let key: String

    public init(defaults: UserDefaults = .standard, key: String = UserDefaultsOnboardingProgressStore.defaultKey) {
        self.defaults = defaults
        self.key = key
    }

    public func load() -> OnboardingProgress {
        guard let data = defaults.data(forKey: key),
            let progress = try? JSONDecoder().decode(OnboardingProgress.self, from: data)
        else { return OnboardingProgress() }
        return progress
    }

    public func save(_ progress: OnboardingProgress) {
        guard let data = try? JSONEncoder().encode(progress) else { return }
        defaults.set(data, forKey: key)
    }
}

/// Keeps the progress in memory: tests, previews and UI tests that start fresh.
@MainActor
public final class InMemoryOnboardingProgressStore: OnboardingProgressStore {
    public private(set) var progress: OnboardingProgress

    public init(_ progress: OnboardingProgress = OnboardingProgress()) {
        self.progress = progress
    }

    public func load() -> OnboardingProgress {
        progress
    }

    public func save(_ progress: OnboardingProgress) {
        self.progress = progress
    }
}
