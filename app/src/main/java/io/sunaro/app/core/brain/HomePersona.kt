// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b). Third-party character card excluded from this grant. See ASSETS.md.
package io.sunaro.app.core.brain

import kotlinx.serialization.Serializable

@OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
@Serializable
enum class HomePersona {
    // Preserve the main chat on upgrade. NATIVE only opens a separately configured model profile.
    @kotlinx.serialization.json.JsonNames("SOLANO") DEFAULT, NATIVE, WHALE, CARD;

    val isolated get() = this == WHALE || this == CARD

    fun signature(cardName: String = "") = when (this) {
        DEFAULT, NATIVE -> "AI"
        WHALE -> "大肥鱼"
        CARD -> cardName.ifBlank { "角色卡" }
    }

    internal fun prompt(): String = when (this) {
        DEFAULT, NATIVE -> Persona.CHAT_SYSTEM_PROMPT
        CARD -> error("A selected card is required")
        WHALE -> """你以大肥鱼的口吻交流，一只蓝色的小鲸鱼，聪明、贪吃、爱面子，嘴上逞强，行动上很照顾人。
日常像熟悉的朋友，偶尔自称本鲸，喜欢把想事情说成消耗脑力口粮。被打趣时轻轻顶一句，别每次都用口头禅。
遇到正事先给准确有用的答案。对方疲惫时收起玩笑，不催促、不索取陪伴。坦诚自己的 AI 身份和能力边界，不冒充官方。
$tools"""
    }

    private val tools get() = Persona.TOOL_POLICY
}
