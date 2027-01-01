// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.island

import androidx.compose.runtime.Composable
import io.sunaro.app.core.surface.IslandCommand
import io.sunaro.app.core.surface.LiveIslandSnapshot

@Composable
internal fun SunaroDynamicIsland(
    dynamicIslandEnabled: Boolean,
    snapshot: LiveIslandSnapshot,
    onCommand: (IslandCommand) -> Unit
) = Unit
