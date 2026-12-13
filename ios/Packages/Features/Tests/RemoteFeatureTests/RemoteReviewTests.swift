import Foundation
import RemoteCore
import Testing

@testable import RemoteFeature

private let day: TimeInterval = 24 * 60 * 60
private let pause: Duration = .seconds(10)

/// A history that meets the day and command thresholds, with no request yet.
private let seasoned = ReviewRecord(
    activeDays: 3,
    lastActiveDay: ReviewDay(year: 2027, month: 1, day: 15),
    successfulCommands: 20
)

/// The time the prompter sees; tests move it by hand.
@MainActor
final class ReviewClock {
    /// 15 January 2027, 08:00 UTC.
    var now = Date(timeIntervalSince1970: 1_800_000_000)

    func advance(by seconds: TimeInterval) {
        now += seconds
    }
}

@MainActor
@Suite("Remote review prompt")
struct RemoteReviewTests: RemoteModelTesting {
    let sink = RecordingSink()
    let scheduler = ManualScheduler()
    let clock = ReviewClock()

    private func makePrompter(_ store: InMemoryReviewRecordStore, version: String = "1.0") throws -> ReviewPrompter {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = try #require(TimeZone(secondsFromGMT: 0))
        let clock = self.clock
        return ReviewPrompter(store: store, appVersion: version, calendar: calendar, now: { clock.now })
    }

    private func makeReviewModel(_ prompter: ReviewPrompter, device: TVDevice = Fixtures.device) -> RemoteScreenModel {
        RemoteScreenModel(
            device: device,
            state: ControllerState(connection: .connected, supportedKeys: Fixtures.typicalKeys),
            sink: sink,
            scheduler: scheduler,
            reviewPrompter: prompter
        )
    }

    /// Presses Home `count` times, each press reaching the TV before the next.
    private func pressHome(_ model: RemoteScreenModel, times count: Int) async {
        for _ in 0..<count {
            model.activate(.home)
            await model.waitUntilIdle()
        }
    }

    private func connection(_ connection: ConnectionState) -> ControllerState {
        ControllerState(connection: connection, supportedKeys: Fixtures.typicalKeys)
    }

    // MARK: - Counting

    @Test func countsEachDayOnceAndCommandsOnlyUpToWhatThePolicyNeeds() throws {
        let store = InMemoryReviewRecordStore()
        let prompter = try makePrompter(store)
        for _ in 0..<3 {
            prompter.commandSucceeded()
        }
        #expect(store.record.activeDays == 1)
        #expect(store.record.successfulCommands == 3)

        clock.advance(by: day)
        for _ in 0..<30 {
            prompter.commandSucceeded()
        }
        #expect(store.record.activeDays == 2)
        #expect(store.record.lastActiveDay == ReviewDay(year: 2027, month: 1, day: 16))
        #expect(store.record.successfulCommands == 20)
        // Saves stop once 20 commands have worked; the new day was saved with the fourth.
        #expect(store.saveCount == 20)
        #expect(prompter.session.successfulCommands == 33)
    }

    @Test func aClockSetBackDoesNotCountADayAgain() throws {
        let store = InMemoryReviewRecordStore()
        let prompter = try makePrompter(store)
        clock.advance(by: day)
        prompter.commandSucceeded()
        clock.advance(by: -day)
        prompter.commandSucceeded()
        #expect(store.record.activeDays == 1)
        #expect(store.record.lastActiveDay == ReviewDay(year: 2027, month: 1, day: 16))
    }

    @Test func aRequestIsRememberedForItsVersionAcrossLaunches() throws {
        let store = InMemoryReviewRecordStore(seasoned)
        let prompter = try makePrompter(store)
        for _ in 0..<10 {
            prompter.commandSucceeded()
        }
        #expect(prompter.requestIfDue())
        #expect(store.record.lastRequestVersion == "1.0")
        #expect(store.record.lastRequestDate == clock.now)
        #expect(!prompter.requestIfDue())

        let relaunched = try makePrompter(store)
        for _ in 0..<10 {
            relaunched.commandSucceeded()
        }
        #expect(!relaunched.awaitsPause)
        #expect(!relaunched.requestIfDue())
    }

