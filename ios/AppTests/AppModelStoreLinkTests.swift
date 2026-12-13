import AuthFeature
import BackendClient
import Entitlements
import Foundation
import SettingsFeature
import Testing

@testable import Telemote

/// Which account the store is on around a sign-out (#15, decision 4: the RevenueCat app user id is
/// the backend user id). The user's own sign-out keeps the store on the account until the next
/// sign-in switches it, so RevenueCat makes no anonymous customer in between; account deletion
/// unlinks it. Settings' Restore Purchases never runs on an earlier sign-in's account.
@MainActor
@Suite("App model: store account")
struct AppModelStoreLinkTests: AppModelTesting {
    /// A second account of the stub backend (test data, `example.com` is reserved).
    private let secondEmail = "second@example.com"

    @Test func onlyTheUsersOwnSignOutKeepsTheStoreLinked() {
        #expect(AppModel.keepsStoreLinked(after: .userInitiated))
        #expect(!AppModel.keepsStoreLinked(after: .sessionExpired))
        #expect(!AppModel.keepsStoreLinked(after: .accountDeleted))
        #expect(!AppModel.keepsStoreLinked(after: nil))
    }

    @Test func signingOutPausesTheStoreOnTheAccount() async {
        let store = RecordingStore()
        let environment = makeEnvironment([LaunchOptions.Argument.signedIn], store: store)
        defer { remove(environment) }
        let model = AppModel(environment: environment, lastDevice: nil)
        store.forgetCalls()

        await model.session.signOut()
        await model.sessionDidChange()
        #expect(model.session.signOutReason == .userInitiated)
        #expect(store.calls.contains(.pause))
        #expect(!store.calls.contains(.logOut))
    }

    @Test func deletingTheAccountUnlinksTheStore() async {
        let store = RecordingStore()
        let environment = makeEnvironment([LaunchOptions.Argument.signedIn], store: store)
        defer { remove(environment) }
        let model = AppModel(environment: environment, lastDevice: nil)
        store.forgetCalls()

        model.session.requestAccountDeletion()
        await model.session.confirmAccountDeletion()
        await model.sessionDidChange()
        #expect(model.session.signOutReason == .accountDeleted)
        #expect(store.calls.contains(.logOut))
        #expect(!store.calls.contains(.pause))
    }

    @Test func settingsRestoreLinksTheSignedInAccountFirst() async throws {
        let store = RecordingStore()
        let environment = makeEnvironment([LaunchOptions.Argument.signedIn], store: store)
        defer { remove(environment) }
        let model = AppModel(environment: environment, lastDevice: nil)
        let second = try await signInAnotherAccountWhileOffline(model, environment: environment, store: store)

        // Back online, Restore Purchases first moves the store to the signed-in account.
        store.failLogIn(with: nil)
        store.forgetCalls()
        let settings = model.makeSettingsModel()
        await settings.restorePurchases()
        let calls = store.calls
        let linked = try #require(calls.firstIndex(of: .logIn(second)))
        let restored = try #require(calls.firstIndex(of: .restore))
        #expect(linked < restored)
        #expect(settings.planMessage == .nothingToRestore)
    }

    @Test func settingsRestoreNeverRunsOnTheEarlierAccount() async throws {
        let store = RecordingStore()
        let environment = makeEnvironment([LaunchOptions.Argument.signedIn], store: store)
        defer { remove(environment) }
        let model = AppModel(environment: environment, lastDevice: nil)
        let second = try await signInAnotherAccountWhileOffline(model, environment: environment, store: store)

        // Still offline: the store cannot move to the signed-in account, so nothing is restored.
        store.forgetCalls()
        let settings = model.makeSettingsModel()
        await settings.restorePurchases()
        #expect(store.calls.contains(.logIn(second)))
        #expect(!store.calls.contains(.restore))
        #expect(settings.planMessage == .failed(.network))
    }

    /// The signed-in user signs out, so the store stays on that account. Another account signs in
    /// while offline: its link fails and the store stays on the first account. Returns the second
    /// account's id.
    private func signInAnotherAccountWhileOffline(
        _ model: AppModel,
        environment: AppEnvironment,
        store: RecordingStore
    ) async throws -> String {
        let first = try #require(environment.backend.storedUser()).id
        await model.session.signOut()
        await model.sessionDidChange()
        store.failLogIn(with: .network)
        await signIn(model, email: secondEmail)
        await model.sessionDidChange()
        let second = try #require(environment.backend.storedUser()).id
        #expect(second != first)
        #expect(environment.access.userID == second)
        #expect(store.calls.contains(.logIn(second)))
        return second
    }
}
