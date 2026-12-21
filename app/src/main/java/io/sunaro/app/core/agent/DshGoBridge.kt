// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.agent

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.net.Uri
import android.util.Log
import androidx.core.net.toUri
import io.sunaro.app.core.store.CoreJson

/**
 * Production partner bridge for handing off terminal, SSH, and coding tasks to DSH-GO.
 * Supports official release/dev package candidates, user-configured package override,
 * structured `io.dshgo.action.AGENT_HANDOFF` intents, `dshgo://handoff` deep links,
 * and standard `ACTION_SEND` fallback.
 */
class DshGoBridge(
    private val context: Context,
    private val customPackageProvider: () -> String = { "" }
) : ExternalAgentBridge {

    override val id: String = "partner.dshgo"
    override val displayName: String = "DSH-GO"

    fun resolvedPackage(): String? {
        val pm = context.packageManager
        val custom = runCatching { customPackageProvider() }.getOrDefault("").trim()
        if (custom.isNotEmpty() && isPackageAvailable(pm, custom)) {
            return custom
        }
        for (candidate in KNOWN_PACKAGES) {
            if (isPackageAvailable(pm, candidate)) {
                return candidate
            }
        }
        resolveIntentPackage(pm, Intent(ACTION_DSH_HANDOFF))?.let { return it }
        resolveIntentPackage(pm, Intent(Intent.ACTION_VIEW, "dshgo://handoff".toUri()))?.let { return it }

        return null
    }

    private fun isPackageAvailable(pm: PackageManager, pkg: String): Boolean {
        if (pm.getLaunchIntentForPackage(pkg) != null) return true
        val deepLink = Intent(Intent.ACTION_VIEW, "dshgo://handoff".toUri()).setPackage(pkg)
        return pm.queryIntentActivities(deepLink, PackageManager.MATCH_DEFAULT_ONLY).isNotEmpty()
    }

    private fun resolveIntentPackage(pm: PackageManager, intent: Intent): String? {
        val candidates = pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
            .mapNotNull { it.activityInfo?.packageName?.takeIf { name -> name.isNotBlank() } }
            .filter { it !in SYSTEM_CHOOSER_PACKAGES && it != context.packageName }
            .distinct()
        if (candidates.isEmpty()) return null
        for (known in KNOWN_PACKAGES) {
            if (known in candidates) return known
        }
        return candidates.firstOrNull { !it.endsWith(".run") } ?: candidates.first()
    }

    override fun isInstalled(): Boolean = resolvedPackage() != null

    override suspend fun handoff(task: AgentTask): HandoffResult {
        val targetPkg = resolvedPackage() ?: return HandoffResult.NotInstalled(displayName)
        val payload = CoreJson.encodeToString(AgentTask.serializer(), task)
        val pm = context.packageManager

        // 1. Dedicated structured agent handoff action
        val dedicated = Intent(ACTION_DSH_HANDOFF).apply {
            setPackage(targetPkg)
            putExtra(Intent.EXTRA_TEXT, task.prompt)
            putExtra(EXTRA_AGENT_TASK, payload)
            putExtra(EXTRA_TASK_KIND, task.kind.name)
            putExtra(EXTRA_SOURCE_PACKAGE, context.packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (pm.resolveActivity(dedicated, 0) != null) {
            val ok = runCatching { context.startActivity(dedicated); true }.getOrDefault(false)
            if (ok) return HandoffResult.Delivered(displayName)
        }

        // 2. Deep-link URI handoff
        val deepUri = "dshgo://handoff".toUri().buildUpon()
            .appendQueryParameter("kind", task.kind.name)
            .appendQueryParameter("prompt", task.prompt)
            .appendQueryParameter("source", context.packageName)
            .build()
        val deepLink = Intent(Intent.ACTION_VIEW, deepUri).apply {
            setPackage(targetPkg)
            putExtra(EXTRA_AGENT_TASK, payload)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (pm.resolveActivity(deepLink, 0) != null) {
            val ok = runCatching { context.startActivity(deepLink); true }.getOrDefault(false)
            if (ok) return HandoffResult.Delivered(displayName)
        }

        // 3. Universal ACTION_SEND fallback
        return runCatching {
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                setPackage(targetPkg)
                putExtra(Intent.EXTRA_TEXT, task.prompt)
                putExtra(EXTRA_AGENT_TASK, payload)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(sendIntent)
            HandoffResult.Delivered(displayName)
        }.getOrElse { err ->
            HandoffResult.Failed(err.message ?: "无法唤醒 $displayName")
        }
    }

    fun launchPartner(): Boolean {
        val pkg = resolvedPackage() ?: run {
            Log.w(TAG, "launchPartner: no DSH-GO package resolved")
            return false
        }
        val pm = context.packageManager
        val launch = pm.getLaunchIntentForPackage(pkg)
        if (launch != null) {
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val launched = runCatching {
                context.startActivity(launch)
                true
            }.onFailure {
                Log.w(TAG, "Partner launch failed")
            }.getOrDefault(false)
            if (launched) return true
        }

        val fallback = Intent(Intent.ACTION_VIEW, "dshgo://".toUri())
            .setPackage(pkg)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (pm.queryIntentActivities(fallback, PackageManager.MATCH_DEFAULT_ONLY).isNotEmpty()) {
            return runCatching {
                context.startActivity(fallback)
                true
            }.onFailure {
                Log.w(TAG, "Partner deep-link fallback failed")
            }.getOrDefault(false)
        }
        Log.w(TAG, "Partner has no launchable activity or deep-link")
        return false
    }

    fun openGitHub(): Boolean {
        val intent = Intent(Intent.ACTION_VIEW, GITHUB_URL.toUri()).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            true
        }.onFailure {
            Log.w(TAG, "Partner repository could not be opened")
        }.getOrDefault(false)
    }

    fun loadPartnerIcon(): Drawable? {
        val pkg = resolvedPackage() ?: return null
        return runCatching { context.packageManager.getApplicationIcon(pkg) }.getOrNull()
    }

    companion object {
        private const val TAG = "DshGoBridge"
        const val GITHUB_URL: String = "https://github.com/ccch1mneyyy/dsh-Go"

        private val SYSTEM_CHOOSER_PACKAGES: Set<String> = setOf(
            "android",
            "com.android.intentresolver",
            "com.android.internal.app",
            "com.miui.resolver"
        )

        val KNOWN_PACKAGES: List<String> = listOf(
            "io.github.ccch1mneyyy.dsh_app",
            "io.github.ccch1mneyyy.dsh_app.run",
            "com.dsh.go",
            "io.dshgo.app",
            "dev.dshgo.app",
            "com.dshgo.terminal",
            "org.dshgo.app"
        )
        const val ACTION_DSH_HANDOFF: String = "io.dshgo.action.AGENT_HANDOFF"
        const val EXTRA_AGENT_TASK: String = "io.sunaro.extra.AGENT_TASK"
        const val EXTRA_TASK_KIND: String = "io.sunaro.extra.TASK_KIND"
        const val EXTRA_SOURCE_PACKAGE: String = "io.sunaro.extra.SOURCE_PACKAGE"
    }
}
