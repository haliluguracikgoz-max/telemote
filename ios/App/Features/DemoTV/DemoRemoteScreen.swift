import DemoTV
import DesignSystem
import RemoteFeature
import SwiftUI

/// The remote for the Demo TV, with the virtual TV's screen above it in portrait and beside it
/// in landscape. Everything the remote does shows up on the screen: App Review and the store
/// screenshots use it, and so can anyone without a supported TV.
///
/// Use it in place of `RemoteScreen` for a device whose protocol is `.demo`; the model follows
/// the session as for any TV:
///
/// ```swift
/// DemoRemoteScreen(model: remoteModel)
///     .task { await remoteModel.follow(session.stateUpdates()) }
/// ```
///
/// The session reaches the same Demo TV through `DemoTVAdapter`, which the controller factory
/// registers with the brand adapters. In UI-test runs, pass `exposesStateToUITests: true` so tests
/// can read the TV's state (`DemoTVTestState`: `demo.volume`, `demo.foregroundApp`, ...).
struct DemoRemoteScreen: View {
    private let model: RemoteScreenModel
    private let station: DemoTVStation
    private let exposesStateToUITests: Bool

    init(model: RemoteScreenModel, station: DemoTVStation = .shared, exposesStateToUITests: Bool = false) {
        self.model = model
        self.station = station
        self.exposesStateToUITests = exposesStateToUITests
    }

    var body: some View {
        RemoteScreen(model: model) {
            VStack(spacing: Tokens.Spacing.sm) {
                DemoTVScreen(
                    controller: station.controller(for: model.device),
                    exposesStateToUITests: exposesStateToUITests
                )
                // The TV gets the height this line leaves. So the line stops growing at xxxLarge
                // and may shrink to about the default size: two lines then hold it in every
                // language, and it is never cut short.
                Text(L10n.Demo.intro)
                    .font(Tokens.Typography.footnote.font)
                    .foregroundStyle(Tokens.Color.textSecondary.color)
                    .multilineTextAlignment(.center)
                    .lineLimit(2)
                    .minimumScaleFactor(0.7)
                    .dynamicTypeSize(...DynamicTypeSize.xxxLarge)
            }
        }
        .task {
            await station.useNames(.localized)
        }
    }
}
