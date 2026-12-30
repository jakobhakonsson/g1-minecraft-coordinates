package app.g1coordinates.core

/** Messages for the Even Realities G1, as documented in github.com/even-realities/EvenDemoApp and MentraOS. */
object G1Protocol {
    const val SERVICE = "6E400001-B5A3-F393-E0A9-E50E24DCCA9E"
    const val WRITE = "6E400002-B5A3-F393-E0A9-E50E24DCCA9E"
    const val NOTIFY = "6E400003-B5A3-F393-E0A9-E50E24DCCA9E"
    const val NOTIFY_CONFIG = "00002902-0000-1000-8000-00805F9B34FB"
    const val MTU = 251

    const val TEXT: Byte = 0x4E
    /** Something the wearer did: a touch, or a movement of the head. */
    val EVENT = 0xF5.toByte()
    private const val SHOW_NEW_TEXT: Byte = 0x71
    private const val MAX_TEXT_BYTES = 180

    val INIT = byteArrayOf(0x4D, 0x01)
    val EXIT = byteArrayOf(0x18)

    enum class Side { LEFT, RIGHT }

    /** Each arm is its own Bluetooth device, named like G1_45_L_92333. */
    data class ArmName(val pair: String, val side: Side)

    private val armName = Regex(".*G\\d+_(\\d+)_([LR])_[^_]+")

    fun parseName(name: String?): ArmName? {
        val (pair, side) = armName.matchEntire(name ?: return null)?.destructured ?: return null
        return ArmName(pair, if (side == "L") Side.LEFT else Side.RIGHT)
    }

    fun text(text: String, sequence: Int): List<ByteArray> {
        // The glasses ignore an empty text, so a blank screen is a single space.
        val parts = splitUtf8(text.ifEmpty { " " } + "\n", MAX_TEXT_BYTES)
        return parts.mapIndexed { i, part ->
            byteArrayOf(
                TEXT, sequence.toByte(), parts.size.toByte(), i.toByte(), SHOW_NEW_TEXT,
                0, 0, // position of new characters
                1, 1, // page 1 of 1
            ) + part
        }
    }

    fun heartbeat(sequence: Int): ByteArray =
        byteArrayOf(0x25, 6, 0, sequence.toByte(), 4, sequence.toByte())

    /** The glasses answer with the command, then 0xC9 for done or 0xCB for "send the next part". */
    fun isSuccess(reply: ByteArray): Boolean = when {
        reply.isEmpty() -> false
        reply[0] == 0x25.toByte() -> true
        else -> reply.size > 1 && (reply[1] == 0xC9.toByte() || reply[1] == 0xCB.toByte())
    }

    /** True when the wearer looks up, false when they look down again, null for any other message. */
    fun headUp(message: ByteArray): Boolean? = when {
        message.size < 2 || message[0] != EVENT -> null
        message[1] == 0x02.toByte() -> true
        message[1] == 0x03.toByte() -> false
        else -> null
    }

    private fun splitUtf8(text: String, max: Int): List<ByteArray> {
        val bytes = text.toByteArray(Charsets.UTF_8)
        val out = mutableListOf<ByteArray>()
        var start = 0
        while (start < bytes.size) {
            var end = minOf(start + max, bytes.size)
            while (end < bytes.size && bytes[end].toInt() and 0xC0 == 0x80) end--
            out += bytes.copyOfRange(start, end)
            start = end
        }
        return out
    }
}
