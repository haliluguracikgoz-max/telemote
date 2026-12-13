import AuthFeature
import Entitlements
import SwiftUI

/// The sign-in flow: the email screen, then the code screen. When a code is accepted the session
/// signs in and the app moves on; this view only has to be shown while signed out.
struct SignInFlowView: View {
    @State private var model: SignInModel
    private let freeWindowHours: Int
    private let purchases: (any PurchaseProviding)?

    /// - Parameters:
    ///   - session: the app's session, signed in when a code is accepted.
    ///   - freeWindowHours: the free window's length for the notice on the email screen: the cached
    ///     `RemoteConfig.freeWindowHours`, or 24 without a config, so a fresh install still shows
    ///     the notice; 0 hides it.
    ///   - purchases: the store, for the yearly price in that notice; nil hides the notice.
    ///   - locale: the language of the code email; the app's language by default.
    init(
        session: SessionModel,
        freeWindowHours: Int = 24,
        purchases: (any PurchaseProviding)? = nil,
        locale: String? = Bundle.main.preferredLocalizations.first
    ) {
        _model = State(initialValue: SignInModel(session: session, locale: locale))
        self.freeWindowHours = freeWindowHours
        self.purchases = purchases
    }

    var body: some View {
        NavigationStack {
            EmailEntryView(model: model, freeWindowHours: freeWindowHours, purchases: purchases)
                .navigationDestination(isPresented: $model.isShowingCodeStep) {
                    CodeEntryView(model: model)
                }
        }
    }
}
