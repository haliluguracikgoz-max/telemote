import Foundation
import ProtocolSupport
import RemoteCore
import Transport

// HTTP exchanges and the classification of answers (docs/protocols/roku.md sections 3 and 9).
extension RokuECPController {
    /// Sends one request and returns whatever HTTP answer came back; a failure without an answer
    /// becomes its `TVError` (unreachable, refused, timed out). Touches no actor state, so several
    /// can run at once.
    nonisolated func exchange(_ method: HTTPRequest.Method, _ target: String) async throws -> HTTPResponse {
        // Built from the IP literal and port: Roku refuses a host name in `Host` (fixture
        // `device-info-hostname-host-header`), and URLSession derives `Host` from the URL.
        guard let authority, let url = URL(string: "http://\(authority)\(target)") else {
            throw TVError.unreachable
        }
        let budget = ECPTiming.budget(method, target)
        let request = HTTPRequest(
            method: method,
            url: url,
            body: method == .post ? Data() : nil,
            timeout: budget.timeout,
            maximumResponseBytes: budget.limit
        )
        do {
            return try await http.send(request)
        } catch {
            throw TVError(mapping: error)
        }
    }

    /// `GET target` as a value instead of a throw, for `async let`; nil when `condition` is false.
    nonisolated func fetch(_ target: String, when condition: Bool = true) async -> Result<HTTPResponse, TVError>? {
        guard condition else {
            return nil
        }
        do {
            return .success(try await exchange(.get, target))
        } catch {
            return .failure(TVError(mapping: error))
        }
    }

    /// Sends one request: a 2xx answer is returned, anything else throws its classified error.
    func send(_ method: HTTPRequest.Method, _ target: String) async throws -> HTTPResponse {
        try classified(try await exchange(method, target))
    }

    /// The body of a 2xx answer to `GET target`.
    func query(_ target: String) async throws -> Data {
        try await send(.get, target).body
    }

    /// A command: `POST` with an empty body.
    func post(_ target: String) async throws {
        _ = try await send(.post, target)
    }

    /// Returns a 2xx answer; throws the error of any other (section 9.1). A Limited answer or a 401
    /// also records the mode it reveals.
    func classified(_ response: HTTPResponse) throws -> HTTPResponse {
        let outcome = ECPOutcome.classify(status: response.status, body: response.body)
        switch outcome {
        case .ok:
            return response
        case .limitedMode:
            controlMode = .limited
        case .controlDisabled:
            controlMode = .disabled
        default:
            break
        }
        throw outcome.error ?? TVError.unreachable
    }

    /// The parsed answer of a query the capabilities can do without: nil when it was skipped,
    /// failed or did not parse. A refusal (control not allowed) and cancellation still throw.
    func optionalAnswer<T>(_ answer: Result<HTTPResponse, TVError>?, parse: (Data) throws -> T) throws -> T? {
        guard let answer else {
            return nil
        }
        do {
            let response = try classified(try answer.get())
            return try parse(response.body)
        } catch TVError.limitedMode {
            throw TVError.limitedMode
        } catch TVError.cancelled {
            throw TVError.cancelled
        } catch {
            return nil
        }
    }

    /// The error a list or query throws. A refusal while connected also ends the connection, as it
    /// does for commands.
    func queryFailure(_ error: any Error, ticket: Int) -> TVError {
        let failure = TVError(mapping: error)
        if failure == .limitedMode, ticket == epoch, state.connection == .connected {
            noteFailure(failure, duringConnect: false)
        }
        return failure
    }

    /// `keyup` for every held key, so a lost touch-up cannot leave the TV scrolling.
    func releaseHeldKeys() async {
        let held = heldKeys.sorted()
        heldKeys.removeAll()
        for name in held {
            try? await post(ECPTarget.key(name, .up))
        }
    }
}
