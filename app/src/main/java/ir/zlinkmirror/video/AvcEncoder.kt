package ir.zlinkmirror.video

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Bundle
import android.view.Surface
import ir.zlinkmirror.util.AppLog
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

class AvcEncoder(
    val width: Int,
    val height: Int,
    private val fps: Int,
    private val bitrateBps: Int,
    private val onEncoded: (data: ByteArray, length: Int, isKeyframe: Boolean, isConfig: Boolean) -> Unit
) {
    private var codec: MediaCodec? = null
    private var inputSurface: Surface? = null
    private var drainThread: Thread? = null
    private val running = AtomicBoolean(false)

    @Volatile private var cachedConfig: ByteArray? = null

    fun start(): Surface {
        val alignedW = width and 15.inv()
        val alignedH = height and 15.inv()
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, alignedW, alignedH).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrateBps)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
            setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000L)
            try {
                setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
                setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline)
                setInteger(MediaFormat.KEY_LEVEL, MediaCodecInfo.CodecProfileLevel.AVCLevel31)
            } catch (_: Exception) { }
        }

        val c = createPreferredEncoder()
        c.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val surface = c.createInputSurface()
        c.start()

        codec = c
        inputSurface = surface
        running.set(true)
        drainThread = Thread({ drainLoop(c) }, "ExynosAvcDrain").apply { start() }
        AppLog.add("Encoder started: ${c.name} ${alignedW}x${alignedH} @${fps}fps ${bitrateBps / 1000}kbps")
        return surface
    }

    fun requestKeyframe() {
        try {
            val b = Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }
            codec?.setParameters(b)
        } catch (_: Exception) { }
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        try { codec?.signalEndOfInputStream() } catch (_: Exception) { }
        try { drainThread?.join(500) } catch (_: InterruptedException) { }
        try { codec?.stop() } catch (_: Exception) { }
        try { codec?.release() } catch (_: Exception) { }
        try { inputSurface?.release() } catch (_: Exception) { }
        codec = null
        inputSurface = null
        AppLog.add("Encoder stopped")
    }

    private fun createPreferredEncoder(): MediaCodec {
        val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
        for (info in list.codecInfos) {
            if (info.isEncoder && info.name.equals("OMX.Exynos.AVC.Encoder", ignoreCase = true)) {
                return try {
                    MediaCodec.createByCodecName(info.name)
                } catch (_: Exception) {
                    MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
                }
            }
        }
        return MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
    }

    private fun drainLoop(c: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        while (running.get()) {
            val outIdx = try {
                c.dequeueOutputBuffer(info, 20_000L)
            } catch (_: IllegalStateException) {
                break
            }

            when {
                outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    extractCsd(c.outputFormat)?.let { cfg ->
                        cachedConfig = cfg
                        onEncoded(cfg, cfg.size, false, true)
                    }
                }
                outIdx >= 0 -> {
                    val buf = c.getOutputBuffer(outIdx)
                    if (buf != null && info.size > 0) {
                        val isConfig = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                        val isKey = (info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0
                        val out = ByteArray(info.size)
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        buf.get(out)

                        if (isConfig) {
                            cachedConfig = out
                            onEncoded(out, out.size, false, true)
                        } else {
                            if (isKey) {
                                cachedConfig?.let { onEncoded(it, it.size, false, true) }
                            }
                            onEncoded(out, out.size, isKey, false)
                        }
                    }
                    try {
                        c.releaseOutputBuffer(outIdx, false)
                    } catch (_: IllegalStateException) {
                        break
                    }
                }
            }
        }
    }

    private fun extractCsd(format: MediaFormat): ByteArray? {
        val sps = format.getByteBuffer("csd-0") ?: return null
        val pps = format.getByteBuffer("csd-1")
        val spsBytes = readBuf(sps)
        val ppsBytes = pps?.let { readBuf(it) } ?: ByteArray(0)
        return spsBytes + ppsBytes
    }

    private fun readBuf(bb: ByteBuffer): ByteArray {
        val dup = bb.duplicate()
        dup.position(0)
        val out = ByteArray(dup.remaining())
        dup.get(out)
        return out
    }
}