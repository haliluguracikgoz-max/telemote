import Foundation
import RemoteCore

// The Source key (#27): the TV's own Source key, or the list of the TV's inputs.

extension RemoteScreenModel {
    /// The Source key, while the controls show and pressing it can do something now.
    public var sourceButton: SourceButton? {
        guard availability == .ready, panel == nil else { return nil }
        return controls.source
    }

    /// The Source key was pressed. It sends the TV's own Source key and stays on the remote
    /// (`pressSourceKey()`), or it shows the TV's inputs (`inputPicker`).
    public func activateSourceButton() {
        switch sourceButton {
        case .key:
            pressSourceKey()
        case .list(let hasSourceKey):
            restartReviewPause()
            inputPicker = InputPicker(content: .loading, offersSourceKey: hasSourceKey)
            loadInputs()
        case nil:
            break
        }
    }

    /// Whether `input` is the source the TV shows now (`ControllerState.currentInputID`), which the
    /// list marks. None is while the TV does not say, or while an app is in front.
    public func isCurrent(_ input: TVInput) -> Bool {
        input.id == state.currentInputID
    }

    /// Asks the TV for its inputs again: the list's Try Again.
    public func reloadInputs() {
        guard inputPicker != nil else { return }
        inputPicker?.content = .loading
        loadInputs()
    }

    /// Closes the list and switches the TV to `input`. A failure gives the error haptic and a
    /// toast, like a key press.
    public func chooseInput(_ input: TVInput) {
        guard inputPicker != nil else { return }
        closeSourceList()
        guard availability == .ready else { return }
        restartReviewPause()
        enqueue(.switchInput(id: input.id))
    }

    /// Closes the list and presses the TV's own Source key instead.
    public func useTVSourceKey() {
        guard inputPicker?.offersSourceKey == true else { return }
        closeSourceList()
        pressSourceKey()
    }

    /// Closes the list: the user dismissed it, or the TV can no longer be reached.
    public func closeSourceList() {
        inputsTask?.cancel()
        inputsTask = nil
        inputPicker = nil
    }

    /// Sends the TV's Source key like any key (press haptic, failure toast) and changes nothing
    /// else on the remote, except that the D-pad replaces the number pad: whatever the TV shows
    /// (its source list, its connected devices, the next input), the user answers it on the TV with
    /// the D-pad and OK.
    private func pressSourceKey() {
        if isNumberPadShown {
            toggleNumberPad()
        }
        activate(.input)
    }

    private func loadInputs() {
        inputsTask?.cancel()
        let sink = self.sink
        inputsTask = Task { [weak self] in
            let result: Result<[TVInput], TVError>
            do {
                let inputs = try await sink.inputs()
                result = .success(inputs)
            } catch {
                result = .failure(.fromSink(error))
            }
            guard !Task.isCancelled else { return }
            self?.inputsLoaded(result)
        }
    }

    /// A failure shows in the list, with Try Again, and plays the error haptic (through
    /// `failureCount`): the toast would be hidden behind the list.
    private func inputsLoaded(_ result: Result<[TVInput], TVError>) {
        inputsTask = nil
        guard inputPicker != nil else { return }
        switch result {
        case .success(let inputs):
            inputPicker?.content = .inputs(InputPicker.listing(inputs))
        case .failure(let error):
            // The list is still waiting, so even a cancellation the TV reports is a failure here.
            inputPicker?.content = .failed(RemoteIssue(error) ?? .unreachable)
            failureCount += 1
            reviewPrompter?.commandFailed()
        }
    }
}
