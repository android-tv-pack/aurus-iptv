package io.github.android_tv_pack.aurus

import android.util.Log

/**
 * What the player library writes to the device's log, without addresses: its messages can quote a playlist, whose links
 * hold the subscription key. Only the kinds of errors and where they arose are kept.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal object Quiet : androidx.media3.common.util.Log.Logger {
    fun start() = androidx.media3.common.util.Log.setLogger(this)

    private val address = Regex("""[a-zA-Z][a-zA-Z0-9+.-]*://[^\s"']+""")
    internal fun clean(message: String, t: Throwable?): String {
        val b = StringBuilder(message.lineSequence().first().replace(address, "(address)"))
        var e = t; var n = 0
        while (e != null && n++ < 6) {
            b.append("\n  ").append(e.javaClass.name)
            for (s in e.stackTrace.take(6)) b.append("\n    at ").append(s)
            e = e.cause
        }
        return b.toString()
    }
    override fun d(tag: String, message: String, throwable: Throwable?) { Log.d(tag, clean(message, throwable)) }
    override fun i(tag: String, message: String, throwable: Throwable?) { Log.i(tag, clean(message, throwable)) }
    override fun w(tag: String, message: String, throwable: Throwable?) { Log.w(tag, clean(message, throwable)) }
    override fun e(tag: String, message: String, throwable: Throwable?) { Log.e(tag, clean(message, throwable)) }
}
