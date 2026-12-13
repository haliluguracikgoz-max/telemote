import Foundation
import RemoteCore
import Testing

@testable import ProtocolSupport

@Suite("JSON reader", .timeLimit(.minutes(1)))
struct JSONReaderTests {
    /// An app list shaped like an LG `listApps` reply, about 940 bytes per app: 1,250 apps make
    /// about 1.18 MB, more than the 1.15 MB list LG measured on a TV with many apps.
    static func appList(count: Int) throws -> Data {
        let apps = (0..<count).map { number -> JSONValue in
            let resources = "http://192.168.1.20:3000/resources/com.example.app\(number)/"
            return .object([
                "id": .string("com.example.app\(number)"),
                "title": .string("Example App \(number)"),
                "version": .string("1.4.\(number)"),
                "vendor": .string("Example Vendor Ltd."),
                "icon": .string(resources + "icon.png"),
                "largeIcon": .string(resources + "largeIcon.png"),
                "mediumIcon": .string(resources + "mediumIcon.png"),
                "bgImage": .string(resources + "bg.jpg"),
                "splashBackground": .string(resources + "splash.png"),
                "folderPath": .string("/mnt/lg/apps/usr/palm/applications/com.example.app\(number)"),
                "main": .string("index.html"),
                "type": .string("web"),
                "visible": .bool(true),
                "removable": .bool(true),
                "systemApp": .bool(false),
                "trustLevel": .string("default"),
                "iconColor": .string("#1a2b3c"),
                "nativeLifeCycleInterfaceVersion": .number(2),
                "uiRevision": .number(2.5),
                "requiredPermissions": .array([.string("time.query"), .string("media.operation")]),
                "deeplinkingParams": .string(#"{"contentTarget":"$CONTENTID"}"#),
                "locale": .object([
                    "title": .string("Appli d\u{2019}exemple"),
                    "titleLarge": .string("Example App \(number) \u{2013} HD"),
                ]),
            ])
        }
        return try JSONValue.object(["returnValue": .bool(true), "apps": .array(apps)]).jsonData()
    }

    @Test func aLargeAppListParsesQuickly() throws {
        let data = try Self.appList(count: 1_250)
        #expect(data.count > 1_150_000)
        let clock = ContinuousClock()
        let started = clock.now
        let list = try JSONValue.parse(data, limits: .document)
        let elapsed = clock.now - started
        // Generous for a debug build on a shared CI runner; the reader takes a fraction of it.
        #expect(elapsed < .seconds(3), "\(elapsed)")
        let apps = try #require(list["apps"]?.arrayValue)
        #expect(apps.count == 1_250)
        #expect(apps[1_234]["id"]?.stringValue == "com.example.app1234")
        #expect(apps[1_234]["visible"]?.boolValue == true)
        #expect(apps[1_234]["uiRevision"]?.doubleValue == 2.5)
        #expect(apps[1_234]["requiredPermissions"]?[1]?.stringValue == "media.operation")
        #expect(apps[1_234]["deeplinkingParams"]?.stringValue == #"{"contentTarget":"$CONTENTID"}"#)
        #expect(apps[1_234]["locale"]?["titleLarge"]?.stringValue == "Example App 1234 \u{2013} HD")
    }

    @Test func readsTheSameValuesAsTheDecoder() throws {
        let appListData = try Self.appList(count: 20)
        let appList = try #require(String(data: appListData, encoding: .utf8))
        let documents =
            JSONFuzzTests.seeds + [
                #"{"s":"\u00e9\n\"q\"\/","n":[0,-0,-1,2.5,1E+2,1e-2,1e300,-9223372036854775808],"b":[true,false]}"#,
                #"{"z":null,"o":{},"a":[],"nested":[[{"k":[1,{"m":"v"}]}]],"u":"\uD83D\uDE00 \u20AC"}"#,
                appList,
            ]
        for text in documents {
            let decoded = try BoundedJSON.decode(JSONValue.self, from: text, limits: .document)
            #expect(try JSONValue.parse(text, limits: .document) == decoded)
        }
    }

    @Test func readsEscapesAndUnicode() throws {
        let value = try JSONValue.parse(#"["\"\\\/\b\f\n\r\t","\u00e9\u20AC","\uD83D\uDE00","é€😀","\u0000",""]"#)
        #expect(value == ["\"\\/\u{8}\u{C}\n\r\t", "é€", "😀", "é€😀", "\u{0}", ""])
    }

    @Test func brokenTextBecomesReplacementCharacters() throws {
        let surrogates = try JSONValue.parse(#"["\uD800","\uDC00x","\uD800\u0041","\uDBFF\uDBFF"]"#)
        #expect(surrogates == ["\u{FFFD}", "\u{FFFD}x", "\u{FFFD}A", "\u{FFFD}\u{FFFD}"])
        // "a", an invalid byte, "b".
        #expect(try JSONValue.parse(Data([0x22, 0x61, 0xFF, 0x62, 0x22])) == "a\u{FFFD}b")
    }

    @Test func readsWhitespaceLiteralsAndTopLevelValues() throws {
        #expect(try JSONValue.parse(" \t\n\r[ true , false , null ] \n") == [true, false, .null])
        #expect(try JSONValue.parse("5") == 5)
        #expect(try JSONValue.parse(#""x""#) == "x")
        #expect(try JSONValue.parse("null") == .null)
        #expect(try JSONValue.parse(Data([0xEF, 0xBB, 0xBF] + Array("[1]".utf8))) == [1])
        #expect(try JSONValue.parse(#"{"a":1,"a":2}"#)["a"]?.intValue == 2)
        #expect(try JSONValue.parse("[-0,0.5,1E+2,1e-2,10,-12.5e3]") == [-0.0, 0.5, 100, 0.01, 10, -12_500])
    }

    /// `JSONDecoder` accepts one trailing comma before `]` or `}` (on Linux and Apple platforms), and
    /// `JSONValue.parse` accepted it while it decoded through `JSONDecoder`; the reader keeps that.
    @Test func acceptsOneTrailingCommaLikeTheDecoder() throws {
        #expect(try JSONValue.parse("[1, ]") == .array([.number(1)]))
        let object = try JSONValue.parse(#"{"a":[{},],"b":2 , }"#)
        #expect(object == .object(["a": .array([.object([:])]), "b": .number(2)]))
        for text in ["[1, ]", #"{"a":[{},],"b":2 , }"#] {
            #expect(try JSONValue.parse(text) == BoundedJSON.decode(JSONValue.self, from: text))
        }
    }

    @Test(arguments: [
        "", " ", "[,]", "[,1]", "[1,,]", "{,}", #"{"a":1,,}"#, #"{"a":1 "b":2}"#, "[01]", "[1.]", "[.5]", "[+1]",
        "[1e]", "[1e+]", "[-]", "[NaN]", "[Infinity]", "[0x10]", "[1e400]", "[-1e400]", "tru", "True", "nul",
        "[1] x", "[1][2]", #"{"a" 1}"#, "{1:2}", #"{"a":}"#, "// c\n1", "[1 2]", "\"tab\tinside\"",
        "\"bad \\x escape\"", "\"\\u12G4\"", "\"\\u12\"", "\"\\", "\"open", "\u{0}",
    ])
    func rejectsWhatIsNotJSON(_ text: String) {
        #expect(throws: TVError.self) {
            try JSONValue.parse(text)
        }
    }

    @Test func theReaderAlsoChecksTheDepth() throws {
        let shallow = try #require(JSONReader.read(Array("[[1]]".utf8), maximumDepth: 2))
        #expect(shallow == [[1]])
        #expect(JSONReader.read(Array("[[[1]]]".utf8), maximumDepth: 2) == nil)
        #expect(JSONReader.read(Array(#"{"a":{"b":{}}}"#.utf8), maximumDepth: 2) == nil)
    }
}
