package ir.zlinkmirror.video

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Surface
import android.view.WindowManager
import ir.zlinkmirror.protocol.DisplaySize
import ir.zlinkmirror.protocol.ReceiverInfo
import ir.zlinkmirror.protocol.TouchEvent
import ir.zlinkmirror.protocol.ZLinkSession
import ir.zlinkmirror.touch.ZLinkTouchService
import ir.zlinkmirror.ui.MainActivity
import ir.zlinkmirror.util.AppLog
import ir.zlinkmirror.util.Prefs
import java.util.concurrent.atomic.AtomicBoolean

class MirrorService : Service() {

    companion object {
        const val ACTION_START = "ir.zlinkmirror.START"
        const val ACTION_STOP = "ir.zlinkmirror.STOP"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val EXTRA_IP = "ip"

        private const val CHANNEL_ID = "zlink_mirror_channel"
        private const val NOTIF_ID = 1001

        @Volatile var currentState: ZLinkSession.State = ZLinkSession.State.DISCONNECTED
        @Volatile var receiverInfo: ReceiverInfo? = null
        @Volatile var receiverDisplay: DisplaySize? = null
        @Volatile var frameCount: Long = 0L

        var uiCallback: (() -> Unit)? = null
    }

    private lateinit var prefs: Prefs
    private lateinit var wm: WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val stopping = AtomicBoolean(false)

    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var encoder: AvcEncoder? = null
    private var session: ZLinkSession? = null
    private var savedResultCode: Int = Activity.RESULT_CANCELED
    private var savedResultData: Intent? = null
    private var targetIp: String = ""
    private var reconnectAttempt = 0

    private var phoneW = 1080
    private var phoneH = 2220
    private var phoneDpi = 420

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        readPhoneMetrics()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopping.set(true)
                teardownAll()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                stopping.set(false)
                reconnectAttempt = 0
                targetIp = intent.getStringExtra(EXTRA_IP) ?: prefs.receiverIp
                savedResultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                @Suppress("DEPRECATION")
                savedResultData = intent.getParcelableExtra(EXTRA_RESULT_DATA)
                startForeground(NOTIF_ID, buildNotification("Connecting to $targetIp"))
                connectSession()
            }
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        stopping.set(true)
        teardownAll()
        super.onDestroy()
    }

    private fun readPhoneMetrics() {
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(dm)
        phoneW = minOf(dm.widthPixels, dm.heightPixels)
        phoneH = maxOf(dm.widthPixels, dm.heightPixels)
        phoneDpi = dm.densityDpi
    }

    private fun currentRotationDegrees(): Int {
        @Suppress("DEPRECATION")
        return when (wm.defaultDisplay.rotation) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
    }

    private fun connectSession() {
        if (stopping.get()) return
        session?.stop("Restarting")
        frameCount = 0L

        session = ZLinkSession(targetIp, listener = object : ZLinkSession.Listener {
            override fun onStateChanged(state: ZLinkSession.State, detail: String) {
                currentState = state
                updateNotification("$state ${if (detail.isNotEmpty()) "- $detail" else ""}")
                mainHandler.post { uiCallback?.invoke() }
            }

            override fun onReceiverInfo(info: ReceiverInfo) {
                receiverInfo = info
                mainHandler.post { uiCallback?.invoke() }
            }

            override fun onDisplaySize(size: DisplaySize) {
                receiverDisplay = size
                mainHandler.post { uiCallback?.invoke() }
            }

            override fun onTouch(event: TouchEvent) {
                ZLinkTouchService.instance?.handleRemoteTouch(
                    event, phoneW, phoneH, prefs.touchMode
                )
            }

            override fun onReadyToStream() {
                reconnectAttempt = 0
                startProjectionPipeline()
            }

            override fun onDisconnected(reason: String) {
                stopProjectionPipeline()
                if (!stopping.get() && prefs.autoReconnect) {
                    scheduleReconnect()
                }
            }
        }).also { it.start() }
    }

    private fun startProjectionPipeline() {
        stopProjectionPipeline()
        val data = savedResultData ?: run {
            AppLog.add("Missing MediaProjection permission intent")
            return
        }
        val (videoW, videoH) = prefs.getResolution()
        val fps = prefs.getFps()
        val bitrate = prefs.getBitrate()

        if (projection == null) {
            val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projection = mgr.getMediaProjection(savedResultCode, data)
        }

        val enc = AvcEncoder(videoW, videoH, fps, bitrate) { bytes, len, _, _ ->
            val rot = currentRotationDegrees()
            val ok = session?.sendVideoFrame(videoW, videoH, phoneW, phoneH, rot, bytes, 0, len) ?: false
            if (ok) {
                frameCount++
                if (frameCount % 60L == 0L) {
                    mainHandler.post { uiCallback?.invoke() }
                }
            }
        }
        val surface = enc.start()
        encoder = enc

        virtualDisplay = projection?.createVirtualDisplay(
            "ZLinkMirrorDisplay",
            videoW,
            videoH,
            phoneDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            surface,
            null,
            null
        )
        AppLog.add("VirtualDisplay active: ${videoW}x${videoH} (phone ${phoneW}x${phoneH})")
    }

    private fun stopProjectionPipeline() {
        try { virtualDisplay?.release() } catch (_: Exception) { }
        virtualDisplay = null
        encoder?.stop()
        encoder = null
    }

    private fun teardownAll() {
        mainHandler.removeCallbacksAndMessages(null)
        session?.stop("Service stopped")
        session = null
        stopProjectionPipeline()
        try { projection?.stop() } catch (_: Exception) { }
        projection = null
        currentState = ZLinkSession.State.DISCONNECTED
        uiCallback?.invoke()
    }

    private fun scheduleReconnect() {
        reconnectAttempt++
        val delayMs = minOf(10_000L, 1500L * reconnectAttempt)
        AppLog.add("Auto-reconnect #$reconnectAttempt in ${delayMs}ms")
        mainHandler.postDelayed({
            if (!stopping.get()) connectSession()
        }, delayMs)
    }

    private fun createChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val ch = NotificationChannel(CHANNEL_ID, "ZLink Mirror", NotificationManager.IMPORTANCE_LOW)
        nm.createNotificationChannel(ch)
    }

    private fun buildNotification(text: String): Notification {
        val pi = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("ZLink5 Mirror")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, buildNotification(text))
    }
}