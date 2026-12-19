import Testing

@testable import Telemote

/// Tests run in the Debug configuration, where the UI-test switches exist.
@Suite("Launch options")
struct LaunchOptionsTests {
    @Test func aPlainLaunchIsStandard() {
        #expect(LaunchOptions(arguments: ["/path/Telemote"]) == .standard)
        let localized = ["Telemote", "-AppleLanguages", "(ar)", "-AppleLocale", "ar_SA"]
        #expect(LaunchOptions(arguments: localized) == .standard)
    }

    @Test func readsEverySwitch() {
        let arguments = [
            "Telemote",
            LaunchOptions.Argument.stubBackend,
            LaunchOptions.Argument.uiTesting,
            LaunchOptions.Argument.resetState,
            LaunchOptions.Argument.signedIn,
            LaunchOptions.Argument.demoTV,
            LaunchOptions.Argument.stubEmailUnavailable,
            LaunchOptions.Argument.stubFreeWindowEnded,
            LaunchOptions.Argument.sharingUsage,
            LaunchOptions.Argument.askUsageSharing,
            LaunchOptions.Argument.stubTV,
            LaunchOptions.Argument.stubTVAsksToPair,
            LaunchOptions.Argument.stubTVLineup,
            LaunchOptions.Argument.stubTVNotResponding,
            LaunchOptions.Argument.stubTVSaved,
            LaunchOptions.Argument.stubSubscribed,
        ]
        let options = LaunchOptions(arguments: arguments)
        #expect(options.usesStubBackend)
        #expect(options.isUITesting)
        #expect(options.resetsState)
        #expect(options.startsSignedIn)
        #expect(options.startsWithDemoTV)
        #expect(options.stubEmailUnavailable)
        #expect(options.stubFreeWindowEnded)
        #expect(options.usesStubPurchases)
        #expect(options.startsSharingUsage)
        #expect(options.asksUsageSharing)
        #expect(options.usesStubTV)
        #expect(options.stubTVAsksToPair)
        #expect(options.stubTVLineup)
        #expect(options.stubTVNotResponding)
        #expect(options.startsWithStubTV)
        #expect(options.stubSubscribed)
        #expect(options.stubKillSwitches.isEmpty)
        #expect(options.stubMinimumAppVersion == nil)
    }

    @Test func aStubTVThatAsksToPairIsTheStubTV() {
        let options = LaunchOptions(arguments: ["Telemote", LaunchOptions.Argument.stubTVAsksToPair])
        #expect(options.stubTVAsksToPair)
        #expect(options.usesStubTV)
        #expect(!LaunchOptions(arguments: ["Telemote", LaunchOptions.Argument.stubTV]).stubTVAsksToPair)
    }

    @Test func theStoreLineupIsAStubTVToo() {
        let options = LaunchOptions(arguments: ["Telemote", LaunchOptions.Argument.stubTVLineup])
        #expect(options.stubTVLineup)
        #expect(options.usesStubTV)
        #expect(!options.stubTVAsksToPair)
        #expect(!LaunchOptions(arguments: ["Telemote", LaunchOptions.Argument.stubTV]).stubTVLineup)
    }

    @Test func aTVThatDoesNotRespondIsAStubTVToo() {
        let options = LaunchOptions(arguments: ["Telemote", LaunchOptions.Argument.stubTVNotResponding])
        #expect(options.stubTVNotResponding)
        #expect(options.usesStubTV)
        #expect(!options.startsWithStubTV)
        #expect(!LaunchOptions(arguments: ["Telemote", LaunchOptions.Argument.stubTV]).stubTVNotResponding)
    }

    @Test func aSavedStubTVIsAStubTVToo() {
        let options = LaunchOptions(arguments: ["Telemote", LaunchOptions.Argument.stubTVSaved])
        #expect(options.startsWithStubTV)
        #expect(options.usesStubTV)
        #expect(!options.stubTVNotResponding)
        #expect(!LaunchOptions(arguments: ["Telemote", LaunchOptions.Argument.stubTV]).startsWithStubTV)
    }

    @Test func readsTheSubscribedStubAccount() {
        #expect(LaunchOptions(arguments: ["Telemote", LaunchOptions.Argument.stubSubscribed]).stubSubscribed)
        #expect(!LaunchOptions(arguments: ["Telemote", LaunchOptions.Argument.signedIn]).stubSubscribed)
    }

    @Test func stubPurchasesWorkWithTheRealBackendToo() {
        let options = LaunchOptions(arguments: ["Telemote", LaunchOptions.Argument.stubPurchases])
        #expect(options.usesStubPurchases)
        #expect(!options.usesStubBackend)
    }

    @Test func theStubBackendNeverReachesRevenueCat() {
        let options = LaunchOptions(arguments: ["Telemote", LaunchOptions.Argument.stubBackend])
        #expect(options.usesStubPurchases)
    }

    @Test func collectsKillSwitches() {
        let prefix = LaunchOptions.Argument.stubKillSwitchPrefix
        let arguments = [prefix + "samsung", prefix + "lg", prefix, "--stub-kill-switch"]
        #expect(LaunchOptions(arguments: arguments).stubKillSwitches == ["samsung", "lg"])
    }

    @Test func readsTheStubMinimumVersion() {
        let prefix = LaunchOptions.Argument.stubMinimumVersionPrefix
        #expect(LaunchOptions(arguments: ["Telemote", prefix + "99.0"]).stubMinimumAppVersion == "99.0")
        #expect(LaunchOptions(arguments: ["Telemote", prefix]).stubMinimumAppVersion == nil)
    }

    @Test func resumingTheFirstRunStartsSignedIn() {
        let options = LaunchOptions(arguments: ["Telemote", LaunchOptions.Argument.resumeFirstRun])
        #expect(options.resumesFirstRun)
        #expect(options.startsSignedIn)
        #expect(!LaunchOptions(arguments: ["Telemote", LaunchOptions.Argument.signedIn]).resumesFirstRun)
    }

    @Test func readsTheAppearance() {
        let prefix = LaunchOptions.Argument.appearancePrefix
        #expect(LaunchOptions(arguments: ["Telemote"]).appearance == nil)
        #expect(LaunchOptions(arguments: ["Telemote", prefix + "dark"]).appearance == .dark)
        #expect(LaunchOptions(arguments: ["Telemote", prefix + "light"]).appearance == .light)
        #expect(LaunchOptions(arguments: ["Telemote", prefix + "sepia"]).appearance == nil)
    }

    @Test func readsTheStubStorefront() {
        let prefix = LaunchOptions.Argument.stubStorefrontPrefix
        #expect(LaunchOptions(arguments: ["Telemote"]).stubStorefront == nil)
        #expect(LaunchOptions(arguments: ["Telemote", prefix + "FRA"]).stubStorefront == "FRA")
        #expect(LaunchOptions(arguments: ["Telemote", prefix]).stubStorefront == nil)
    }
}
