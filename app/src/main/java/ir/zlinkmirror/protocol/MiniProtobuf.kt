package ir.zlinkmirror.protocol

import java.nio.charset.StandardCharsets

data class ReceiverInfo(
    val vendor: String = "",
    val model: String = "",
    val deviceId: String = "",
    val code: String = "",
    val fullId: String = ""
)

data class DisplaySize(val width: Int, val height: Int)

data class TouchEvent(val x: Int, val y: Int, val isDown: Boolean)

object MiniProtobuf {
    val START_MIRROR_PAYLOAD: ByteArray = byteArrayOf(0x08, 0x84.toByte(), 0x12, 0x10, 0x01)

    fun decodeHelloStatus(data: ByteArray): Int {
        val fields = parseFields(data)
        return (fields[2] as? Long)?.toInt() ?: -1
    }

    fun decodeReceiverInfo(data: ByteArray): ReceiverInfo {
        val fields = parseFields(data)
        return ReceiverInfo(
            vendor = fields.str(2),
            model = fields.str(3),
            deviceId = fields.str(4),
            code = fields.str(6),
            fullId = fields.str(7)
        )
    }

    fun decodeDisplaySize(data: ByteArray): DisplaySize? {
        val fields = parseFields(data)
        val w = (fields[2] as? Long)?.toInt() ?: return null
        val h = (fields[3] as? Long)?.toInt() ?: return null
        return DisplaySize(w, h)
    }

    fun decodeTouch(data: ByteArray): TouchEvent? {
        val fields = parseFields(data)
        val x = (fields[2] as? Long)?.toInt() ?: return null
        val y = (fields[3] as? Long)?.toInt() ?: return null
        val state = (fields[4] as? Long)?.toInt() ?: return null
        return TouchEvent(x, y, state == 1)
    }

    private fun Map<Int, Any>.str(key: Int): String {
        val raw = this[key] as? ByteArray ?: return ""
        return String(raw, StandardCharsets.UTF_8)
    }

    private fun parseFields(data: ByteArray): Map<Int, Any> {
        val out = HashMap<Int, Any>()
        var idx = 0
        while (idx < data.size) {
            val tagRes = readVarint(data, idx) ?: break
            val tag = tagRes.first.toInt()
            idx = tagRes.second
            val fieldNo = tag ushr 3
            val wireType = tag and 0x07
            when (wireType) {
                0 -> {
                    val v = readVarint(data, idx) ?: break
                    out[fieldNo] = v.first
                    idx = v.second
                }
                2 -> {
                    val lenRes = readVarint(data, idx) ?: break
                    val len = lenRes.first.toInt()
                    idx = lenRes.second
                    if (len < 0 || idx + len > data.size) break
                    out[fieldNo] = data.copyOfRange(idx, idx + len)
                    idx += len
                }
                5 -> {
                    if (idx + 4 > data.size) break
                    idx += 4
                }
                1 -> {
                    if (idx + 8 > data.size) break
                    idx += 8
                }
                else -> break
            }
        }
        return out
    }

    private fun readVarint(data: ByteArray, start: Int): Pair<Long, Int>? {
        var idx = start
        var result = 0L
        var shift = 0
        while (idx < data.size && shift < 64) {
            val b = data[idx].toInt() and 0xFF
            idx++
            result = result or ((b and 0x7F).toLong() shl shift)
            if ((b and 0x80) == 0) return result to idx
            shift += 7
        }
        return null
    }
}