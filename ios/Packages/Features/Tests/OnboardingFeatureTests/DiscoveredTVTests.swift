import RemoteCore
import Testing

@testable import OnboardingFeature

@Suite("Discovered TV rows")
struct DiscoveredTVTests {
    @Test func samsungAndLGUseTheirBrandName() {
        let samsung = DiscoveredTV(Samples.tv(.samsungTizen, manufacturer: "Samsung Electronics", model: "QN65Q80C"))
        #expect(samsung.brand == "Samsung")
        #expect(samsung.model == "QN65Q80C")
        #expect(samsung.hint == .confirmOnTV)

        let lg = DiscoveredTV(Samples.tv(.lgWebOS, manufacturer: "LG Electronics"))
        #expect(lg.brand == "LG")
        #expect(lg.hint == .confirmOnTV)
    }

    @Test func multiMakerPlatformsShowTheMaker() {
        let sony = DiscoveredTV(Samples.tv(.androidTVRemote, manufacturer: "Sony"))
        #expect(sony.brand == "Sony")
        #expect(sony.hint == .codeOnTV)

        let generic = DiscoveredTV(Samples.tv(.androidTVRemote))
        #expect(generic.brand == "Android TV")

        let roku = DiscoveredTV(Samples.tv(.rokuECP, manufacturer: "TCL"))
        #expect(roku.brand == "TCL")
        #expect(roku.hint == .noPairing)
    }

    @Test func hidesAModelThatRepeatsTheName() {
        let tv = DiscoveredTV(Samples.tv(.rokuECP, name: "Roku Ultra", model: "Roku Ultra"))
        #expect(tv.name == "Roku Ultra")
        #expect(tv.model == nil)
    }

    @Test func fallsBackWhenTheTVHasNoName() {
        #expect(DiscoveredTV(Samples.tv(.lgWebOS, name: " ", model: "OLED55C3")).name == "OLED55C3")
        #expect(DiscoveredTV(Samples.tv(.lgWebOS, name: "")).name == "LG")
        #expect(DiscoveredTV(Samples.tv(.dlna, name: "", host: "192.168.1.9")).name == "192.168.1.9")
    }

    @Test func cleansTextFromTheNetwork() {
        let tv = DiscoveredTV(Samples.tv(.samsungTizen, name: "\u{202E}Living\nRoom\u{2066}\t"))
        #expect(tv.name == "Living Room")
        let long = DiscoveredTV(Samples.tv(.samsungTizen, name: String(repeating: "x", count: 500)))
        #expect(long.name.count == DiscoveredTV.maximumTextLength)
    }

    @Test func keepsJoinersThatScriptsNeed() {
        let name = "\u{062A}\u{0644}\u{0641}\u{0627}\u{0632}\u{200C}\u{0627}\u{0644}\u{0635}\u{0627}\u{0644}\u{0629}"
        #expect(DiscoveredTV(Samples.tv(.samsungTizen, name: name)).name == name)
    }

    @Test func protocolsWithoutPairingHaveNoHint() {
        #expect(PairingHint(.dlna) == nil)
        #expect(PairingHint(.demo) == nil)
    }

    @Test func brandNamesCoverEveryControllableProtocol() {
        for tvProtocol in TVProtocol.allCases where tvProtocol != .dlna && tvProtocol != .demo {
            #expect(!TVBrandName.names(for: tvProtocol).isEmpty)
        }
        #expect(TVBrandName.names(for: .androidTVRemote) == ["Android TV", "Google TV"])
    }
}
