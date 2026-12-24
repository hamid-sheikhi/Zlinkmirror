package ir.zlinkmirror.util

import android.content.Context

class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("zlink_mirror_prefs", Context.MODE_PRIVATE)

    var receiverIp: String
        get() = sp.getString("receiver_ip", "192.168.43.114") ?: "192.168.43.114"
        set(value) = sp.edit().putString("receiver_ip", value.trim()).apply()

    var resolutionIndex: Int
        get() = sp.getInt("res_idx", 0)
        set(value) = sp.edit().putInt("res_idx", value).apply()

    var fpsIndex: Int
        get() = sp.getInt("fps_idx", 1)
        set(value) = sp.edit().putInt("fps_idx", value).apply()

    var autoReconnect: Boolean
        get() = sp.getBoolean("auto_reconnect", true)
        set(value) = sp.edit().putBoolean("auto_reconnect", value).apply()

    var lang: String
        get() = sp.getString("lang", "fa") ?: "fa"
        set(value) = sp.edit().putString("lang", value).apply()

    var touchMode: Int
        get() = sp.getInt("touch_mode", 0)
        set(value) = sp.edit().putInt("touch_mode", value).apply()

    fun getResolution(): Pair<Int, Int> = when (resolutionIndex) {
        1 -> 1280 to 720
        2 -> 1024 to 592
        else -> 960 to 640
    }

    fun getFps(): Int = when (fpsIndex) {
        0 -> 20
        2 -> 30
        else -> 24
    }

    fun getBitrate(): Int = when (resolutionIndex) {
        1 -> 2_600_000
        2 -> 2_100_000
        else -> 1_900_000
    }
}