import Foundation
import Testing

@testable import Transport

@Suite("One-shot results and locks")
struct LockingTests {
    @Test func aResultBeforeTheWaitIsKept() async throws {
        let oneShot = OneShot<Int>()
        #expect(oneShot.resolve(.success(1)))
        #expect(!oneShot.resolve(.success(2)))
        #expect(oneShot.isResolved)
        #expect(try await oneShot.value() == 1)
    }

    @Test func aWaiterGetsTheFirstResult() async throws {
        let oneShot = OneShot<String>()
        let waiter = Task { try await oneShot.value() }
        await Task.yield()
        #expect(oneShot.resolve(.success("ready")))
        #expect(!oneShot.resolve(.failure(TransportError.timedOut)))
        #expect(try await waiter.value == "ready")
    }

    @Test func failuresAreDelivered() async {
        let oneShot = OneShot<Void>()
        oneShot.resolve(.failure(TransportError.timedOut))
        await #expect(throws: TransportError.timedOut) {
            try await oneShot.value()
        }
        await #expect(throws: TransportError.closed) {
            try await oneShot.value()
        }
    }

    @Test func exactlyOneRacerWins() async {
        let oneShot = OneShot<Int>()
        let winners = await withTaskGroup(of: Bool.self, returning: Int.self) { group in
            for index in 0..<64 {
                group.addTask { oneShot.resolve(.success(index)) }
            }
            var count = 0
            for await won in group where won {
                count += 1
            }
            return count
        }
        #expect(winners == 1)
    }

    @Test func lockedValuesSurviveConcurrentUpdates() async {
        let counter = Locked(0)
        await withTaskGroup(of: Void.self) { group in
            for _ in 0..<100 {
                group.addTask {
                    for _ in 0..<10 {
                        counter.withLock { $0 += 1 }
                    }
                }
            }
        }
        #expect(counter.value == 1_000)
        counter.set(5)
        let doubled = counter.withLock { value in
            value *= 2
            return value
        }
        #expect(doubled == 10)
    }
}
