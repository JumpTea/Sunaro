// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.onboarding

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.core.AccessOptions
import io.sunaro.app.ui.panels.PreferenceGroup
import io.sunaro.app.ui.panels.PreferenceIcons
import io.sunaro.app.ui.panels.PreferenceToggle
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.theme.SunaroIcons

@Composable
internal fun MemoryOptions(vm: SunaroViewModel) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val a = settings.access
    fun change(f: (AccessOptions) -> AccessOptions) { vm.core.settings.update { it.copy(access = f(it.access)) } }
    PreferenceGroup(stringResource(R.string.preference_memory_context)) {
        PreferenceToggle(PreferenceIcons.Memory, stringResource(R.string.setup_mem), a.useMemory,
            { v -> change { it.copy(useMemory = v) } }, stringResource(R.string.setup_mem_desc))
        if (a.useMemory) {
            val pages = mapOf(
                "MAIN" to (SunaroIcons.Chat to stringResource(R.string.setup_main)),
                "NOTEBOOK" to (SunaroIcons.Note to stringResource(R.string.setup_notes)),
                "GALLERY" to (SunaroIcons.Photo to stringResource(R.string.setup_photos))
            )
            PreferenceToggle(SunaroIcons.Link, stringResource(R.string.setup_share),
                a.sharedPages.any { it != "MAIN" && it != "WORLD" },
                { v -> change { it.copy(sharedPages = if (v) pages.keys + "WORLD" else setOf("MAIN")) } },
                stringResource(R.string.setup_share_desc))
            if (a.sharedPages - "WORLD" != setOf("MAIN")) pages.forEach { (page, option) ->
                PreferenceToggle(option.first, option.second, page in a.sharedPages, { v ->
                    change {
                        val group = if (page == "MAIN") setOf("MAIN", "WORLD") else setOf(page)
                        val next = if (v) it.sharedPages + group else it.sharedPages - group
                        it.copy(sharedPages = if (next - "WORLD" == setOf("MAIN")) setOf("MAIN") else next)
                    }
                })
            }
        }
    }
    if (!a.useMemory) return
    PreferenceGroup(stringResource(R.string.preference_memory_cloud)) {
        PreferenceToggle(PreferenceIcons.Cloud, stringResource(R.string.preference_memory_cloud_name), a.cloudDream,
            { v -> change { it.copy(cloudDream = v) } }, stringResource(R.string.setup_dream_desc))
    }
    if (a.cloudDream) AccountDreamOption(vm)
}

@Composable
internal fun CloudOptions(vm: SunaroViewModel) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val a = settings.access
    fun change(f: (AccessOptions) -> AccessOptions) { vm.core.settings.update { it.copy(access = f(it.access)) } }
    PreferenceGroup(stringResource(R.string.preference_cloud_tools)) {
        PreferenceToggle(SunaroIcons.Search, stringResource(R.string.setup_query), a.cloudNotifications,
            { v -> change { it.copy(cloudNotifications = v) } }, stringResource(R.string.setup_query_desc))
        PreferenceToggle(SunaroIcons.Bell, stringResource(R.string.setup_digest), a.cloudDigest,
            { v -> change { it.copy(cloudDigest = v) } }, stringResource(R.string.setup_digest_desc))
        PreferenceToggle(SunaroIcons.Sparkle, stringResource(R.string.setup_suggest), a.cloudProposals,
            { v -> change { it.copy(cloudProposals = v) } }, stringResource(R.string.setup_suggest_desc))
    }
}
