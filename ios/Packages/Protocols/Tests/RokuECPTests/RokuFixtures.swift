import Foundation
import RemoteCore
import Testing
import Transport
import TransportTesting

@testable import RokuECP

/// `shared/protocol-fixtures/roku/manifest.json` (format version 1), decoded once.
enum RokuFixtures {
    static let directory = "shared/protocol-fixtures/roku"

    private static let cached = Result {
        try JSONDecoder().decode(RokuFixtureManifest.self, from: Fixtures.data(directory + "/manifest.json"))
    }

    static func manifest() throws -> RokuFixtureManifest {
        try cached.get()
    }

    // Arguments of the parameterized replay tests. A manifest that does not load fails
    // `RokuFixtureReplayTests.manifestLoads` instead of hiding the cases.
    static var parsingCases: [ParsingFixture] { (try? manifest().parsing) ?? [] }
    static var httpCases: [HTTPFixture] { (try? manifest().http) ?? [] }
    static var encodingCases: [EncodingFixture] { (try? manifest().encoding) ?? [] }
}

enum FixtureError: Error {
    case missing(String)
    case invalid(String)
    case unknownParser(String)
}

struct RokuFixtureManifest: Decodable, Sendable {
    var formatVersion: Int
    var brand: String
    var http: [HTTPFixture]
    var parsing: [ParsingFixture]
    var encoding: [EncodingFixture]

    func httpCase(_ id: String) throws -> HTTPFixture {
        guard let fixture = http.first(where: { $0.id == id }) else {
            throw FixtureError.missing(id)
        }
        return fixture
    }
}

/// One request and the answer a Roku (or the mock) gives to it.
struct HTTPFixture: Decodable, Sendable, CustomTestStringConvertible {
    struct Request: Decodable, Sendable {
        var method: String
        var target: String
    }

    struct Response: Decodable, Sendable {
        var status: Int
        var headers: [[String]]
        var body: String?
        var bodyFile: String?
    }

    var id: String
    var request: Request
    /// Nil: no HTTP answer at all.
    var response: Response?
    var parser: String?
    var expect: FixtureExpectation

    var testDescription: String { id }

    func responseBody() throws -> Data {
        guard let response else {
            return Data()
        }
        if let bodyFile = response.bodyFile {
            return try Fixtures.data(RokuFixtures.directory + "/" + bodyFile)
        }
        return Data((response.body ?? "").utf8)
    }

    func httpResponse() throws -> HTTPResponse? {
        guard let response else {
            return nil
        }
        var headers: [String: String] = [:]
        for field in response.headers where field.count == 2 {
            headers[field[0].lowercased()] = field[1]
        }
        return HTTPResponse(status: response.status, headers: headers, body: try responseBody())
    }
}

/// A body for one parser and whether the reference client accepts it.
struct ParsingFixture: Decodable, Sendable, CustomTestStringConvertible {
    struct Piece: Decodable, Sendable {
        var text: String
        var count: Int
    }

    var id: String
    var parser: String
    var body: String?
    var bodyBase64: String?
    var generate: [Piece]?
    var expect: FixtureExpectation

    var testDescription: String { id }

    func bodyData() throws -> Data {
        if let body {
            return Data(body.utf8)
        }
        if let bodyBase64 {
            guard let data = Data(base64Encoded: bodyBase64) else {
                throw FixtureError.invalid(id)
            }
            return data
        }
        guard let generate else {
            throw FixtureError.invalid(id)
        }
        var data = Data()
        for piece in generate {
            let chunk = Data(piece.text.utf8)
            for _ in 0..<piece.count {
                data.append(chunk)
            }
        }
        return data
    }
}

/// An input for one encoder and the request targets (or packet) it must produce.
struct EncodingFixture: Decodable, Sendable, CustomTestStringConvertible {
    var id: String
    var kind: String
    var action: String?
    var key: String?
    var text: String?
    var appId: String?
    var params: [[String]]?
    var mac: String?
    var expect: FixtureExpectation

    var testDescription: String { id }
}

/// The `expect` block of any case. Parser outputs decode straight into the adapter's models,
/// whose property names are the reference client's field names.
struct FixtureExpectation: Decodable, Sendable {
    enum CodingKeys: String, CodingKey {
        case outcome
        case result
        case targets
        case packetBase64
        case deviceInfo
        case apps
        case activeApp
        case mediaPlayer
        case tvChannels
        case tvActiveChannel
        case audioDevice
        case rootDescription
    }

    var outcome: String?
    var result: String?
    var targets: [String]?
    var packetBase64: String?
    var deviceInfo: RokuDeviceInfo?
    var apps: [RokuApp]?
    var activeApp: RokuActiveApp?
    var mediaPlayer: RokuMediaPlayer?
    var tvChannels: [RokuTVChannel]?
    var tvActiveChannel: RokuTVActiveChannel?
    var audioDevice: RokuAudioDevice?
    var rootDescription: RokuRootDescription?
    /// `tvActiveChannel` is present; it may be null (no active channel).
    var namesTVActiveChannel: Bool

