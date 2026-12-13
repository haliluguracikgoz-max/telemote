import AuthFeature
import BackendClient
import Foundation
import Testing

@testable import SettingsFeature

@Suite("Settings model")
@MainActor
struct SettingsModelTests {
    private let auth = FakeAuthService()
    private let wipes = CallRecorder()
    private let languageOpens = CallRecorder()

    private func makeModels(links: SettingsLinks = SettingsLinks()) -> (SessionModel, SettingsModel) {
        let wipes = self.wipes
        let languageOpens = self.languageOpens
        let session = SessionModel(auth: auth) { wipes.record() }
        let settings = SettingsModel(
            session: session,
            appVersion: AppVersionInfo(version: "1.0.0", build: "42"),
            links: links
        ) {
            languageOpens.record()
        }
        return (session, settings)
    }

    @Test func theAccountVersionAndLinksAreShown() throws {
        let privacy = try #require(URL(string: "https://example.com/privacy"))
        let (_, settings) = makeModels(links: SettingsLinks(privacyPolicy: privacy))
        #expect(settings.email == "user@example.com")
        #expect(settings.appVersion == AppVersionInfo(version: "1.0.0", build: "42"))
        #expect(settings.links.privacyPolicy == privacy)
        #expect(settings.links.hasAny)
        #expect(!SettingsLinks().hasAny)
    }

    @Test func signingOutAsksFirst() async {
        let (session, settings) = makeModels()

        settings.requestSignOut()
        #expect(settings.isConfirmingSignOut)
        settings.isConfirmingSignOut = false
        #expect(session.isSignedIn)

        settings.requestSignOut()
        await settings.confirmSignOut()

        #expect(!settings.isConfirmingSignOut)
        #expect(session.state == .signedOut(.userInitiated))
        #expect(settings.email == nil)
        #expect(auth.signOutCount == 1)
        settings.requestSignOut()
        #expect(!settings.isConfirmingSignOut)
    }

    @Test func theDeletionAlertFollowsItsBinding() {
        let (session, settings) = makeModels()

        settings.isConfirmingDeletion = true
        #expect(session.deletion == .confirming)
        settings.isConfirmingDeletion = false
        #expect(session.deletion == .idle)
        settings.requestAccountDeletion()
        #expect(settings.isConfirmingDeletion)
    }

    @Test func deletingTheAccountWipesTheDeviceAndSignsOut() async {
        let (session, settings) = makeModels()
        settings.requestAccountDeletion()
        let gate = auth.holdDeletion()
        let deleting = Task { await settings.confirmAccountDeletion() }

        #expect(await waitUntil { settings.isDeleting })
        settings.requestSignOut()
        #expect(!settings.isConfirmingSignOut)
        await gate.open()
        await deleting.value

        #expect(auth.deleteCount == 1)
        #expect(wipes.callCount == 1)
        #expect(!settings.isDeleting)
        #expect(session.state == .signedOut(.accountDeleted))
    }

    @Test func aFailedDeletionIsExplainedUntilDismissed() async {
        auth.answerDeletion(with: .failure(.offline))
        let (session, settings) = makeModels()
        settings.requestAccountDeletion()

        await settings.confirmAccountDeletion()

        #expect(settings.deletionIssue == .offline)
        #expect(settings.isShowingDeletionError)
        #expect(session.isSignedIn)
        #expect(wipes.callCount == 0)
        settings.isShowingDeletionError = false
        #expect(settings.deletionIssue == nil)
        #expect(session.deletion == .idle)
    }

    @Test func theLanguageRowOpensTheSystemPage() {
        let (_, settings) = makeModels()
        settings.openLanguage()
        #expect(languageOpens.callCount == 1)
    }
}
