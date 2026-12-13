import Foundation
import RemoteCore

extension RemoteScreenModel {
    /// The app moved to the background: the rating prompt counts the next use of the app afresh.
    public func didEnterBackground() {
        reviewPrompter?.endSession()
    }

    /// A key was pressed: the pause before a rating request starts over. The remote waits only
    /// while a request could follow, so after the request of this version no timer runs.
    func restartReviewPause() {
        cancelReviewPause()
        guard let prompter = reviewPrompter, prompter.awaitsPause else { return }
        reviewPause = scheduler.schedule(after: prompter.policy.pause) { [weak self] in
            self?.reviewPauseElapsed()
        }
    }

    func cancelReviewPause() {
        reviewPause?.cancel()
        reviewPause = nil
    }

    /// No key was pressed for the whole pause: asks for a review if the TV is still connected, no
    /// key is held down, and the policy allows it.
    private func reviewPauseElapsed() {
        reviewPause = nil
        // Never over the Source list: the user is choosing an input.
        guard state.connection == .connected, cycles.isEmpty, inputPicker == nil, let prompter = reviewPrompter else {
            return
        }
        if prompter.requestIfDue() {
            reviewRequestCount += 1
        }
    }
}
