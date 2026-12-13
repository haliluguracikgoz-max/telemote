import Foundation
import RemoteCore

/// One press of one key, from finger down until its button's activation is settled.
struct PressCycle {
    let id: Int
    let behavior: PressBehavior
    /// `hold` was sent: a `release` must follow.
    var isHeld = false
    var isFingerDown = true
    /// The button's action for this press has arrived.
    var isActivated = false
    var longPressTimer: RemoteScheduledWork?
    var graceTimer: RemoteScheduledWork?
}

extension RemoteScreenModel {
    /// How `key` reacts to a press on this TV.
    public func behavior(for key: RemoteKey) -> PressBehavior {
        PressBehavior(key: key, holdableKeys: state.holdableKeys)
    }

    /// Whether a press of `key` is sent now: it is shown and the TV can be reached.
    public func canPress(_ key: RemoteKey) -> Bool {
        availability == .ready && controls.shows(key)
    }

    /// The finger landed on (`true`) or left (`false`) a key. Repeating keys start at once; keys
    /// the TV holds natively become a long press after `RemoteTiming.longPressDelay`.
    public func press(_ key: RemoteKey, isPressed: Bool) {
        restartReviewPause()
        if isPressed {
            pressBegan(key)
        } else {
            pressEnded(key)
        }
    }

    /// The key's button was activated: the finger lifted on it, or VoiceOver, Switch Control or a
    /// keyboard pressed it. Sends a tap, unless the press itself already sent the key.
    public func activate(_ key: RemoteKey) {
        restartReviewPause()
        guard canPress(key) else { return }
        guard var cycle = cycles[key], !cycle.isActivated else {
            enqueue(.tap(key))
            return
        }
        cycle.isActivated = true
        if cycle.behavior == .longPress, !cycle.isHeld {
            cycle.longPressTimer?.cancel()
            cycle.longPressTimer = nil
            enqueue(.tap(key))
        }
        if cycle.isFingerDown {
            cycles[key] = cycle
        } else {
            cycle.graceTimer?.cancel()
            cycles[key] = nil
        }
    }

    /// Ends every press in progress, so no key stays held, and stops waiting for a pause: call it
    /// when the screen disappears or the app moves to the background.
    public func releaseAll() {
        cancelReviewPause()
        for key in Array(cycles.keys) {
            endCycle(key)
        }
    }

    private func pressBegan(_ key: RemoteKey) {
        guard canPress(key) else { return }
        // A second press without a touch-up for the first: finish the first.
        endCycle(key)
        let pressBehavior = behavior(for: key)
        guard pressBehavior != .tap else { return }
        nextCycleID += 1
        var cycle = PressCycle(id: nextCycleID, behavior: pressBehavior)
        if pressBehavior == .repeating {
            cycle.isHeld = true
            enqueue(.hold(key))
        } else {
            let id = cycle.id
            cycle.longPressTimer = scheduler.schedule(after: timing.longPressDelay) { [weak self] in
                self?.longPressElapsed(key, cycle: id)
            }
        }
        cycles[key] = cycle
    }

    private func pressEnded(_ key: RemoteKey) {
        guard var cycle = cycles[key], cycle.isFingerDown else { return }
        cycle.isFingerDown = false
        cycle.longPressTimer?.cancel()
        cycle.longPressTimer = nil
        if cycle.isHeld {
            enqueue(.release(key))
        }
        guard !cycle.isActivated else {
            cycles[key] = nil
            return
        }
        // The button's action may still arrive (the finger lifted on the key): it sends the tap
        // of a short press and is ignored after a hold. If it never comes, the press was cancelled.
        let id = cycle.id
        cycle.graceTimer = scheduler.schedule(after: timing.activationGrace) { [weak self] in
            self?.activationGraceElapsed(key, cycle: id)
        }
        cycles[key] = cycle
    }

    private func longPressElapsed(_ key: RemoteKey, cycle id: Int) {
        guard var cycle = cycles[key], cycle.id == id else { return }
        guard cycle.isFingerDown, !cycle.isHeld, !cycle.isActivated else { return }
        cycle.isHeld = true
        cycle.longPressTimer = nil
        cycles[key] = cycle
        longPressCount += 1
        enqueue(.hold(key))
    }

    private func activationGraceElapsed(_ key: RemoteKey, cycle id: Int) {
        guard cycles[key]?.id == id else { return }
        cycles[key] = nil
    }

    private func endCycle(_ key: RemoteKey) {
        guard let cycle = cycles.removeValue(forKey: key) else { return }
        cycle.longPressTimer?.cancel()
        cycle.graceTimer?.cancel()
        if cycle.isHeld, cycle.isFingerDown {
            enqueue(.release(key))
        }
    }
}
