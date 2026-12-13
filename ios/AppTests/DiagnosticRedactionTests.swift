import Foundation
import Testing

@testable import Telemote

/// MetricKit payloads leave the device without the parts that may hold app memory (ADR 0004).
@Suite("Diagnostic redaction")
struct DiagnosticRedactionTests {
    @Test func removesExceptionMessagesAndArgumentsAtEveryDepth() throws {
        let reason: [String: Any] = [
            "composedMessage": "Invalid token for tester@example.com",
            "formatString": "Invalid token for %@",
            "arguments": ["tester@example.com"],
            "exceptionType": "NSInvalidArgumentException",
            "className": "NSException",
            "exceptionName": "NSInvalidArgumentException",
        ]
        let metaData: [String: Any] = ["appVersion": "1.0", "exceptionReason": reason]
        let crash: [String: Any] = [
            "diagnosticMetaData": metaData,
            "callStackTree": ["callStackPerThread": true],
        ]
        let payload: [String: Any] = ["timeStampBegin": "2026-12-13 10:00:00", "crashDiagnostics": [crash]]
        let redacted = try #require(DiagnosticRedaction.redacted(try data(payload)))
        let text = try #require(String(bytes: redacted, encoding: .utf8))
        #expect(!text.contains("tester@example.com"))
        #expect(!text.contains("composedMessage"))
        #expect(!text.contains("arguments"))

        let root = try #require(try JSONSerialization.jsonObject(with: redacted) as? [String: Any])
        let crashes = try #require(root["crashDiagnostics"] as? [[String: Any]])
        let keptMetaData = try #require(crashes.first?["diagnosticMetaData"] as? [String: Any])
        let kept = try #require(keptMetaData["exceptionReason"] as? [String: Any])
        #expect(kept["formatString"] as? String == "Invalid token for %@")
        #expect(kept["exceptionName"] as? String == "NSInvalidArgumentException")
        #expect(keptMetaData["appVersion"] as? String == "1.0")
        #expect(root["timeStampBegin"] as? String == "2026-12-13 10:00:00")
        #expect(crashes.first?["callStackTree"] != nil)
    }

    @Test func walksDeepCallStackTreesWithoutRecursion() throws {
        var frame: [String: Any] = ["address": 1, "arguments": ["secret"]]
        for depth in 0..<100 {
            frame = ["subFrames": [frame], "offsetIntoBinaryTextSegment": depth]
        }
        let redacted = try #require(DiagnosticRedaction.redacted(try data(["callStackTree": frame])))
        let text = try #require(String(bytes: redacted, encoding: .utf8))
        #expect(!text.contains("secret"))
        #expect(text.contains("\"address\":1"))
    }

    @Test func refusesWhatIsNotAJSONObject() {
        #expect(DiagnosticRedaction.redacted(Data("[1, 2]".utf8)) == nil)
        #expect(DiagnosticRedaction.redacted(Data("not json".utf8)) == nil)
        #expect(DiagnosticRedaction.redacted(Data()) == nil)
    }

    @Test func leavesAPayloadWithoutMessagesAsItWas() throws {
        let payload: [String: Any] = ["cpuMetrics": ["cumulativeCPUTime": "100 sec"], "appVersion": "1.0"]
        let redacted = try #require(DiagnosticRedaction.redacted(try data(payload)))
        let root = try #require(try JSONSerialization.jsonObject(with: redacted) as? NSDictionary)
        #expect(root == payload as NSDictionary)
    }

    private func data(_ object: [String: Any]) throws -> Data {
        try JSONSerialization.data(withJSONObject: object)
    }
}
