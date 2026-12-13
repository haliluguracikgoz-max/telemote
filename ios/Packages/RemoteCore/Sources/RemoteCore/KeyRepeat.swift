/// How a held key repeats on a TV without native press-and-hold (`ControllerState.holdableKeys`).
/// Only keys whose `RemoteKey.repeatsWhileHeld` is true repeat.
public struct KeyRepeatTiming: Hashable, Sendable {
    /// Pause between the first tap and the first repeat.
    public var initialDelay: Duration
    /// Pause between repeats.
    public var interval: Duration
    /// Repeating stops after this long even without a release, so a lost touch-up cannot keep
    /// raising the volume.
    public var maximumHold: Duration

    public init(
        initialDelay: Duration = .milliseconds(400),
        interval: Duration = .milliseconds(120),
        maximumHold: Duration = .seconds(30)
    ) {
        self.initialDelay = initialDelay
        self.interval = interval
        self.maximumHold = maximumHold
    }
}
