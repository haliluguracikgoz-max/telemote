import Testing

@testable import AuthFeature

@Suite struct SignInInputTests {
    static let normalizedCodes: [(String, String?)] = [
        ("482913", "482913"),
        ("482 913", "482913"),
        ("482-913", "482913"),
        (" 4 8 2 9 1 3 ", "482913"),
        ("٤٨٢٩١٣", "482913"),
        ("۴۸۲۹۱۳", "482913"),
        ("４８２９１３", "482913"),
        ("48291", nil),
        ("4829134", nil),
        ("48291a", nil),
        ("", nil),
    ]

    @Test(arguments: SignInInputTests.normalizedCodes)
    func codesNormalizeLikeCodeFormat(input: String, expected: String?) {
        #expect(SignInCode.normalized(input) == expected)
    }

    struct CodeEdit: Sendable, CustomTestStringConvertible {
        /// What the field held.
        let previous: String
        /// The field's text after the edit.
        let input: String
        /// What the field keeps.
        let kept: String

        var testDescription: String { "\(previous) -> \(input)" }
    }

    static let codeEdits = [
        CodeEdit(previous: "", input: "4", kept: "4"),
        CodeEdit(previous: "4", input: "4a", kept: "4"),
        CodeEdit(previous: "48291", input: "482913", kept: "482913"),
        CodeEdit(previous: "482913", input: "4829137", kept: "482913"),
        CodeEdit(previous: "", input: "Your code: ٤٨٢٩١٣. It expires in 10 minutes.", kept: "482913"),
        CodeEdit(previous: "", input: "Code 482 913", kept: "482913"),
        CodeEdit(previous: "12", input: "12482913", kept: "482913"),
        CodeEdit(previous: "1", input: "1482913", kept: "482913"),
        CodeEdit(previous: "", input: "123 456 789", kept: "123456"),
        CodeEdit(previous: "", input: "no digits", kept: ""),
    ]

    @Test(arguments: SignInInputTests.codeEdits)
    func theCodeFieldKeepsOnlyTheCode(edit: CodeEdit) {
        #expect(SignInCode.sanitized(edit.input, previous: edit.previous) == edit.kept)
    }

    @Test func otherLengthsWork() {
        #expect(SignInCode.normalized("1234", length: 4) == "1234")
        #expect(SignInCode.sanitized("123456", length: 4) == "1234")
    }

    static let validEmails: [(String, String)] = [
        ("user@example.com", "user@example.com"),
        ("  User@Example.com \n", "User@Example.com"),
        ("first.last+tag@mail.example.org", "first.last+tag@mail.example.org"),
        ("a@b.co", "a@b.co"),
    ]

    @Test(arguments: SignInInputTests.validEmails)
    func plausibleAddressesPass(input: String, expected: String) {
        #expect(EmailAddress.validated(input) == expected)
    }

    static let invalidEmails = [
        "",
        "user",
        "user@",
        "@example.com",
        "user@example",
        "user@example.c",
        "user@@example.com",
        "us er@example.com",
        ".user@example.com",
        "user.@example.com",
        "user@.example.com",
        "user@example..com",
        "user@-example.com",
        "user@example-.com",
        String(repeating: "a", count: 65) + "@example.com",
        "user@" + String(repeating: "a", count: 64) + ".com",
        "user@" + String(repeating: "abcdefghi.", count: 25) + "com",
    ]

    @Test(arguments: SignInInputTests.invalidEmails)
    func implausibleAddressesFail(input: String) {
        #expect(EmailAddress.validated(input) == nil)
    }
}
