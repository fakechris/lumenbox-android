package com.lumenopen.lumenbox.app.sync

import androidx.work.Operation
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * Whether WorkManager took an asking (`INV-2955`). WorkManager throws nothing for a request it
 * would not take: it says so in the asking's result, once the asking has ended. One that failed,
 * or was cancelled, was not taken. A waiting given up is given up — the asking itself goes on, and
 * its ending is told to nobody.
 */
internal suspend fun took(operation: Operation): Boolean {
    val result = operation.result
    return suspendCancellableCoroutine { waiting ->
        // Told of all the same when the waiting was given up: a continuation cancelled takes no telling,
        // and throws none (`a waiting given up is given up, and the asking goes on`).
        result.addListener(
            { waiting.resume(runCatching { result.get() }.isSuccess) },
            Executor { it.run() },
        )
    }
}

/**
 * [ask] made, and whether WorkManager took it (`INV-2955`). An asking that could not be made — WorkManager
 * would not be come by, or would not write the request down — was not taken: nothing is thrown to the
 * person for it, and [notMade] is told, to keep it where logs are kept. A waiting given up is given up.
 */
internal suspend fun carried(ask: () -> Operation, notMade: (Exception) -> Unit): Boolean = try {
    took(ask())
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (err: Exception) {
    notMade(err)
    false
}
