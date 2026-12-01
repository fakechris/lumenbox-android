package com.lumenopen.lumenbox.session

import kotlinx.coroutines.CancellationException

suspend fun <T> handlePendingOAuthCallback(
    callbackUri: String,
    onConsumed: () -> Unit,
    handle: suspend (String) -> T,
): Result<T> {
    val result = try {
        Result.success(handle(callbackUri))
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Throwable) {
        Result.failure(failure)
    }
    onConsumed()
    return result
}
