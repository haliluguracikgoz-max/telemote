package app.telemote.protocols.androidtv

import app.telemote.core.ConnectionState
import app.telemote.core.ControllerState
import app.telemote.core.RemoteKey
import app.telemote.core.VolumeState

/**
 * One control session as a pure state machine (§7). The controller feeds it every decoded TV message
 * and sends the replies it returns, in order; it never touches a socket or a clock. Not thread-safe:
 * the controller owns it.
 */
internal class RemoteSession(
    val client: ClientInfo,
    val requested: RemoteFeatures = RemoteFeatures.REQUESTED,
) {
    /** What Telemote reports about itself in `remote_configure` (§7.1, step 2). */
    data class ClientInfo(val packageName: String, val appVersion: String) {
        companion object {
            /** Telemote's values, the same as on iOS. */
            val TELEMOTE: ClientInfo = ClientInfo(packageName = "app.telemote", appVersion = "1.0.0")
        }
    }

    /** The bits from the TV's latest `remote_configure`; null before the first one. */
    var tvFeatures: RemoteFeatures? = null
        private set

    /** True from the first `remote_start`, the TV's "ready" signal (§7.1, step 5). */
    var isReady: Boolean = false
        private set

    /** `remote_start.started`: on, or in standby (§7.7). */
    var isPoweredOn: Boolean? = null
        private set

    var volume: VolumeState? = null
        private set

    var foregroundAppId: String? = null
        private set

    var isTextInputFocused: Boolean = false
        private set

    val ime: ImeCounters = ImeCounters()

    /** The bits both sides support; empty until the TV's first `remote_configure`. */
    val negotiated: RemoteFeatures
        get() = tvFeatures?.let { requested intersect it } ?: RemoteFeatures.NONE

    /** Applies one message from the TV and returns the messages to send back, in order. */
    fun receive(message: RemoteMessage): List<RemoteMessage> {
        val replies = answer(message)
        applyReports(message)
        applyTextInput(message)
        return replies
    }

    /** The controller state this session shows (capability-driven UI). */
    fun controllerState(connection: ConnectionState): ControllerState {
        val features = negotiated
        val keys: Set<RemoteKey> = if (RemoteFeatures.KEY in features) AndroidKeyCode.supportedKeys else emptySet()
        return ControllerState(
            connection = connection,
            capabilities = features.capabilities,
            supportedKeys = keys,
            holdableKeys = keys,
            volume = volume,
            foregroundAppId = foregroundAppId,
            isTextInputFocused = isTextInputFocused,
        )
    }

    /** Answers every `remote_configure`, `remote_set_active` and ping (§7.1, §7.3). */
    private fun answer(message: RemoteMessage): List<RemoteMessage> {
        val replies = ArrayList<RemoteMessage>(1)
        message.configure?.let { configure ->
            tvFeatures = RemoteFeatures(configure.code1)
            replies += configureReply()
        }
        if (message.setActive != null) {
            replies += RemoteMessage(setActive = RemoteSetActive(negotiated.rawValue))
        }
        message.pingRequest?.let { ping ->
            replies += RemoteMessage(pingResponse = RemotePingResponse(ping.val1))
        }
        return replies
    }

    private fun configureReply(): RemoteMessage {
        val info = RemoteDeviceInfo(
            unknown1 = 1,
            unknown2 = "1",
            packageName = client.packageName,
            appVersion = client.appVersion,
        )
        return RemoteMessage(configure = RemoteConfigure(negotiated.rawValue, info))
    }

    private fun applyReports(message: RemoteMessage) {
        message.start?.let { start ->
            isPoweredOn = start.started
            isReady = true
        }
        message.setVolumeLevel?.let { report -> volume = volumeState(report) }
    }

    private fun applyTextInput(message: RemoteMessage) {
        message.imeKeyInject?.let { inject ->
            val app = inject.appInfo?.appPackage.orEmpty()
            if (app.isNotEmpty()) foregroundAppId = app
            ime.noteKeyInject(inject)
            isTextInputFocused = inject.textFieldStatus != null
        }
        message.imeBatchEdit?.let { edit -> ime.noteBatchEdit(edit) }
        message.imeShowRequest?.textFieldStatus?.let { status ->
            ime.noteFieldCounter(status.counterField)
            isTextInputFocused = true
        }
    }

    companion object {
        /**
         * The volume as 0..100. A report without `volume_max` carries no level (§7.7: Philips
         * TPM171E, Nexus Player), so it shows nothing.
         */
        fun volumeState(report: RemoteSetVolumeLevel): VolumeState? {
            if (report.volumeMax == 0u) return null
            val maximum = report.volumeMax.toLong()
            val level = minOf(report.volumeLevel.toLong(), maximum)
            val percent = (level * 100 + maximum / 2) / maximum
            return VolumeState(level = percent.toInt(), isMuted = report.volumeMuted)
        }
    }
}

/**
 * The counters a text edit carries (§7.5). The key-inject values are stored every time, zeros
 * included, so a previous app's counters are never reused; when they are zero, the TV's batch-edit
 * values that arrived after them are the fallback (tronikos, issue #51).
 */
internal class ImeCounters {
    private var keyInjectIme = 0
    private var keyInjectField = 0
    private var batchIme = 0
    private var batchField = 0

    val imeCounter: Int get() = if (keyInjectIme != 0) keyInjectIme else batchIme
    val fieldCounter: Int get() = if (keyInjectField != 0) keyInjectField else batchField

    fun noteKeyInject(inject: RemoteImeKeyInject) {
        keyInjectIme = inject.appInfo?.counter ?: 0
        keyInjectField = inject.textFieldStatus?.counterField ?: 0
        batchIme = 0
        batchField = 0
    }

    fun noteBatchEdit(edit: RemoteImeBatchEdit) {
        batchIme = edit.imeCounter
        batchField = edit.fieldCounter
    }

    /** The TV confirmed an edit: the next edit uses the new field counter. */
    fun noteFieldCounter(counter: Int) {
        keyInjectField = counter
    }
}
