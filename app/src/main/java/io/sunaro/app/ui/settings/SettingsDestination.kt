// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.settings

import androidx.annotation.StringRes
import io.sunaro.app.R
import java.text.Normalizer

internal enum class SettingsGroup(val label: Int) {
    LOOK(R.string.group_look), ASSISTANT(R.string.group_assistant), PHONE(R.string.group_phone)
}

private data class SearchTarget(@param:StringRes val label: Int, val terms: String)

internal enum class SettingsDestination(
    val group: SettingsGroup, @param:StringRes val title: Int, @param:StringRes val summary: Int,
    private val keywords: String, private vararg val targets: SearchTarget
) {
    AVATAR(SettingsGroup.LOOK, R.string.spirit_title, R.string.avatar_summary,
        "取名 起名 改名 名字 昵称 形象 形态 伙伴 智慧体 晨雾 流萤 solano 风灵 粒子 雾墨 水墨 本色 悬停 巡边 漫游 日冕 潮汐 光环 原生 大肥鱼",
        SearchTarget(R.string.portrait_select,
            "自定义头像 更换头像 设置头像 换照片 选择照片 伙伴头像 原生头像 默认ai头像 大肥鱼头像 solano头像"),
        SearchTarget(R.string.portrait_reset, "还原头像 恢复头像")),
    THEME(SettingsGroup.LOOK, R.string.item_theme, R.string.desc_theme, "日夜 自动 浅色 深色 暗色 夜间模式 黑暗模式 跟随系统 极简 全息 雨夜 琥珀 动态取色 预览",
        SearchTarget(R.string.launcher_title, "桌面图标 日冕图标 原版图标 应用图标 换图标 黑底白标 白底黑标 启动器 icon")),
    EFFECTS(SettingsGroup.LOOK, R.string.item_effects, R.string.desc_effects, "动画 边缘 微光 光效 位置 强度 速度 加载",
        SearchTarget(R.string.toggle_scanlines, "横纹 横线 横向扫描纹 扫描线 细横线 scanlines")),
    SPLASH(SettingsGroup.LOOK, R.string.item_splash, R.string.desc_splash, "相逢 音量 仪式 开机 图片 动图 开屏动画",
        SearchTarget(R.string.splash_meet, "相逢开屏 桃紫柔光 柔光开屏"),
        SearchTarget(R.string.splash_orbs, "双圆 双色圆环"),
        SearchTarget(R.string.splash_corona, "日冕开屏动画 日冕启动动画")),
    WALLPAPER(SettingsGroup.LOOK, R.string.item_wallpaper, R.string.desc_wallpaper, "颜色 主色 调色 恢复 动图",
        SearchTarget(R.string.section_package, "主题配置备份 主题备份 导入 导出")),
    MODEL(SettingsGroup.ASSISTANT, R.string.item_model, R.string.desc_model, "大模型 思考强度 openai 文字",
        SearchTarget(R.string.seek_sign_in, "deepseek 深度求索 一键免钥登录 一键免密钥登录 一键登录 免钥登陆 免密钥登陆"),
        SearchTarget(R.string.section_brain, "账号 帐号 账户 授权 余额 钱包"),
        SearchTarget(R.string.ds_account_leave, "退出登录 退出账号"),
        SearchTarget(R.string.section_vision_brain, "多模态 识图 看图 相册 实时视觉 flash 视觉模型"),
        SearchTarget(R.string.toggle_stream_reply, "逐字 流式 整句 sse"),
        SearchTarget(R.string.section_brain, "api key apikey 密钥 接口地址")),
    VOICE(SettingsGroup.ASSISTANT, R.string.item_voice, R.string.desc_voice, "live 说话 对讲",
        SearchTarget(R.string.label_voice_tts_vendor, "tts 语音合成 朗读 播报"),
        SearchTarget(R.string.label_voice_asr_vendor, "asr stt 听写 语音识别 麦克风"),
        SearchTarget(R.string.label_voice_preset_chips, "音色"),
        SearchTarget(R.string.toggle_voice_duplex, "全双工 实时打断 语音打断 duplex"),
        SearchTarget(R.string.voice_quick_reply, "快速接话 停顿 等待时间")),
    MEMORY(SettingsGroup.ASSISTANT, R.string.item_memory, R.string.desc_memory, "自进化 画像 梦境 dreaming 习惯 长期记忆 跨页共享 清空记忆 记忆偏好",
        SearchTarget(R.string.history_open, "语音与画面 历史画面 媒体历史 语音历史 历史录音"),
        SearchTarget(R.string.section_evolution, "护眼阈值 护眼规则 环境光 早点开启 晚点开启 lx 回滚 规则提案"),
        SearchTarget(R.string.section_memory_dream, "自动记忆整理 云端整理 本地整理 暂缓整理 记忆调度")),
    MAIL(SettingsGroup.ASSISTANT, R.string.mail_accounts, R.string.mail_settings_summary, "邮箱 邮件 QQ 163 IMAP SMTP 授权码 收件箱"),
    DIGEST(SettingsGroup.ASSISTANT, R.string.item_digest, R.string.desc_digest, "录音 通话 未接来电 通知权限 通知监听 信息中心 转录 同步 定时摘要"),
    COMFORT(SettingsGroup.PHONE, R.string.item_comfort, R.string.desc_comfort, "柔光 调暗 电量 温度 色温 暖色",
        SearchTarget(R.string.toggle_global_overlay, "跨应用 护眼蒙版 全局 叠加 悬浮窗 悬浮显示")),
    SYSTEM(SettingsGroup.PHONE, R.string.item_system, R.string.desc_system, "系统控制 媒体播放 铃声 闹钟 通知音量 免打扰 dnd",
        SearchTarget(R.string.toggle_haptics_enabled, "震动 振动 触觉 轻触反馈 触感反馈 按键反馈")),
    WORLD(SettingsGroup.PHONE, R.string.item_world, R.string.desc_world, "物理 世界 连接设备",
        SearchTarget(R.string.ha_setup_title, "ha hass home assistant homeassistant 家居中枢"),
        SearchTarget(R.string.lamp_default_pick, "选择默认灯 设置默认灯 灯光 一键开灯 一键关灯 控灯"),
        SearchTarget(R.string.world_tab_mqtt, "mqtt"),
        SearchTarget(R.string.world_tab_webhook, "webhook"),
        SearchTarget(R.string.world_tab_local, "低功耗蓝牙 蓝牙设备 bluetooth ble nfc 贴纸")),
    STATUS(SettingsGroup.PHONE, R.string.item_status, R.string.desc_status, "插件 传感器 执行器 系统权限"),
    ADVANCED(SettingsGroup.PHONE, R.string.item_advanced, R.string.desc_advanced, "shizuku 高阶 dshgo 终端 l2 包名");

    private val aliases = normalize("$keywords ${targets.joinToString(" ") { it.terms }}")

    fun matches(query: String, labels: String): Boolean = matches(searchTerms(query), labels)

    fun matches(terms: List<String>, labels: String): Boolean {
        if (terms.isEmpty()) return true
        if (terms.any { it == NO_MATCH_TERM }) return false
        val searchable = normalize(labels)
        return terms.all { it.isNotBlank() && matchesTerm(searchable, aliases, it) }
    }

    /** Prefer the most specific control over a broad match on the page name. */
    @StringRes
    fun targetLabel(terms: List<String>): Int? = terms.asSequence()
        .filter { it.length >= 2 }
        .sortedByDescending { it.length }
        .firstNotNullOfOrNull { term -> targets.firstOrNull { term in it.terms }?.label }
}

