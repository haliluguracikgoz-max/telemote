import Dispatch
import Foundation
import Synchronization
import Testing

@testable import Discovery

@Suite("Concurrency helpers")
struct ConcurrencyTests {
    @Test func returnsTheValueInTime() async {
        let value = await withDeadline(.seconds(5)) { 42 }
        #expect(value == 42)
    }

    @Test func aThrowingOperationGivesNil() async {
        let value: Int? = await withDeadline(.seconds(5)) { throw CancellationError() }
        #expect(value == nil)
    }

    /// The deadline holds even for work that never checks for cancellation.
    @Test func returnsAtTheDeadlineForUncancellableWork() async {
        let clock = ContinuousClock()
        let started = clock.now
        let value: Int? = await withDeadline(.milliseconds(100)) {
            await withCheckedContinuation { continuation in
                DispatchQueue.global().asyncAfter(deadline: .now() + 10) {
                    continuation.resume(returning: 1)
                }
            }
        }
        #expect(value == nil)
        #expect(clock.now - started < .seconds(5))
    }

    @Test func returnsAtOnceWhenTheCallerIsCancelled() async {
        let clock = ContinuousClock()
        let started = clock.now
        let caller = Task {
            await withDeadline(.seconds(30)) {
                try await Task.sleep(for: .seconds(30))
                return 1
            }
        }
        try? await Task.sleep(for: .milliseconds(50))
        caller.cancel()
        let value = await caller.value
        #expect(value == nil)
        #expect(clock.now - started < .seconds(5))
    }

    @Test func runsEveryElementWithinTheLimit() async {
        let counter = ConcurrencyCounter()
        await forEachConcurrently(Array(0..<40), maximum: 4) { element in
            counter.start(element)
            try? await Task.sleep(for: .milliseconds(5))
            counter.finish()
        }
        let counts = counter.counts
        #expect(counts.finished.sorted() == Array(0..<40))
        #expect(counts.peak <= 4)
        #expect(counts.peak >= 1)
        #expect(counts.running == 0)
    }

    @Test func startsNothingMoreOnceCancelled() async {
        let counter = ConcurrencyCounter()
        let work = Task {
            await forEachConcurrently(Array(0..<40), maximum: 4) { element in
                counter.start(element)
                try? await Task.sleep(for: .seconds(30))
                counter.finish()
            }
        }
        #expect(await eventually { counter.counts.running == 4 })
        work.cancel()
        await work.value
        #expect(counter.counts.finished.count == 4)
        #expect(counter.counts.running == 0)
    }
}

/// Counts how many bodies run at once.
final class ConcurrencyCounter: Sendable {
    struct Counts: Sendable {
        var running = 0
        var peak = 0
        var finished: [Int] = []
    }

    private let state = Mutex(Counts())

    var counts: Counts {
        state.withLock { $0 }
    }

    func start(_ element: Int) {
        state.withLock { counts in
            counts.running += 1
            counts.peak = max(counts.peak, counts.running)
            counts.finished.append(element)
        }
    }

    func finish() {
        state.withLock { $0.running -= 1 }
    }
}

@Suite("Platform networking")
struct PlatformNetworkingTests {
    /// A datagram sent to the channel's own port on the loopback interface comes back with its sender.
    @Test func roundTripsADatagramOverLoopback() async throws {
        let channel = try POSIXDatagramChannel()
        defer { channel.close() }
        let port = try #require(channel.localPort)
        let payload = Data("M-SEARCH * HTTP/1.1\r\n\r\n".utf8)
        try await channel.send(payload, to: "127.0.0.1", port: port)
        let received = await withDeadline(.seconds(5)) {
            var iterator = channel.datagrams.makeAsyncIterator()
            return await iterator.next()
        }
        let datagram = try #require(received.flatMap { $0 })
        #expect(datagram.payload == payload)
        #expect(datagram.host == "127.0.0.1")
        #expect(datagram.port == port)
    }

    @Test func refusesInvalidDestinationsAndSendingAfterClose() async throws {
        let channel = try POSIXDatagramChannel()
        let payload = Data("x".utf8)
        await #expect(throws: DatagramChannelError.invalidAddress) {
            try await channel.send(payload, to: "fe80::1", port: 1900)
        }
        await #expect(throws: DatagramChannelError.invalidAddress) {
            try await channel.send(payload, to: "127.0.0.1", port: 0)
        }
        channel.close()
        channel.close()
        await #expect(throws: DatagramChannelError.closed) {
            try await channel.send(payload, to: "127.0.0.1", port: 1900)
        }
    }

    @Test func readsTheLoopbackInterface() {
        let interfaces = SystemNetworkInterfaces().currentInterfaces()
        let loopback = interfaces.first { $0.address == "127.0.0.1" }
        #expect(loopback?.isLoopback == true)
        #expect(loopback?.netmask == "255.0.0.0")
        #expect(SubnetPlanner.preferredInterface(among: interfaces.filter(\.isLoopback)) == nil)
    }
}
