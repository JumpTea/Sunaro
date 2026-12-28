// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.appearance

import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json

/** Storage port keeping the `appearance` package strictly decoupled from `core`. */
interface AppearancePersistence {
    fun <T> read(name: String, serializer: KSerializer<T>): T?
    fun <T> write(name: String, serializer: KSerializer<T>, value: T): Boolean
    fun existsOrBackup(name: String): Boolean
}

internal val AppearanceJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    isLenient = false
}

internal val AppearancePrettyJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    prettyPrint = true
}
