import RemoteCore
import Testing

@testable import PairingFeature

@Suite("Code entry")
struct CodeEntryTests {
    @Test("Lower-case hex becomes upper-case and completes the code")
    func lowerCaseHex() {
        let entry = CodeEntry(format: .sixHex, input: "a1b2c3")
        #expect(entry.characters == "A1B2C3")
        #expect(entry.isComplete)
        #expect(entry.code == "A1B2C3")
        #expect(!entry.hasRejectedInput)
    }

    @Test("Digits from any script and full-width letters are converted")
    func digitsFromAnyScript() {
        #expect(CodeEntry(format: .sixHex, input: "١٢٣abc").code == "123ABC")
        #expect(CodeEntry(format: .sixHex, input: "۴۵۶DEF").code == "456DEF")
        #expect(CodeEntry(format: .sixHex, input: "ＡＢＣ１２３").code == "ABC123")
        #expect(CodeEntry(format: .fourDigits, input: "٤٥٦٧").code == "4567")
    }

    @Test("Spaces and dashes between groups are ignored")
    func separators() {
        for input in ["A1B 2C3", "a1b-2c3", "A1B\u{2013}2C3", "A1B\u{2212}2C3", " a1b2c3 ", "A1B\u{00A0}2C3"] {
            let entry = CodeEntry(format: .sixHex, input: input)
            #expect(entry.code == "A1B2C3", "input \(input)")
            #expect(!entry.hasRejectedInput, "input \(input)")
        }
    }

    @Test("Characters outside the alphabet are rejected and flagged")
    func rejectsOtherCharacters() {
        let entry = CodeEntry(format: .sixHex, input: "A1G2")
        #expect(entry.characters == "A12")
        #expect(entry.hasRejectedInput)
        #expect(!entry.isComplete)
        #expect(entry.remainingCount == 3)

        let digits = CodeEntry(format: .fourDigits, input: "12a4")
        #expect(digits.characters == "124")
        #expect(digits.hasRejectedInput)
    }

    @Test("Turkish dotted and dotless i are never hex letters; a-f map without locale rules")
    func turkishLetters() {
        let entry = CodeEntry(format: .sixHex, input: "ıİiIabcdef")
        #expect(entry.characters == "ABCDEF")
        #expect(entry.hasRejectedInput)
    }

    @Test("Input beyond the code length is ignored")
    func capsLength() {
        let entry = CodeEntry(format: .sixHex, input: "A1B2C3D4")
        #expect(entry.characters == "A1B2C3")
        #expect(entry.remainingCount == 0)
    }

    @Test("Updating replaces the previous content and clears the rejection flag")
    func updateReplaces() {
        var entry = CodeEntry(format: .sixHex, input: "zz")
        #expect(entry.hasRejectedInput)
        entry.update("ab")
        #expect(entry.characters == "AB")
        #expect(!entry.hasRejectedInput)
        entry.update("")
        #expect(entry.characters.isEmpty)
        #expect(entry.remainingCount == 6)
    }
}
