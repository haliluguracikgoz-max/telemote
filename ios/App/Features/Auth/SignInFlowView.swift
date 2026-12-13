import AuthFeature
import SwiftUI

/// The sign-in flow: the email screen, then the code screen. When a code is accepted the session
/// signs in and the app moves on; this view only has to be shown while signed out.
struct SignInFlowView: View {
    @State private var model: SignInModel

    /// - Parameters:
    ///   - session: the app's session, signed in when a code is accepted.
    ///   - locale: the language of the code email; the app's language by default.
    init(session: SessionModel, locale: String? = Bundle.main.preferredLocalizations.first) {
        _model = State(initialValue: SignInModel(session: session, locale: locale))
    }

    var body: some View {
        NavigationStack {
            EmailEntryView(model: model)
                .navigationDestination(isPresented: $model.isShowingCodeStep) {
                    CodeEntryView(model: model)
                }
        }
    }
}
