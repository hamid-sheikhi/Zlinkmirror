package ir.zlinkmirror.protocol

import ir.zlinkmirror.util.AppLog
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class ZLinkSession(
    private val host: String,
    private val port: Int = ZLinkOpcodes.DEFAULT_PORT,
    private val listener: Listener
) {
    interface Listener {
        fun onStateChanged(state: State, detail: String = "")
        fun onReceiverInfo(info: ReceiverInfo)
        fun onDisplaySize(size: DisplaySize)
        fun onTouch(event: TouchEvent)
        fun onReadyToStream()
        fun onDisconnected(reason: String)
    }

    enum class State { DISCONNECTED, CONNECTING, HANDSHAKE, STREAMING }

    private val running = AtomicBoolean(false)
    private val startedMirror = AtomicBoolean(false)
    private val lastHeartbeatMs = AtomicLong(0L)

    @Volatile private var socket: Socket? = null
    @Volatile private var codec: ZLinkFrameCodec? = null
    @Volatile private var readerThread: Thread? = null
    @Volatile private var watchdogThread: Thread? = null

    fun start() {
        if (!running.compareAndSet(false, true)) return
        startedMirror.set(false)
        readerThread = Thread({ runSession() }, "ZLinkReader").apply { start() }
    }

    fun stop(reason: String = "User disconnect") {
        if (!running.compareAndSet(true, false)) return
        try { socket?.close() } catch (_: IOException) { }
        socket = null
        codec = null
        watchdogThread?.interrupt()
        listener.onStateChanged(State.DISCONNECTED, reason)
        listener.onDisconnected(reason)
    }

    fun sendVideoFrame(
        videoW: Int,
        videoH: Int,
        phoneW: Int,
        phoneH: Int,
        rotationDeg: Int,
        nalu: ByteArray,
        offset: Int = 0,
        length: Int = nalu.size
    ): Boolean {
        val c = codec ?: return false
        if (!running.get() || !startedMirror.get()) return false
        return try {
            c.writeVideoFrame(videoW, videoH, phoneW, phoneH, rotationDeg, nalu, offset, length)
            true
        } catch (e: IOException) {
            AppLog.add("Video write error: ${e.message}")
            stop("Write failed: ${e.message}")
            false
        }
    }

    private fun runSession() {
        var disconnectReason = "Closed"
        try {
            listener.onStateChanged(State.CONNECTING, "$host:$port")
            AppLog.add("Connecting TCP $host:$port ...")
            val s = Socket()
            s.tcpNoDelay = true
            s.sendBufferSize = 256 * 1024
            s.receiveBufferSize = 64 * 1024
            s.connect(InetSocketAddress(host, port), 4500)
            socket = s

            val c = ZLinkFrameCodec(s.getInputStream(), s.getOutputStream())
            codec = c
            lastHeartbeatMs.set(System.currentTimeMillis())

            listener.onStateChanged(State.HANDSHAKE, "Sending 0x0907")
            c.writeFrame(ZLinkOpcodes.HELLO)
            AppLog.add("TX 0x0907 HELLO")

            startWatchdog()

            var gotDisplay = false
            while (running.get()) {
                val frame = c.readFrame()
                when (frame.opcode) {
                    ZLinkOpcodes.HELLO_ACK -> {
                        val status = MiniProtobuf.decodeHelloStatus(frame.payload)
                        AppLog.add("RX 0x0917 HELLO_ACK status=$status")
                    }
                    ZLinkOpcodes.RECEIVER_INFO -> {
                        val info = MiniProtobuf.decodeReceiverInfo(frame.payload)
                        AppLog.add("RX 0x091C ${info.fullId} (${info.model})")
                        listener.onReceiverInfo(info)
                    }
                    ZLinkOpcodes.DISPLAY_SIZE -> {
                        val ds = MiniProtobuf.decodeDisplaySize(frame.payload)
                        if (ds != null) {
                            gotDisplay = true
                            AppLog.add("RX 0x0908 display=${ds.width}x${ds.height}")
                            listener.onDisplaySize(ds)
                        }
                        beginMirrorIfNeeded(c)
                    }
                    ZLinkOpcodes.HEARTBEAT -> {
                        lastHeartbeatMs.set(System.currentTimeMillis())
                        c.writeFrame(ZLinkOpcodes.HEARTBEAT_ACK)
                        if (!gotDisplay && !startedMirror.get()) {
                            beginMirrorIfNeeded(c)
                        }
                    }
                    ZLinkOpcodes.TOUCH_EVENT -> {
                        MiniProtobuf.decodeTouch(frame.payload)?.let { listener.onTouch(it) }
                    }
                    else -> {
                        AppLog.add("RX unknown op=0x${frame.opcode.toString(16)} len=${frame.payload.size}")
                    }
                }
            }
        } catch (e: IOException) {
            disconnectReason = e.message ?: "IO error"
            if (running.get()) AppLog.add("Session error: $disconnectReason")
        } catch (e: Exception) {
            disconnectReason = e.message ?: "Unexpected error"
            AppLog.add("Session crash: $disconnectReason")
        } finally {
            if (running.compareAndSet(true, false)) {
                try { socket?.close() } catch (_: IOException) { }
                socket = null
                codec = null
                watchdogThread?.interrupt()
                listener.onStateChanged(State.DISCONNECTED, disconnectReason)
                listener.onDisconnected(disconnectReason)
            }
        }
    }

    private fun beginMirrorIfNeeded(c: ZLinkFrameCodec) {
        if (startedMirror.compareAndSet(false, true)) {
            c.writeFrame(ZLinkOpcodes.START_MIRROR, MiniProtobuf.START_MIRROR_PAYLOAD)
            AppLog.add("TX 0x0904 START_MIRROR")
            listener.onStateChanged(State.STREAMING, "$host:$port")
            listener.onReadyToStream()
        }
    }

    private fun startWatchdog() {
        watchdogThread = Thread({
            while (running.get()) {
                try { Thread.sleep(3000) } catch (_: InterruptedException) { return@Thread }
                val idleMs = System.currentTimeMillis() - lastHeartbeatMs.get()
                if (startedMirror.get() && idleMs > 10_000L) {
                    AppLog.add("Heartbeat timeout (${idleMs}ms)")
                    stop("Heartbeat timeout")
                    return@Thread
                }
            }
        }, "ZLinkWatchdog").apply { start() }
    }
}