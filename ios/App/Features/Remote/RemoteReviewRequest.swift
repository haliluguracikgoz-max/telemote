import RemoteFeature
import StoreKit
import SwiftUI

/// Asks for an App Store rating with Apple's own prompt each time the remote's policy says so
/// (`RemoteScreenModel.reviewRequestCount`, #23). There is no question of ours before it
/// (Guideline 5.6.1); Apple decides whether the prompt appears, and it never does in TestFlight.
struct RemoteReviewRequest: ViewModifier {
    let model: RemoteScreenModel

    @Environment(\.requestReview) private var requestReview

    func body(content: Content) -> some View {
        content.onChange(of: model.reviewRequestCount) {
            requestReview()
        }
    }
}
