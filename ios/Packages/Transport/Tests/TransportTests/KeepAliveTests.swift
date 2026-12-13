import Foundation
import Testing

@testable import Transport

@Suite("WebSocket keep-alive")
struct KeepAliveTests {
    let start = ContinuousClock.Instant.now

    func at(_ duration: Duration) -> ContinuousClock.Instant {
        start.advanced(by: duration)
    }

    @Test func offByDefault() {
        #expect(!WebSocketKeepAlive.none.isEnabled)
        #expect(WebSocketKeepAlive.none.tickInterval == nil)
        #expect(!WebSocketKeepAlive(pingInterval: .zero, silenceTimeout: .seconds(-1)).isEnabled)
        #expect(WebSocketKeepAlive(silenceTimeout: .seconds(12)).isEnabled)
    }

    @Test func tickIntervals() {
        #expect(WebSocketKeepAlive(pingInterval: .seconds(10)).tickInterval == .seconds(10))
        #expect(WebSocketKeepAlive(silenceTimeout: .seconds(12)).tickInterval == .seconds(3))
        let both = WebSocketKeepAlive(pingInterval: .seconds(10), silenceTimeout: .seconds(15))
        #expect(both.tickInterval == .milliseconds(3_750))
        #expect(WebSocketKeepAlive(pingInterval: .milliseconds(10)).tickInterval == .milliseconds(100))
    }

    @Test func silenceTimesOut() {
        var monitor = KeepAliveMonitor(keepAlive: WebSocketKeepAlive(silenceTimeout: .seconds(12)), now: start)
        #expect(monitor.action(at: at(.seconds(11))) == .wait)
        monitor.noteActivity(at: at(.seconds(11)))
        #expect(monitor.action(at: at(.seconds(22))) == .wait)
        #expect(monitor.action(at: at(.seconds(23))) == .timeOut)
    }

    @Test func pingsOnSchedule() {
        var monitor = KeepAliveMonitor(keepAlive: WebSocketKeepAlive(pingInterval: .seconds(10)), now: start)
        #expect(monitor.action(at: at(.seconds(9))) == .wait)
        #expect(monitor.action(at: at(.seconds(10))) == .ping)
        #expect(monitor.action(at: at(.seconds(11))) == .wait)
        #expect(monitor.action(at: at(.seconds(20))) == .ping)
        // Without a silence timeout a quiet peer is never timed out.
        #expect(monitor.action(at: at(.seconds(1_000))) == .ping)
    }

    @Test func pongsKeepAPingedConnectionAlive() {
        let keepAlive = WebSocketKeepAlive(pingInterval: .seconds(10), silenceTimeout: .seconds(15))
        var monitor = KeepAliveMonitor(keepAlive: keepAlive, now: start)
        #expect(monitor.action(at: at(.seconds(10))) == .ping)
        monitor.noteActivity(at: at(.milliseconds(10_050)))  // the pong
        #expect(monitor.action(at: at(.seconds(20))) == .ping)
        #expect(monitor.action(at: at(.seconds(25))) == .wait)
        #expect(monitor.action(at: at(.seconds(26))) == .timeOut)  // the second ping got no pong
    }

    @Test func aLateCheckWaitsOneTickBeforeJudgingSilence() {
        // Checks are due every 200 ms, but this process did not run for 850 ms.
        let keepAlive = WebSocketKeepAlive(silenceTimeout: .milliseconds(800))
        var quiet = KeepAliveMonitor(keepAlive: keepAlive, now: start)
        #expect(quiet.action(at: at(.milliseconds(850))) == .wait)
        #expect(quiet.action(at: at(.milliseconds(1_050))) == .timeOut)
        // A message that waited for the process to run counts before the next check judges.
        var talkative = KeepAliveMonitor(keepAlive: keepAlive, now: start)
        #expect(talkative.action(at: at(.milliseconds(850))) == .wait)
        talkative.noteActivity(at: at(.milliseconds(860)))
        #expect(talkative.action(at: at(.milliseconds(1_050))) == .wait)
    }

    @Test func aLatePingGetsAsLongToBeAnsweredAsOneOnSchedule() {
        let keepAlive = WebSocketKeepAlive(pingInterval: .milliseconds(200), silenceTimeout: .milliseconds(800))
        var monitor = KeepAliveMonitor(keepAlive: keepAlive, now: start)
        #expect(monitor.action(at: at(.milliseconds(200))) == .ping)
        monitor.noteActivity(at: at(.milliseconds(210)))  // the pong
        // The check due at 400 ms runs at 1 s, so the next ping goes out 600 ms late.
        #expect(monitor.action(at: at(.seconds(1))) == .ping)
        #expect(monitor.action(at: at(.milliseconds(1_200))) == .ping)
        #expect(monitor.action(at: at(.milliseconds(1_400))) == .ping)
        #expect(monitor.action(at: at(.milliseconds(1_599))) == .wait)
        #expect(monitor.action(at: at(.milliseconds(1_600))) == .timeOut)
    }

    @Test func activityNeverMovesBackwards() {
        var monitor = KeepAliveMonitor(keepAlive: WebSocketKeepAlive(silenceTimeout: .seconds(5)), now: start)
        monitor.noteActivity(at: at(.seconds(4)))
        monitor.noteActivity(at: at(.seconds(1)))
        #expect(monitor.lastActivity == at(.seconds(4)))
        #expect(monitor.action(at: at(.seconds(8))) == .wait)
        #expect(monitor.action(at: at(.seconds(9))) == .timeOut)
    }
}
