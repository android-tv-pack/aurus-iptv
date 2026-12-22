package io.github.android_tv_pack.aurus

import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject

/**
 * Up to 0.37 the app was installed under another id (its working name) and signed with a test key. To Android an app with
 * another id is another app, so the settings have to be handed over: the last version under the old id gives them to the new
 * app and to nothing else, and the new app takes them from the old one and from nothing else. Each knows the other by its
 * id and by the key it is signed with.
 */
internal object Move {
    const val OLD = "app.hermes.channels"
    const val NEW = "io.github.android_tv_pack.aurus"
    private const val OLD_KEY = "a1078122a4634280e0f64fc9e468e8b07b854e6652953692549f9b7efac86fcd"
    private const val NEW_KEY = "5744d3e9b294a7d93b7fdd28211ff1bf648fc9bf95f092235b66bd7d6d3441c6"
    private const val TAG = "Channels"
    private const val MOVED = "moved"
    private const val TOLD = "moveTold"
    /** what belongs to the installed app itself, not to its user */
    private val own = setOf("homeChannel", "updateChecked", "updateSeen", "updateAfter", MOVED, TOLD)

    enum class Took { NOTHING, SETTINGS, OLD_TOO_OLD, FAILED, EMPTY }

    fun installed(ctx: Context, id: String): Boolean = try { ctx.packageManager.getPackageInfo(id, 0); true } catch (_: Exception) { false }

    private fun sha(b: ByteArray) = java.security.MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
    /** (old app) is this file the new app, signed with its key? */
    @Suppress("DEPRECATION")
    fun isNewApk(ctx: Context, f: java.io.File): Boolean = try {
        val pm = ctx.packageManager
        val a = pm.getPackageArchiveInfo(f.path, PackageManager.GET_SIGNATURES)
        val s = a?.signatures?.takeIf { it.isNotEmpty() }
            ?: if (Build.VERSION.SDK_INT >= 28) pm.getPackageArchiveInfo(f.path, PackageManager.GET_SIGNING_CERTIFICATES)?.signingInfo?.apkContentsSigners else null
        a?.packageName == NEW && s != null && s.size == 1 && sha(s[0].toByteArray()) == NEW_KEY
    } catch (_: Exception) { false }

