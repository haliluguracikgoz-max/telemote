#if canImport(Network)
import Foundation
import Network
import Testing

@testable import Discovery

/// What the platform's connection checker makes of `NWConnection`. No test can take local network
/// access away, so the tests of a denied path give the states themselves.
@Suite("Connection checker")
struct NetworkConnectionCheckerTests {
    /// Nothing listens on TCP port 1 of the loopback interface.
    @Test func aRefusedConnectionIsAnAnswer() async {
        let result = await NetworkConnectionChecker().check(host: "127.0.0.1", port: 1, timeout: .seconds(5))
        #expect(result == .answered)
    }

    /// macOS has only 127.0.0.1 on the loopback interface: packets to its neighbor go nowhere.
    @Test func aConnectionThatGetsOutWithoutAnAnswerIsSilent() async {
        let checker = NetworkConnectionChecker()
        let result = await checker.check(host: "127.0.0.2", port: 8001, timeout: .milliseconds(400))
        #expect(result == .silent)
    }

    /// Without local network access a connection waits with ENETDOWN, as it does without any network:
    /// only its path tells the two apart.
    @Test func aDeniedPathMeansBlocked() {
        let states: [NWConnection.State] = [.preparing, .waiting(.posix(.ENETDOWN)), .failed(.posix(.ENETDOWN))]
        for state in states {
            #expect(NetworkConnectionChecker.result(of: state, isDenied: true) == .blocked)
            #expect(NetworkConnectionChecker.result(of: state, isDenied: false) == nil)
        }
    }

    @Test func anAcceptedRefusedOrResetConnectionIsAnAnswer() {
        let states: [NWConnection.State] = [.ready, .waiting(.posix(.ECONNREFUSED)), .failed(.posix(.ECONNRESET))]
        for state in states {
            #expect(NetworkConnectionChecker.result(of: state, isDenied: false) == .answered)
        }
    }
}
#endif
