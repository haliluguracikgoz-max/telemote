import RemoteCore
import Testing

@testable import PairingFeature

@Suite("Troubleshooting center")
@MainActor
struct TroubleshootingModelTests {
    // MARK: - Brand-aware topics

    @Test("Roku Limited mode leads with the Roku setting, suggested and focused")
    func limitedModeTopics() {
        let model = TroubleshootingModel(
            context: TroubleshootingContext(entryPoint: .remote, tvProtocol: .rokuECP, issue: .limitedMode)
        ) { _ in .passed }
        #expect(model.items.first?.topic == .tvSettings(.roku))
        #expect(model.items.first?.isSuggested == true)
        #expect(model.items.dropFirst().allSatisfy { !$0.isSuggested })
        #expect(model.focusedTopic == .tvSettings(.roku))
    }

    @Test("Discovery without a TV starts with the permission and shows every brand")
    func discoveryTopics() {
        let topics = TroubleshootingTopic.topics(for: TroubleshootingContext(entryPoint: .discovery))
        #expect(
            topics == [
                .localNetworkPermission, .sameNetwork, .tvPower(nil), .restartTV(nil), .vpn, .clientIsolation,
                .tvSettings(nil), .findIPAddress(nil),
            ])
        let model = TroubleshootingModel(context: TroubleshootingContext(entryPoint: .discovery)) { _ in .passed }
        #expect(model.focusedTopic == nil)
        #expect(model.items.allSatisfy { !$0.isSuggested })
    }

    @Test("Samsung Deny points to the TV's device list first")
    func samsungRejectedTopics() {
        let context = TroubleshootingContext(entryPoint: .pairing, tvProtocol: .samsungTizen, issue: .pairingRejected)
        #expect(TroubleshootingTopic.topics(for: context) == [.tvSettings(.samsung), .pairAgain, .sameNetwork])
    }

    @Test("A prompt nobody answered on a paired TV points to the TV's settings first")
    func pairingTimedOutTopics() {
        let remote = TroubleshootingContext(entryPoint: .remote, tvProtocol: .samsungTizen, issue: .pairingTimedOut)
        #expect(
            TroubleshootingTopic.topics(for: remote) == [
                .tvSettings(.samsung), .pairAgain, .sameNetwork, .tvPower(.samsung), .clientIsolation, .vpn,
            ])
        let pairing = TroubleshootingContext(entryPoint: .pairing, tvProtocol: .samsungTizen, issue: .pairingTimedOut)
        #expect(TroubleshootingTopic.topics(for: pairing).first == .sameNetwork)
    }

    @Test(
        "A known TV that gives no answer is restarted first, with the brand's steps (#28)",
        arguments: [TroubleshootingContext.EntryPoint.remote, .pairing, .discovery],
        [TVError.unreachable, .timedOut]
    )
    func silentTVTopics(entryPoint: TroubleshootingContext.EntryPoint, issue: TVError) {
        let context = TroubleshootingContext(entryPoint: entryPoint, tvProtocol: .lgWebOS, issue: issue)
        #expect(
            TroubleshootingTopic.topics(for: context) == [
                .restartTV(.lg), .tvPower(.lg), .sameNetwork, .localNetworkPermission, .vpn, .clientIsolation,
                .tvSettings(.lg), .findIPAddress(.lg),
            ])
    }

    @Test("A TV that looks off and a silent address start with turning the TV on, then a restart")
    func powerBeforeRestart() {
        // The remote shows a TV that may be off without an error.
        let off = TroubleshootingContext(entryPoint: .remote, tvProtocol: .samsungTizen)
        #expect(
            TroubleshootingTopic.topics(for: off) == [
                .tvPower(.samsung), .restartTV(.samsung), .sameNetwork, .localNetworkPermission, .vpn,
                .clientIsolation, .tvSettings(.samsung), .findIPAddress(.samsung),
            ])
        let typedAddress = TroubleshootingContext(entryPoint: .discovery, issue: .unreachable)
        #expect(
            TroubleshootingTopic.topics(for: typedAddress) == [
                .tvPower(nil), .restartTV(nil), .sameNetwork, .localNetworkPermission, .vpn, .clientIsolation,
                .tvSettings(nil), .findIPAddress(nil),
            ])
    }

    @Test("A TV that refuses the connection is restarted after its settings were checked")
    func refusedConnectionTopics() {
        let context = TroubleshootingContext(entryPoint: .pairing, tvProtocol: .rokuECP, issue: .connectionRefused)
        #expect(
            TroubleshootingTopic.topics(for: context) == [
                .tvSettings(.roku), .restartTV(.roku), .tvPower(.roku), .sameNetwork, .localNetworkPermission,
                .vpn, .clientIsolation, .findIPAddress(.roku),
            ])
    }

    @Test("Pair again needs a known TV and never shows on the discovery screen")
    func pairAgainNeedsATV() {
        let discovery = TroubleshootingContext(entryPoint: .discovery, tvProtocol: .lgWebOS, issue: .unauthorized)
        #expect(!TroubleshootingTopic.topics(for: discovery).contains(.pairAgain))
        let remote = TroubleshootingContext(entryPoint: .remote, tvProtocol: .lgWebOS, issue: .unauthorized)
        #expect(TroubleshootingTopic.topics(for: remote).first == .pairAgain)
    }

    @Test("Every error opens a non-empty checklist without duplicates")
    func everyIssueHasTopics() {
        let issues: [TVError?] = [
            nil, .unreachable, .connectionRefused, .timedOut, .pairingRequired, .pairingRejected, .pairingTimedOut,
            .invalidPairingCode, .unauthorized, .unsupported, .limitedMode, .certificateChanged, .untrustedHost,
            .protocolViolation("x"), .disabledRemotely, .cancelled,
        ]
        for issue in issues {
            for entryPoint in [TroubleshootingContext.EntryPoint.discovery, .pairing, .remote] {
                let topics = TroubleshootingTopic.topics(
                    for: TroubleshootingContext(entryPoint: entryPoint, tvProtocol: .androidTVRemote, issue: issue))
                #expect(!topics.isEmpty, "\(String(describing: issue))")
                #expect(Set(topics).count == topics.count, "\(String(describing: issue))")
            }
        }
    }

    // MARK: - Test again

    @Test("Test again runs the injected check and shows its progress and result")
    func testAgainPasses() async {
        let checks = Recorder<TroubleshootingTopic>()
        let release = Gate()
        let model = TroubleshootingModel(
            context: TroubleshootingContext(entryPoint: .remote, tvProtocol: .samsungTizen, issue: .unreachable)
        ) { topic in
            await checks.append(topic)
            try? await release.wait()
            return .passed
        }
        model.testAgain(.sameNetwork)
        #expect(model.isTesting)
        #expect(model.item(for: .sameNetwork)?.status == .testing)
        #expect(model.focusedTopic == .sameNetwork)

        model.testAgain(.vpn)
        #expect(model.item(for: .vpn)?.status == .notTested)

        await release.open()
        await waitUntil("the result") { !model.isTesting }
        #expect(model.item(for: .sameNetwork)?.status == .passed)
        #expect(model.isResolved)
        #expect(await checks.values == [.sameNetwork])
    }

    @Test("A failed check keeps the error and leaves the problem unresolved")
    func testAgainFails() async {
        let model = TroubleshootingModel(
            context: TroubleshootingContext(entryPoint: .pairing, tvProtocol: .rokuECP, issue: .limitedMode)
        ) { _ in .failed(.limitedMode) }
        model.testAgain(.tvSettings(.roku))
        await waitUntil("the result") { !model.isTesting }
        #expect(model.item(for: .tvSettings(.roku))?.status == .failed(.limitedMode))
        #expect(!model.isResolved)
    }

    @Test("Items without a check and topics the center does not list are ignored")
    func untestableTopics() {
        let model = TroubleshootingModel(context: TroubleshootingContext(entryPoint: .discovery)) { _ in .passed }
        model.testAgain(.findIPAddress(nil))
        model.testAgain(.pairAgain)
        // No TV is known: any other TV that answers would pass the check.
        model.testAgain(.restartTV(nil))
        #expect(!model.isTesting)
        model.focus(.pairAgain)
        #expect(model.focusedTopic == nil)
    }

    @Test("Back in the foreground, the focused item is tested again until it passes")
    func foregroundRetest() async {
        let checks = Recorder<TroubleshootingTopic>()
        let model = TroubleshootingModel(
            context: TroubleshootingContext(entryPoint: .remote, tvProtocol: .rokuECP, issue: .limitedMode)
        ) { topic in
            await checks.append(topic)
            return await checks.values.count == 1 ? .failed(.limitedMode) : .passed
        }
        model.appDidBecomeActive()
        await waitUntil("the first check") { model.item(for: .tvSettings(.roku))?.status == .failed(.limitedMode) }
        model.appDidBecomeActive()
        await waitUntil("the second check") { model.item(for: .tvSettings(.roku))?.status == .passed }
        model.appDidBecomeActive()
        #expect(!model.isTesting)
        #expect(await checks.values == [.tvSettings(.roku), .tvSettings(.roku)])
    }

    @Test("Back from restarting the TV, the app asks that TV without a tap")
    func foregroundRetestAfterARestart() async {
        let checks = Recorder<TroubleshootingTopic>()
        let model = TroubleshootingModel(
            context: TroubleshootingContext(entryPoint: .remote, tvProtocol: .samsungTizen, issue: .unreachable)
        ) { topic in
            await checks.append(topic)
            return .passed
        }
        #expect(model.items.first?.topic == .restartTV(.samsung))
        #expect(model.items.first?.isSuggested == true)
        model.appDidBecomeActive()
        await waitUntil("the result") { model.isResolved }
        #expect(await checks.values == [.restartTV(.samsung)])
    }

    @Test("Cancel stops a running check and ignores its late result")
    func cancelRunningCheck() async {
        let release = Gate()
        let model = TroubleshootingModel(context: TroubleshootingContext(entryPoint: .discovery)) { _ in
            try? await release.wait()
            return .passed
        }
        model.focus(.localNetworkPermission)
        model.testAgain(.localNetworkPermission)
        #expect(model.isTesting)
        model.cancel()
        #expect(!model.isTesting)
        #expect(model.item(for: .localNetworkPermission)?.status == .notTested)
        await release.open()
        for _ in 0..<50 {
            await Task.yield()
        }
        #expect(!model.isResolved)
    }
}
