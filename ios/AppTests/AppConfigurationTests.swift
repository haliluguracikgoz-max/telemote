import Foundation
import Testing

@testable import Telemote

@Suite("App configuration")
struct AppConfigurationTests {
    private let complete: [String: Any] = [
        "TMAPIBaseURL": "https://api.example.com",
        "TMAppGroupID": "group.app.telemote",
        "TMKeychainGroup": "app.telemote.shared",
        "TMSupportEmail": "support@example.com",
        "TMPrivacyURL": "https://example.com/privacy",
        "TMTermsURL": "https://example.com/terms",
        "TMRevenueCatAPIKey": "public-sdk-key-for-tests",
        "TMAppStoreID": "1234567890",
        "CFBundleDisplayName": "Telemote",
        "CFBundleName": "TelemoteBundle",
        "CFBundleShortVersionString": "0.1.0",
        "CFBundleVersion": "7",
    ]

    @Test func readsEveryValue() {
        let configuration = AppConfiguration(infoDictionary: complete)
        #expect(configuration.apiBaseURL == URL(string: "https://api.example.com"))
        #expect(configuration.appGroupID == "group.app.telemote")
        #expect(configuration.keychainGroup == "app.telemote.shared")
        #expect(configuration.supportEmail == "support@example.com")
        #expect(configuration.privacyURL == URL(string: "https://example.com/privacy"))
        #expect(configuration.termsURL == URL(string: "https://example.com/terms"))
        #expect(configuration.revenueCatAPIKey == "public-sdk-key-for-tests")
        #expect(configuration.supportMailURL == URL(string: "mailto:support@example.com"))
        #expect(configuration.appStoreID == "1234567890")
        let review = URL(string: "https://apps.apple.com/app/id1234567890?action=write-review")
        #expect(configuration.writeReviewURL == review)
        #expect(configuration.appStorePageURL == URL(string: "https://apps.apple.com/app/id1234567890"))
        #expect(configuration.appName == "Telemote")
        #expect(configuration.appVersion == "0.1.0")
        #expect(configuration.buildNumber == "7")
    }

    @Test func treatsEmptyAndUnexpandedValuesAsMissing() {
        var info = complete
        info["TMAppGroupID"] = "$(APP_GROUP_ID)"
        info["TMKeychainGroup"] = "   "
        info["TMAPIBaseURL"] = "$(API_BASE_URL)"
        info["TMRevenueCatAPIKey"] = "$(REVENUECAT_IOS_KEY)"
        info["TMAppStoreID"] = "$(APP_STORE_ID)"
        info["CFBundleDisplayName"] = ""
        let configuration = AppConfiguration(infoDictionary: info)
        #expect(configuration.appGroupID == nil)
        #expect(configuration.keychainGroup == nil)
        #expect(configuration.apiBaseURL == nil)
        #expect(configuration.revenueCatAPIKey == nil)
        #expect(configuration.appStoreID == nil)
        #expect(configuration.writeReviewURL == nil)
        #expect(configuration.appStorePageURL == nil)
        #expect(configuration.appName == "TelemoteBundle")
    }

    @Test(arguments: [
        ("6846630111", true),
        ("1", true),
        ("123456789012345", true),
        ("1234567890123456", false),
        ("id6846630111", false),
        ("6846 630111", false),
        ("-6846630111", false),
        ("６８４６", false),
    ])
    func linksToTheAppStoreOnlyWithANumericID(text: String, linked: Bool) {
        let configuration = AppConfiguration(infoDictionary: ["TMAppStoreID": text])
        #expect((configuration.appStoreID != nil) == linked)
        #expect((configuration.writeReviewURL != nil) == linked)
        #expect((configuration.appStorePageURL != nil) == linked)
    }

    @Test func anEmptyRevenueCatKeyMeansNoPurchases() {
        var info = complete
        info["TMRevenueCatAPIKey"] = ""
        #expect(AppConfiguration(infoDictionary: info).revenueCatAPIKey == nil)
        info["TMRevenueCatAPIKey"] = " \n"
        #expect(AppConfiguration(infoDictionary: info).revenueCatAPIKey == nil)
    }

    @Test(arguments: [
        ("support@example.com", true),
        ("first.last+tv@example.co.uk", true),
        ("", false),
        ("support", false),
        ("support@localhost", false),
        ("a@b@example.com", false),
        ("@example.com", false),
        ("support@.example.com", false),
        ("support@example.com.", false),
        ("sup port@example.com", false),
        ("support@example.com?subject=hi", false),
    ])
    func linksOnlyToPlainSupportAddresses(address: String, linked: Bool) {
        let configuration = AppConfiguration(infoDictionary: ["TMSupportEmail": address])
        #expect((configuration.supportMailURL != nil) == linked)
    }

    @Test(arguments: [
        ("https://api.example.com", true),
        ("https://api-production-7463280a.up.railway.app", true),
        ("http://localhost:3000", true),
        ("http://127.0.0.1:3000", true),
        ("http://api.example.com", false),
        ("ftp://api.example.com", false),
        ("api.example.com", false),
        ("https://", false),
    ])
    func acceptsOnlySecureBaseURLs(text: String, accepted: Bool) {
        let configuration = AppConfiguration(infoDictionary: ["TMAPIBaseURL": text])
        #expect((configuration.apiBaseURL != nil) == accepted)
    }

    @Test func survivesAnEmptyDictionary() {
        let configuration = AppConfiguration(infoDictionary: [:])
        #expect(configuration.apiBaseURL == nil)
        #expect(configuration.appName.isEmpty)
        #expect(configuration.appVersion == "0")
    }

    @Test func theRunningAppHasABackend() {
        // Telemote.xcconfig sets API_BASE_URL; a broken value would make sign-in impossible.
        #expect(AppConfiguration.main.apiBaseURL != nil)
        #expect(!AppConfiguration.main.appName.isEmpty)
        // APP_STORE_ID: without it, Settings has no "Rate Telemote" row and the update screen no
        // Update button.
        #expect(AppConfiguration.main.writeReviewURL != nil)
        #expect(AppConfiguration.main.appStorePageURL != nil)
    }
}
