package io.github.android_tv_pack.aurus

import android.graphics.Color
import android.text.InputType
import io.github.android_tv_pack.aurus.core.Guide
import io.github.android_tv_pack.aurus.core.M3u

/**
 * What the app does beside playing channels: its colours and text size, the PIN lock for groups, reminders, and the
 * way to [MultiView]. What it may ask of the app is [ExtrasHost].
 */
object Extras {

    private var host: ExtrasHost? = null
    private const val SEP = "\u001F"
    private const val LINE = "\u001E"

    // ---------------------------------------------------------------- the look

    private class Theme(val name: String, val color: Int)
    private val themes = listOf(
        Theme("Aurus cyan", 0),
        Theme("Gold", Color.rgb(232, 190, 108)),
        Theme("Amber", Color.rgb(238, 162, 100)),
        Theme("Coral", Color.rgb(236, 138, 132)),
        Theme("Violet", Color.rgb(178, 162, 238)),
        Theme("Green", Color.rgb(116, 206, 158)),
        Theme("White", Color.rgb(222, 226, 234)))
    private fun num(prefs: Prefs, k: String, count: Int) = (prefs.extraGet(k).toIntOrNull() ?: 0).coerceIn(0, count - 1)

    fun accent(prefs: Prefs): Int = themes[num(prefs, "theme", themes.size)].color

    private val sizes = listOf("Usual" to 1f, "Larger" to 1.12f, "Largest" to 1.24f)
    fun textScale(prefs: Prefs): Float = sizes[num(prefs, "text", sizes.size)].second
    fun compact(prefs: Prefs): Boolean = prefs.extraGet("compact") == "1"

    // ---------------------------------------------------------------- the lock

    /** the lock is lifted until the app is left */
    private var open = false
    private var lockedIs: Set<String>? = null
    private fun locked(prefs: Prefs): Set<String> = lockedIs ?: prefs.extraGet("locked").split(SEP).filter { it.isNotEmpty() }.toSet().also { lockedIs = it }
    private fun setLocked(prefs: Prefs, s: Set<String>) { prefs.extraPut("locked", s.joinToString(SEP)); lockedIs = null }
    private fun sha(s: String) = java.security.MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
    private fun pinOf(pin: String) = sha("aurus-pin:$pin")
    private fun hasPin(prefs: Prefs) = prefs.extraGet("pin").isNotEmpty()

    fun hides(c: M3u.Channel): Boolean {
        val p = host?.prefs ?: return false
        return !open && hasPin(p) && c.group in locked(p)
    }

    /** [c] is in a locked group, whether or not the lock is lifted now: the TV's home screen is never given it */
    fun isLocked(c: M3u.Channel): Boolean { val p = host?.prefs ?: return false; return hasPin(p) && c.group in locked(p) }
    /** a PIN is set: what it guards does not stay on the screen when the app is left */
    fun guards(): Boolean = host?.let { hasPin(it.prefs) } == true
    fun guardsSettings(): Boolean = guards() && host?.prefs?.extraGet("lockSettings") == "1"

    private fun pinSheet(title: String, text: String, then: (String) -> Unit) {
        val h = host ?: return
        val sh = Sheet(h.ui, title, text)
        val e = sh.input("", "4 digits", InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD)
        sh.button("Cancel").button("OK", primary = true) { then(e.text.toString().trim()) }.show { h.refocus() }
    }
    private fun note(title: String, text: String) { val h = host ?: return; Sheet(h.ui, title, text).button("Close", primary = true).show { h.refocus() } }

    /** [then] runs once the PIN was given (at once, where the lock is lifted already) */
    private fun askPin(why: String, then: () -> Unit) {
        val h = host ?: return
        if (open || !hasPin(h.prefs)) { then(); return }
        pinSheet("Enter the PIN", why) { v ->
            if (pinOf(v) == h.prefs.extraGet("pin")) { open = true; then() } else note("That is not the PIN", "Nothing was changed.")
        }
    }
    private fun newPin(then: () -> Unit) {
        val h = host ?: return
        pinSheet("Choose a PIN", "Four digits. It is asked for before locked channels are shown. If it is forgotten, only clearing the app's data removes it.") { a ->
            if (a.length != 4 || !a.all { it.isDigit() }) { note("A PIN is four digits", "Nothing was changed."); return@pinSheet }
            pinSheet("The PIN once more", "To be sure of it.") { b ->
                if (a != b) note("The two were not the same", "Nothing was changed.")
                else { h.prefs.extraPut("pin", pinOf(a)); open = true; then() }
            }
        }
    }

    fun groupNote(id: String): String? { val p = host?.prefs ?: return null; return if (hasPin(p) && id in locked(p)) (if (open) "\uD83D\uDD13" else "\uD83D\uDD12") else null }

    fun groupClick(id: String): Boolean {
        val h = host ?: return false
        if (open || !hasPin(h.prefs) || id !in locked(h.prefs)) return false
        askPin("These channels are locked. With the PIN they are shown until the app is left.") { h.relist() }
        return true
    }

