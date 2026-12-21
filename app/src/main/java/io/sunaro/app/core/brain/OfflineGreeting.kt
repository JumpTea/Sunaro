// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.brain

import io.sunaro.app.R
import java.util.Locale

/** Replies the phone can give immediately without asking the user to set up a model. */
internal object OfflineGreeting {
    fun message(text: String): Int? {
        if (text.length > 40) return null
        return when (text.trim().trimEnd('。', '？', '?', '！', '!').lowercase(Locale.ROOT)) {
            "你好", "你好呀", "嗨", "哈喽", "在吗", "在不在", "hello", "hi", "早上好", "下午好", "晚上好" ->
                R.string.local_hello
            "你是谁", "你叫什么", "你叫什么名字", "你的名字" -> R.string.local_intro
            "有什么用", "能做什么", "你会什么", "你能做什么", "你能干什么", "你有什么功能",
            "你能帮我什么", "你可以做什么", "你能做些什么", "怎么用", "帮助" -> R.string.local_capabilities
            "谢谢", "谢谢你", "多谢", "辛苦了" -> R.string.local_welcome
            "晚安" -> R.string.local_bed
            else -> null
        }
    }
}
