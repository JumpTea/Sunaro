// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.brain

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** Carries the sending decision through cold flows to the transport's actual enqueue operation. */
internal class ProfileDispatch(
    private val destination: String,
    private val authorize: (submit: () -> Unit) -> Unit
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ProfileDispatch>

    /** Only the synchronous enqueue runs under the caller's locks. A refused dispatch returns null. */
    fun <T : Any> submit(actualDestination: String?, enqueue: () -> T): T? {
        if (destination.isBlank() || destination != actualDestination) return null
        var result: T? = null
        authorize { if (result == null) result = enqueue() }
        return result
    }
}
