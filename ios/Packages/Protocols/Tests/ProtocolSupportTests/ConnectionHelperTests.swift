import Foundation
import ProtocolSupport
import RemoteCore
import Testing
import Transport

@Suite("Keep-alive supervisor", .timeLimit(.minutes(1)))
struct KeepAliveSupervisorTests {
    @Test func pingsEveryIntervalWhileTheTVAnswers() async {
        let clock = ManualClock()
        let pings = AsyncCounter()
        let timeouts = AsyncCounter()
        let supervisor = KeepAliveSupervisor(
            interval: .seconds(10),
            timeout: .seconds(15),
            clock: clock,
            ping: { pings.increment() },
            onTimeout: { timeouts.increment() }
        )
        supervisor.start()
        for round in 1...4 {
            await clock.waitForSleepers(1)
            clock.advance(by: .seconds(10))
            await pings.wait(for: round)
            supervisor.noteActivity()
        }
        supervisor.stop()
        #expect(timeouts.value == 0)
        #expect(clock.sleeperCount == 0)
    }

    @Test func silenceTriggersTheTimeoutOnce() async {
        let clock = ManualClock()
        let timeouts = AsyncCounter()
        let supervisor = KeepAliveSupervisor(
            interval: .seconds(5),
            timeout: .seconds(16),
            clock: clock,
            onTimeout: { timeouts.increment() }
        )
        supervisor.start()
        for _ in 1...3 {
            await clock.waitForSleepers(1)
            clock.advance(by: .seconds(5))
        }
        await clock.waitForSleepers(1)
        #expect(timeouts.value == 0)
        clock.advance(by: .seconds(5))
        await timeouts.wait(for: 1)
        #expect(clock.sleeperCount == 0)
        clock.advance(by: .seconds(60))
        #expect(timeouts.value == 1)
    }

    @Test func messagesFromTheTVKeepTheConnectionAlive() async {
        let clock = ManualClock()
        let timeouts = AsyncCounter()
        let supervisor = KeepAliveSupervisor(
            interval: .seconds(5),
            timeout: .seconds(16),
            clock: clock,
            onTimeout: { timeouts.increment() }
        )
        supervisor.start()
        for _ in 1...10 {
            await clock.waitForSleepers(1)
            supervisor.noteActivity()
            clock.advance(by: .seconds(5))
        }
        await clock.waitForSleepers(1)
        supervisor.stop()
        #expect(timeouts.value == 0)
    }

    @Test func aLateCheckWaitsOneMoreIntervalForQueuedMessages() async {
        let clock = ManualClock()
        let timeouts = AsyncCounter()
        let supervisor = KeepAliveSupervisor(
            interval: .seconds(2),
            timeout: .seconds(16),
            clock: clock,
            onTimeout: { timeouts.increment() }
        )
        supervisor.start()
        await clock.waitForSleepers(1)
        // This process ran late (busy, or suspended in the background): the check comes 20 s on.
        clock.advance(by: .seconds(20))
        await clock.waitForSleepers(1)
        #expect(timeouts.value == 0)
        // The TV's messages queued meanwhile arrive before the next check.
        supervisor.noteActivity()
        clock.advance(by: .seconds(2))
        await clock.waitForSleepers(1)
        supervisor.stop()
        #expect(timeouts.value == 0)
    }

    @Test func aLateCheckStillFindsADeadConnection() async {
        let clock = ManualClock()
        let timeouts = AsyncCounter()
        let supervisor = KeepAliveSupervisor(
            interval: .seconds(2),
            timeout: .seconds(16),
            clock: clock,
            onTimeout: { timeouts.increment() }
        )
        supervisor.start()
        await clock.waitForSleepers(1)
        clock.advance(by: .seconds(20))
        await clock.waitForSleepers(1)
        #expect(timeouts.value == 0)
        // Nothing arrives: the next check, on time, judges the silence.
        clock.advance(by: .seconds(2))
        await timeouts.wait(for: 1)
        #expect(clock.sleeperCount == 0)
    }

