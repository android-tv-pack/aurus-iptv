package io.github.android_tv_pack.aurus

import io.github.android_tv_pack.aurus.core.OneAtATime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class OneAtATimeTest {
    @Test fun aSlowReadingHoldsUpTheNextAndOnlyTheLatestIsDone() {
        val one = OneAtATime("test")
        val now = AtomicInteger(); val most = AtomicInteger()
        val done = java.util.Collections.synchronizedList(ArrayList<String>())
        val begun = CountDownLatch(1); val go = CountDownLatch(1); val end = CountDownLatch(1)
        fun run(name: String, body: (() -> Boolean) -> Unit) = one.ask { wanted ->
            val n = now.incrementAndGet(); most.updateAndGet { maxOf(it, n) }
            body(wanted); done.add(name + (if (wanted()) "" else " overtaken")); now.decrementAndGet()
        }
        run("first") { begun.countDown(); go.await(5, TimeUnit.SECONDS) }          // (stands still in its read)
        assertTrue(begun.await(5, TimeUnit.SECONDS))
        for (i in 2..20) run("$i") {}
        run("last") { end.countDown() }
        Thread.sleep(50)
        assertEquals(1, now.get())
        go.countDown()
        assertTrue(end.await(5, TimeUnit.SECONDS))
        Thread.sleep(50)
        assertEquals(1, most.get())
        assertEquals(listOf("first overtaken", "last"), done.toList())
    }

    @Test fun whatWasDroppedIsNotBegun() {
        val one = OneAtATime("test")
        val begun = CountDownLatch(1); val go = CountDownLatch(1); val ran = AtomicInteger()
        one.ask { begun.countDown(); go.await(5, TimeUnit.SECONDS) }
        assertTrue(begun.await(5, TimeUnit.SECONDS))
        one.ask { ran.incrementAndGet() }
        one.drop(); go.countDown(); Thread.sleep(100)
        assertEquals(0, ran.get())
    }
}
