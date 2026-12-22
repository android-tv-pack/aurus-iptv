package io.github.android_tv_pack.aurus

import android.os.Handler
import android.view.KeyEvent
import android.widget.FrameLayout
import io.github.android_tv_pack.aurus.core.Library

/** What [Extras] and [MultiView] may ask of the app. */
interface ExtrasHost {
    val activity: MainActivity
    val ui: Ui
    val prefs: Prefs
    val root: FrameLayout
    val main: Handler
    fun library(): Library?
    /** the channel that plays (its place in the playlist), -1 = none */
    fun current(): Int
    /** leaves whatever is open and plays the channel [key] */
    fun watch(key: String)
    fun say(text: String)
    /** draws the whole app anew (a change of its look); the settings open again where they stood */
    fun restyle()
    /** the focus goes back to where it was before a sheet */
    fun refocus()
    /** the favourites and the channels watched last (their places in the playlist), without those that are not shown */
    fun favourites(): List<Int>
    fun recent(): List<Int>
    /** which channels are shown has changed */
    fun relist()
    /** something other than the app's own player plays, or has stopped: the screen is kept on for it, or let go */
    fun playing(on: Boolean)
    /** the app's own playing stops ([on]) for something else to play, or may go on again */
    fun hold(on: Boolean)
    /** a plain player of its own, for another picture; whoever asks for it lets it go */
    fun player(): androidx.media3.exoplayer.ExoPlayer
    /** what a player plays the stream at [address] from */
    fun source(address: String): androidx.media3.exoplayer.source.MediaSource
}
