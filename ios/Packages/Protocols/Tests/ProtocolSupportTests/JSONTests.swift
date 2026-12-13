import Foundation
import ProtocolSupport
import RemoteCore
import Testing

@Suite("Bounded JSON")
struct BoundedJSONTests {
    private struct Volume: Decodable, Equatable {
        var volume: Int
        var muted: Bool
    }

    @Test func decodesValidMessages() throws {
        let json = #"{"volume":12,"muted":false}"#
        #expect(try BoundedJSON.decode(Volume.self, from: json) == Volume(volume: 12, muted: false))
        #expect(try BoundedJSON.decode(Volume.self, from: Data(json.utf8)) == Volume(volume: 12, muted: false))
    }

    @Test func rejectsOversizedInput() {
        let limits = JSONLimits(maximumBytes: 16, maximumDepth: 8)
        #expect(throws: TVError.protocolViolation("JSON too large")) {
            try BoundedJSON.validate(Data(#"{"volume":12,"muted":false}"#.utf8), limits: limits)
        }
    }

    @Test func rejectsDeepNesting() {
        let limits = JSONLimits(maximumBytes: 1_000, maximumDepth: 3)
        #expect(throws: Never.self) {
            try BoundedJSON.validate(Data("[[[1]]]".utf8), limits: limits)
        }
        #expect(throws: TVError.protocolViolation("JSON nested too deeply")) {
            try BoundedJSON.validate(Data("[[[[1]]]]".utf8), limits: limits)
        }
    }

    @Test func ignoresBracketsInsideStrings() throws {
        let limits = JSONLimits(maximumBytes: 1_000, maximumDepth: 1)
        let json = #"{"name":"[[[{{{ \" ]]]","other":"\\"}"#
        try BoundedJSON.validate(Data(json.utf8), limits: limits)
        let value = try JSONValue.parse(json, limits: limits)
        #expect(value["name"]?.stringValue == #"[[[{{{ " ]]]"#)
        #expect(value["other"]?.stringValue == "\\")
    }

    @Test(arguments: ["]", "[1]]", "{\"a\":1", "[\"open", "}{"])
    func rejectsUnbalancedInput(_ text: String) {
        #expect(throws: TVError.self) {
            try BoundedJSON.validate(Data(text.utf8), limits: .message)
        }
    }

    @Test func reportsUndecodableInputAsAProtocolViolation() {
        #expect(throws: TVError.protocolViolation("Undecodable JSON")) {
            try BoundedJSON.decode(Volume.self, from: #"{"volume":"loud","muted":false}"#)
        }
    }
}

@Suite("JSON values")
struct JSONValueTests {
    @Test func parsesEveryKindOfValue() throws {
        let value = try JSONValue.parse(#"{"a":[1,2.5,"x",true,null,{"b":-3}],"n":12345678}"#)
        #expect(value["a"]?[0]?.intValue == 1)
        #expect(value["a"]?[1]?.doubleValue == 2.5)
        #expect(value["a"]?[1]?.intValue == nil)
        #expect(value["a"]?[2]?.stringValue == "x")
        #expect(value["a"]?[3]?.boolValue == true)
        #expect(value["a"]?[4]?.isNull == true)
        #expect(value["a"]?[5]?["b"]?.intValue == -3)
        #expect(value["a"]?[6] == nil)
        #expect(value["n"]?.intValue == 12_345_678)
        #expect(value["missing"] == nil)
        #expect(value[0] == nil)
    }

    @Test func keepsBooleansAndNumbersApart() throws {
        #expect(try JSONValue.parse("[true,1,0,false]") == [true, 1, 0, false])
    }

    @Test func encodesDeterministically() throws {
        let frame: JSONValue = [
            "type": "request",
            "id": "7",
            "uri": "ssap://audio/setVolume",
            "payload": ["volume": 15, "ratio": 0.5, "muted": false, "app": nil],
        ]
        let text = try frame.jsonString()
        let payload = #"{"app":null,"muted":false,"ratio":0.5,"volume":15}"#
        #expect(text == #"{"id":"7","payload":"# + payload + #","type":"request","uri":"ssap://audio/setVolume"}"#)
        #expect(try JSONValue.parse(text) == frame)
    }

    @Test func duplicateKeysKeepTheLastValue() {
        let value = JSONValue(dictionaryLiteral: ("a", 1), ("a", 2))
        #expect(value["a"]?.intValue == 2)
    }

    @Test func hugeNumbersStayNumbers() throws {
        let value = try JSONValue.parse("[1e300,-9223372036854775808,18446744073709551616]")
        #expect(value[0]?.doubleValue == 1e300)
        #expect(value[0]?.intValue == nil)
        #expect(value[2]?.intValue == nil)
        _ = try value.jsonData()
    }
}

@Suite("JSON fuzzing", .timeLimit(.minutes(1)))
struct JSONFuzzTests {
    static let seeds: [String] = [
        #"{"type":"response","id":"1","payload":{"returnValue":true,"volume":12,"muted":false}}"#,
        #"{"event":"ms.channel.connect","data":{"clients":[{"id":"a","attributes":{"name":"VGVs"}}],"token":"1"}}"#,
        #"[1,2.5,-3e10,"é\n",null,true,false,{"a":[[],{}]}]"#,
        #"{"launchPoints":[{"id":"netflix","title":"Netflix","icon":"http://10.0.0.2:3000/r/i.png"}]}"#,
    ]

