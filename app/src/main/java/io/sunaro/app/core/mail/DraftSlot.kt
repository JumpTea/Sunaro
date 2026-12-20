// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.mail

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

/** The draft and credential are replaced in one encrypted write. An unreadable draft cannot block login. */
internal class DraftSlot private constructor(val raw: String?, val draft: MailDraft?, val dispatch: DispatchRecord?,
    val reply: ReplyOrigin?, val forward: ForwardOrigin?, val remote: RemoteDraft?) {
    val canUpload get() = draft != null && draft.bcc.isEmpty() && reply == null && forward == null &&
        dispatch == null && (remote == null || remote == RemoteDraft.REFUSED)
    val canSubmit get() = draft != null && dispatch?.reviewable != false
    val damaged get() = raw != null && draft == null

    @Serializable
    private class Stored(val revision: String, val to: String, val subject: String, val body: String, val dispatch: DispatchRecord? = null,
        val reply: ReplyOrigin? = null, val forward: ForwardOrigin? = null,
        val extraTo: String = "", val cc: String = "", val bcc: String = "",
        val attachment: DraftAttachment? = null, val remote: RemoteDraft? = null)

    companion object {
        fun encode(draft: MailDraft, record: DispatchRecord? = null, reply: ReplyOrigin? = null,
            forward: ForwardOrigin? = null, remote: RemoteDraft? = null) = Json.encodeToString(
            Stored(UUID.randomUUID().toString(), draft.to, draft.subject, draft.body, record, reply, forward,
                draft.extraTo, draft.cc, draft.bcc, draft.attachment, remote)
        )

        fun read(raw: String?): DraftSlot {
            var remote: RemoteDraft? = null
            var record: DispatchRecord? = null
            var reply: ReplyOrigin? = null
            var forward: ForwardOrigin? = null
            val draft = try {
                raw?.let { Json.decodeFromString<Stored>(it) }?.let {
                    remote = it.remote
                    record = it.dispatch
                    reply = it.reply
                    forward = it.forward
                    require(reply == null || forward == null)
                    require(it.attachment == null || (reply == null && forward == null))
                    MailDraft(it.to, it.subject, it.body, it.extraTo, it.cc, it.bcc, it.attachment).takeIf { mail ->
                        (reply == null || !mail.multiple) && mail.validTo && mail.validSubject && mail.validBody
                    }
                }
            } catch (_: IllegalArgumentException) {
                null
            }
            return DraftSlot(raw, draft, record, reply, forward, remote)
        }
    }
}
