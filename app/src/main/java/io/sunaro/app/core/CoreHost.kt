// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core

import android.content.Context

interface CoreHost {
    val core: EmanatorCore
}

fun Context.emanator(): EmanatorCore {
    val app = applicationContext
    check(app is CoreHost) { "Application must implement CoreHost" }
    return app.core
}
