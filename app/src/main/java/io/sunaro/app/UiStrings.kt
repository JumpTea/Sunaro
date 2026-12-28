// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import android.content.res.Resources
import androidx.annotation.StringRes
import java.util.ServiceLoader

/** Strings for event handlers and UI controllers that outlive a composition. */
internal fun interface UiStrings {
    fun get(@StringRes id: Int): String

    companion object {
        @Volatile private var applicationResources: Resources? = null

        fun initialize(resources: Resources) {
            applicationResources = resources
        }

        // Plain JVM tests have no Android Application. The test source set supplies the XML reader.
        private val host by lazy { ServiceLoader.load(UiStrings::class.java).first() }

        fun resolve(@StringRes id: Int) = applicationResources?.getString(id) ?: host.get(id)
    }
}

internal fun uiString(@StringRes id: Int) = UiStrings.resolve(id)

internal fun uiString(@StringRes id: Int, vararg args: Any?) = UiStrings.resolve(id).format(*args)
