package app.telemote.core.testing

import app.telemote.core.CodeFormat
import app.telemote.core.DeviceId
import app.telemote.core.KillSwitchProvider
import app.telemote.core.PairingInteraction
import app.telemote.core.PairingPrompt
import app.telemote.core.TVController
import app.telemote.core.TVControllerFactory
import app.telemote.core.TVDevice
import app.telemote.core.TVError
import app.telemote.core.TVProtocol
import app.telemote.core.TVWaker
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/** Hands out the registered fake for a device, or a new one that connects at once. */
class FakeFactory : TVControllerFactory {
    private val controllers = ConcurrentHashMap<DeviceId, FakeTVController>()

    fun register(controller: FakeTVController) {
        controllers[controller.device.id] = controller
    }

    override suspend fun makeController(device: TVDevice): TVController =
        controllers.computeIfAbsent(device.id) { FakeTVController(device) }
}

/** Kill switches a test turns on and off. */
class FakeKillSwitches(disabled: Set<TVProtocol> = emptySet()) : KillSwitchProvider {
    /** The protocols switched off. */
    @Volatile
    var disabled: Set<TVProtocol> = disabled

    override suspend fun isDisabled(tvProtocol: TVProtocol): Boolean = tvProtocol in disabled
}

/** A waker that records the TVs it was asked to wake. */
class FakeWaker : TVWaker {
    /** Counts `wake` calls. */
    val wakes: AsyncCounter = AsyncCounter()

    private val devices = CopyOnWriteArrayList<TVDevice>()

    /** The TVs woken, in order. */
    val woken: List<TVDevice> get() = devices.toList()

    override suspend fun wake(device: TVDevice) {
        devices.add(device)
        wakes.increment()
    }
}

/** A pairing UI that shows nothing and answers a code request with [code], or cancels without one. */
class FakePairing(val code: String? = null) : PairingInteraction {
    override suspend fun show(prompt: PairingPrompt) = Unit

    override suspend fun requestCode(format: CodeFormat, attempt: Int): String = code ?: throw TVError.Cancelled

    override suspend fun finish() = Unit
}