    @Test func randomBytesNeverCrash() {
        var generator = SplitMix64(seed: 0x5EED)
        for _ in 0..<2_000 {
            let count = Int.random(in: 0...256, using: &generator)
            let bytes = (0..<count).map { _ in UInt8.random(in: 0...255, using: &generator) }
            expectParsedOrRejected(Data(bytes))
        }
    }

    @Test func mutatedMessagesNeverCrash() {
        var generator = SplitMix64(seed: 42)
        let alphabet = Array(#"{}[]",:\0123456789.eE+-truefalsn "#.utf8)
        for _ in 0..<4_000 {
            var bytes = Array(Self.seeds[Int.random(in: Self.seeds.indices, using: &generator)].utf8)
            for _ in 0..<Int.random(in: 1...8, using: &generator) {
                mutate(&bytes, alphabet: alphabet, using: &generator)
            }
            expectParsedOrRejected(Data(bytes))
        }
    }

    /// `JSONValue.parse` reads its own bytes; whatever `JSONDecoder` accepts it must read the same,
    /// and for valid UTF-8 without `\u` escapes (where it is deliberately lenient) it must reject
    /// what `JSONDecoder` rejects.
    @Test func theReaderAgreesWithTheDecoder() {
        var generator = SplitMix64(seed: 0xC0FFEE)
        let alphabet = Array(#"{}[]",:\0123456789.eE+-truefalsn "#.utf8)
        var compared = 0
        for _ in 0..<4_000 {
            var bytes = Array(Self.seeds[Int.random(in: Self.seeds.indices, using: &generator)].utf8)
            for _ in 0..<Int.random(in: 1...3, using: &generator) {
                mutate(&bytes, alphabet: alphabet, using: &generator)
            }
            let data = Data(bytes)
            let read = try? JSONValue.parse(data)
            let text = String(decoding: bytes, as: UTF8.self)
            if let decoded = try? BoundedJSON.decode(JSONValue.self, from: data) {
                compared += 1
                #expect(read == decoded, "\(text)")
            } else if String(bytes: bytes, encoding: .utf8) != nil, !text.contains(#"\u"#) {
                #expect(read == nil, "\(text)")
            }
        }
        #expect(compared > 100)
    }

    @Test func nestingBombsAreRejectedBeforeParsing() {
        let bomb = String(repeating: "[", count: 200_000) + String(repeating: "]", count: 200_000)
        let limits = JSONLimits(maximumBytes: 1_000_000, maximumDepth: 32)
        #expect(throws: TVError.protocolViolation("JSON nested too deeply")) {
            try JSONValue.parse(bomb, limits: limits)
        }
    }

    private func mutate(_ bytes: inout [UInt8], alphabet: [UInt8], using generator: inout SplitMix64) {
        switch Int.random(in: 0..<4, using: &generator) {
        case 0 where !bytes.isEmpty:
            bytes.remove(at: Int.random(in: bytes.indices, using: &generator))
        case 1:
            let byte = alphabet[Int.random(in: alphabet.indices, using: &generator)]
            bytes.insert(byte, at: Int.random(in: 0...bytes.count, using: &generator))
        case 2 where !bytes.isEmpty:
            bytes[Int.random(in: bytes.indices, using: &generator)] = UInt8.random(in: 0...255, using: &generator)
        default:
            bytes = Array(bytes.prefix(Int.random(in: 0...bytes.count, using: &generator)))
        }
    }

    private func expectParsedOrRejected(_ data: Data) {
        do throws(TVError) {
            _ = try JSONValue.parse(data)
        } catch {
            guard case .protocolViolation = error else {
                Issue.record("Unexpected error: \(error)")
                return
            }
        }
    }
}
