package io.github.android_tv_pack.aurus

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import io.github.android_tv_pack.aurus.core.Portal
import io.github.android_tv_pack.aurus.core.Xtream
import io.github.android_tv_pack.aurus.core.Guide
import io.github.android_tv_pack.aurus.core.Library
import io.github.android_tv_pack.aurus.core.M3u
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream

/**
 * The playlist and the guide, fetched and kept on the device.
 *
 * The playlist is read from its copy on the device at once (so a channel plays within a second of starting) and
 * fetched again in the background when the copy is half a day old. The guide is walked once into two small files
 * (its channels, and the programmes of the next day and a half); memory holds only what is on in the next hours.
 * Nothing that holds the playlist link or a stream address is logged.
 */
object Repo {
    private const val TAG = "Channels"
    private const val FRESH_MS = 12L * 3600 * 1000
    private const val WINDOW_MS = 36L * 3600 * 1000
    private const val SOON_MS = 8L * 3600 * 1000

    private val main = Handler(Looper.getMainLooper())
    @Volatile var lib: Library? = null
        private set
    @Volatile var error = ""
        private set
    /** "", "Reading the guide", "No guide" ... for the settings */
    @Volatile var guideNote = ""
        private set
    /** the thread that fetches for the playlist that is watched (null: none does) */
    @Volatile private var worker: Any? = null
    private val busy: Boolean get() = worker != null
    /** the playlist that is watched (see Prefs.source), and a count of the times it or its link changed: what a thread
     *  started before such a change still finds out goes to that playlist's files, not to what is shown */
    @Volatile private var src = 0
    @Volatile private var gen = 0
    val source: Int get() = src
    private fun tail(s: Int) = if (s == 0) "" else "-$s"

    /** another playlist is watched from now on */
    @Synchronized fun switchTo(s: Int) {
        src = s; gen++; worker = null
        lib = null; gids = emptyArray(); icons = emptyMap(); soon = emptyMap(); error = ""; guideNote = ""; covered = 0; recDays = 0; recCount = 0; guideUrl = ""
    }
    @Volatile private var gids: Array<String?> = emptyArray()
    @Volatile private var icons: Map<String, String> = emptyMap()
    @Volatile private var soon: Map<String, List<Guide.Prog>> = emptyMap()
    @Volatile private var soonAt = 0L

