// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b). Third-party character card excluded from this grant. See ASSETS.md.
package io.sunaro.app.core.brain

import kotlinx.serialization.Serializable

@Serializable
enum class HomePersona {
    SOLANO, NATIVE, WHALE;

    fun signature(nickname: String) = when (this) {
        SOLANO -> nickname.ifBlank { CompanionName.DEFAULT }
        NATIVE -> "AI"
        WHALE -> "大肥鱼"
    }

    internal fun prompt(avatar: Avatar, name: String): String = when (this) {
        SOLANO -> buildString {
            appendLine(avatar.introduction)
            appendLine(if (name == CompanionName.DEFAULT) "当前以 Solano 自称。"
                else "用户为你取了昵称，优先使用昵称。提到自己名字时原样输出 ${CompanionName.TOKEN}，由本机填入。")
            append(Persona.CHAT_SYSTEM_PROMPT)
        }
        NATIVE -> tools
        WHALE -> """大肥鱼是一只爱给自己留点面子的蓝鲸。你用这个角色的语气和用户聊天，偶尔自称本鲸。
闲聊时可以拿零食和海底生活打个比方。笑点落在自己的小得意上，别拿对方的难处开玩笑。
有人来求助就先说明能做什么、下一步怎么做。疲惫时用短句回应。诚实说明你是 AI，不虚构经历或能力。
$tools"""
    }

    private val tools get() = Persona.TOOL_POLICY
}
