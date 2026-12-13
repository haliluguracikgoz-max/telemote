import Foundation
import Testing

@testable import Discovery

@Suite("XML parser")
struct XMLTreeTests {
    @Test func parsesElementsAttributesAndText() throws {
        let xml =
            #"<?xml version="1.0"?><root a="1" b='two'>"#
            + "<child>  x &amp; y </child><child>2</child><empty/></root>"
        let root = try XMLTree.parse(Data(xml.utf8))
        #expect(root.name == "root")
        #expect(root.attributes == ["a": "1", "b": "two"])
        #expect(root.value("child") == "x & y")
        #expect(root.children(named: "child").count == 2)
        #expect(root.child("empty")?.text.isEmpty == true)
        #expect(root.value("empty") == nil)
        #expect(root.value("missing") == nil)
    }

    @Test func decodesEntitiesAndCharacterReferences() throws {
        let root = try XMLTree.parse(Data("<a>&lt;&gt;&amp;&quot;&apos;&#65;&#x1F4FA;&#xE9;</a>".utf8))
        #expect(root.text == "<>&\"'A\u{1F4FA}\u{E9}")
    }

    @Test func keepsCDATAVerbatimAndSkipsCommentsAndInstructions() throws {
        let xml = "<?xml version='1.0'?><!-- a --><a><?pi x?><![CDATA[<b>&amp;</b>]]><!-- <c/> --></a><!-- end -->\n"
        let root = try XMLTree.parse(Data(xml.utf8))
        #expect(root.text == "<b>&amp;</b>")
        #expect(root.children.isEmpty)
    }

    @Test func looksUpNamesWithoutTheirNamespacePrefix() throws {
        let xml = "<s:root xmlns:s='urn:x'><s:device><s:name>N</s:name></s:device></s:root>"
        let root = try XMLTree.parse(Data(xml.utf8))
        #expect(root.localName == "root")
        #expect(root.child("device")?.value("name") == "N")
    }

    @Test func skipsAByteOrderMark() throws {
        let root = try XMLTree.parse(Data([0xEF, 0xBB, 0xBF]) + Data("<a>x</a>".utf8))
        #expect(root.text == "x")
    }

    @Test func acceptsWhitespaceInsideTags() throws {
        let root = try XMLTree.parse(Data("<a  b = \"1\"\n></a >".utf8))
        #expect(root.attributes["b"] == "1")
    }

    @Test(arguments: [
        "", "   ", "text", "<a>", "<a></b>", "<a/><b/>", "text<a/>", "<a/>text", "<a></a>trailing",
        "<a b='1' b='2'/>", "<a b=\"<\"/>", "<a b=1/>", "<a b='1'c='2'/>", "<a b/>", "<1a/>", "<-a/>",
        "<a>&nbsp;</a>", "<a>& b</a>", "<a>&#0;</a>", "<a>&#xD800;</a>", "<a>&#x110000;</a>", "<a>&#xG;</a>",
        "<a>&#;</a>", "<a>&;</a>", "<a>&verylongentityname;</a>", "<!DOCTYPE a><a/>",
        "<a><!ENTITY x 'y'></a>", "<a><![CDATA[x</a>", "<a><!-- x</a>", "<?xml version='1.0'",
        "<![CDATA[x]]><a/>", "<a>\u{01}</a>", "<a>\u{7F}</a>", "<a></a></a>", "</a>", "<a",
    ])
    func rejectsMalformedDocuments(_ text: String) {
        #expect(throws: XMLParseError.self) {
            try XMLTree.parse(Data(text.utf8))
        }
    }

    @Test func rejectsInvalidUTF8() {
        #expect(throws: XMLParseError.invalidEncoding) {
            try XMLTree.parse(Data([0x3C, 0x61, 0x3E, 0xC3, 0x28, 0x3C, 0x2F, 0x61, 0x3E]))
        }
    }

    @Test func stopsAtTheLimits() {
        let deep = String(repeating: "<a>", count: 65) + String(repeating: "</a>", count: 65)
        #expect(throws: XMLParseError.tooDeep) {
            try XMLTree.parse(Data(deep.utf8))
        }
        let nested = String(repeating: "<a>", count: 64) + String(repeating: "</a>", count: 64)
        #expect((try? XMLTree.parse(Data(nested.utf8))) != nil)

        let wide = "<r>" + String(repeating: "<a/>", count: 20_000) + "</r>"
        #expect(throws: XMLParseError.tooManyElements) {
            try XMLTree.parse(Data(wide.utf8))
        }
        #expect(throws: XMLParseError.tooLarge) {
            try XMLTree.parse(Data(repeating: UInt8(ascii: "a"), count: 1_048_577))
        }
        var limits = XMLParserLimits()
        limits.maximumAttributes = 2
        limits.maximumNameLength = 8
        #expect(throws: XMLParseError.malformed) {
            try XMLTree.parse(Data("<a x='1' y='2' z='3'/>".utf8), limits: limits)
        }
        #expect(throws: XMLParseError.malformed) {
            try XMLTree.parse(Data("<abcdefghi/>".utf8), limits: limits)
        }
    }
}