    private fun fetch(address: String): InputStream {
        var c = URL(address).openConnection() as HttpURLConnection
        var hops = 0
        while (true) {
            c.connectTimeout = 10000; c.readTimeout = 30000
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) AurusIPTV")
            val code = c.responseCode
            if (code in 301..308 && hops++ < 4) {
                val next = URL(c.url, c.getHeaderField("Location") ?: throw java.io.IOException("HTTP $code"))
                c.disconnect(); c = next.openConnection() as HttpURLConnection
                continue
            }
            if (code != 200) throw java.io.IOException("HTTP $code")
            return c.inputStream
        }
    }
    private fun text(address: String) = fetch(address).bufferedReader().use { it.readText() }

    /** the address gave something else than a playlist, or one this device has no room for ([what]: see [M3u.notAList], "big") */
    class NotAList(val what: String) : java.io.IOException(what)

    /** a playlist, read no further than it takes to see that it is none: an EPG given by mistake has a hundred megabytes and more */
    private fun list(address: String): String {
        val raw = java.io.BufferedInputStream(fetch(address), 1 shl 16)
        raw.mark(2); val b0 = raw.read(); val b1 = raw.read(); raw.reset()
        val most = (Runtime.getRuntime().maxMemory() / 12).coerceIn(8_000_000L, 40_000_000L)
        return (if (b0 == 0x1f && b1 == 0x8b) GZIPInputStream(raw, 1 shl 16) else raw).bufferedReader().use { r ->
            val out = StringBuilder(); val buf = CharArray(1 shl 14); var sure = false
            while (true) {
                val n = r.read(buf); if (n < 0) break
                out.append(buf, 0, n)
                if (!sure && out.length > 1000) { M3u.notAList(out.substring(0, minOf(out.length, M3u.LOOK + 1000)), false)?.let { throw NotAList(it) }; sure = out.length > M3u.LOOK || out.indexOf("#EXTINF") >= 0 }
                if (out.length > most) throw NotAList("big")
            }
            if (!sure) M3u.notAList(out.toString(), true)?.let { throw NotAList(it) }
            out.toString()
        }
    }

    /** the name and password of a login were not accepted */
    class Refused : java.io.IOException("login")

    private fun textWith(address: String, headers: Map<String, String>): String {
        val c = URL(address).openConnection() as HttpURLConnection
        c.connectTimeout = 10000; c.readTimeout = 30000
        for ((k, v) in headers) c.setRequestProperty(k, v)
        if (c.responseCode != 200) throw java.io.IOException("HTTP ${c.responseCode}")
        return c.inputStream.bufferedReader().use { it.readText() }
    }

    @Volatile private var portal: Portal? = null

    /** the playlist behind [link]: the file at that address, or what a login's server lists, written out as a playlist */
    private fun listText(link: String): String = when {
        Xtream.isLogin(link) -> {
            val info = text(link)
            if (!Xtream.accepted(info)) throw Refused()
            Xtream.toM3u(link, info, text(Xtream.categories(link)), text(Xtream.streams(link)))
        }
        Portal.isLogin(link) -> Portal(link, ::textWith).let { it.login(); portal = it; it.m3u() }
        else -> list(link)
    }

    /** the address a portal's channel plays from right now (asks the portal: not for the main thread) */
    fun portalAddress(ctx: Context, channel: String): String {
        val link = Prefs(ctx.applicationContext).playlist
        val p = portal?.takeIf { it.link == link } ?: Portal(link, ::textWith).also { portal = it }
        return p.address(channel)
    }

    private fun listFile(ctx: Context, s: Int = src) = File(ctx.filesDir, "playlist${tail(s)}.m3u")
    private fun extraFile(ctx: Context, s: Int = src) = File(ctx.filesDir, "extra${tail(s)}.m3u")
    private fun chanFile(ctx: Context, s: Int = src) = File(ctx.filesDir, "guide-channels${tail(s)}.tsv")
    private fun progFile(ctx: Context, s: Int = src) = File(ctx.filesDir, "guide2${tail(s)}.tsv")
    /** what was on earlier (titles only), for the channels that are recorded */
    private fun pastFile(ctx: Context, s: Int = src) = File(ctx.filesDir, "guide-past${tail(s)}.tsv")
    /** how many days back the playlist's channels are recorded at most (0 = none is) */
    @Volatile var recDays = 0
        private set
    @Volatile var recCount = 0
        private set

    // ---- figures for the settings
    @Volatile var covered = 0
        private set
    fun listTime(ctx: Context): Long = listFile(ctx.applicationContext).let { if (it.exists()) it.lastModified() else 0L }
    fun guideTime(ctx: Context): Long = progFile(ctx.applicationContext).let { if (it.exists()) it.lastModified() else 0L }
    val guideLink: String get() = guideUrl
    val working: Boolean get() = busy

    /** playlist [s] gets its programme data from elsewhere: what was read of the old EPG goes (the playlist's own copy stays) */
    fun forgetGuide(ctx: Context, s: Int) {
        chanFile(ctx, s).delete(); progFile(ctx, s).delete(); pastFile(ctx, s).delete()
        if (s == src) { covered = 0; lib = null; gids = emptyArray(); icons = emptyMap(); soon = emptyMap(); guideNote = ""; gen++; worker = null }
    }

    /** playlist [s] is removed: what was kept of it on the device goes */
    fun forgetFiles(ctx: Context, s: Int) {
        if (s == src) { forget(ctx); return }
        listFile(ctx, s).delete(); extraFile(ctx, s).delete(); chanFile(ctx, s).delete(); progFile(ctx, s).delete(); pastFile(ctx, s).delete()
    }

    /** a new playlist link was given: what was kept of the old one goes */
    @Synchronized fun forget(ctx: Context) {
        listFile(ctx).delete(); extraFile(ctx).delete(); chanFile(ctx).delete(); progFile(ctx).delete(); pastFile(ctx).delete()
        File(ctx.filesDir, "guide.tsv").delete()            // (the file of an earlier version)
        covered = 0
        lib = null; gids = emptyArray(); icons = emptyMap(); soon = emptyMap(); error = ""
        gen++; worker = null
    }

    /** all settings are replaced: everything kept of any playlist goes, and what is still being read finds no place any more */
    @Synchronized fun reset(ctx: Context) {
        gen++; worker = null; portal = null
        lib = null; gids = emptyArray(); icons = emptyMap(); soon = emptyMap(); error = ""; guideNote = ""; covered = 0
        ctx.applicationContext.filesDir.listFiles()?.forEach { if (it.isFile && (it.name.startsWith("playlist") || it.name.startsWith("extra") || it.name.startsWith("guide"))) it.delete() }
    }

    /**
     * Makes the channels ready ([ready] on the main thread, also when it fails: see [error]), then the guide
     * ([guide] on the main thread whenever there is more to show). [force] fetches everything again.
     */
    fun start(ctx: Context, force: Boolean, ready: () -> Unit, guide: () -> Unit) {
        val app = ctx.applicationContext
        val prefs = Prefs(app)
        // (a reading that is under way tells whoever asked last, not a screen that is gone)
        readyNow = ready; guideNow = guide
        if (lib != null && !force) { ready(); if (!busy && soon.isEmpty()) loadGuide(app, prefs, false, guide) else guide(); return }
        // (what is asked for now takes the place of a reading that is under way: that one ends by itself)
        if (busy) { if (force) { gen++; worker = null } else return }
        val link = prefs.playlist; val extraLink = prefs.extra; val ownGuide = prefs.guideLink
        if (link.isEmpty()) { error = "none"; ready(); return }
        val s = src; val g = gen
        val me = Any(); worker = me
        val readyG = Runnable { if (g == gen) readyNow?.invoke() }; val guideG = { if (g == gen) guideNow?.invoke(); Unit }
        Thread({
            try {
                val lf = listFile(app, s); val ef = extraFile(app, s)
                val t0 = SystemClock.elapsedRealtime()
                val stale = force || !lf.exists() || System.currentTimeMillis() - lf.lastModified() > FRESH_MS
                var own: String? = if (lf.exists() && !force) lf.readText() else null
                var fetched = false
                if (own == null) { own = listText(link); if (!keep(lf, own, g)) return@Thread; fetched = true }
                var other: String? = if (ef.exists() && !force) ef.readText() else null
                if (other == null && extraLink.isNotEmpty()) other = try { list(extraLink).also { keep(ef, it, g) } } catch (e: Exception) { Log.w(TAG, "logo list failed: ${(e as? NotAList)?.what ?: e.javaClass.simpleName}"); null } catch (_: OutOfMemoryError) { null }
                val merged = M3u.merge(M3u.parse(own), other?.let { M3u.parse(it) })
                if (merged.channels.isEmpty()) throw java.io.IOException("empty")
                val made = Library(merged.channels)
                val shown = whileNow(g) {
                    recCount = merged.channels.count { it.rec != null }
                    recDays = merged.channels.maxOfOrNull { it.rec?.days ?: 0 } ?: 0
                    lib = made
                    guideUrl = ownGuide.ifEmpty { merged.guideUrl }
                    error = ""
                }
                if (!shown) return@Thread
                Log.i(TAG, "playlist: ${merged.channels.size} channels, ${M3u.groups(merged.channels).size} groups, ${merged.channels.count { it.logo.isNotEmpty() }} logos, $recCount recorded (up to $recDays days), ${SystemClock.elapsedRealtime() - t0} ms" + (if (fetched) " (fetched)" else ""))
                main.post(readyG)
                // an old copy is replaced for the next start
                if (stale && !fetched) try {
                    val fresh = listText(link)
                    if (M3u.parse(fresh).channels.isNotEmpty()) keep(lf, fresh, g)
                    if (extraLink.isNotEmpty()) list(extraLink).let { if (it.isNotEmpty()) keep(ef, it, g) }
                } catch (_: Exception) {} catch (_: OutOfMemoryError) {}
                guideWork(app, force, guideG, s, g)
            } catch (e: Exception) {
                Log.w(TAG, "playlist failed: ${e.javaClass.simpleName} ${(e as? NotAList)?.what.orEmpty()}")
                whileNow(g) { if (lib == null) error = if (e is Refused) "login" else (e as? NotAList)?.what ?: "failed" }
                main.post(readyG)
            } catch (e: OutOfMemoryError) {
                Log.w(TAG, "playlist failed: too large")
                whileNow(g) { if (lib == null) error = "big" }
                main.post(readyG)
            } finally { if (worker === me) worker = null }
        }, "channels-list").start()
    }

    @Volatile private var readyNow: (() -> Unit)? = null
    @Volatile private var guideNow: (() -> Unit)? = null

    /** what a thread found out is shown only while it is still wanted: checked and done in one, so that nothing comes between; false = it was not */
    @Synchronized private fun whileNow(g: Int, show: () -> Unit): Boolean { if (g != gen) return false; show(); return true }

    /** keeps what was fetched, whole or not at all; false = the link has changed since [g] and it is no longer wanted */
    @Synchronized private fun keep(f: File, text: String, g: Int): Boolean {
        if (g != gen) return false
        val t = File(f.path + ".tmp")
        t.writeText(text)
        return t.renameTo(f)
    }

    @Volatile private var guideUrl = ""

    private fun loadGuide(app: Context, prefs: Prefs, force: Boolean, guide: () -> Unit) {
        if (busy) return
        val s = src; val g = gen
        val me = Any(); worker = me
        Thread({ try { guideWork(app, force, { if (g == gen) guide() }, s, g) } finally { if (worker === me) worker = null } }, "channels-guide").start()
    }

    private fun guideWork(app: Context, force: Boolean, changed: () -> Unit, s: Int, g: Int) {
        if (g != gen) return
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
        val l = lib ?: return
        if (guideUrl.isEmpty()) { whileNow(g) { guideNote = "No EPG link" }; index(app, l, s, g); main.post { if (g == gen) changed() }; return }
        val cf = chanFile(app, s); val pf = progFile(app, s)
        if (cf.exists() && pf.exists()) { index(app, l, s, g); loadSoon(app, s, g); main.post { if (g == gen) changed() } }
        val qf = pastFile(app, s)
        val pastMs = recDays.coerceAtMost(7) * 86_400_000L
        if (force || !cf.exists() || !pf.exists() || (pastMs > 0 && !qf.exists()) || due(app, s)) {
            whileNow(g) { guideNote = "Reading the EPG" }
            File(app.filesDir, "guide.tsv").delete()            // (the file of an earlier version, without descriptions)
            main.post { if (g == gen) changed() }
            // (each reading has files of its own: one that was overtaken by a newer choice of EPG must not write into the newer one's)
            val tc = File(app.filesDir, "guide-channels${tail(s)}.$g.tmp"); val tp = File(app.filesDir, "guide${tail(s)}.$g.tmp"); val tq = File(app.filesDir, "guide-past${tail(s)}.$g.tmp")
            try {
                val t0 = SystemClock.elapsedRealtime()
                val now = System.currentTimeMillis()
                var chans = 0; var progs = 0
                val raw = fetch(guideUrl)
                // (packed or not: told from the first two bytes, since a link need not end in .gz and may lead on to another)
                val head = java.io.BufferedInputStream(raw, 1 shl 16)
                head.mark(2); val b0 = head.read(); val b1 = head.read(); head.reset()
                val input: InputStream = if (b0 == 0x1f && b1 == 0x8b) GZIPInputStream(head, 1 shl 16) else head
                tc.bufferedWriter().use { wc ->
                    tq.bufferedWriter().use { wq ->
                    tp.bufferedWriter().use { wp ->
                        val scan = Guide.Scanner({ b ->
                            Guide.chanOf(b)?.let { c -> wc.write(c.id + "\t" + c.icon + "\t" + c.names.joinToString("\t") { it.replace('\t', ' ') } + "\n"); chans++ }
                        }, { b ->
                            Guide.progOf(b)?.let { (id, p) ->
                                if (p.stop <= now - 3600_000 && p.stop > now - pastMs) wq.write(id + "\t" + p.start + "\t" + p.stop + "\t" + p.title.replace('\t', ' ').replace('\n', ' ') + "\n")
                                if (p.stop > now - 3600_000 && p.start < now + WINDOW_MS) { wp.write(id + "\t" + p.start + "\t" + p.stop + "\t" + p.title.replace('\t', ' ').replace('\n', ' ') + "\t" + p.desc.take(600).replace('\t', ' ').replace('\n', ' ') + "\n"); progs++ }
                            }
                        })
                        input.use { s ->
                            val buf = ByteArray(1 shl 16)
                            while (true) { if (g != gen) throw java.io.IOException("overtaken"); val n = s.read(buf); if (n < 0) break; scan.feed(buf, n) }
                        }
                    }
                    }
                }
                if (chans == 0) throw java.io.IOException("no channels")
                synchronized(this) {
                    if (g != gen) throw java.io.IOException("overtaken")
                    tc.renameTo(cf); tp.renameTo(pf); tq.renameTo(qf)
                }
                Log.i(TAG, "guide: $chans channels, $progs programmes, ${(SystemClock.elapsedRealtime() - t0) / 1000} s")
                whileNow(g) { guideNote = "" }
                index(app, l, s, g); loadSoon(app, s, g)
            } catch (e: Exception) {
                tc.delete(); tp.delete(); tq.delete()
                whileNow(g) { guideNote = if (cf.exists()) "" else "Could not read the EPG" }
                Log.w(TAG, "guide failed: ${e.javaClass.simpleName}")
                // (asked for again in five minutes, not in half an hour: see keepFresh)
                whileNow(g) { soonAt = System.currentTimeMillis() - 1500_000 }
            }
            main.post { if (g == gen) changed() }
        } else whileNow(g) { guideNote = "" }
    }

    /** which channel of the guide each channel of the playlist is: by the id the playlist states, else by name */
    private fun index(app: Context, l: Library, s: Int, gn: Int) {
        val ids = HashSet<String>(); val names = HashMap<String, String>(); val ic = HashMap<String, String>()
        try {
            chanFile(app, s).bufferedReader().useLines { lines ->
                for (line in lines) {
                    val f = line.split('\t')
                    if (f.size < 2) continue
                    ids.add(f[0])
                    if (f[1].isNotEmpty()) ic[f[0]] = f[1]
                    for (i in 2 until f.size) M3u.norm(f[i]).let { if (it.isNotEmpty()) names.putIfAbsent(it, f[0]) }
                }
            }
        } catch (_: Exception) {}
        val g = arrayOfNulls<String>(l.channels.size)
        var n = 0
        for ((i, c) in l.channels.withIndex()) {
            g[i] = if (c.tvgId.isNotEmpty() && c.tvgId in ids) c.tvgId else names[M3u.norm(c.name)]
            if (g[i] != null) n++
        }
        if (!whileNow(gn) { icons = ic; gids = g; covered = n }) return
        if (ids.isNotEmpty()) Log.i(TAG, "guide covers $n of ${l.channels.size} channels")
    }

    /** what is on in the next hours, for the channels of the playlist */
    private fun loadSoon(app: Context, s: Int, g: Int) {
        val want = gids.filterNotNull().toHashSet()
        val now = System.currentTimeMillis()
        val out = HashMap<String, ArrayList<Guide.Prog>>()
        val had = HashSet<String>()
        try {
            progFile(app, s).bufferedReader().useLines { lines ->
                for (line in lines) {
                    val a = line.indexOf('\t')
                    if (a <= 0 || line.substring(0, a) !in want) continue
                    had.add(line.substring(0, a))
                    val f = line.split('\t', limit = 5)
                    if (f.size < 4) continue
                    val start = f[1].toLongOrNull() ?: continue; val stop = f[2].toLongOrNull() ?: continue
                    if (stop > now && start < now + SOON_MS) out.getOrPut(f[0]) { ArrayList() }.add(Guide.Prog(start, stop, f[3]))
                }
            }
        } catch (_: Exception) {}
        for (v in out.values) v.sortBy { it.start }
        // (ranOut: what was read has run out for most channels; many EPGs reach only to the end of the day they were read on)
        if (!whileNow(g) { soon = out; soonAt = now; ranOut = had.size >= 20 && out.size * 2 < had.size }) return
        Log.i(TAG, "guide: programmes soon for ${out.size} of ${had.size} channels it had any for (${(now - progFile(app, s).lastModified()) / 60000} min old)")
    }

    @Volatile private var ranOut = false
    /** what is kept of the EPG is to be read anew: it is half a day old, or (not more often than hourly) it has run out */
    private fun due(app: Context, s: Int): Boolean {
        val age = System.currentTimeMillis() - progFile(app, s).lastModified()
        return age > FRESH_MS || (ranOut && age > 3600_000)
    }

    /** call now and then: what is "soon" moves on with the clock */
    fun keepFresh(ctx: Context, changed: () -> Unit) {
        if (busy || lib == null || (soon.isEmpty() && !ranOut) || System.currentTimeMillis() - soonAt < 1800_000) return
        val app = ctx.applicationContext
        val s = src; val g = gen
        val me = Any(); worker = me
        Thread({ try {
            loadSoon(app, s, g); main.post { if (g == gen) changed() }
            // (an app that is left running is not started anew: the EPG is read again from here)
            if (g == gen && guideUrl.isNotEmpty() && due(app, s)) guideWork(app, false, { if (g == gen) changed() }, s, g)
        } finally { if (worker === me) worker = null } }, "channels-soon").start()
    }

    fun logo(i: Int): String {
        val c = lib?.channels?.getOrNull(i) ?: return ""
        return c.logo.ifEmpty { gids.getOrNull(i)?.let { icons[it] }.orEmpty() }
    }

    fun nowNext(i: Int, now: Long): Pair<Guide.Prog?, Guide.Prog?> = Guide.nowNext(gids.getOrNull(i)?.let { soon[it] }, now)

    /**
     * Every programme the guide has for channel [i], in time order; with [past] also what was on in the days before. Reads
     * files: not for the main thread. It stops, with nothing, as soon as it is no longer [wanted].
     */
    fun programmes(ctx: Context, i: Int, past: Boolean = false, wanted: () -> Boolean = { true }): List<Guide.Prog> {
        val id = gids.getOrNull(i) ?: return emptyList()
        val out = ArrayList<Guide.Prog>()
        val buf = ByteArray(1 shl 16)
        for (file in listOfNotNull(if (past) pastFile(ctx.applicationContext) else null, progFile(ctx.applicationContext))) try {
            val pick = Guide.Picker(id) { line ->
                val f = line.split('\t', limit = 5)
                val start = f.getOrNull(1)?.toLongOrNull(); val stop = f.getOrNull(2)?.toLongOrNull()
                if (f.size >= 4 && start != null && stop != null) out.add(Guide.Prog(start, stop, f[3], f.getOrNull(4).orEmpty()))
            }
            file.inputStream().use { s ->
                while (true) { if (!wanted()) return emptyList(); val n = s.read(buf); if (n < 0) break; pick.feed(buf, n) }
            }
            pick.end()
        } catch (_: Exception) {}
        out.sortBy { it.start }
        return out
    }
}
