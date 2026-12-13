import SwiftUI

@main
struct TelemoteApp: App {
    /// Built once at launch from local data only, so the first screen never waits for the network.
    @State private var model = AppModel.launch()

    var body: some Scene {
        WindowGroup {
            RootView(model: model)
        }
    }
}
