package io.github.android_tv_pack.aurus

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL

/**
 * The app's own updates, from the releases of its public repository.
 *
 * A released build follows the releases; a beta build follows the betas too. The newer build is downloaded and
 * handed to Android's installer, which asks before it installs and takes only a build signed like this one.
 *
 * The releases of the app under its present id are tagged "aurus-0.38"; the ones under its first id were tagged "v0.36".
 * The old app reads only the latter, so that it is never offered a build it cannot install. Its last version (MOVER)
 * looks for the newest release of the new app instead, and installs that one beside itself.
 */
internal object Update {

    const val REPO = "android-tv-pack/aurus-iptv"
    const val ACTION_STATUS = "io.github.android_tv_pack.aurus.UPDATE_STATUS"
    private const val DAY_MS = 24L * 3600 * 1000

    /** what the tags of this app's releases begin with */
    const val TAG = "aurus-"
    private const val ASSET = "Aurus-IPTV.apk"

    class Release(val tag: String, val pre: Boolean, val apk: String) {
        /** "3.20" or "3.20 beta" */
        val name: String get() = tag.removePrefix("v").removePrefix(TAG).replace("-", " ")
    }

    // ---------------------------------------------------------------- plain logic (unit-tested)

    /**
     * "v3.19", "3.19.2", "3.20-beta", "3.20-beta2" as numbers that compare in release order
     * (a beta comes before the release it leads to), or null when it is not a version.
     */
    fun version(s: String): LongArray? {
        val m = Regex("""^(?:v|aurus-)?(\d+)\.(\d+)(?:\.(\d+))?(?:-beta(\d*))?$""").find(s.trim()) ?: return null
        val g = m.groupValues
        val beta = s.contains("-beta")
        return longArrayOf(g[1].toLong(), g[2].toLong(), g[3].toLongOrNull() ?: 0, if (beta) 0 else 1, g[4].toLongOrNull() ?: 0)
    }

    /** is version [a] newer than [b]? (false when either is not a version) */
    fun newer(a: String, b: String): Boolean {
        val x = version(a) ?: return false
        val y = version(b) ?: return false
        for (i in x.indices) if (x[i] != y[i]) return x[i] > y[i]
        return false
    }

    /** the release to offer to a build named [current]: the newest one that is newer; betas only to a beta build */
    fun pick(releases: List<Release>, current: String): Release? {
        val betas = current.contains("beta")
        return releases.filter { it.apk.isNotEmpty() && (betas || !it.pre) && newer(it.tag, current) }
            .sortedWith { p, q -> if (newer(p.tag, q.tag)) -1 else if (newer(q.tag, p.tag)) 1 else 0 }
            .firstOrNull()
    }

    // ---------------------------------------------------------------- the service

    private val main by lazy { Handler(Looper.getMainLooper()) }
    @Volatile var available: Release? = null
        private set
    @Volatile var checking = false
        private set
    private var askedAt = 0L
    /** (old app) the new one was just installed: said once */
    @Volatile private var done = false
    fun takeDone(): Boolean = done.also { done = false }
    @Volatile private var failed = false
    @Volatile private var checkedOnce = false
    /** -1 = nothing is being fetched, else the percent fetched */
    @Volatile var progress = -1
        private set
    @Volatile private var note = ""
    /** Android's question, kept until it is answered: it is not shown while another app is in front */
    @Volatile private var question: Intent? = null

    /** shows Android's question (again); false = there is none any more, the update has to be started anew */
    fun confirm(ctx: Context): Boolean {
        val q = question
        if (q != null) try { ctx.startActivity(Intent(q)); return true } catch (e: Exception) { android.util.Log.w("Channels", "can't show the installer: ${e.javaClass.simpleName}") }
        drop(ctx)
        return false
    }
    /** forgets a download that was not installed */
    fun drop(ctx: Context) {
        question = null; progress = -1; note = ""
        val pi = ctx.applicationContext.packageManager.packageInstaller
        for (s in pi.mySessions) try { pi.abandonSession(s.sessionId) } catch (_: Exception) {}
    }

    fun label(): String = when {
        progress in 0..99 -> "Downloading  $progress%"
        progress >= 100 -> "Confirm the update"
        note.isNotEmpty() -> note
        checking -> "Checking"
        available != null -> available!!.name + " is available"
        failed -> "Could not check"
        checkedOnce -> "Up to date"
        else -> "Check now"
    }

    private fun releases(json: String): List<Release> {
        val a = JSONArray(json)
        val out = ArrayList<Release>()
        for (i in 0 until a.length()) {
            val o = a.getJSONObject(i)
            if (o.optBoolean("draft") || !o.optString("tag_name").startsWith(TAG)) continue
            val assets = o.optJSONArray("assets")
            var apk = ""
            if (assets != null) for (k in 0 until assets.length()) {
                val url = assets.getJSONObject(k).optString("browser_download_url")
                if (url.endsWith("/" + ASSET)) { apk = url; break }
            }
            out += Release(o.optString("tag_name"), o.optBoolean("prerelease"), apk)
        }
        return out
    }