    fun groupHeld(id: String, name: String): Boolean {
        val h = host ?: return false
        if (h.library()?.groups?.contains(id) != true) return false
        val isLocked = id in locked(h.prefs)
        fun toggle() {
            setLocked(h.prefs, if (isLocked) locked(h.prefs) - id else locked(h.prefs) + id)
            h.relist()
            h.say(if (isLocked) "$name is no longer locked." else "$name is locked: it is shown now, and hidden once the app is left.")
        }
        Sheet(h.ui, name, if (isLocked) "This group is locked: its channels are shown only with the PIN." else "Lock this group? Its channels are then shown only with the PIN: not in the lists, not by their number, not on the home screen.")
            .button("Cancel").button(if (isLocked) "Unlock it" else "Lock it", primary = true) {
                if (hasPin(h.prefs)) askPin("To change what is locked.") { toggle() } else newPin { toggle() }
            }.show { h.refocus() }
        return true
    }

    fun settingsAsked(then: () -> Unit): Boolean {
        val p = host?.prefs ?: return false
        if (open || !hasPin(p) || p.extraGet("lockSettings") != "1") return false
        askPin("The settings are locked.") { then() }
        return true
    }

    // ---------------------------------------------------------------- reminders

    private class Reminder(val start: Long, val key: String, val channel: String, val title: String)
    private var remindersAre: List<Reminder>? = null
    private fun reminders(prefs: Prefs): List<Reminder> = remindersAre ?: prefs.extraGet("reminders").split(LINE).mapNotNull {
        val f = it.split(SEP); val t = f.getOrNull(0)?.toLongOrNull()
        if (f.size == 4 && t != null) Reminder(t, f[1], f[2], f[3]) else null
    }.also { remindersAre = it }
    private fun setReminders(prefs: Prefs, l: List<Reminder>) {
        prefs.extraPut("reminders", l.sortedBy { it.start }.joinToString(LINE) { listOf(it.start.toString(), it.key, it.channel, it.title).joinToString(SEP) })
        remindersAre = null
        handOn()
    }

    /**
     * The reminders are handed to the Aurora launcher, where it is installed: it shows them when Aurus is not the app
     * in front (Aurus itself can only remind while it is open).
     */
    private fun handOn() {
        val h = host ?: return
        try {
            val items = reminders(h.prefs).map { listOf(it.start.toString(), it.title, "on " + it.channel, Home.link(it.key)).joinToString("\t") }
            h.activity.sendBroadcast(android.content.Intent("app.hermes.aurora.REMIND").setClassName("app.hermes.aurora", "app.hermes.aurora.RemindReceiver")
                .putExtra("from", h.activity.packageName).putExtra("items", items.toTypedArray()))
        } catch (e: Exception) {}
    }
    private fun clean(s: String) = s.replace(SEP, " ").replace(LINE, " ")
    private fun hm(t: Long) = java.text.SimpleDateFormat("EEE HH:mm", java.util.Locale.getDefault()).format(java.util.Date(t))

    fun programme(key: String, channel: String, p: Guide.Prog): Boolean {
        val h = host ?: return false
        val all = reminders(h.prefs)
        val had = all.any { it.key == key && it.start == p.start }
        setReminders(h.prefs, if (had) all.filter { !(it.key == key && it.start == p.start) } else all + Reminder(p.start, key, clean(channel), clean(p.title)))
        h.say(if (had) "The reminder is taken off." else "You will be reminded when it begins.")
        return true
    }
    fun programmeMark(key: String, p: Guide.Prog): String {
        val pr = host?.prefs ?: return ""
        return if (reminders(pr).any { it.key == key && it.start == p.start }) "\uD83D\uDD14 " else ""
    }
    /** a line under the name of the channel whose programmes are listed */
    fun guideHint(): String = "OK ON A LATER ONE: REMIND ME"

    private val tick = object : Runnable {
        override fun run() {
            val h = host ?: return
            h.main.removeCallbacks(this)
            h.main.postDelayed(this, 15_000)
            val now = System.currentTimeMillis()
            val all = reminders(h.prefs)
            val due = all.filter { it.start - now <= 45_000 }
            if (due.isEmpty()) return
            setReminders(h.prefs, all - due.toSet())
            // (one that began long ago, while the app was closed, is only dropped)
            val r = due.lastOrNull { now - it.start < 10 * 60_000 } ?: return
            // (the channel it is about is the one that is on, as after the launcher's reminder: nothing to say)
            val l = h.library()
            if (l != null && h.current() in l.channels.indices && l.keyOf(h.current()) == r.key) return
            if (h.prefs.extraGet("remindSwitch") == "1") { h.watch(r.key); h.say("${r.title}\nbegins on ${r.channel}.") }
            else Sheet(h.ui, r.title, "Begins now on ${r.channel}.").button("Not now").button("Watch", primary = true) { h.watch(r.key) }.show { h.refocus() }
        }
    }

    // ---------------------------------------------------------------- the app's side

