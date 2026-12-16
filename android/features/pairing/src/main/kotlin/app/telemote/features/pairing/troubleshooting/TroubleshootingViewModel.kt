package app.telemote.features.pairing.troubleshooting

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.telemote.features.pairing.Platform
import kotlinx.coroutines.CoroutineScope

/**
 * The troubleshooting center as its own screen: discovery and the remote open it with their context
 * and checks (the pairing screen opens it from a failure itself, see
 * [app.telemote.features.pairing.PairingViewModel.openTroubleshooting]).
 *
 * ```kotlin
 * val viewModel: TroubleshootingViewModel = viewModel(
 *     factory = TroubleshootingViewModel.factory(
 *         TroubleshootingContext(EntryPoint.Remote, device.tvProtocol, error),
 *         test = { topic -> checks.run(topic, device) },
 *     ),
 * )
 * TroubleshootingScreen(viewModel.model, openSettings = ..., onDone = ...)
 * ```
 */
class TroubleshootingViewModel(
    context: TroubleshootingContext,
    test: suspend (TroubleshootingTopic) -> TroubleshootingTestResult,
    hasLocalNetworkPermission: Boolean = true,
    scope: CoroutineScope = Platform.mainScope(),
) : ViewModel(scope) {
    val model: TroubleshootingModel = TroubleshootingModel(context, test, scope, hasLocalNetworkPermission)

    override fun onCleared() {
        model.cancel()
    }

    companion object {
        /** Creates the ViewModel for this device's Android version (the local network permission exists from Android 17). */
        fun factory(
            context: TroubleshootingContext,
            test: suspend (TroubleshootingTopic) -> TroubleshootingTestResult,
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer { TroubleshootingViewModel(context, test, Platform.hasLocalNetworkPermission) }
        }
    }
}