    @Test func aFailingPingTriggersTheTimeout() async {
        let clock = ManualClock()
        let timeouts = AsyncCounter()
        let supervisor = KeepAliveSupervisor(
            interval: .seconds(10),
            timeout: .seconds(15),
            clock: clock,
            ping: { throw TransportError.closed },
            onTimeout: { timeouts.increment() }
        )
        supervisor.start()
        await clock.waitForSleepers(1)
        clock.advance(by: .seconds(10))
        await timeouts.wait(for: 1)
        #expect(clock.sleeperCount == 0)
    }

    @Test func stopCancelsTheWatch() async {
        let clock = ManualClock()
        let timeouts = AsyncCounter()
        let supervisor = KeepAliveSupervisor(
            interval: .seconds(5),
            timeout: .seconds(5),
            clock: clock,
            onTimeout: { timeouts.increment() }
        )
        supervisor.start()
        await clock.waitForSleepers(1)
        supervisor.stop()
        #expect(clock.sleeperCount == 0)
        clock.advance(by: .seconds(60))
        #expect(timeouts.value == 0)
    }
}

@Suite("Pending replies", .timeLimit(.minutes(1)))
struct PendingRepliesTests {
    @Test func aReplyThatArrivesDuringSendIsNotLost() async throws {
        let replies = PendingReplies<String, Int>()
        let value = try await replies.request("1", timeout: .seconds(5)) {
            _ = replies.resolve("1", with: 42)
        }
        #expect(value == 42)
        #expect(replies.pendingCount == 0)
    }

    @Test func laterRepliesReachTheWaiter() async throws {
        let replies = PendingReplies<String, String>()
        let task = Task {
            try await replies.request("abc", timeout: .seconds(30)) {}
        }
        while replies.pendingCount == 0 {
            await Task.yield()
        }
        #expect(replies.resolve("abc", with: "ok"))
        #expect(try await task.value == "ok")
        #expect(!replies.resolve("abc", with: "late"))
    }

