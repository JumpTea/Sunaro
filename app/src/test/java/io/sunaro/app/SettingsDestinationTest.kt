// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.ui.settings.SettingsDestination
import io.sunaro.app.ui.settings.searchTerms
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsDestinationTest {
    @Test fun mailboxSearchOpensAccountManagement() {
        for (query in listOf("QQ 邮箱", "163", "IMAP", "收件箱", "邮件 授权码")) {
            assertTrue(query, SettingsDestination.MAIL.matches(searchTerms(query), ""))
        }
    }

    @Test fun commonKeylessLoginNamesLeadToTheActualBrowserButton() {
        listOf("深度求索", "DS", "登录", "免钥", "免密钥", "免 Key", "免 API Key 登录",
            "DS一键免钥登录", "DeepSeek免密钥登录", "深度求索 登录", "ＤＳ　免Ｋｅｙ").forEach { query ->
            val terms = searchTerms(query)
            val pages = SettingsDestination.entries.filter { it.matches(terms, "") }
            assertEquals(query, listOf(SettingsDestination.MODEL), pages)
            assertEquals(query, R.string.seek_sign_in, SettingsDestination.MODEL.targetLabel(terms))
        }
        assertEquals(R.string.ds_account_leave, SettingsDestination.MODEL.targetLabel(searchTerms("退出登录")))
        assertEquals(R.string.section_brain, SettingsDestination.MODEL.targetLabel(searchTerms("API key")))
    }

    @Test fun canFindCardsAndLightsAndNeverSuggestRetiredSettings() {
        val examples = listOf(
            Triple("头像", SettingsDestination.AVATAR, R.string.portrait_select),
            Triple("大肥鱼头像", SettingsDestination.AVATAR, R.string.portrait_select),
            Triple("默认 AI 头像", SettingsDestination.AVATAR, R.string.portrait_select),
            Triple("自定义头像", SettingsDestination.AVATAR, R.string.portrait_select),
            Triple("还原头像", SettingsDestination.AVATAR, R.string.portrait_reset),
            Triple("开灯", SettingsDestination.WORLD, R.string.lamp_default_pick),
            Triple("默认灯", SettingsDestination.WORLD, R.string.lamp_default_pick),
            Triple("灯光", SettingsDestination.WORLD, R.string.lamp_default_pick)
        )
        examples.forEach { (query, destination, label) ->
            val terms = searchTerms(query)
            assertEquals(query, listOf(destination), SettingsDestination.entries.filter { it.matches(terms, "") })
            assertEquals(query, label, destination.targetLabel(terms))
        }
        for (term in listOf("日冕", "开屏音乐", "桌面图标", "感知与权限", "电量", "护眼", "eye comfort")) {
            assertTrue(term, SettingsDestination.entries.none { it.matches(term, "") })
        }
        assertTrue(SettingsDestination.AVATAR.matches("角色卡", ""))
        assertTrue(SettingsDestination.THEME.matches("暖调黑白", ""))
        assertEquals(R.string.toggle_meet_opening, SettingsDestination.THEME.targetLabel(searchTerms("开屏动画")))
        assertTrue(SettingsDestination.WORLD.matches("智能家居", ""))
    }

    @Test
    fun searchCombinesDisplayTextAndAliases() {
        assertTrue(SettingsDestination.THEME.matches("暮色", "暮色、晨光与系统外观"))
        assertTrue(SettingsDestination.EFFECTS.matches("横纹", "画面效果"))
        assertTrue(SettingsDestination.VOICE.matches("  TTS  语音 ", "实时语音"))
        assertTrue(SettingsDestination.ADVANCED.matches("DSH-GO", "搭档与扩展"))
        assertFalse(SettingsDestination.LIVE_ACTIVITY.matches("TTS", "实时活动与悬浮球"))
    }

    @Test fun commonFormsOfTechnicalTermsAndFullWidthInputFindOnlyTheRightPage() {
        val samples = mapOf(
            "Ｔ．Ｔ．Ｓ" to SettingsDestination.VOICE,
            "A_S_R" to SettingsDestination.VOICE,
            "API–Key" to SettingsDestination.MODEL,
            "DSH‐GO" to SettingsDestination.ADVANCED,
            "ＨＡ" to SettingsDestination.WORLD,
            "HomeAssistant" to SettingsDestination.WORLD,
            "Home　Assistant" to SettingsDestination.WORLD,
            "蓝牙 / NFC" to SettingsDestination.WORLD
        )
        samples.forEach { (query, destination) ->
            assertEquals(query, listOf(destination), SettingsDestination.entries.filter { it.matches(query, "") })
        }
    }

    @Test fun aSearchExplainsWhichControlToLookFor() {
        assertEquals(R.string.toggle_scanlines, SettingsDestination.EFFECTS.targetLabel(searchTerms("横纹")))
        assertEquals(R.string.toggle_haptics_enabled, SettingsDestination.SYSTEM.targetLabel(searchTerms("轻触反馈")))
        assertEquals(R.string.voice_quick_reply, SettingsDestination.VOICE.targetLabel(searchTerms("快速接话")))
        assertEquals(R.string.history_open, SettingsDestination.MEMORY.targetLabel(searchTerms("历史画面")))
        assertEquals(R.string.section_evolution, SettingsDestination.MEMORY.targetLabel(searchTerms("规则提案")))
        val live = SettingsDestination.LIVE_ACTIVITY
        assertEquals(R.string.settings_global_floating_orb_enabled, live.targetLabel(searchTerms("悬浮球")))
        assertEquals(R.string.settings_dynamic_island_enabled, live.targetLabel(searchTerms("灵动岛")))
        assertEquals(R.string.settings_assistant_open, live.targetLabel(searchTerms("digital assistant")))
        assertTrue(live.matches("floating orb", ""))
        assertTrue(SettingsDestination.MEMORY.matches("规则提案", "记忆与规则"))
        assertFalse(SettingsDestination.LIVE_ACTIVITY.matches("规则提案", "实时活动与悬浮球"))
    }

    @Test fun whitespaceResetsSearchWhilePunctuationAndUnrelatedTermsDoNotMatchEverything() {
        assertTrue(SettingsDestination.entries.all { it.matches("  \t　", "") })
        assertTrue(SettingsDestination.entries.none { it.matches("—", "") })
        assertTrue(SettingsDestination.entries.none { it.matches("TTS　MQTT", "") })
        assertTrue(SettingsDestination.VOICE.matches("TTS\t实时", "实时语音"))
        assertFalse(SettingsDestination.VOICE.matches("TTS\t通知", "实时语音"))
    }
}