private val joiners = Regex("[._\\p{Pd}]")
private val separators = Regex("[\\s\\p{Z},、/]+")
private val keyless = Regex("免\\s*(?:api\\s*)?key")
// Treat DS as a provider only when it is a standalone token or is directly attached to a
// non-ASCII suffix (e.g. "DS账号"), leaving DSH-GO and embedded ASCII sequences unchanged.
private val deepSeekAlias = Regex("(?<![a-z0-9])(?:deep\\s*seek|深度求索|ds)(?![a-z0-9])")
private const val NO_MATCH_TERM = "\u0000"

private fun normalize(value: String) = Normalizer.normalize(value, Normalizer.Form.NFKC)
    .lowercase().let(::cleanControls).replace(joiners, "")

/** Drop invisible format/control characters and turn control separators into whitespace. */
private fun cleanControls(value: String): String {
    val out = StringBuilder(value.length)
    for (c in value) {
        when {
            c in '\u001C'..'\u001F' -> out.append(' ')
            c.isWhitespace() -> out.append(c)
            else -> {
                val type = Character.getType(c)
                if (type != Character.CONTROL.toInt() && type != Character.FORMAT.toInt()) out.append(c)
            }
        }
    }
    return out.toString()
}

private fun matchesTerm(searchable: String, aliases: String, term: String): Boolean {
    if (containsLinear(searchable, term) || containsLinear(aliases, term)) return true
    // A control separator can split an ASCII prefix from an attached non-ASCII suffix.
    var hasAscii = false
    var hasNonAscii = false
    for (c in term) {
        if (c.code < 0x80) hasAscii = true else hasNonAscii = true
        if (hasAscii && hasNonAscii) break
    }
    if (!hasAscii || !hasNonAscii) return false
    val pieces = ArrayList<String>(2)
    var start = 0
    var ascii = term[0].code < 0x80
    for (i in 1 until term.length) {
        val nextAscii = term[i].code < 0x80
        if (nextAscii != ascii) {
            pieces += term.substring(start, i)
            start = i
            ascii = nextAscii
        }
    }
    pieces += term.substring(start)
    return pieces.size > 1 && pieces.all { containsLinear(searchable, it) || containsLinear(aliases, it) }
}

/** Linear-time substring probe (KMP) so long repeated labels cannot trigger quadratic scans. */
private fun containsLinear(haystack: String, needle: String): Boolean {
    if (needle.isEmpty()) return true
    if (needle.length > haystack.length) return false
    if (needle.length == 1) return haystack.indexOf(needle[0]) >= 0
    val prefix = IntArray(needle.length)
    var k = 0
    for (i in 1 until needle.length) {
        val c = needle[i]
        while (k > 0 && needle[k] != c) k = prefix[k - 1]
        if (needle[k] == c) k++
        prefix[i] = k
    }
    var matched = 0
    for (i in haystack.indices) {
        val c = haystack[i]
        while (matched > 0 && needle[matched] != c) matched = prefix[matched - 1]
        if (needle[matched] == c) {
            matched++
            if (matched == needle.length) return true
        }
    }
    return false
}

internal fun searchTerms(query: String): List<String> {
    if (query.isBlank()) return emptyList()
    val terms = normalize(query).trim().replace(keyless, "免钥").replace(deepSeekAlias, "deepseek ")
        .split(separators).filter { it.isNotBlank() }
    // Punctuation by itself must not make every setting look like a match.
    return terms.ifEmpty { listOf(NO_MATCH_TERM) }
}
