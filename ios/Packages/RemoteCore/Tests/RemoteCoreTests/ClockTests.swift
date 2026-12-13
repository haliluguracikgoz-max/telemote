import Foundation
import RemoteCoreTesting
import Testing

@testable import RemoteCore

@Suite("Manual clock", .timeLimit(.minutes(1)))
struct ManualClockTests {
    @Test func sleeperWakesOnlyAfterItsDeadline() async throws {
        let clock = ManualClock()
        let woke = Locked(false)
        let task = Task {
            try await clock.sleep(for: .seconds(5))
            woke.set(true)
        }
        await clock.waitForSleepers(1)
        clock.advance(by: .seconds(4))
        #expect(clock.sleeperCount == 1)
        #expect(!woke.value)
        clock.advance(by: .seconds(1))
        try await task.value
        #expect(woke.value)
        #expect(clock.now.offset == .seconds(5))
    }

    @Test func sleepersWakeInDeadlineOrder() async throws {
        let clock = ManualClock()
        let order = Locked<[Int]>([])
        let late = Task {
            try await clock.sleep(for: .seconds(2))
            order.update { $0.append(2) }
        }
        let early = Task {
            try await clock.sleep(for: .seconds(1))
            order.update { $0.append(1) }
        }
        await clock.waitForSleepers(2)
        clock.advance(by: .seconds(1))
        try await early.value
        #expect(clock.sleeperCount == 1)
        clock.advance(by: .seconds(1))
        try await late.value
        #expect(order.value == [1, 2])
    }

    @Test func cancellingASleeperThrows() async {
        let clock = ManualClock()
        let task = Task {
            try await clock.sleep(for: .seconds(1))
        }
        await clock.waitForSleepers(1)
        task.cancel()
        await #expect(throws: CancellationError.self) {
            try await task.value
        }
        #expect(clock.sleeperCount == 0)
    }

    @Test func pastDeadlinesReturnAtOnce() async throws {
        let clock = ManualClock()
        clock.advance(by: .seconds(10))
        try await clock.sleep(until: ManualClock.Instant(offset: .seconds(3)))
        #expect(clock.sleeperCount == 0)
    }

    @Test func worksBehindAnExistential() async throws {
        let clock = ManualClock()
        let existential: any Clock<Duration> = clock
        let task = Task {
            try await existential.sleep(for: .milliseconds(250))
        }
        await clock.waitForSleepers(1)
        clock.advance(by: .milliseconds(250))
        try await task.value
    }

    @Test func stopwatchFollowsTheClock() {
        let clock = ManualClock()
        let stopwatch = Stopwatch(clock: clock)
        clock.advance(by: .milliseconds(1_500))
        #expect(stopwatch.elapsed == .milliseconds(1_500))
        let existential: any Clock<Duration> = clock
        let other = Stopwatch(clock: existential)
        clock.advance(by: .seconds(1))
        #expect(other.elapsed == .seconds(1))
        #expect(stopwatch.elapsed == .milliseconds(2_500))
    }
}

@Suite("State broadcaster", .timeLimit(.minutes(1)))
struct StateBroadcasterTests {
    @Test func streamsStartWithTheCurrentValue() async {
        let broadcaster = StateBroadcaster(1)
        broadcaster.send(2)
        var iterator = broadcaster.stream().makeAsyncIterator()
        #expect(await iterator.next() == 2)
        broadcaster.send(3)
        #expect(await iterator.next() == 3)
        #expect(broadcaster.value == 3)
    }

    @Test func everySubscriberGetsEveryUpdate() async {
        let broadcaster = StateBroadcaster("a")
        var first = broadcaster.stream().makeAsyncIterator()
        var second = broadcaster.stream().makeAsyncIterator()
        broadcaster.send("b")
        #expect(await first.next() == "a")
        #expect(await first.next() == "b")
        #expect(await second.next() == "a")
        #expect(await second.next() == "b")
    }

    @Test func finishEndsEveryStream() async {
        let broadcaster = StateBroadcaster(0)
        var iterator = broadcaster.stream().makeAsyncIterator()
        #expect(await iterator.next() == 0)
        broadcaster.finish()
        #expect(await iterator.next() == nil)
        broadcaster.send(5)
        #expect(broadcaster.value == 0)
        var late = broadcaster.stream().makeAsyncIterator()
        #expect(await late.next() == 0)
        #expect(await late.next() == nil)
    }

    @Test func releasingTheBroadcasterEndsStreams() async {
        var broadcaster: StateBroadcaster<Int>? = StateBroadcaster(7)
        let stream = broadcaster?.stream() ?? AsyncStream { $0.finish() }
        broadcaster = nil
        var iterator = stream.makeAsyncIterator()
        #expect(await iterator.next() == 7)
        #expect(await iterator.next() == nil)
    }

    @Test func slowSubscribersKeepTheNewestValues() async {
        let broadcaster = StateBroadcaster(0, bufferSize: 2)
        var iterator = broadcaster.stream().makeAsyncIterator()
        for value in 1...10 {
            broadcaster.send(value)
        }
        #expect(await iterator.next() == 9)
        #expect(await iterator.next() == 10)
    }

    @Test func cancelledStreamsAreDropped() async {
        let broadcaster = StateBroadcaster(0)
        let task = Task {
            for await _ in broadcaster.stream() {}
        }
        while broadcaster.subscriberCount == 0 {
            await Task.yield()
        }
        task.cancel()
        await task.value
        #expect(broadcaster.subscriberCount == 0)
    }
}
