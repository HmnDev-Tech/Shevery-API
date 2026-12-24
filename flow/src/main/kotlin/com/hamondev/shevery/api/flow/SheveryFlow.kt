@file:JvmName("SheveryFlow")

package com.hamondev.shevery.api.flow

import android.content.Context
import com.hamondev.shevery.api.SheveryPrivilege
import com.hamondev.shevery.api.SheveryPrivilege.Snapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Observes the current session and subsequent connection and permission changes.
 * Each collector registers one observer and releases it on cancellation. Slow collectors
 * skip intermediate states. Collect with repeatOnLifecycle for a screen-bound subscription.
 */
public fun connectionEvents(): Flow<Snapshot> = callbackFlow<Snapshot> {
    val subscription = SheveryPrivilege.observe { trySend(it) }
    awaitClose { subscription.close() }
}.conflate()

/**
 * Shares a single observer until this scope is cancelled. Call once in a viewModelScope
 * or lifecycleScope. The last value is informational and cannot authorize a request.
 */
public fun CoroutineScope.connectionState(): StateFlow<Snapshot> =
    connectionEvents().stateIn(this, SharingStarted.Eagerly, SheveryPrivilege.snapshot())

/**
 * Requests one asynchronous connection and waits for a completed handshake. The returned
 * state can be PERMISSION_REQUIRED. Cancellation stops only this wait and leaves the shared
 * transport running. This function never requests permission or replays a command.
 *
 * @throws ConnectionTimeoutException when [timeoutMillis] elapses before a ready snapshot.
 * @throws IllegalArgumentException if [timeoutMillis] is not positive.
 */
public suspend fun Context.awaitReady(timeoutMillis: Long = 10_000): Snapshot {
    require(timeoutMillis > 0) { "timeoutMillis must be positive" }
    return withTimeoutOrNull(timeoutMillis) {
        SheveryPrivilege.connectAsync(this@awaitReady)
        connectionEvents().first { it.isReady && it === SheveryPrivilege.snapshot() }
    } ?: throw ConnectionTimeoutException(timeoutMillis)
}
