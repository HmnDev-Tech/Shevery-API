package com.hamondev.shevery.api.flow

import android.os.Looper
import com.hamondev.shevery.api.SheveryPrivilege
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [24, 34, 37])
@LooperMode(LooperMode.Mode.PAUSED)
class SheveryFlowTest {
    private fun observerCount(): Int {
        val field = SheveryPrivilege::class.java.getDeclaredField("observers")
        field.isAccessible = true
        return (field.get(null) as Set<*>).size
    }

    @Test
    fun firstReceivesCurrentStateThenUnsubscribes() = runBlocking {
        val initial = observerCount()
        val next = async(Dispatchers.Unconfined) { connectionEvents().first() }
        assertEquals(initial + 1, observerCount())
        shadowOf(Looper.getMainLooper()).idle()
        assertSame(SheveryPrivilege.snapshot(), withTimeout(2_000) { next.await() })
        assertEquals(initial, observerCount())
    }

    @Test
    fun cancellingScopeReleasesObserverBeforeStickyDelivery() = runBlocking {
        val initial = observerCount()
        val job = SupervisorJob()
        val state = CoroutineScope(job + Dispatchers.Unconfined).connectionState()
        assertSame(SheveryPrivilege.snapshot(), state.value)
        assertEquals(initial + 1, observerCount())
        job.cancelAndJoin()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(initial, observerCount())
    }

    @Test
    fun missingServerTimesOutAndReleasesObserver() {
        val context = RuntimeEnvironment.getApplication()
        val initial = observerCount()
        assertThrows(ConnectionTimeoutException::class.java) {
            runBlocking { context.awaitReady(100) }
        }
        assertEquals(initial, observerCount())
    }

    @Test
    fun invalidDeadlineDoesNotStartConnection() {
        val initial = SheveryPrivilege.snapshot()
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { RuntimeEnvironment.getApplication().awaitReady(0) }
        }
        assertSame(initial, SheveryPrivilege.snapshot())
    }
}