    @Test func requestsTimeOut() async {
        let clock = ManualClock()
        let replies = PendingReplies<Int, Int>(clock: clock)
        let task = Task {
            try await replies.request(7, timeout: .seconds(10)) {}
        }
        await clock.waitForSleepers(1)
        clock.advance(by: .seconds(10))
        await #expect(throws: TVError.timedOut) {
            try await task.value
        }
        #expect(replies.pendingCount == 0)
    }

    @Test func failAllFailsEveryWaiter() async {
        let replies = PendingReplies<Int, Int>()
        let first = Task {
            try await replies.request(1, timeout: .seconds(60)) {}
        }
        let second = Task {
            try await replies.request(2, timeout: .seconds(60)) {}
        }
        while replies.pendingCount < 2 {
            await Task.yield()
        }
        replies.failAll(.unreachable)
        await #expect(throws: TVError.unreachable) {
            try await first.value
        }
        await #expect(throws: TVError.unreachable) {
            try await second.value
        }
        #expect(replies.pendingCount == 0)
    }

    @Test func aFailedSendDiscardsTheRequest() async {
        let replies = PendingReplies<Int, Int>()
        await #expect(throws: TVError.connectionRefused) {
            try await replies.request(1, timeout: .seconds(5)) {
                throw TransportError.connectionRefused
            }
        }
        #expect(replies.pendingCount == 0)
        #expect(!replies.resolve(1, with: 1))
    }

    @Test func aSendThatNeverReturnsTimesOutAtTheLimit() async {
        let clock = ManualClock()
        let replies = PendingReplies<Int, Int>(clock: clock)
        // Like Network.framework's send, it ignores cancellation: only the test lets it return.
        let release = AsyncCounter()
        let task = Task {
            try await replies.request(1, timeout: .seconds(10)) {
                await release.wait(for: 1)
            }
        }
        await clock.waitForSleepers(1)
        clock.advance(by: .seconds(10) - .milliseconds(1))
        #expect(clock.sleeperCount == 1)
        clock.advance(by: .milliseconds(1))
        await #expect(throws: TVError.timedOut) {
            try await task.value
        }
        #expect(replies.pendingCount == 0)
        // The send that returns late changes nothing.
        release.increment()
        #expect(!replies.resolve(1, with: 1))
        #expect(replies.pendingCount == 0)
    }

    @Test func aReplyDuringTheSendIsKeptUntilItReturns() async throws {
        let clock = ManualClock()
        let replies = PendingReplies<Int, Int>(clock: clock)
        let release = AsyncCounter()
        let task = Task {
            try await replies.request(1, timeout: .seconds(10)) {
                _ = replies.resolve(1, with: 42)
                await release.wait(for: 1)
            }
        }
        await clock.waitForSleepers(1)
        // Nine seconds in, the send returns: the reply that came during it is the answer.
        clock.advance(by: .seconds(9))
        release.increment()
        #expect(try await task.value == 42)
        #expect(replies.pendingCount == 0)
    }

    /// LG decides in its send whether a prompt may be shown at all: that error must win over the
    /// TV's answer that came in the meantime.
    @Test func aSendErrorWinsOverAnEarlierReply() async {
        let replies = PendingReplies<Int, Int>()
        await #expect(throws: TVError.pairingRequired) {
            try await replies.request(1, timeout: .seconds(5)) {
                _ = replies.resolve(1, with: 42)
                throw TVError.pairingRequired
            }
        }
        #expect(replies.pendingCount == 0)
    }

    @Test func aSendThatFailsLaterEndsTheRequestAtOnce() async {
        let clock = ManualClock()
        let replies = PendingReplies<Int, Int>(clock: clock)
        let failure = AsyncCounter()
        let task = Task {
            try await replies.request(1, timeout: .seconds(10)) {
                await failure.wait(for: 1)
                throw TransportError.closed
            }
        }
        await clock.waitForSleepers(1)
        failure.increment()
        await #expect(throws: TVError.unreachable) {
            try await task.value
        }
        #expect(replies.pendingCount == 0)
        #expect(clock.sleeperCount == 0)
    }

    @Test func failuresEndARequestWhoseSendHangs() async {
        let replies = PendingReplies<Int, Int>(clock: ManualClock())
        let sends = AsyncCounter()
        let release = AsyncCounter()
        let first = Task {
            try await replies.request(1, timeout: .seconds(10)) {
                sends.increment()
                await release.wait(for: 1)
            }
        }
        let second = Task {
            try await replies.request(2, timeout: .seconds(10)) {
                sends.increment()
                await release.wait(for: 1)
            }
        }
        await sends.wait(for: 2)
        #expect(replies.fail(1, with: .unauthorized))
        await #expect(throws: TVError.unauthorized) {
            try await first.value
        }
        // The socket closed: the receive loop fails every waiter.
        replies.failAll(.unreachable)
        await #expect(throws: TVError.unreachable) {
            try await second.value
        }
        #expect(replies.pendingCount == 0)
        release.increment()
    }

    @Test func eventsReachEveryWaiter() async throws {
        let replies = PendingReplies<String, Int>()
        let first = Task {
            try await replies.next("ms.channel.connect", timeout: .seconds(30))
        }
        let second = Task {
            try await replies.next("ms.channel.connect", timeout: .seconds(30))
        }
        while replies.pendingCount < 2 {
            await Task.yield()
        }
        #expect(replies.fail("other", with: .unauthorized) == false)
        #expect(replies.resolve("ms.channel.connect", with: 1))
        #expect(try await first.value == 1)
        #expect(try await second.value == 1)
    }

    @Test func cancellingTheCallerEndsTheWait() async {
        let replies = PendingReplies<Int, Int>()
        let task = Task {
            try await replies.request(3, timeout: .seconds(60)) {}
        }
        while replies.pendingCount == 0 {
            await Task.yield()
        }
        task.cancel()
        await #expect(throws: TVError.cancelled) {
            try await task.value
        }
        #expect(replies.pendingCount == 0)
    }
}

@Suite("Error mapping")
struct ErrorMappingTests {
    @Test func mapsTransportErrors() {
        #expect(TVError(mapping: TransportError.connectionRefused) == .connectionRefused)
        #expect(TVError(mapping: TransportError.timedOut) == .timedOut)
        #expect(TVError(mapping: TransportError.closed) == .unreachable)
        #expect(TVError(mapping: TransportError.tls(.certificateChanged)) == .certificateChanged)
        #expect(TVError(mapping: TransportError.tls(.untrustedHost)) == .untrustedHost)
        #expect(TVError(mapping: TransportError.unsupportedOnThisPlatform) == .unsupported)
    }

