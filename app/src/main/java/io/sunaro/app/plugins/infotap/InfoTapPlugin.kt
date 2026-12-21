// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.plugins.infotap

import io.sunaro.app.plugins.infotap.NotificationTapService
import io.sunaro.app.core.actuator.CapabilityTier
import io.sunaro.app.core.digest.InfoItem
import io.sunaro.app.core.digest.InfoSource
import io.sunaro.app.core.digest.InfoSourceKind
import io.sunaro.app.core.plugin.SunaroPlugin
import io.sunaro.app.core.plugin.PluginCategory
import io.sunaro.app.core.plugin.PluginContext
import io.sunaro.app.core.plugin.PluginDescriptor

class InfoTapPlugin : SunaroPlugin {

    private var started: Boolean = false

    override val descriptor: PluginDescriptor = PluginDescriptor(
        id = "plugin.l1.infotap",
        title = "全域信息神经采集器",
        summary = "按需采集系统通知、通话记录元数据与用户授权录音目录摘要，同步至桌面视窗",
        tier = CapabilityTier.L1_STANDARD,
        category = PluginCategory.INFORMATION
    )

    override suspend fun start(ctx: PluginContext) {
        if (started) return
        ctx.infoSources.register(object : InfoSource {
            override val kind: InfoSourceKind = InfoSourceKind.NOTIFICATION
            override suspend fun pull(since: Long): List<InfoItem> {
                NotificationTapService.syncActiveNotifications()
                return emptyList()
            }
        })
        ctx.infoSources.register(CallLogSource(ctx.app))
        ctx.infoSources.register(
            LocalFolderTranscriptSource(
                context = ctx.app,
                settingsRepo = ctx.settings,
                secrets = ctx.secrets,
                store = ctx.store,
                bus = ctx.bus
            )
        )
        started = true
    }

    override fun stop() {
        started = false
    }
}
