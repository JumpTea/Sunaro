// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.live

import io.sunaro.app.core.brain.*
import io.sunaro.app.core.letters.CrossEntityLookup
import io.sunaro.app.core.letters.HomeContinuity
import io.sunaro.app.core.letters.ProjectEvidence
import io.sunaro.app.core.privacy.OutboundPrivacyGateway
import io.sunaro.app.core.profile.ProfileSurface
import io.sunaro.app.core.profile.UserProfileBase
import io.sunaro.app.core.session.takeWellFormed

/** Context at the call boundary. Never read a different role or another conversation. */
internal class CallContext private constructor(val name: String, val style: String, val recent: String) {
    override fun toString() = "CallContext(redacted)"

    fun asksForName(words: String) = nameQuery.matches(words.trim().trimEnd('?', '？', '。', '.', '！', '!'))

    companion object {
        private val nameQuery = Regex(
            """(?:你(?:还)?(?:知道|记得))?(?:我叫什(?:么|麽)(?:名字)?|我的名字是什么|我的称呼是什么|""" +
                """你(?:应该|一般|平时)?(?:怎么|如何)称呼我|你(?:应该|该|平时)?叫我什么)(?:吗)?|""" +
                """(?i:what(?:'s| is) my name|what (?:do|should) you call me|do you remember my name)"""
        )
        private val excluded = setOf("localOnly", "profileGen", "tool", "retryPrompt", "error", "attachments",
            "camera", "screen", "liveFrame", "provisional", "partial", "projectResult", "cardId", "planQuote",
            "liveInterrupted", "offlineReply", "videoCall")

        fun open(role: CallRole, temporary: Boolean, profile: UserProfileBase?, lines: List<ChatLine>,
            includeContext: Boolean): CallContext {
            if (temporary) return CallContext("", "", "")
            val surface = if (role == CallRole.NIM) ProfileSurface.NIM else ProfileSurface.HOME_DEFAULT
            val shared = profile?.takeIf { it.renderFor(surface).isNotBlank() }
            val style = if (shared == null || !includeContext) "" else
                listOf(shared.language.promptLine, shared.expressionStyle.promptLine)
                    .filter(String::isNotBlank).joinToString("。")
            val recent = if (includeContext && role == CallRole.CHAT) recentChat(lines) else ""
            return CallContext(shared?.preferredName.orEmpty().trim(), style, recent)
        }

        private fun eligible(line: ChatLine) = line.kind == ChatLineKind.TEXT && line.task == null &&
            !line.streaming && !line.thinking && !line.isRefoloVisit && line.text.isNotBlank() &&
            line.tags["source"] in setOf(null, "voice") && line.tags["persona"] in setOf(null, "DEFAULT") &&
            line.tags.keys.none { it in excluded } && safe(line.text)

        fun safe(words: String) = words.length in 1..12_000 && !HomeContinuity.privateContent(words) &&
            !ProjectEvidence.hidden(words) && !CrossEntityLookup.requestsNim(words) &&
            !CrossEntityLookup.requestsHome(words) && OutboundPrivacyGateway.isSafe(words)

        private fun recentChat(lines: List<ChatLine>) = lines.takeLast(32).asReversed().asSequence()
            .zipWithNext().mapNotNull { (reply, question) ->
                if (question.role != ChatRole.USER || reply.role != ChatRole.ASSISTANT ||
                    !eligible(question) || !eligible(reply) ||
                    reply.tags["inReplyTo"]?.let { it != question.id } == true) return@mapNotNull null
                "User: " + question.text.takeWellFormed(200) + "\nAssistant: " + reply.text.takeWellFormed(240)
            }.take(2).toList().asReversed().joinToString("\n")
    }
}
