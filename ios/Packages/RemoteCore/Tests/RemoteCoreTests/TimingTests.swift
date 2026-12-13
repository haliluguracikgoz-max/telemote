import Foundation
import RemoteCore
import Testing

@Suite("Exponential backoff")
struct BackoffTests {
    private func seconds(_ duration: Duration) -> Double {
        duration.secondsValue
    }

    @Test func backoffGrowsAndCaps() {
        let backoff = ExponentialBackoff(initial: .milliseconds(250), maximum: .seconds(4), multiplier: 2, jitter: 0)
        #expect(abs(seconds(backoff.delay(forAttempt: 1, randomUnit: 0.5)) - 0.25) < 1e-9)
        #expect(abs(seconds(backoff.delay(forAttempt: 2, randomUnit: 0.5)) - 0.5) < 1e-9)
        #expect(abs(seconds(backoff.delay(forAttempt: 5, randomUnit: 0.5)) - 4) < 1e-9)
        #expect(abs(seconds(backoff.delay(forAttempt: 10_000, randomUnit: 0.5)) - 4) < 1e-9)
    }

    @Test func jitterStaysInsideItsBand() {
        let backoff = ExponentialBackoff(initial: .seconds(1), maximum: .seconds(60), multiplier: 2, jitter: 0.2)
        #expect(abs(seconds(backoff.delay(forAttempt: 1, randomUnit: 0)) - 0.8) < 1e-9)
        #expect(abs(seconds(backoff.delay(forAttempt: 1, randomUnit: 1)) - 1.2) < 1e-9)
    }
}