    @Test func nothingIsRequestedWhileTheRemoteIsCovered() throws {
        let store = InMemoryReviewRecordStore(seasoned)
        let prompter = try makePrompter(store)
        prompter.isRemoteCovered = { true }
        for _ in 0..<10 {
            prompter.commandSucceeded()
        }
        #expect(!prompter.requestIfDue())
        #expect(store.record.lastRequestVersion == nil)
    }

    @Test func troubleLastsUntilTheTVIsConnectedAgain() throws {
        let prompter = try makePrompter(InMemoryReviewRecordStore())
        prompter.connectionChanged(.reconnecting(attempt: 1))
        clock.advance(by: 10 * 60)
        prompter.connectionChanged(.connected)
        let reconnected = clock.now
        #expect(prompter.session.lastTrouble == reconnected)

        clock.advance(by: 60)
        prompter.connectionChanged(.connected)
        #expect(prompter.session.lastTrouble == reconnected)
    }

    @Test func turningTheTVOffAndOnIsNotTrouble() throws {
        let prompter = try makePrompter(InMemoryReviewRecordStore())
        for state in [ConnectionState.asleep, .disconnected, .connecting, .connected] {
            prompter.connectionChanged(state)
        }
        #expect(prompter.session.lastTrouble == nil)
    }

    // MARK: - The remote screen

    @Test func asksAfterAPauseFollowingTenCommandsThatWorked() async throws {
        let store = InMemoryReviewRecordStore(seasoned)
        let model = makeReviewModel(try makePrompter(store))
        await pressHome(model, times: 10)
        scheduler.advance(by: .seconds(9))
        #expect(model.reviewRequestCount == 0)
        scheduler.advance(by: .seconds(1))
        #expect(model.reviewRequestCount == 1)
        #expect(store.record.lastRequestVersion == "1.0")
    }

    @Test func nineCommandsAreNotEnough() async throws {
        let model = makeReviewModel(try makePrompter(InMemoryReviewRecordStore(seasoned)))
        await pressHome(model, times: 9)
        scheduler.advance(by: pause)
        #expect(model.reviewRequestCount == 0)
    }

    @Test func aKeyPressStartsThePauseOver() async throws {
        let model = makeReviewModel(try makePrompter(InMemoryReviewRecordStore(seasoned)))
        await pressHome(model, times: 10)
        scheduler.advance(by: .seconds(9))
        await pressHome(model, times: 1)
        scheduler.advance(by: .seconds(9))
        #expect(model.reviewRequestCount == 0)
        scheduler.advance(by: .seconds(1))
        #expect(model.reviewRequestCount == 1)
    }

    @Test func aKeyHeldDownIsNotAPause() async throws {
        let model = makeReviewModel(try makePrompter(InMemoryReviewRecordStore(seasoned)))
        await pressHome(model, times: 10)
        model.press(.volumeUp, isPressed: true)
        await model.waitUntilIdle()
        scheduler.advance(by: pause)
        #expect(model.reviewRequestCount == 0)

        model.activate(.volumeUp)
        model.press(.volumeUp, isPressed: false)
        await model.waitUntilIdle()
        scheduler.advance(by: pause)
        #expect(model.reviewRequestCount == 1)
    }

    @Test func aReleaseOnlyCompletesItsHold() async throws {
        let model = makeReviewModel(try makePrompter(InMemoryReviewRecordStore(seasoned)))
        await pressHome(model, times: 8)
        model.press(.volumeUp, isPressed: true)
        model.activate(.volumeUp)
        model.press(.volumeUp, isPressed: false)
        await model.waitUntilIdle()
        scheduler.advance(by: pause)
        let calls = await sink.calls
        #expect(Array(calls.suffix(2)) == [.hold(.volumeUp), .release(.volumeUp)])
        #expect(model.reviewRequestCount == 0)
    }

