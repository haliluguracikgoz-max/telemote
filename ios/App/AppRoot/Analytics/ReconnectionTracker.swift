import Foundation
import RemoteCore

/// Measures reconnections for `reconnected` (ADR 0004): from the moment the session starts
/// connecting again to a TV it was connected to in this run (after a drop, or on the way back
/// from the background) until it is connected. A first connection, a pairing, a TV that falls
/// asleep or fails, a switch to another TV and a trip to the background end the measurement
/// without an event, so time spent away from the app is never counted.
struct ReconnectionTracker {
    /// A finished reconnection.
    struct Reconnection: Hashable, Sendable {
        let tvProtocol: TVProtocol
        let duration: Duration
    }

    private struct Measurement {
        let device: DeviceID
        let start: ContinuousClock.Instant
    }

    private var connectedBefore: Set<DeviceID> = []
    private var measurement: Measurement?
    private var isInBackground = false

    /// The reconnection that `state`, seen at `instant`, completes, if any.
    mutating func update(_ state: SessionState, at instant: ContinuousClock.Instant) -> Reconnection? {
        guard let device = state.device else {
            measurement = nil
            return nil
        }
        switch state.connection {
        case .connecting, .reconnecting:
            if !isInBackground, connectedBefore.contains(device.id), measurement?.device != device.id {
                measurement = Measurement(device: device.id, start: instant)
            }
            return nil
        case .connected:
            defer {
                measurement = nil
                connectedBefore.insert(device.id)
            }
            guard let current = measurement, current.device == device.id else { return nil }
            return Reconnection(tvProtocol: device.tvProtocol, duration: instant - current.start)
        case .disconnected, .pairing, .asleep, .failed:
            measurement = nil
            return nil
        }
    }

    /// The app went to the background: a reconnection under way is not measured, and none starts.
    mutating func enterBackground() {
        isInBackground = true
        measurement = nil
    }

    /// The app is active again with the session in `state`: a reconnection under way is measured
    /// from `instant`.
    mutating func enterForeground(_ state: SessionState, at instant: ContinuousClock.Instant) {
        isInBackground = false
        _ = update(state, at: instant)
    }
}
