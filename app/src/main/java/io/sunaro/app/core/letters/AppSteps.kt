// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

import android.content.Intent
import android.net.Uri
import android.provider.CalendarContract
import io.sunaro.app.core.mail.MailDraft

@kotlinx.serialization.Serializable
internal data class AppStep(val tool: NimTool, val target: String, val text: String,
    val start: Long? = null,
    val requires: Set<Int> = emptySet(),
    val mailVersion: String? = null,
    val durationMinutes: Int = 60
) {
    fun valid() = (mailVersion == null || start != null && mailVersion.length == 44) &&
        durationMinutes in 15..240 &&
        text.length <= 2000 &&
        text.none { (it.isISOControl() && it !in "\t\n\r") || isBidiControlChar(it) } &&
        runCatching { text.encodeToByteArray(throwOnInvalidSequence = true) }.isSuccess &&
        (start == null ||
        tool == NimTool.CALENDAR && start in 1..Long.MAX_VALUE - durationMinutes * LetterPolicy.MINUTE) && when (tool) {
        NimTool.EMAIL -> MailDraft.validAddress(target) && text.isNotBlank() && MailDraft(target, "", text).validBody
        NimTool.PHONE, NimTool.SMS -> target.matches(Regex("""\+?[0-9]{3,15}""")) &&
            (if (tool == NimTool.PHONE) text.isEmpty() else text.isNotBlank())
        NimTool.SLACK, NimTool.CALENDAR -> target.isEmpty() && text.isNotBlank()
        else -> false
    }

    fun intent(): Intent {
        require(valid())
        return when (tool) {
            NimTool.EMAIL -> Intent(Intent.ACTION_SENDTO, Uri.fromParts("mailto", target, null))
                .putExtra(Intent.EXTRA_TEXT, text)
            NimTool.SMS -> Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", target, null))
                .putExtra("sms_body", text)
            NimTool.SLACK -> Intent(Intent.ACTION_SEND).setType("text/plain").setPackage("com.Slack")
                .putExtra(Intent.EXTRA_TEXT, text)
            NimTool.PHONE -> Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", target, null))
            NimTool.CALENDAR -> Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI)
                .putExtra(CalendarContract.Events.TITLE, calendarTitle(text))
                .putExtra(CalendarContract.Events.DESCRIPTION, text).apply {
                    start?.let {
                        putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, it)
                        putExtra(CalendarContract.EXTRA_EVENT_END_TIME, it + durationMinutes * LetterPolicy.MINUTE)
                    }
                }
            else -> error("Unsupported tool")
        }
    }
}
