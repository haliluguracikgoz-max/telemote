package app.telemote.protocols.androidtv

// Session, key, power, volume and app-link messages of `remotemessage.proto` (§7.1-§7.7).

/** `RemoteConfigure`: feature bits ([code1]) and, from the TV, its device information. */
internal data class RemoteConfigure(
    var code1: Int = 0,
    var deviceInfo: RemoteDeviceInfo? = null,
) : WireMessage {
    override fun merge(reader: ProtobufReader) {
        while (true) {
            val field = reader.nextField() ?: return
            when (field.number) {
                1 -> code1 = field.int32()
                2 -> deviceInfo = field.mergeInto(deviceInfo, ::RemoteDeviceInfo)
            }
        }
    }

    override fun encode(writer: ProtobufWriter) {
        writer.writeInt32IfSet(1, code1)
        writer.writeMessageIfPresent(2, deviceInfo)
    }
}

/** `RemoteDeviceInfo`. */
internal data class RemoteDeviceInfo(
    var model: String = "",
    var vendor: String = "",
    var unknown1: Int = 0,
    var unknown2: String = "",
    var packageName: String = "",
    var appVersion: String = "",
) : WireMessage {
    override fun merge(reader: ProtobufReader) {
        while (true) {
            val field = reader.nextField() ?: return
            when (field.number) {
                1 -> model = field.string()
                2 -> vendor = field.string()
                3 -> unknown1 = field.int32()
                4 -> unknown2 = field.string()
                5 -> packageName = field.string()
                6 -> appVersion = field.string()
            }
        }
    }

    override fun encode(writer: ProtobufWriter) {
        writer.writeStringIfSet(1, model)
        writer.writeStringIfSet(2, vendor)
        writer.writeInt32IfSet(3, unknown1)
        writer.writeStringIfSet(4, unknown2)
        writer.writeStringIfSet(5, packageName)
        writer.writeStringIfSet(6, appVersion)
    }
}

/** `RemoteSetActive`: the negotiated feature bits, from the client. */
internal data class RemoteSetActive(var active: Int = 0) : WireMessage {
    override fun merge(reader: ProtobufReader) {
        while (true) {
            val field = reader.nextField() ?: return
            if (field.number == 1) active = field.int32()
        }
    }

    override fun encode(writer: ProtobufWriter) {
        writer.writeInt32IfSet(1, active)
    }
}

/** `RemotePingRequest`: sent by the TV about every 5 s (§7.3). */
internal data class RemotePingRequest(
    var val1: Int = 0,
    var val2: Int = 0,
) : WireMessage {
    override fun merge(reader: ProtobufReader) {
        while (true) {
            val field = reader.nextField() ?: return
            when (field.number) {
                1 -> val1 = field.int32()
                2 -> val2 = field.int32()
            }
        }
    }

    override fun encode(writer: ProtobufWriter) {
        writer.writeInt32IfSet(1, val1)
        writer.writeInt32IfSet(2, val2)
    }
}

/** `RemotePingResponse`: echoes the ping's `val1`. */
internal data class RemotePingResponse(var val1: Int = 0) : WireMessage {
    override fun merge(reader: ProtobufReader) {
        while (true) {
            val field = reader.nextField() ?: return
            if (field.number == 1) val1 = field.int32()
        }
    }

    override fun encode(writer: ProtobufWriter) {
        writer.writeInt32IfSet(1, val1)
    }
}

/** `RemoteDirection`. */
internal enum class RemoteDirection(val raw: Int) {
    Unknown(0),
    StartLong(1),
    EndLong(2),
    Short(3),
}

/** `RemoteKeyInject`: one key event (§7.4). */
internal data class RemoteKeyInject(
    /** A `RemoteKeyCode` (Android `KEYCODE_*`) number. */
    var keyCode: Int = 0,
    /** A [RemoteDirection] number. */
    var direction: Int = 0,
) : WireMessage {
    override fun merge(reader: ProtobufReader) {
        while (true) {
            val field = reader.nextField() ?: return
            when (field.number) {
                1 -> keyCode = field.int32()
                2 -> direction = field.int32()
            }
        }
    }

    override fun encode(writer: ProtobufWriter) {
        writer.writeInt32IfSet(1, keyCode)
        writer.writeInt32IfSet(2, direction)
    }
}

/** `RemoteStart`: the power state; the first one marks the session as ready (§7.1, §7.7). */
internal data class RemoteStart(var started: Boolean = false) : WireMessage {
    override fun merge(reader: ProtobufReader) {
        while (true) {
            val field = reader.nextField() ?: return
            if (field.number == 1) started = field.bool()
        }
    }

    override fun encode(writer: ProtobufWriter) {
        writer.writeBoolIfSet(1, started)
    }
}

/** `RemoteSetVolumeLevel`: the TV's volume report (§7.7). [volumeMax] 0 means no level. */
internal data class RemoteSetVolumeLevel(
    var unknown1: UInt = 0u,
    var unknown2: UInt = 0u,
    var playerModel: String = "",
    var unknown4: UInt = 0u,
    var unknown5: UInt = 0u,
    var volumeMax: UInt = 0u,
    var volumeLevel: UInt = 0u,
    var volumeMuted: Boolean = false,
) : WireMessage {
    override fun merge(reader: ProtobufReader) {
        while (true) {
            val field = reader.nextField() ?: return
            when (field.number) {
                1 -> unknown1 = field.uint32()
                2 -> unknown2 = field.uint32()
                3 -> playerModel = field.string()
                4 -> unknown4 = field.uint32()
                5 -> unknown5 = field.uint32()
                6 -> volumeMax = field.uint32()
                7 -> volumeLevel = field.uint32()
                8 -> volumeMuted = field.bool()
            }
        }
    }

    override fun encode(writer: ProtobufWriter) {
        writer.writeUInt32IfSet(1, unknown1)
        writer.writeUInt32IfSet(2, unknown2)
        writer.writeStringIfSet(3, playerModel)
        writer.writeUInt32IfSet(4, unknown4)
        writer.writeUInt32IfSet(5, unknown5)
        writer.writeUInt32IfSet(6, volumeMax)
        writer.writeUInt32IfSet(7, volumeLevel)
        writer.writeBoolIfSet(8, volumeMuted)
    }
}

/** `RemoteAppLinkLaunchRequest`: opens a deep link (§7.6). */
internal data class RemoteAppLinkLaunchRequest(var appLink: String = "") : WireMessage {
    override fun merge(reader: ProtobufReader) {
        while (true) {
            val field = reader.nextField() ?: return
            if (field.number == 1) appLink = field.string()
        }
    }

    override fun encode(writer: ProtobufWriter) {
        writer.writeStringIfSet(1, appLink)
    }
}
