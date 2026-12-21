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
        try {
            plugin.defaultRules()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            emptyList()
        }
    }

    suspend fun startAll(ctx: PluginContext) {
        val next = plugins.map { PluginStatus(it.descriptor, running = false) }.toMutableList()
        _statuses.value = next.toList()
        try {
            for (index in plugins.indices) {
                val plugin = plugins[index]
                try {
                    plugin.start(ctx)
                    next[index] = PluginStatus(plugin.descriptor, running = true)
                } catch (e: CancellationException) {
                    _statuses.value = next.toList()
                    throw e
                } catch (err: Throwable) {
                    next[index] = PluginStatus(plugin.descriptor, running = false, error = err.message ?: "启动失败")
                }
                _statuses.value = next.toList()
            }
        } finally {
            _statuses.value = next.toList()
        }
    }

    fun stopAll() {
        var cancellation: CancellationException? = null
        val next = plugins.map { plugin ->
            try {
                plugin.stop()
            } catch (e: CancellationException) {
                if (cancellation == null) cancellation = e
            } catch (_: Throwable) {
                // Keep stopping remaining plugins; status is cleared below.
            }
            PluginStatus(plugin.descriptor, running = false)
        }
        _statuses.value = next
        cancellation?.let { throw it }
    }
}
