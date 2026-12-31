// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.surface

import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import io.sunaro.app.R
import io.sunaro.app.core.desk.DeskLaunchContract

/**
 * Registers dynamic launcher shortcuts using [DeskLaunchContract.mainIntent] so both
 * `io.sunaro.app` and `io.sunaro.app.preview` resolve the right package without static mismatch.
 */
object SunaroShortcuts {
    fun shortcutIdForTarget(target: String?): String? = when (target) {
        DeskLaunchContract.TARGET_MORNING -> "nim_morning"
        DeskLaunchContract.TARGET_AGENDA -> "nim_agenda"
        DeskLaunchContract.TARGET_NOTEBOOK -> "open_notebook"
        DeskLaunchContract.TARGET_VIDEO_CALL -> "video_call"
        else -> null
    }

    fun reportUsed(context: Context, target: String?) {
        val id = shortcutIdForTarget(target) ?: return
        runCatching { ShortcutManagerCompat.reportShortcutUsed(context, id) }
    }

    fun sync(context: Context) {
        runCatching {
            val icon = IconCompat.createWithResource(context, R.mipmap.ic_launcher)
            val shortcuts = listOf(
                shortcut(context, context.getString(R.string.shortcut_video_call), DeskLaunchContract.TARGET_VIDEO_CALL, icon),
                shortcut(context, "本机晨报", DeskLaunchContract.TARGET_MORNING, icon),
                shortcut(context, "查看待办", DeskLaunchContract.TARGET_AGENDA, icon),
                shortcut(context, "笔记本", DeskLaunchContract.TARGET_NOTEBOOK, icon)
            )
            ShortcutManagerCompat.setDynamicShortcuts(context, shortcuts)
        }
    }

    private fun shortcut(
        context: Context,
        label: String,
        target: String,
        icon: IconCompat
    ): ShortcutInfoCompat {
        val intent = DeskLaunchContract.mainIntent(context).apply {
            putExtra(DeskLaunchContract.EXTRA_OPEN_TARGET, target)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        return ShortcutInfoCompat.Builder(context, requireNotNull(shortcutIdForTarget(target)))
            .setShortLabel(label)
            .setLongLabel(label)
            .setIcon(icon)
            .setIntent(intent)
            .build()
    }
}