    fun start(host: ExtrasHost) { this.host = host }
    fun resume() { host?.let { it.main.removeCallbacks(tick); it.main.postDelayed(tick, 5000) }; handOn() }
    /** the settings were replaced as a whole (see [Move]): what was read from them before no longer holds, and the lock is closed */
    fun forget() { open = false; lockedIs = null; remindersAre = null }
    fun stop(redrawn: Boolean) { if (!redrawn) open = false; MultiView.close(null) }

    // ---------------------------------------------------------------- the settings

    private fun step(prefs: Prefs, k: String, count: Int, d: Int) = prefs.extraPut(k, ((num(prefs, k, count) + (if (d == 0) 1 else d) + count) % count).toString())

    /** the rows of the Interface tab */
    fun lookRows(): List<Page.Row> {
        val h = host ?: return emptyList()
        val prefs = h.prefs
        return listOf(
            Page.Row("Colour", "Of what is in focus, everywhere in the app", { themes[num(prefs, "theme", themes.size)].name }) { d -> step(prefs, "theme", themes.size, d); h.restyle() },
            Page.Row("Text size", "In the lists, the guide and the settings", { sizes[num(prefs, "text", sizes.size)].first }) { d -> step(prefs, "text", sizes.size, d); h.restyle() },
            Page.Row("Channel list", "Roomy, or one line a channel", { if (compact(prefs)) "Compact" else "Roomy" }) { prefs.extraPut("compact", if (compact(prefs)) "0" else "1"); h.restyle() }
        )
    }

    /** the rows of the Playback tab */
    fun playRows(): List<Page.Row> {
        val h = host ?: return emptyList()
        val prefs = h.prefs
        return listOf(
            Page.Row("Multi-view", "Up to four channels at once, the sound from one", { "Open" }, steps = false) { MultiView.open(h) },
            Page.Row("Pictures in multi-view", "How many channels are shown at once", { MultiView.count(prefs).toString() }) { d ->
                prefs.extraPut("tiles", (((MultiView.count(prefs) - 2 + (if (d == 0) 1 else d) + 3) % 3) + 2).toString())
            }
        )
    }

    /** the tab of the PIN and the reminders */
    fun tab(): Page.Tab? {
        val h = host ?: return null
        val prefs = h.prefs
        return Page.Tab("PIN and reminders", "A PIN keeps groups of channels, and the settings, out of reach of children. Reminders tell you when a programme you chose begins.",
            stats = { listOf("LOCKED GROUPS" to (if (hasPin(prefs)) locked(prefs).size.toString() else "No PIN yet"), "REMINDERS" to reminders(prefs).size.toString()) },
            rows = listOf(
                Page.Row("PIN", "To lock a group: hold OK on it in the channel list", { if (hasPin(prefs)) "Set  \u00B7  OK changes it" else "Not set" }, steps = false) {
                    if (!hasPin(prefs)) newPin { h.relist(); h.refocus() }
                    else Sheet(h.ui, "PIN", "Change the PIN, or take it off: without a PIN nothing is locked.").button("Close")
                        .button("Take it off") { open = false; askPin("To take the PIN off.") { prefs.extraPut("pin", ""); h.relist() } }
                        .button("Change it", primary = true) { open = false; askPin("The PIN there is now.") { newPin { h.refocus() } } }.show { h.refocus() }
                },
                Page.Row("Lock the settings", "The PIN is asked for before the settings open", { if (prefs.extraGet("lockSettings") == "1") "On" else "Off" }) {
                    if (!hasPin(prefs)) note("Set a PIN first", "The row above sets it.")
                    else askPin("To change what is locked.") { prefs.extraPut("lockSettings", if (prefs.extraGet("lockSettings") == "1") "0" else "1"); h.refocus() }
                },
                Page.Row("Locked groups", "OK on one unlocks it", { locked(prefs).size.toString() }, steps = false) {
                    if (locked(prefs).isEmpty()) note("No group is locked", "In the channel list, hold OK on a group to lock it.")
                    else askPin("To change what is locked.") {
                        val sh = Sheet(h.ui, "Locked groups", "OK on a group unlocks it.")
                        for (g in locked(prefs).sorted()) sh.item(g.replaceFirstChar { it.titlecase() }, { "Locked" }) { setLocked(prefs, locked(prefs) - g); h.relist() }
                        sh.button("Close").show { h.refocus() }
                    }
                },
                Page.Row("Reminders", "Set in a channel's programmes (Right), OK on a later one", { reminders(prefs).size.toString() }, steps = false) {
                    val all = reminders(prefs)
                    if (all.isEmpty()) note("No reminders", "While watching, press Right for the channel's programmes, then OK on one that has not begun.")
                    else {
                        val sh = Sheet(h.ui, "Reminders", "OK on one takes it off.")
                        for (r in all) sh.item(hm(r.start) + "  " + r.title, { r.channel }) { setReminders(prefs, reminders(prefs).filter { it !== r }) }
                        sh.button("Close").show { h.refocus() }
                    }
                },
                Page.Row("When a programme begins", "Ask first, or switch to it by itself", { if (prefs.extraGet("remindSwitch") == "1") "Switch" else "Ask" }) {
                    prefs.extraPut("remindSwitch", if (prefs.extraGet("remindSwitch") == "1") "0" else "1")
                }
            ))
    }
}