    fun signedBy(ctx: Context, id: String, key: String): Boolean = try {
        @Suppress("DEPRECATION")
        val s = if (Build.VERSION.SDK_INT >= 28) ctx.packageManager.getPackageInfo(id, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo?.apkContentsSigners
            else ctx.packageManager.getPackageInfo(id, PackageManager.GET_SIGNATURES).signatures
        s != null && s.size == 1 && sha(s[0].toByteArray()) == key
    } catch (_: Exception) { false }
    fun isNewApp(ctx: Context, id: String?) = id == NEW && signedBy(ctx, NEW, NEW_KEY)
    fun oldIsHere(ctx: Context) = !BuildConfig.MOVER && ctx.packageName == NEW && signedBy(ctx, OLD, OLD_KEY)
    fun newIsHere(ctx: Context) = isNewApp(ctx, NEW)

    private fun store(ctx: Context) = ctx.applicationContext.getSharedPreferences("s", Context.MODE_PRIVATE)
    fun moved(ctx: Context) = BuildConfig.MOVER && store(ctx).getBoolean(MOVED, false)

    /**
     * (new app) the old one's settings are on this device's disk. A file of its own, written and flushed only after they were:
     * what the settings themselves say in memory is no proof, Android changes that before it tries to write.
     */
    private fun receipt(ctx: Context) = java.io.File(ctx.applicationContext.filesDir, "move.received")
    fun received(ctx: Context) = receipt(ctx).length() > 0
    private fun giveReceipt(ctx: Context) {
        val f = receipt(ctx)
        try { java.io.FileOutputStream(f).use { it.write(1); it.flush(); it.fd.sync() } }
        catch (e: Exception) { f.delete(); Log.w(TAG, "move: no receipt (${e.javaClass.simpleName})") }
    }
    private fun put(e: android.content.SharedPreferences.Editor, k: String, v: Any?) { when (v) {
        is String -> e.putString(k, v); is Int -> e.putInt(k, v); is Long -> e.putLong(k, v); is Float -> e.putFloat(k, v); is Boolean -> e.putBoolean(k, v)
    } }

    /** (old app) everything the user has set, each with its kind, and how many there are; packed, as an answer has to be small */
    fun pack(ctx: Context): Bundle {
        val all = store(ctx).all.filter { it.key !in own }
        fun packed(m: Map<String, Any?>): ByteArray {
            val a = JSONArray()
            for ((k, v) in m) when (v) {
                is String -> a.put(JSONArray().put(k).put("s").put(v)); is Int -> a.put(JSONArray().put(k).put("i").put(v)); is Long -> a.put(JSONArray().put(k).put("l").put(v))
                is Float -> a.put(JSONArray().put(k).put("f").put(v.toString())); is Boolean -> a.put(JSONArray().put(k).put("b").put(v))
            }
            val o = java.io.ByteArrayOutputStream()
            java.util.zip.GZIPOutputStream(o).use { it.write(JSONObject().put("v", 1).put("n", a.length()).put("all", a).toString().toByteArray()) }
            return o.toByteArray()
        }
        var b = packed(all)
        // (the channels' picture rates are found again by watching)
        if (b.size > MOST) b = packed(all.filter { !it.key.endsWith("rates3") })
        if (b.size > MOST) throw IllegalStateException("too much")
        return Bundle().apply { putByteArray("settings", b) }
    }
    private const val MOST = 700_000

    /** is this where a playlist's or the library's link is kept (see [Prefs])? The names of playlists alone are nothing to watch */
    internal fun isLink(key: String) = key == "films" || Regex("""(s\d+\.)?playlist""").matches(key)

    /** asks the old app itself: another app that answers under its provider's name is not asked */
    private fun ask(ctx: Context, what: String): Bundle? {
        val p = ctx.packageManager.resolveContentProvider("$OLD.move", 0) ?: throw NoSuchElementException()
        if (p.packageName != OLD || !signedBy(ctx, OLD, OLD_KEY)) throw SecurityException("another app answers")
        return ctx.contentResolver.call(Uri.parse("content://$OLD.move"), what, null, null)
    }

    /** (new app) takes the settings over: by itself only while it has none of its own, else when the user says so ([replace]) */
    fun take(ctx: Context, prefs: Prefs, replace: Boolean = false): Took {
        if (!oldIsHere(ctx)) return Took.NOTHING
        if (received(ctx) && !replace) { tell(ctx); return Took.NOTHING }
        if (!replace && (prefs.sources.isNotEmpty() || prefs.films.isNotEmpty())) return Took.NOTHING
        try {
            val z = ask(ctx, "settings")?.getByteArray("settings") ?: return Took.FAILED
            val o = JSONObject(java.util.zip.GZIPInputStream(z.inputStream()).use { it.readBytes() }.toString(Charsets.UTF_8))
            val a = o.getJSONArray("all")
            if (o.getInt("v") != 1 || o.getInt("n") != a.length()) return Took.FAILED
            // (an old app without a playlist has nothing to hand over yet: no receipt for that)
            if ((0 until a.length()).none { a.getJSONArray(it).let { x -> isLink(x.getString(0)) && x.optString(2).isNotBlank() } }) return if (replace) Took.EMPTY else Took.NOTHING
            val st = store(ctx); val e = st.edit(); val before = HashMap(st.all)
            if (replace) for (k in st.all.keys) if (k !in own) e.remove(k)
            for (i in 0 until a.length()) {
                val x = a.getJSONArray(i); val k = x.getString(0)
                if (k !in own) when (x.getString(1)) {
                    "s" -> e.putString(k, x.getString(2)); "i" -> e.putInt(k, x.getInt(2)); "l" -> e.putLong(k, x.getLong(2))
                    "f" -> e.putFloat(k, x.getString(2).toFloat()); "b" -> e.putBoolean(k, x.getBoolean(2)); else -> return Took.FAILED
                }
            }
            receipt(ctx).delete()
            // (first the lists kept of another playlist and whoever still reads one: nothing of them may turn up under the new settings)
            Repo.reset(ctx)
            if (!e.remove(TOLD).commit()) {
                // (not written, but changed in memory: that is taken back)
                val u = st.edit().clear(); for ((k, v) in before) put(u, k, v); u.commit()
                Extras.forget()
                Log.w(TAG, "move: the settings could not be written")
                return Took.FAILED
            }
            giveReceipt(ctx)
            Extras.forget()
            Log.i(TAG, "move: ${a.length()} settings taken over")
        } catch (e: NoSuchElementException) { return Took.OLD_TOO_OLD
        } catch (e: Exception) { Log.w(TAG, "move: ${e.javaClass.simpleName}"); return Took.FAILED }
        tell(ctx)
        return Took.SETTINGS
    }

    /** (new app) lets the old one know, until it has heard it */
    private fun tell(ctx: Context) {
        if (!received(ctx) || store(ctx).getBoolean(TOLD, false)) return
        try { if (ask(ctx, "done")?.getBoolean("retired") == true) store(ctx).edit().putBoolean(TOLD, true).apply() } catch (e: Exception) { Log.w(TAG, "move: the old app was not told (${e.javaClass.simpleName})") }
    }

    /** (old app) the new one has everything: this one no longer answers to links nor fills the TV's home screen */
    fun retire(ctx: Context): Boolean {
        if (!store(ctx).edit().putBoolean(MOVED, true).commit()) return false
        try { ctx.packageManager.setComponentEnabledSetting(ComponentName(ctx.packageName, "$NEW.Links"), PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP) } catch (_: Exception) { return false }
        Home.publish(ctx, emptyList())
        return true
    }

    /** (old app) opens the new one; false = it is not there */
    fun open(ctx: Context): Boolean {
        if (!newIsHere(ctx)) return false
        val i = ctx.packageManager.getLeanbackLaunchIntentForPackage(NEW) ?: ctx.packageManager.getLaunchIntentForPackage(NEW) ?: return false
        return try { ctx.startActivity(i); true } catch (_: Exception) { false }
    }

    /** (new app) Android asks whether to remove the old one */
    fun removeOld(ctx: Context) {
        if (!received(ctx)) return
        try { ctx.startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:$OLD"))) } catch (e: Exception) { Log.w(TAG, "can't ask to remove the old app: ${e.javaClass.simpleName}") }
    }
}

/** Only in the last version under the old id: hands the settings to the new app, whoever else asks gets nothing. */
class MoveProvider : ContentProvider() {
    override fun onCreate() = true
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val ctx = context ?: return null
        if (!BuildConfig.MOVER || !Move.isNewApp(ctx, callingPackage)) throw SecurityException("not for this app")
        return when (method) {
            "settings" -> Move.pack(ctx)
            "done" -> Bundle().apply { putBoolean("retired", Move.retire(ctx)) }
            else -> null
        }
    }
    override fun query(u: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?) = null
    override fun getType(u: Uri): String? = null
    override fun insert(u: Uri, v: ContentValues?): Uri? = null
    override fun delete(u: Uri, s: String?, a: Array<String>?) = 0
    override fun update(u: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0
}
