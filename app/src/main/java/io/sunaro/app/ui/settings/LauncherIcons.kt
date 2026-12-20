// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.settings

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import io.sunaro.app.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal enum class LauncherIcon(
    val alias: String,
    @param:StringRes val label: Int,
    @param:DrawableRes val image: Int
) {
    CORONA("LauncherCorona", R.string.launcher_corona, R.mipmap.ic_launcher),
    BLACK("LauncherEyesBlack", R.string.launcher_black, R.mipmap.ic_launcher_black),
    WHITE("LauncherEyesWhite", R.string.launcher_white, R.mipmap.ic_launcher_white)
}

internal object LauncherIcons {
    private val lock = Mutex()

    // The package manager persists aliases across restarts and app updates.
    suspend fun update(context: Context, choice: LauncherIcon? = null): LauncherIcon? =
        withContext(Dispatchers.IO) {
            lock.withLock {
                val pm = context.packageManager
                fun component(icon: LauncherIcon) =
                    ComponentName(context, context.packageName + "." + icon.alias)

                fun current() = LauncherIcon.entries.singleOrNull { icon ->
                    when (pm.getComponentEnabledSetting(component(icon))) {
                        PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> icon == LauncherIcon.CORONA
                        PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
                        else -> false
                    }
                }

                try {
                    if (choice != null && current() != choice) {
                        val others = LauncherIcon.entries.filter { it != choice }
                        val on = PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                        val off = PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                        val flags = PackageManager.DONT_KILL_APP
                        if (Build.VERSION.SDK_INT >= 33) {
                            pm.setComponentEnabledSettings(LauncherIcon.entries.map { icon ->
                                val state = if (icon == choice) on else off
                                PackageManager.ComponentEnabledSetting(component(icon), state, flags)
                            })
                        } else {
                            // On older versions always leave a launchable component, even on failure.
                            pm.setComponentEnabledSetting(component(choice), on, flags)
                            others.forEach { pm.setComponentEnabledSetting(component(it), off, flags) }
                        }
                    }
                    current()
                } catch (_: RuntimeException) {
                    null
                }
            }
        }
}
