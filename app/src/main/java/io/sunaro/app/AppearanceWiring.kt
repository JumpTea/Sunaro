// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.appearance.AppearancePersistence
import io.sunaro.app.appearance.AppearanceRepository
import io.sunaro.app.core.store.JsonStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.serialization.KSerializer
import java.nio.file.Files

/** App-layer adapter bridging [JsonStore] to [AppearancePersistence] without coupling `appearance` to `core`. */
class JsonStoreAppearancePersistence(private val store: JsonStore) : AppearancePersistence {
    override fun <T> read(name: String, serializer: KSerializer<T>): T? = store.read(name, serializer)
    override fun <T> write(name: String, serializer: KSerializer<T>, value: T): Boolean = store.write(name, serializer, value)
    override fun existsOrBackup(name: String): Boolean {
        val file = store.fileFor(name).toPath()
        return !Files.notExists(file) || !Files.notExists(file.resolveSibling("${file.fileName}.bak"))
    }
}

fun AppearanceRepository(store: JsonStore, persistScope: CoroutineScope? = null): AppearanceRepository =
    AppearanceRepository(JsonStoreAppearancePersistence(store), persistScope)
