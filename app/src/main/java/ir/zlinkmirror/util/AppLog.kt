package ir.zlinkmirror.util

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

object AppLog {
    private const val MAX_LINES = 200
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)
    private val lines = CopyOnWriteArrayList<String>()
    private val listeners = CopyOnWriteArrayList<(String) -> Unit>()

    @Synchronized
    fun add(msg: String) {
        val entry = "[${fmt.format(Date())}] $msg"
        lines.add(entry)
        while (lines.size > MAX_LINES) {
            lines.removeAt(0)
        }
        val text = snapshot()
        for (l in listeners) l(text)
    }

    fun snapshot(): String = lines.joinToString("\n")

    fun clear() {
        lines.clear()
        for (l in listeners) l("")
    }

    fun subscribe(listener: (String) -> Unit) {
        listeners.add(listener)
        listener(snapshot())
    }

    fun unsubscribe(listener: (String) -> Unit) {
        listeners.remove(listener)
    }
}