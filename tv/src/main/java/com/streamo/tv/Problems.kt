package com.streamo.tv

import com.streamo.app.isNetworkError
import com.streamo.app.ui.friendlyError
import kotlinx.coroutines.TimeoutCancellationException
import java.net.SocketException

/** Turns errors into something a person on the couch can act on. */
object Problems {
    const val OFFLINE = "No internet connection"
    const val SLOW = "This is taking too long. The internet may be slow right now"
    const val WRONG_CLOCK = "The TV's clock is wrong, so nothing can load. It usually corrects itself within a minute."
    const val CANT_PLAY = "This video can't be played on this TV"

    /** Boxes without a battery clock start years in the past, and then no secure website will load. */
    private const val OLDEST_REAL_DATE = 1_796_083_200_000 // 1 December 2026

    fun explain(e: Throwable, online: Boolean, now: Long = System.currentTimeMillis()): String = when {
        now < OLDEST_REAL_DATE -> WRONG_CLOCK
        e is TimeoutCancellationException -> SLOW
        !online || isNetwork(e) -> OFFLINE
        e is IllegalStateException && e.message.orEmpty().contains("this TV") -> CANT_PLAY
        else -> friendlyError(e).removeSuffix(".")
    }

    fun isNetwork(e: Throwable): Boolean =
        generateSequence(e) { it.cause.takeIf { c -> c !== it } }.take(8).any { isNetworkError(it) || it is SocketException }
}
