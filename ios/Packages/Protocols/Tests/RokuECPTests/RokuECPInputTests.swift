import Foundation
import RemoteCore
import Testing
import Transport

@testable import RokuECP

/// The Source button (#27). A Roku TV lists its inputs (the `tvin` entries of `query/apps`, with
/// the names the TV shows) and switches by launching an input's `tvinput.*` id; players have
/// neither. Roku has no generic input key, only one key per input (`InputHDMI1`...), so `.input`
/// is never offered and the button opens the in-app list.
@Suite struct RokuECPInputTests {
    static let inputCapabilities: Set<Capability> = [.inputList, .inputSwitch]

    /// Only a Roku TV (`is-tv`) whose app list has `tvin` entries offers the list and the switch,
    /// and reports the input on screen. Everything else refuses both without a request and leaves
    /// `currentInputID` nil, and `.input` is never a supported key.
    @Test func onlyARokuTVThatListsInputsOffersThem() async throws {
        for setup in Self.setups {
            let tv = try FixtureTV(.init(profile: setup.profile))
            tv.respond(to: "GET /query/apps", with: setup.apps)
            tv.respond(to: "GET /query/active-app", with: .fixture("active-app-input"))
            let controller = try await tv.connectedController()
            let state = await controller.state
            let expected: Set<Capability> = setup.offersInputs ? Self.inputCapabilities : []
            #expect(state.capabilities.intersection(Self.inputCapabilities) == expected, "\(setup.name)")
            #expect(state.foregroundAppID == "tvinput.hdmi1", "\(setup.name)")
            let input: String? = setup.offersInputs ? "tvinput.hdmi1" : nil
            #expect(state.currentInputID == input, "\(setup.name)")
            #expect(!state.supportedKeys.contains(.input), "\(setup.name)")
            await #expect(throws: TVError.unsupported, "\(setup.name)") {
                try await controller.perform(.key(.input, .tap))
            }
            if !setup.offersInputs {
                await #expect(throws: TVError.unsupported, "\(setup.name)") { try await controller.inputs() }
                await #expect(throws: TVError.unsupported, "\(setup.name)") {
                    try await controller.perform(.switchInput(id: "tvinput.hdmi1"))
                }
            }
            #expect(tv.log.isEmpty, "\(setup.name)")
        }
    }

    /// A device and the app list it answers.
    private struct Setup: Sendable {
        var name: String
        var profile: FixtureTV.Profile
        var apps: FixtureTV.Answer
        var offersInputs: Bool
    }

    private static let setups = [
        Setup(name: "TV", profile: .tv, apps: .fixture("apps-tv"), offersInputs: true),
        Setup(name: "TV without inputs", profile: .tv, apps: .fixture("apps-stick"), offersInputs: false),
        Setup(name: "TV without an app list", profile: .tv, apps: .body(status: 503, body: ""), offersInputs: false),
        Setup(name: "player", profile: .stick, apps: .fixture("apps-stick"), offersInputs: false),
        Setup(name: "player listing inputs", profile: .stick, apps: .fixture("apps-tv"), offersInputs: false),
    ]

    /// The `tvin` entries in the TV's order, with the names the TV shows: Live TV included, renamed
    /// inputs as renamed, entities decoded, any script; the id when a name is empty.
    @Test func inputsKeepTheTVsOrderAndNames() async throws {
        let tv = try FixtureTV()
        let controller = try await tv.connectedController()
        let inputs = try await controller.inputs()
        let ids = ["tvinput.dtv", "tvinput.hdmi1", "tvinput.hdmi2", "tvinput.hdmi3", "tvinput.cvbs"]
        #expect(inputs.map(\.id) == ids)
        #expect(inputs.first?.name == "Live TV")
        #expect(inputs.contains(TVInput(id: "tvinput.hdmi1", name: "Game console")))
        let entries = [
            #"<app id="tvinput.dtv" type="tvin" version="1.0.0">Antenna TV</app>"#,
            #"<app id="12" type="appl" version="5.2.6100">Netflix</app>"#,
            #"<app id="tvinput.hdmi2" type="tvin" version="1.0.0">PS5 &amp; Xbox</app>"#,
            #"<app id="tvinput.hdmi1" type="tvin" version="1.0.0"> Uydu alıcısı </app>"#,
            #"<app id="tvinput.hdmi3" type="tvin" version="1.0.0"></app>"#,
        ]
        tv.respond(to: "GET /query/apps", with: .body(status: 200, body: "<apps>" + entries.joined() + "</apps>"))
        let expected = [
            TVInput(id: "tvinput.dtv", name: "Antenna TV"),
            TVInput(id: "tvinput.hdmi2", name: "PS5 & Xbox"),
            TVInput(id: "tvinput.hdmi1", name: "Uydu alıcısı"),
            TVInput(id: "tvinput.hdmi3", name: "tvinput.hdmi3"),
        ]
        #expect(try await controller.inputs() == expected)
        #expect(try await controller.apps().map(\.id) == ["12"])
    }

    /// Reading the inputs also reads `query/active-app`, so `state.currentInputID` names the input
    /// on screen (an HDMI input or Live TV) even after a switch with the TV's own remote. An app or
    /// the home screen is no input, and a failed answer keeps the last known value.
    @Test func readingTheInputsFindsTheOneOnScreen() async throws {
        let tv = try FixtureTV()
        tv.respond(to: "GET /query/active-app", with: .fixture("active-app-input"))
        let controller = try await tv.connectedController()
        // Known from the connection already.
        #expect(await controller.state.currentInputID == "tvinput.hdmi1")
        let screens: [(fixture: String, input: String?)] = [
            ("active-app-live-tv", "tvinput.dtv"),
            ("active-app-app", nil),
            ("active-app-home", nil),
            ("active-app-input", "tvinput.hdmi1"),
        ]
        for screen in screens {
            tv.respond(to: "GET /query/active-app", with: .fixture(screen.fixture))
            let inputs = try await controller.inputs()
            let state = await controller.state
            #expect(state.currentInputID == screen.input, "\(screen.fixture)")
            if let input = screen.input {
                #expect(state.foregroundAppID == input, "\(screen.fixture)")
                #expect(inputs.contains { $0.id == input }, "\(screen.fixture)")
            }
        }
        tv.clearLog()
        for failure in [FixtureTV.Answer.body(status: 503, body: ""), .failure(.timedOut)] {
            tv.respond(to: "GET /query/active-app", with: failure)
            #expect(try await controller.inputs().count == 5)
            #expect(await controller.state.currentInputID == "tvinput.hdmi1")
        }
        #expect(await controller.state.connection == .connected)
        let requests = ["GET /query/active-app", "GET /query/active-app", "GET /query/apps", "GET /query/apps"]
        #expect(tv.log.sorted() == requests)
    }

    /// `switchInput` launches the input's `tvinput.*` id and marks it as on screen. Ids that are
    /// not inputs are refused without a request.
    @Test func switchingLaunchesTheInputsID() async throws {
        let tv = try FixtureTV()
        let controller = try await tv.connectedController()
        let ids = ["tvinput.dtv", "tvinput.hdmi1", "tvinput.cvbs"]
        for id in ids {
            try await controller.perform(.switchInput(id: id))
            #expect(await controller.state.currentInputID == id)
        }
        #expect(tv.log == ids.map { "POST /launch/\($0)" })
        tv.clearLog()
        for id in ["12", "", "tvinputhdmi1", "TVINPUT.hdmi1"] {
            await #expect(throws: TVError.unsupported, "\(id)") { try await controller.perform(.switchInput(id: id)) }
        }
        #expect(tv.log.isEmpty)
        #expect(await controller.state.currentInputID == "tvinput.cvbs")
    }

    /// Launching an app or pressing Home leaves no input on screen; tuning a channel shows Live TV,
    /// and so does `activeApp()` when the TV reports it.
    @Test func otherCommandsMoveTheInputOnScreen() async throws {
        let tv = try FixtureTV()
        let controller = try await tv.connectedController()
        let steps: [(command: Command, input: String?)] = [
            (.switchInput(id: "tvinput.hdmi2"), "tvinput.hdmi2"),
            (.launchApp(id: "12", deepLink: nil), nil),
            (.openChannel(id: "7.1"), "tvinput.dtv"),
            (.key(.home, .tap), nil),
        ]
        for step in steps {
            try await controller.perform(step.command)
            #expect(await controller.state.currentInputID == step.input, "\(step.command)")
        }
        tv.respond(to: "GET /query/active-app", with: .fixture("active-app-live-tv"))
        #expect(try await controller.activeApp().appId == "tvinput.dtv")
        #expect(await controller.state.currentInputID == "tvinput.dtv")
    }

    /// A switch the TV refuses or never answers throws the error the remote shows (a toast, or the
    /// panel for Limited and for a TV that is gone), leaves the connection as that failure
    /// requires, and does not mark the input.
    @Test func failedSwitchesMapToErrors() async throws {
        for refusal in Self.refusals {
            let tv = try FixtureTV()
            tv.respond(to: "POST /launch/tvinput.hdmi1", with: refusal.answer)
            let controller = try await tv.connectedController()
            await #expect(throws: refusal.error, "\(refusal.name)") {
                try await controller.perform(.switchInput(id: "tvinput.hdmi1"))
            }
            let state = await controller.state
            #expect(state.connection == refusal.connection, "\(refusal.name)")
            #expect(state.foregroundAppID == nil, "\(refusal.name)")
            #expect(state.currentInputID == nil, "\(refusal.name)")
            #expect(tv.log == ["POST /launch/tvinput.hdmi1"], "\(refusal.name)")
        }
    }

    /// An answer to a switch, the error it gives and the connection it leaves.
    private struct Refusal: Sendable {
        var name: String
        var answer: FixtureTV.Answer
        var error: TVError
        var connection: ConnectionState
    }

    private static let refusals = [
        Refusal(
            name: "input not on this TV (404)",
            answer: .fixture("launch-not-installed"),
            error: .unsupported,
            connection: .connected
        ),
        Refusal(
            name: "unexpected status",
            answer: .body(status: 503, body: ""),
            error: .protocolViolation("Unexpected ECP status"),
            connection: .connected
        ),
        Refusal(
            name: "Limited",
            answer: .fixture("launch-limited-strict"),
            error: .limitedMode,
            connection: .failed(.limitedMode)
        ),
        Refusal(
            name: "Disabled",
            answer: .body(status: 401, body: ""),
            error: .limitedMode,
            connection: .failed(.limitedMode)
        ),
        Refusal(
            name: "no answer",
            answer: .failure(.connectionFailed),
            error: .unreachable,
            connection: .disconnected
        ),
        Refusal(
            name: "timeout",
            answer: .failure(.timedOut),
            error: .timedOut,
            connection: .disconnected
        ),
        Refusal(
            name: "connection refused",
            answer: .failure(.connectionRefused),
            error: .connectionRefused,
            connection: .disconnected
        ),
    ]
}
