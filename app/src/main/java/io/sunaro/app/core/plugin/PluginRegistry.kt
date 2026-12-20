// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.plugin

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class PluginRegistry(private val plugins: List<SunaroPlugin>) {

    private val _statuses = MutableStateFlow(
        plugins.map { PluginStatus(it.descriptor, running = false) }
    )
    val statuses: StateFlow<List<PluginStatus>> = _statuses.asStateFlow()

    fun collectDefaultRules() = plugins.flatMap { plugin ->
        runCatching { plugin.defaultRules() }.getOrDefault(emptyList())
    }

    suspend fun startAll(ctx: PluginContext) {
        val next = plugins.map { plugin ->
            try {
                plugin.start(ctx)
                PluginStatus(plugin.descriptor, running = true)
            } catch (e: CancellationException) {
                throw e
            } catch (err: Throwable) {
                PluginStatus(plugin.descriptor, running = false, error = err.message ?: "启动失败")
            }
        }
        _statuses.value = next
    }

    fun stopAll() {
        val next = plugins.map { plugin ->
            runCatching { plugin.stop() }
            PluginStatus(plugin.descriptor, running = false)
        }
        _statuses.value = next
    }
}
