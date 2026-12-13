import Observation
import RemoteCore

/// The outcome of a "Test again" check, reported by the app's injected closure.
public enum TroubleshootingTestResult: Hashable, Sendable {
    /// The check passed (for example the TV answers now).
    case passed
    /// Still failing; the error, when the check produced one.
    case failed(TVError?)
}

/// Where an item's check stands.
public enum TroubleshootingTestStatus: Hashable, Sendable {
    case notTested
    case testing
    case passed
    case failed(TVError?)
}

/// One row of the troubleshooting center.
public struct TroubleshootingItem: Identifiable, Hashable, Sendable {
    public let topic: TroubleshootingTopic
    /// Listed first and highlighted: the most likely fix for the problem that opened the center.
    public let isSuggested: Bool
    public var status: TroubleshootingTestStatus

    public init(
        topic: TroubleshootingTopic,
        isSuggested: Bool = false,
        status: TroubleshootingTestStatus = .notTested
    ) {
        self.topic = topic
        self.isSuggested = isSuggested
        self.status = status
    }

    public var id: TroubleshootingTopic { topic }
}

/// Drives the troubleshooting center: a brand-aware checklist (spec §8.3) where each testable item
/// runs the app's check again. Reachable from discovery, from pairing failures and from the remote's
/// error states; the context says which, and what went wrong.
///
/// When the user leaves the app to fix something (the TV menu, iOS Settings), the focused item is
/// tested again when the app returns to the foreground (`appDidBecomeActive()`).
@MainActor
@Observable
public final class TroubleshootingModel {
    public let context: TroubleshootingContext
    public private(set) var items: [TroubleshootingItem]
    /// The item the user works on; it is tested again on return to the foreground. Starts on the
    /// suggested item when an error opened the center.
    public private(set) var focusedTopic: TroubleshootingTopic?
    /// A check is running (one at a time).
    public private(set) var isTesting = false
    /// A check passed: the problem looks fixed.
    public private(set) var isResolved = false

    private let test: @Sendable (TroubleshootingTopic) async -> TroubleshootingTestResult
    @ObservationIgnored private var testTask: Task<Void, Never>?
    @ObservationIgnored private var testRunID = 0

    /// - Parameter test: runs the check behind "Test again" for a topic, for example a fresh probe
    ///   of the TV, a local-network permission check or a VPN check.
    public init(
        context: TroubleshootingContext,
        test: @escaping @Sendable (TroubleshootingTopic) async -> TroubleshootingTestResult
    ) {
        self.context = context
        self.test = test
        let topics = TroubleshootingTopic.topics(for: context)
        let suggests = context.issue != nil
        items = topics.enumerated().map { index, topic in
            TroubleshootingItem(topic: topic, isSuggested: suggests && index == 0)
        }
        focusedTopic = suggests ? topics.first : nil
    }

    /// The row for a topic, if the center lists it.
    public func item(for topic: TroubleshootingTopic) -> TroubleshootingItem? {
        items.first { $0.topic == topic }
    }

    /// The user opened or acted on an item (expanded it, tapped "Open Settings").
    public func focus(_ topic: TroubleshootingTopic) {
        guard item(for: topic) != nil else { return }
        focusedTopic = topic
    }

    /// Runs the check for a testable item. Ignored while another check runs.
    public func testAgain(_ topic: TroubleshootingTopic) {
        guard topic.isTestable, !isTesting, let index = items.firstIndex(where: { $0.topic == topic }) else {
            return
        }
        focusedTopic = topic
        isTesting = true
        items[index].status = .testing
        testRunID += 1
        let runID = testRunID
        let test = self.test
        testTask = Task { [weak self] in
            let result = await test(topic)
            self?.finishTest(topic, runID: runID, result: result)
        }
    }

    /// The app returned to the foreground: test the focused item again unless it already passed.
    public func appDidBecomeActive() {
        guard let topic = focusedTopic, let item = item(for: topic), topic.isTestable else { return }
        switch item.status {
        case .notTested, .failed:
            testAgain(topic)
        case .testing, .passed:
            break
        }
    }

    /// Stops a running check (the screen closed).
    public func cancel() {
        guard isTesting else { return }
        testRunID += 1
        testTask?.cancel()
        testTask = nil
        isTesting = false
        for index in items.indices where items[index].status == .testing {
            items[index].status = .notTested
        }
    }

    private func finishTest(_ topic: TroubleshootingTopic, runID: Int, result: TroubleshootingTestResult) {
        guard runID == testRunID else { return }
        testTask = nil
        isTesting = false
        guard let index = items.firstIndex(where: { $0.topic == topic }) else { return }
        switch result {
        case .passed:
            items[index].status = .passed
            isResolved = true
        case .failed(let error):
            items[index].status = .failed(error)
        }
    }
}
