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

    @Test fun avatarsLightsAndOptionalSplashAreSearchableBeforeTheyAreSelected() {
        val examples = listOf(
            Triple("日冕图标", SettingsDestination.THEME, R.string.launcher_title),
            Triple("桌面图标", SettingsDestination.THEME, R.string.launcher_title),
            Triple("白底黑标", SettingsDestination.THEME, R.string.launcher_title),
            Triple("头像", SettingsDestination.AVATAR, R.string.portrait_select),
            Triple("大肥鱼头像", SettingsDestination.AVATAR, R.string.portrait_select),
            Triple("默认 AI 头像", SettingsDestination.AVATAR, R.string.portrait_select),
            Triple("自定义头像", SettingsDestination.AVATAR, R.string.portrait_select),
            Triple("还原头像", SettingsDestination.AVATAR, R.string.portrait_reset),
            Triple("相逢开屏", SettingsDestination.SPLASH, R.string.splash_meet),
            Triple("双圆", SettingsDestination.SPLASH, R.string.splash_orbs),
            Triple("日冕开屏", SettingsDestination.SPLASH, R.string.splash_corona),
            Triple("开灯", SettingsDestination.WORLD, R.string.lamp_default_pick),
            Triple("默认灯", SettingsDestination.WORLD, R.string.lamp_default_pick),
            Triple("灯光", SettingsDestination.WORLD, R.string.lamp_default_pick)
        )
        examples.forEach { (query, destination, label) ->
            val terms = searchTerms(query)
            assertEquals(query, listOf(destination), SettingsDestination.entries.filter { it.matches(terms, "") })
            assertEquals(query, label, destination.targetLabel(terms))
        }
        assertTrue(SettingsDestination.SPLASH.matches("日冕", "相逢"))
        assertTrue(SettingsDestination.AVATAR.matches("日冕", "晨雾"))
    }

    @Test
    fun searchCombinesDisplayTextAndAliases() {
        assertTrue(SettingsDestination.THEME.matches("暮色", "暮色、晨光与系统外观"))
        assertTrue(SettingsDestination.EFFECTS.matches("横纹", "画面效果"))
        assertTrue(SettingsDestination.VOICE.matches("  TTS  语音 ", "实时语音"))
        assertTrue(SettingsDestination.ADVANCED.matches("DSH-GO", "搭档与扩展"))
        assertFalse(SettingsDestination.COMFORT.matches("TTS", "护眼与显示"))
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
        assertEquals(R.string.section_evolution, SettingsDestination.MEMORY.targetLabel(searchTerms("护眼阈值")))
        assertEquals(R.string.toggle_global_overlay, SettingsDestination.COMFORT.targetLabel(searchTerms("护眼蒙版")))
        assertTrue(SettingsDestination.MEMORY.matches("护眼阈值", "记忆与规则"))
        assertFalse(SettingsDestination.COMFORT.matches("护眼阈值", "护眼与显示"))
    }

    @Test fun whitespaceResetsSearchWhilePunctuationAndUnrelatedTermsDoNotMatchEverything() {
        assertTrue(SettingsDestination.entries.all { it.matches("  \t　", "") })
        assertTrue(SettingsDestination.entries.none { it.matches("—", "") })
        assertTrue(SettingsDestination.entries.none { it.matches("TTS　MQTT", "") })
        assertTrue(SettingsDestination.VOICE.matches("TTS\t实时", "实时语音"))
        assertFalse(SettingsDestination.VOICE.matches("TTS\t通知", "实时语音"))
    }
}