    /** Looks for a newer release: when asked ([force]) or once a day. [done] runs on the main thread afterwards. */
    fun check(store: Prefs, force: Boolean, done: () -> Unit) {
        if (checking || progress >= 0) return
        if (!force && System.currentTimeMillis() - store.updateChecked < DAY_MS && (checkedOnce || store.updateSeen.isEmpty())) { checkedOnce = true; return }
        // (a copy somebody built with a key of their own has an id of its own, and no releases)
        if (!BuildConfig.MOVER && BuildConfig.APPLICATION_ID != Move.NEW) { note = "Your own build"; main.post(done); return }
        // (GitHub answers a device 60 times an hour)
        val now = android.os.SystemClock.elapsedRealtime()
        if (askedAt != 0L && now - askedAt < 60_000) { checkedOnce = true; main.post(done); return }
        askedAt = now
        if (System.currentTimeMillis() < store.updateAfter) { failed = available == null; main.post(done); return }
        checking = true; note = ""
        Thread({
            try {
                val c = URL("https://api.github.com/repos/$REPO/releases?per_page=100").openConnection() as HttpURLConnection
                c.connectTimeout = 10000; c.readTimeout = 15000
                c.setRequestProperty("Accept", "application/vnd.github+json")
                c.setRequestProperty("User-Agent", "Aurus-IPTV")
                if (c.responseCode == 403 || c.responseCode == 429) {
                    // (too many questions from this network: GitHub says from when on it answers again)
                    val t = System.currentTimeMillis()
                    val at = c.getHeaderField("Retry-After")?.toLongOrNull()?.let { t + it * 1000 } ?: c.getHeaderField("X-RateLimit-Reset")?.toLongOrNull()?.let { it * 1000 } ?: (t + 600_000)
                    store.updateAfter = at.coerceIn(t, t + 3600_000)
                }
                if (c.responseCode != 200) throw java.io.IOException("HTTP ${c.responseCode}")
                val list = releases(c.inputStream.bufferedReader().use { it.readText() })
                available = pick(list, if (BuildConfig.MOVER) "0.0-beta" else BuildConfig.VERSION_NAME)
                failed = false; checkedOnce = true
                store.updateChecked = System.currentTimeMillis()
                store.updateSeen = available?.tag.orEmpty()
            } catch (e: Exception) {
                failed = true
                android.util.Log.w("Channels", "check failed: ${e.javaClass.simpleName}")
            } finally {
                checking = false
                main.post(done)
            }
        }, "update").start()
    }

    /** may the app hand a build to Android's installer? (the user allows that once in Android's settings) */
    fun allowed(ctx: Context): Boolean = Build.VERSION.SDK_INT < 26 || ctx.packageManager.canRequestPackageInstalls()

    /** Fetches [r] and hands it to Android's installer, which asks the user. [changed] runs on the main thread as it goes. */
    fun install(ctx: Context, r: Release, changed: () -> Unit) {
        if (progress >= 0) return
        progress = 0; note = ""
        val app = ctx.applicationContext
        Thread({
            var session: PackageInstaller.Session? = null
            val file = java.io.File(app.cacheDir, "update.apk")
            try {
                var c = URL(r.apk).openConnection() as HttpURLConnection
                c.connectTimeout = 10000; c.readTimeout = 30000
                c.setRequestProperty("User-Agent", "Aurus-IPTV")
                if (c.responseCode != 200) throw java.io.IOException("HTTP ${c.responseCode}")
                val total = c.contentLength.toLong()
                var got = 0L
                var shown = 0
                c.inputStream.use { input -> file.outputStream().use { out ->
                    val buf = ByteArray(1 shl 16)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        got += n
                        val pct = if (total > 0) (got * 99 / total).toInt() else 0
                        if (pct != shown) { shown = pct; progress = pct; main.post(changed) }
                    }
                } }
                if (total > 0 && got != total) throw java.io.IOException("cut short")
                // an update of this app is held against its key by Android; the new app beside the old one is not yet known to it
                if (BuildConfig.MOVER && !Move.isNewApk(app, file)) throw SecurityException("not the new app")
                val pi = app.packageManager.packageInstaller
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                params.setAppPackageName(if (BuildConfig.MOVER) Move.NEW else app.packageName)
                params.setSize(file.length())
                val id = pi.createSession(params)
                session = pi.openSession(id)
                session.openWrite("app", 0, file.length()).use { out -> file.inputStream().use { it.copyTo(out) }; session.fsync(out) }
                progress = 100
                main.post(changed)
                // the installer answers to a receiver, not to the player: the screen stays as it is while Android asks
                val back = Intent(app, UpdateReceiver::class.java).setAction(ACTION_STATUS)
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                session.commit(PendingIntent.getBroadcast(app, 7, back, flags).intentSender)
                session.close()
            } catch (e: Exception) {
                try { session?.abandon() } catch (_: Exception) {}
                progress = -1
                note = "Download failed"
                android.util.Log.w("Channels", "install failed: $e")
                main.post(changed)
            } finally { file.delete() }
        }, "update").start()
    }

    /** called on the main thread when the state shown by [label] has changed */
    @Volatile var onChange: (() -> Unit)? = null

    /**
     * Android's installer reports back (see ACTION_STATUS): it wants to ask the user, it is done, or it refused.
     * Returns the screen to show when it wants to ask.
     */
    fun onStatus(i: Intent): Intent? {
        val status = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            @Suppress("DEPRECATION")
            return i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT).also { question = it }
        }
        question = null
        progress = -1
        done = status == PackageInstaller.STATUS_SUCCESS
        note = when (status) {
            PackageInstaller.STATUS_SUCCESS -> ""
            PackageInstaller.STATUS_FAILURE_ABORTED -> ""                 // the user said no
            else -> "Android did not install it"
        }
        android.util.Log.i("Channels", "installer status $status ${i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()}")
        return null
    }
}

/** Android's installer reports here on the app's update (see Update.install). */
class UpdateReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        if (i.action != Update.ACTION_STATUS) return
        val ask = Update.onStatus(i)
        if (ask != null) {
            try { ctx.startActivity(ask.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            catch (e: Exception) { android.util.Log.w("Channels", "can't show the installer: $e") }
        }
        Update.onChange?.invoke()
    }
}