    @Test func noRequestOnceTheTVIsNoLongerConnected() async throws {
        let model = makeReviewModel(try makePrompter(InMemoryReviewRecordStore(seasoned)))
        await pressHome(model, times: 10)
        model.apply(connection(.asleep))
        scheduler.advance(by: pause)
        #expect(model.reviewRequestCount == 0)
    }

    @Test func aFailedCommandDelaysTheRequestFiveMinutes() async throws {
        let model = makeReviewModel(try makePrompter(InMemoryReviewRecordStore(seasoned)))
        await sink.fail(.tap(.back), with: .timedOut)
        model.activate(.back)
        await model.waitUntilIdle()
        await pressHome(model, times: 10)
        scheduler.advance(by: pause)
        #expect(model.reviewRequestCount == 0)

        clock.advance(by: 5 * 60)
        await pressHome(model, times: 1)
        scheduler.advance(by: pause)
        #expect(model.reviewRequestCount == 1)
    }

    @Test func aDroppedConnectionDelaysTheRequestFiveMinutesFromTheReconnect() async throws {
        let model = makeReviewModel(try makePrompter(InMemoryReviewRecordStore(seasoned)))
        await pressHome(model, times: 10)
        model.apply(connection(.reconnecting(attempt: 1)))
        clock.advance(by: 10 * 60)
        model.apply(connection(.connected))
        await pressHome(model, times: 1)
        scheduler.advance(by: pause)
        #expect(model.reviewRequestCount == 0)

        clock.advance(by: 5 * 60)
        await pressHome(model, times: 1)
        scheduler.advance(by: pause)
        #expect(model.reviewRequestCount == 1)
    }

    @Test func theDemoTVNeverCountsOrAsks() async throws {
        let store = InMemoryReviewRecordStore(seasoned)
        let demo = TVDevice(id: DeviceID(rawValue: "demo"), tvProtocol: .demo, name: "Demo TV", host: "127.0.0.1")
        let model = makeReviewModel(try makePrompter(store), device: demo)
        await pressHome(model, times: 12)
        #expect(scheduler.pendingCount == 0)
        scheduler.advance(by: pause)
        #expect(model.reviewRequestCount == 0)
        #expect(store.record == seasoned)
    }

    @Test func oneRequestPerVersionAndNoWaitingAfterIt() async throws {
        let model = makeReviewModel(try makePrompter(InMemoryReviewRecordStore(seasoned)))
        await pressHome(model, times: 10)
        scheduler.advance(by: pause)
        await pressHome(model, times: 10)
        #expect(scheduler.pendingCount == 0)
        scheduler.advance(by: pause)
        #expect(model.reviewRequestCount == 1)
    }

    @Test func aRemoteWithoutAPrompterNeverWaitsForAPause() async {
        let model = makeModel()
        model.activate(.home)
        await model.waitUntilIdle()
        #expect(scheduler.pendingCount == 0)
        #expect(model.reviewRequestCount == 0)
    }

    @Test func leavingTheScreenStopsWaiting() async throws {
        let model = makeReviewModel(try makePrompter(InMemoryReviewRecordStore(seasoned)))
        await pressHome(model, times: 10)
        model.releaseAll()
        scheduler.advance(by: pause)
        #expect(model.reviewRequestCount == 0)
    }

    @Test func theBackgroundStartsANewUseOfTheApp() async throws {
        let model = makeReviewModel(try makePrompter(InMemoryReviewRecordStore(seasoned)))
        await pressHome(model, times: 10)
        model.releaseAll()
        model.didEnterBackground()
        await pressHome(model, times: 9)
        scheduler.advance(by: pause)
        #expect(model.reviewRequestCount == 0)

        await pressHome(model, times: 1)
        scheduler.advance(by: pause)
        #expect(model.reviewRequestCount == 1)
    }
}