    @Test func keepsTVErrorsAndCancellation() {
        #expect(TVError(mapping: TVError.pairingRejected) == .pairingRejected)
        #expect(TVError(mapping: CancellationError()) == .cancelled)
    }

    @Test func decodingFailuresAreProtocolViolations() {
        let error = DecodingError.dataCorrupted(.init(codingPath: [], debugDescription: "bad"))
        #expect(TVError(mapping: error) == .protocolViolation("Undecodable message"))
    }
}

@Suite("Endpoint URLs")
struct EndpointURLTests {
    @Test func buildsIPv4URLs() {
        let url = EndpointURL.make(
            scheme: "wss",
            host: "192.168.1.20",
            port: 8_002,
            path: "/api/v2/channels/samsung.remote.control"
        )
        #expect(url?.absoluteString == "wss://192.168.1.20:8002/api/v2/channels/samsung.remote.control")
    }

    @Test func bracketsIPv6Literals() {
        let url = EndpointURL.make(scheme: "http", host: "fd00::1", port: 8_060, path: "/query/device-info")
        #expect(url?.absoluteString == "http://[fd00::1]:8060/query/device-info")
        #expect(EndpointURL.authority(host: "[fd00::1]", port: nil) == "[fd00::1]")
    }

    @Test func escapesIPv6Zones() {
        #expect(EndpointURL.authority(host: "fe80::1%en0", port: 3_000) == "[fe80::1%25en0]:3000")
        #expect(EndpointURL.authority(host: "[fe80::1%25en0]", port: nil) == "[fe80::1%25en0]")
        _ = EndpointURL.make(scheme: "ws", host: "fe80::1%en0", port: 3_000)
    }

    @Test func encodesQueryItems() throws {
        let url = try #require(
            EndpointURL.make(
                scheme: "wss",
                host: "10.0.0.2",
                port: 8_002,
                path: "/api/v2/channels/samsung.remote.control",
                queryItems: [URLQueryItem(name: "name", value: "VGVsZW1vdGU=")]
            )
        )
        let components = try #require(URLComponents(url: url, resolvingAgainstBaseURL: false))
        #expect(components.queryItems?.first?.value == "VGVsZW1vdGU=")
    }

    @Test(arguments: ["evil.com/x", "a@b", "", "tv local", "[::1", "1.2.3.4:80", "fe80::1%", "fe80::1%e/n"])
    func rejectsInvalidHosts(_ host: String) {
        #expect(EndpointURL.make(scheme: "http", host: host, port: 80) == nil)
    }

    @Test func rejectsInvalidPortsSchemesAndPaths() {
        #expect(EndpointURL.authority(host: "10.0.0.1", port: 0) == nil)
        #expect(EndpointURL.authority(host: "10.0.0.1", port: 70_000) == nil)
        #expect(EndpointURL.make(scheme: "1ws", host: "10.0.0.1") == nil)
        #expect(EndpointURL.make(scheme: "ws", host: "10.0.0.1", path: "no-slash") == nil)
        #expect(EndpointURL.make(scheme: "ws", host: "tv.local")?.absoluteString == "ws://tv.local")
    }

    /// A saved host may be damaged: whatever URL comes out of a random host keeps the scheme, port
    /// and path it was given, with no user info, query or fragment slipped in through the host.
    @Test func randomHostsStayInsideTheAuthority() {
        var generator = SplitMix64(seed: 0xE4D_0001)
        let alphabet = Array("abcXYZ019-.:%[]/@?#&= é")
        var built = 0
        for _ in 0..<4_000 {
            let length = Int.random(in: 0...24, using: &generator)
            let host = String((0..<length).map { _ in alphabet[Int.random(in: alphabet.indices, using: &generator)] })
            let port = Bool.random(using: &generator) ? nil : Int.random(in: -1...70_000, using: &generator)
            guard let url = EndpointURL.make(scheme: "http", host: host, port: port, path: "/x") else { continue }
            built += 1
            let components = URLComponents(url: url, resolvingAgainstBaseURL: false)
            #expect(url.scheme == "http", "\(host)")
            #expect(components?.user == nil && components?.password == nil, "\(host)")
            #expect(components?.path == "/x" && components?.query == nil && components?.fragment == nil, "\(host)")
            #expect(components?.port == port, "\(host)")
        }
        #expect(built > 50)
    }
}
