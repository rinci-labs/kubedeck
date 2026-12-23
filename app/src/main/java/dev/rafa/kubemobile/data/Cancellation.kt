package dev.rafa.kubemobile.data

import kotlinx.coroutines.CancellationException

/**
 * [runCatching] for work that can be cancelled. A load that was replaced by a newer one must end
 * quietly: caught as a failure, its cancellation would be shown as an error over the newer result.
 */
inline fun <T> runCatchingCancellable(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (failure: Throwable) {
    Result.failure(failure)
}
