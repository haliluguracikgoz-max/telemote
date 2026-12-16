// Ported from ios/Packages/Protocols/Sources/LGWebOS/LGLists.swift.
package app.telemote.protocols.lg

import app.telemote.core.TVApp
import app.telemote.core.TVChannel
import app.telemote.core.TVInput
import app.telemote.protocols.support.JsonValue

/** Apps from `listLaunchPoints` (docs/protocols/lg.md section 7.2). */
internal object LgLaunchPoints {
    /** A TV shows a few dozen apps; longer lists are cut. */
    const val MAXIMUM_COUNT: Int = 512

    /** A later update of the subscription: one launch point with `change`. */
    sealed interface Change {
        data class Upsert(val app: TVApp) : Change

        data class Remove(val id: String) : Change
    }

    /** The full list from the first reply; null when the payload has none (an update). */
    fun apps(payload: Map<String, JsonValue>, tvHost: String): List<TVApp>? {
        val points = payload["launchPoints"]?.arrayValue ?: return null
        val apps = ArrayList<TVApp>()
        val seen = HashSet<String>()
        for (point in points.take(MAXIMUM_COUNT)) {
            val app = app(point, tvHost) ?: continue
            if (seen.add(app.id)) {
                apps.add(app)
            }
        }
        return apps
    }

    /**
     * An update: `"change":"removed"` deletes the app, any other change adds or replaces it
     * (aiowebostv's rule).
     */
    fun change(payload: Map<String, JsonValue>, tvHost: String): Change? {
        val change = payload["change"] ?: return null
        if (change.stringValue == "removed") {
            return LgText.identifier(payload["id"]?.stringValue)?.let { Change.Remove(it) }
        }
        return app(JsonValue.Obj(payload), tvHost)?.let { Change.Upsert(it) }
    }

    /**
     * The name is the title, else the id: either way a cleaned display name. An app with neither
     * is left out.
     */
    fun app(point: JsonValue, tvHost: String): TVApp? {
        val id = LgText.identifier(point["id"]?.stringValue) ?: return null
        val name = LgText.displayName(point["title"]?.stringValue) ?: LgText.displayName(id) ?: return null
        val icon = LgIcons.url(point["largeIcon"]?.stringValue, tvHost)
            ?: LgIcons.url(point["icon"]?.stringValue, tvHost)
        return TVApp(id = id, name = name, iconUrl = icon)
    }
}

/** One external input: what `inputs()` lists, and the app the TV runs while the input is on screen. */
internal data class LgInput(
    val input: TVInput,
    /** `com.webos.app.hdmi1` and the like; null when the TV sent none or an unusable one. */
    val appId: String?,
)

/**
 * Inputs from `getExternalInputList` (docs/protocols/lg.md section 7.3). The label is the name the
 * user gave the input on the TV; without one the id is shown, cleaned the same way.
 */
internal object LgInputs {
    const val MAXIMUM_COUNT: Int = 64

    fun devices(payload: Map<String, JsonValue>): List<LgInput>? {
        val devices = payload["devices"]?.arrayValue ?: return null
        val inputs = ArrayList<LgInput>()
        val seen = HashSet<String>()
        for (device in devices.take(MAXIMUM_COUNT)) {
            val id = LgText.identifier(device["id"]?.stringValue) ?: continue
            val name = LgText.displayName(device["label"]?.stringValue) ?: LgText.displayName(id) ?: continue
            if (!seen.add(id)) continue
            val appId = LgText.identifier(device["appId"]?.stringValue)
            inputs.add(LgInput(TVInput(id = id, name = name), appId))
        }
        return inputs
    }

    fun inputs(payload: Map<String, JsonValue>): List<TVInput>? = devices(payload)?.map { it.input }

    /**
     * The input on screen: the one whose app is in front. Null for any other app, an app id no input
     * has, or no app id at all (section 7.3).
     */
    fun current(inputs: List<LgInput>?, foregroundAppId: String?): String? {
        if (foregroundAppId == null) return null
        return inputs?.firstOrNull { it.appId == foregroundAppId }?.input?.id
    }
}

/**
 * Channels from `getChannelList` (docs/protocols/lg.md section 7.3). Hidden and skipped channels
 * are left out.
 */
internal object LgChannels {
    const val MAXIMUM_COUNT: Int = 10_000

    fun channels(payload: Map<String, JsonValue>): List<TVChannel>? {
        val list = payload["channelList"]?.arrayValue ?: return null
        val channels = ArrayList<TVChannel>()
        val seen = HashSet<String>()
        for (item in list.take(MAXIMUM_COUNT)) {
            val id = LgText.identifier(item["channelId"]?.stringValue) ?: continue
            if (item["isInvisible"]?.boolValue == true || item["isSkipped"]?.boolValue == true) continue
            if (!seen.add(id)) continue
            val number = LgText.displayName(item["channelNumber"]?.stringValue)
            val name = LgText.displayName(item["channelName"]?.stringValue)
            channels.add(TVChannel(id = id, number = number, name = name))
        }
        return channels
    }
}
