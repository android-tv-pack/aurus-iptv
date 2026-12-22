package io.github.android_tv_pack.aurus.core

import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Work of which only the latest counts, done by one thread: what is asked for while something is under way waits for that to
 * end (which it does soon, once it sees it is no longer wanted), and what was overtaken while it waited is never begun.
 */
class OneAtATime(name: String) {
    private val asked = AtomicInteger()
    private val thread = Executors.newSingleThreadExecutor { r -> Thread(r, name).apply { isDaemon = true } }

    /** [work] is given a check that says whether it is still wanted */
    fun ask(work: (wanted: () -> Boolean) -> Unit) {
        val n = asked.incrementAndGet()
        thread.execute { if (n == asked.get()) work { n == asked.get() } }
    }

    /** whatever was asked for is no longer wanted */
    fun drop() { asked.incrementAndGet() }
}
