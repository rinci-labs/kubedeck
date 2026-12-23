package dev.rafa.kubemobile.ui.detail

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch

/**
 * Groups a fast stream into batches, at most one every [intervalMillis], so a screen that shows a
 * log or a terminal updates a few times a second instead of once per line.
 *
 * The first value after a quiet spell is passed on at once, so a slow stream is not delayed.
 * Nothing is dropped: up to [capacity] values wait for the next batch, and beyond that the source
 * is held back until the collector has caught up. A source that fails still delivers what it
 * produced first, then the failure.
 */
internal fun <T : Any> Flow<T>.batched(intervalMillis: Long, capacity: Int): Flow<List<T>> = channelFlow {
    val pending = Channel<T>(capacity)
    launch {
        try {
            this@batched.collect { pending.send(it) }
            pending.close()
        } catch (failure: Throwable) {
            // Handing the failure over through the channel, rather than letting it end this scope,
            // is what keeps it behind the values that arrived before it.
            pending.close(failure)
        }
    }
    for (first in pending) {
        val batch = ArrayList<T>()
        batch += first
        while (true) batch += pending.tryReceive().getOrNull() ?: break
        send(batch)
        delay(intervalMillis)
    }
}
