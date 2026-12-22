package io.github.android_tv_pack.aurus

import android.graphics.Color
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer

/** Multi-view: two to four channels on the screen at once; the one in focus is heard. */
internal object MultiView {
    private class Tile(val box: FrameLayout, val surface: SurfaceView, val name: TextView, val note: TextView, val frame: View) {
        var channel = -1
        var player: ExoPlayer? = null
    }
    private var host: ExtrasHost? = null
    private var layer: FrameLayout? = null
    private var tiles: List<Tile> = emptyList()
    private var at = 0
    private var picker: ListView? = null
    private var shown: List<Int> = emptyList()

    fun count(prefs: Prefs) = (prefs.extraGet("tiles").toIntOrNull() ?: 2).coerceIn(2, 4)

    fun open(h: ExtrasHost) {
        if (layer != null) return
        val l = h.library() ?: return
        val first = h.current()
        if (first !in l.channels.indices) return
        host = h
        h.hold(true)
        val ui = h.ui
        val n = count(h.prefs)
        val w = h.root.width; val hgt = h.root.height
        val root = FrameLayout(h.activity).apply { setBackgroundColor(Color.BLACK); isFocusable = true; isFocusableInTouchMode = true }
        val tw = w / 2; val th = tw * 9 / 16
        val top = if (n == 2) (hgt - th) / 2 else (hgt - 2 * th) / 2
        tiles = (0 until n).map { i ->
            val box = FrameLayout(h.activity)
            val sv = SurfaceView(h.activity).apply { setZOrderMediaOverlay(true); visibility = View.INVISIBLE }
            box.addView(sv, FrameLayout.LayoutParams(-1, -1))
            val note = ui.label(12f, ui.white(200), lines = 3).apply { gravity = Gravity.CENTER; setShadowLayer(ui.u(3).toFloat(), 0f, 0f, Color.BLACK) }
            box.setBackgroundColor(Color.rgb(10, 13, 22))
            box.addView(note, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER).apply { leftMargin = ui.u(20); rightMargin = ui.u(20) })
            val name = ui.label(11f, Color.WHITE, true).apply { background = ui.rounded(Color.argb(170, 6, 9, 18), ui.u(9)); setPadding(ui.u(9), ui.u(4), ui.u(9), ui.u(4)) }
            box.addView(name, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply { leftMargin = ui.u(10); bottomMargin = ui.u(10); rightMargin = ui.u(10) })
            val frame = View(h.activity).apply { background = ui.rounded(Color.TRANSPARENT, 0, maxOf(3, ui.u(2)), ui.accent) }
            box.addView(frame, FrameLayout.LayoutParams(-1, -1))
            // (three pictures: the third stands in the middle of the lower row)
            val left = if (n == 3 && i == 2) w / 4 else (i % 2) * tw
            root.addView(box, FrameLayout.LayoutParams(tw, th).apply { leftMargin = left; topMargin = top + (i / 2) * th })
            Tile(box, sv, name, note, frame)
        }
        // (the keys, said for a while: with four pictures they stand on the lower two)
        val keys = ui.label(10.5f, ui.white(220)).apply {
            text = "\u25C4 \u25BA \u25B2 \u25BC  which one is heard      OK  choose its channel      BACK  watch it alone"
            background = ui.rounded(Color.argb(190, 6, 9, 18), ui.u(11)); setPadding(ui.u(14), ui.u(5), ui.u(14), ui.u(5))
        }
        root.addView(keys, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = ui.u(12) })
        keys.animate().alpha(0f).setStartDelay(9000).setDuration(600).start()
        root.setOnKeyListener { _, k, ev -> key(k, ev) }
        h.root.addView(root, FrameLayout.LayoutParams(-1, -1))
        layer = root
        root.requestFocus()
        at = 0
        play(tiles[0], first)
        for (t in tiles.drop(1)) say(t, "OK: choose a channel")
        mark()
    }

    /** [watch]: the channel to go on with alone; null = none (the app is left) */
    fun close(watch: String?) {
        val h = host ?: return
        val root = layer ?: return
        for (t in tiles) { t.player?.release(); t.player = null }
        tiles = emptyList(); picker = null
        (root.parent as? ViewGroup)?.removeView(root)
        layer = null; host = null
        h.hold(false)
        if (watch != null) h.watch(watch)
    }

    private fun say(t: Tile, s: String) { t.note.text = s; t.note.visibility = if (s.isEmpty()) View.GONE else View.VISIBLE }

    private fun mark() {
        for ((i, t) in tiles.withIndex()) {
            t.frame.visibility = if (i == at) View.VISIBLE else View.INVISIBLE
            t.player?.volume = if (i == at) 1f else 0f
        }
    }

    private fun play(t: Tile, i: Int) {
        val h = host ?: return
        val c = h.library()?.channels?.getOrNull(i) ?: return
        t.channel = i
        t.name.text = "${i + 1}  ${c.name}"
        t.surface.visibility = View.VISIBLE
        say(t, "")
        t.player?.release()
        val p = h.player()
        t.player = p
        p.setVideoSurfaceView(t.surface)
        p.addListener(object : Player.Listener {
            private var tries = 0
            override fun onIsPlayingChanged(on: Boolean) { h.playing(tiles.any { it.player?.isPlaying == true }) }
            override fun onRenderedFirstFrame() { tries = 0; say(t, "") }
            override fun onPlayerError(e: PlaybackException) {
                if (t.player !== p) return
                android.util.Log.w("Channels", "multi-view: #${i + 1} ${e.errorCodeName}")
                val decoder = e.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED || e.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ||
                    e.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES || e.errorCode == PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED
                if (decoder) { say(t, "This device cannot show another picture of this kind at once.\nTry a channel of a smaller picture."); return }
                // a live channel that fell behind, or a slip of the network: on from what is on now, a few times
                if (tries++ < 4) { p.seekToDefaultPosition(); p.prepare() } else say(t, "This channel does not play right now.\nOK: choose another")
            }
        })
        try { p.setMediaSource(h.source(c.url)) } catch (e: Exception) { say(t, "This channel is sent in a form that cannot be shown here."); return }
        p.volume = if (tiles.indexOf(t) == at) 1f else 0f
        p.prepare()
        p.playWhenReady = true
    }

    private fun key(k: Int, ev: KeyEvent): Boolean {
        if (ev.action != KeyEvent.ACTION_DOWN) return true
        val n = tiles.size
        when (k) {
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> {
                val h = host ?: return true
                val l = h.library()
                val t = tiles.getOrNull(at)?.takeIf { it.channel >= 0 } ?: tiles.firstOrNull { it.channel >= 0 }
                close(if (l != null && t != null) l.keyOf(t.channel) else null)
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> { if (at % 2 == 1) at--; mark() }
            KeyEvent.KEYCODE_DPAD_RIGHT -> { if (at % 2 == 0 && at + 1 < n) at++; mark() }
            KeyEvent.KEYCODE_DPAD_UP -> { if (at >= 2) at = if (n == 3) 0 else at - 2; mark() }
            KeyEvent.KEYCODE_DPAD_DOWN -> { if (at < 2 && n > 2) at = minOf(at + 2, n - 1); mark() }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> if (ev.repeatCount == 0) pick()
        }
        return true
    }

    /** the list of channels, to choose the one of the picture in focus */
    private fun pick() {
        val h = host ?: return
        val root = layer ?: return
        val l = h.library() ?: return
        val ui = h.ui
        val t = tiles[at]
        // the favourites first, then the channels watched last, then all of them; the first row looks for a channel by its name
        val favs = h.favourites(); val recent = h.recent().filter { it !in favs }
        val all = l.channels.indices.filter { !Extras.hides(l.channels[it]) }
        fun rows(found: List<Int>?) = listOf(-1) + (found ?: (favs + recent + all))
        shown = rows(null)
        val adapter = object : BaseAdapter() {
            override fun getCount() = shown.size
            override fun getItem(p: Int) = shown[p]
            override fun getItemId(p: Int) = p.toLong()
            override fun getView(p: Int, old: View?, parent: ViewGroup): View {
                val row = (old as? LinearLayout) ?: LinearLayout(h.activity).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    setPadding(ui.u(10), ui.u(7), ui.u(10), ui.u(7))
                    addView(ui.label(10.5f, ui.white(120)), LinearLayout.LayoutParams(ui.u(44), -2))
                    addView(ui.label(13f, Color.WHITE, true), LinearLayout.LayoutParams(0, -2, 1f))
                    addView(ui.label(10.5f, ui.accent))
                }
                val i = shown[p]
                (row.getChildAt(0) as TextView).text = if (i < 0) "" else (i + 1).toString()
                (row.getChildAt(1) as TextView).apply { text = if (i < 0) "Search\u2026" else l.channels[i].name; setTextColor(if (i >= 0 && tiles.any { it.channel == i }) ui.accent else if (i < 0) ui.white(190) else Color.WHITE) }
                (row.getChildAt(2) as TextView).text = if (i < 0) "" else if (p <= favs.size && i in favs) "\u2605" else if (p <= favs.size + recent.size && i in recent) "recent" else ""
                return row
            }
        }
        val list = ListView(h.activity).apply {
            divider = null
            isVerticalScrollBarEnabled = false
            background = ui.rounded(Color.argb(238, 10, 14, 26), 0)
            selector = ui.rounded(ui.white(30), ui.u(10), maxOf(2, ui.u(1.5f)), ui.accent)
            setPadding(ui.u(14), ui.u(14), ui.u(14), ui.u(14)); clipToPadding = false
            this.adapter = adapter
        }
        fun done() { root.removeView(list); picker = null; root.requestFocus() }
        list.setOnItemClickListener { _, _, p, _ ->
            val i = shown[p]
            if (i >= 0) { done(); play(t, i); return@setOnItemClickListener }
            val sh = Sheet(ui, "Search", "A part of the channel's name.")
            val e = sh.input("", "Name", InputType.TYPE_CLASS_TEXT)
            sh.button("Cancel").button("Search", primary = true) {
                val q = e.text.toString().trim()
                shown = rows(if (q.isEmpty()) null else l.search(q).filter { !Extras.hides(l.channels[it]) })
                adapter.notifyDataSetChanged()
                list.setSelection(if (shown.size > 1) 1 else 0)
            }.show { list.requestFocus() }
        }
        list.setOnKeyListener { _, k, ev ->
            if (k == KeyEvent.KEYCODE_BACK || k == KeyEvent.KEYCODE_DPAD_LEFT) { if (ev.action == KeyEvent.ACTION_DOWN) done(); true }
            else k == KeyEvent.KEYCODE_DPAD_RIGHT || k == KeyEvent.KEYCODE_MENU
        }
        root.addView(list, FrameLayout.LayoutParams(ui.u(330), -1, Gravity.START))
        picker = list
        val from = if (t.channel >= 0) t.channel else tiles.firstOrNull { it.channel >= 0 }?.channel ?: 0
        list.setSelectionFromTop((if (favs.isEmpty() && recent.isEmpty()) shown.indexOf(from) else 1).coerceAtLeast(0), ui.u(if (favs.isEmpty() && recent.isEmpty()) 200 else 0))
        list.requestFocus()
    }
}
