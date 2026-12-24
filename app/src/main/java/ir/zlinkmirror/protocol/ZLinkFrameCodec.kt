package ir.zlinkmirror.protocol

import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

object ZLinkOpcodes {
    const val MAGIC: Int = 0xFFFFFF10.toInt()
    const val VERSION: Int = 1

    const val VIDEO_FRAME: Int = 0x0901
    const val TOUCH_EVENT: Int = 0x0903
    const val START_MIRROR: Int = 0x0904
    const val HELLO: Int = 0x0907
    const val DISPLAY_SIZE: Int = 0x0908
    const val HEARTBEAT: Int = 0x0909
    const val HEARTBEAT_ACK: Int = 0x0910
    const val HELLO_ACK: Int = 0x0917
    const val RECEIVER_INFO: Int = 0x091C

    const val DEFAULT_PORT: Int = 6767
}

data class ZLinkFrame(
    val version: Int,
    val opcode: Int,
    val payload: ByteArray
)

class ZLinkFrameCodec(
    input: InputStream,
    private val output: OutputStream
) {
    private val dis = DataInputStream(input)
    private val writeLock = Any()
    private val headerBuf = ByteArray(16)
    private val videoSubBuf = ByteArray(20)

    @Throws(IOException::class)
    fun readFrame(): ZLinkFrame {
        var sync = dis.readInt()
        while (sync != ZLinkOpcodes.MAGIC) {
            val next = dis.readUnsignedByte()
            sync = (sync shl 8) or next
        }
        val version = dis.readInt()
        val opcode = dis.readInt()
        val length = dis.readInt()
        if (length < 0 || length > 4 * 1024 * 1024) {
            throw IOException("Invalid payload length: $length for op=0x${opcode.toString(16)}")
        }
        val payload = if (length == 0) ByteArray(0) else ByteArray(length).also { dis.readFully(it) }
        return ZLinkFrame(version, opcode, payload)
    }

    @Throws(IOException::class)
    fun writeFrame(opcode: Int, payload: ByteArray = EMPTY_BYTES) {
        synchronized(writeLock) {
            val bb = ByteBuffer.wrap(headerBuf).order(ByteOrder.BIG_ENDIAN)
            bb.putInt(ZLinkOpcodes.MAGIC)
            bb.putInt(ZLinkOpcodes.VERSION)
            bb.putInt(opcode)
            bb.putInt(payload.size)
            output.write(headerBuf, 0, 16)
            if (payload.isNotEmpty()) {
                output.write(payload)
            }
            output.flush()
        }
    }

    @Throws(IOException::class)
    fun writeVideoFrame(
        videoW: Int,
        videoH: Int,
        phoneW: Int,
        phoneH: Int,
        rotationDeg: Int,
        naluData: ByteArray,
        naluOffset: Int = 0,
        naluLength: Int = naluData.size
    ) {
        val totalPayload = 20 + naluLength
        synchronized(writeLock) {
            val hb = ByteBuffer.wrap(headerBuf).order(ByteOrder.BIG_ENDIAN)
            hb.putInt(ZLinkOpcodes.MAGIC)
            hb.putInt(ZLinkOpcodes.VERSION)
            hb.putInt(ZLinkOpcodes.VIDEO_FRAME)
            hb.putInt(totalPayload)

            val vb = ByteBuffer.wrap(videoSubBuf).order(ByteOrder.BIG_ENDIAN)
            vb.putInt(videoW)
            vb.putInt(videoH)
            vb.putInt(phoneW)
            vb.putInt(phoneH)
            vb.putInt(rotationDeg)

            output.write(headerBuf, 0, 16)
            output.write(videoSubBuf, 0, 20)
            output.write(naluData, naluOffset, naluLength)
            output.flush()
        }
    }

    companion object {
        private val EMPTY_BYTES = ByteArray(0)
    }
}