import Foundation
import Testing

@testable import Transport

@Suite("HTTP header rules and size limits")
struct HTTPSupportTests {
    @Test func headerNamesAreLowerCasedAndMerged() {
        let headers = HTTPHeaderRules.normalized([
            "Content-Type": "text/xml",
            "content-type": "charset=utf-8",
            "X-Roku-Reserved": "1",
        ])
        #expect(headers == ["content-type": "text/xml, charset=utf-8", "x-roku-reserved": "1"])
    }

    @Test(arguments: ["Content-Type", "x-api-key", "SMART_TV", "a!#$%&'*+-.^_`|~1"])
    func validNames(_ name: String) {
        #expect(HTTPHeaderRules.isValidName(name))
    }

    @Test(arguments: ["", "Bad Name", "Bad:Name", "naïve", "line\nbreak", "(paren)", "quote\""])
    func invalidNames(_ name: String) {
        #expect(!HTTPHeaderRules.isValidName(name))
    }

    @Test(arguments: ["", "plain", "tab\tinside", "ünïcode ✓", "a=b; c=\"d\""])
    func validValues(_ value: String) {
        #expect(HTTPHeaderRules.isValidValue(value))
    }

    @Test(arguments: ["a\r\nX-Injected: 1", "line\nbreak", "nul\u{0}", "delete\u{7F}", "bell\u{7}"])
    func invalidValues(_ value: String) {
        #expect(!HTTPHeaderRules.isValidValue(value))
    }

    @Test func validationRefusesInjection() throws {
        try HTTPHeaderRules.validate(["Authorization": "Bearer abc", "X-Empty": ""])
        #expect(throws: TransportError.invalidURL) {
            try HTTPHeaderRules.validate(["X-Name": "value\r\nHost: evil"])
        }
        #expect(throws: TransportError.invalidURL) {
            try HTTPHeaderRules.validate(["Bad Name": "value"])
        }
    }

    @Test func bodyStopsAtTheLimit() throws {
        var body = ResponseBodyAccumulator(limit: 10)
        try body.append(Data(repeating: 1, count: 6))
        try body.append(Data(repeating: 2, count: 4))
        #expect(throws: TransportError.responseTooLarge) {
            try body.append(Data([3]))
        }
        #expect(throws: TransportError.responseTooLarge) {
            try body.append(byte: 3)
        }
        #expect(body.body.count == 10)
        #expect(body.body.last == 2)
    }

    @Test func byteAppendsHaveTheSameLimit() throws {
        var body = ResponseBodyAccumulator(limit: 3)
        for byte in [UInt8(1), 2, 3] {
            try body.append(byte: byte)
        }
        #expect(throws: TransportError.responseTooLarge) {
            try body.append(byte: 4)
        }
        #expect(body.body == Data([1, 2, 3]))
    }

    @Test func declaredLengthIsCheckedFirst() throws {
        let body = ResponseBodyAccumulator(limit: 100)
        try body.checkDeclaredLength(-1)
        try body.checkDeclaredLength(100)
        #expect(throws: TransportError.responseTooLarge) {
            try body.checkDeclaredLength(101)
        }
        #expect(ResponseBodyAccumulator(limit: -5).limit == 0)
    }
}