    init(from decoder: any Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        outcome = try container.decodeIfPresent(String.self, forKey: .outcome)
        result = try container.decodeIfPresent(String.self, forKey: .result)
        targets = try container.decodeIfPresent([String].self, forKey: .targets)
        packetBase64 = try container.decodeIfPresent(String.self, forKey: .packetBase64)
        deviceInfo = try container.decodeIfPresent(RokuDeviceInfo.self, forKey: .deviceInfo)
        apps = try container.decodeIfPresent([RokuApp].self, forKey: .apps)
        activeApp = try container.decodeIfPresent(RokuActiveApp.self, forKey: .activeApp)
        mediaPlayer = try container.decodeIfPresent(RokuMediaPlayer.self, forKey: .mediaPlayer)
        tvChannels = try container.decodeIfPresent([RokuTVChannel].self, forKey: .tvChannels)
        tvActiveChannel = try container.decodeIfPresent(RokuTVActiveChannel.self, forKey: .tvActiveChannel)
        audioDevice = try container.decodeIfPresent(RokuAudioDevice.self, forKey: .audioDevice)
        rootDescription = try container.decodeIfPresent(RokuRootDescription.self, forKey: .rootDescription)
        namesTVActiveChannel = container.contains(.tvActiveChannel)
    }
}

/// The output of one of the adapter's parsers, by the fixture's parser name.
enum ParsedValue: Equatable {
    case deviceInfo(RokuDeviceInfo)
    case apps([RokuApp])
    case activeApp(RokuActiveApp)
    case mediaPlayer(RokuMediaPlayer)
    case tvChannels([RokuTVChannel])
    case tvActiveChannel(RokuTVActiveChannel?)
    case audioDevice(RokuAudioDevice)
    case rootDescription(RokuRootDescription)

    static let parserNames = [
        "deviceInfo", "apps", "activeApp", "mediaPlayer", "tvChannels", "tvActiveChannel", "audioDevice",
        "rootDescription",
    ]

    static func parse(_ parser: String, _ body: Data) throws -> ParsedValue {
        switch parser {
        case "deviceInfo":
            return .deviceInfo(try ECPParser.deviceInfo(body))
        case "apps":
            return .apps(try ECPParser.apps(body))
        case "activeApp":
            return .activeApp(try ECPParser.activeApp(body))
        case "mediaPlayer":
            return .mediaPlayer(try ECPParser.mediaPlayer(body))
        case "tvChannels":
            return .tvChannels(try ECPParser.tvChannels(body))
        case "tvActiveChannel":
            return .tvActiveChannel(try ECPParser.tvActiveChannel(body))
        case "audioDevice":
            return .audioDevice(try ECPParser.audioDevice(body))
        case "rootDescription":
            return .rootDescription(try ECPParser.rootDescription(body))
        default:
            throw FixtureError.unknownParser(parser)
        }
    }

    /// The output `expect` names for `parser`; nil when it names none.
    static func expected(_ parser: String, in expect: FixtureExpectation) throws -> ParsedValue? {
        switch parser {
        case "deviceInfo":
            return expect.deviceInfo.map(ParsedValue.deviceInfo)
        case "apps":
            return expect.apps.map(ParsedValue.apps)
        case "activeApp":
            return expect.activeApp.map(ParsedValue.activeApp)
        case "mediaPlayer":
            return expect.mediaPlayer.map(ParsedValue.mediaPlayer)
        case "tvChannels":
            return expect.tvChannels.map(ParsedValue.tvChannels)
        case "tvActiveChannel":
            return expect.namesTVActiveChannel ? .tvActiveChannel(expect.tvActiveChannel) : nil
        case "audioDevice":
            return expect.audioDevice.map(ParsedValue.audioDevice)
        case "rootDescription":
            return expect.rootDescription.map(ParsedValue.rootDescription)
        default:
            throw FixtureError.unknownParser(parser)
        }
    }
}

extension TVError {
    var isProtocolViolation: Bool {
        guard case .protocolViolation = self else {
            return false
        }
        return true
    }
}

/// A small, fast, seedable generator (SplitMix64), so fuzz runs repeat exactly.
struct SplitMix64: RandomNumberGenerator {
    private var state: UInt64

    init(seed: UInt64) {
        state = seed
    }

    mutating func next() -> UInt64 {
        state &+= 0x9E37_79B9_7F4A_7C15
        var value = state
        value = (value ^ (value >> 30)) &* 0xBF58_476D_1CE4_E5B9
        value = (value ^ (value >> 27)) &* 0x94D0_49BB_1331_11EB
        return value ^ (value >> 31)
    }
}
