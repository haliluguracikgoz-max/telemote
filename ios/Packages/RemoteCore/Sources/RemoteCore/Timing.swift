import Foundation

/// Reconnect delays: exponential growth with jitter, capped.
public struct ExponentialBackoff: Hashable, Sendable {
    public var initial: Duration
    public var maximum: Duration
    public var multiplier: Double
    /// 0...1: each delay is scaled by a random factor in [1 - jitter, 1 + jitter], then capped.
    public var jitter: Double

    public init(
        initial: Duration = .milliseconds(250),
        maximum: Duration = .seconds(30),
        multiplier: Double = 2,
        jitter: Double = 0.2
    ) {
        self.initial = initial
        self.maximum = maximum
        self.multiplier = multiplier
        self.jitter = jitter
    }

    /// The delay before attempt `attempt` (1-based). `randomUnit` in 0...1 picks the jitter.
    public func delay(forAttempt attempt: Int, randomUnit: Double = .random(in: 0...1)) -> Duration {
        let cap = maximum.secondsValue
        var seconds = initial.secondsValue * pow(multiplier, Double(max(0, attempt - 1)))
        if !seconds.isFinite || seconds > cap {
            seconds = cap
        }
        let clampedJitter = min(max(jitter, 0), 1)
        let unit = min(max(randomUnit, 0), 1)
        seconds *= 1 - clampedJitter + 2 * clampedJitter * unit
        return .seconds(min(max(seconds, 0), cap))
    }
}

extension Duration {
    /// The duration in seconds as a Double.
    public var secondsValue: Double {
        let parts = components
        return Double(parts.seconds) + Double(parts.attoseconds) / 1e18
    }
}

