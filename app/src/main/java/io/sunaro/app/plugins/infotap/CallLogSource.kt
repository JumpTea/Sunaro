// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.plugins.infotap

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CallLog
import androidx.core.content.ContextCompat
import io.sunaro.app.core.digest.InfoItem
import io.sunaro.app.core.digest.InfoSource
import io.sunaro.app.core.digest.InfoSourceKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Opt-in call log metadata reader. Collects only call type, timestamp, duration,
 * cached name, and a privacy-masked last-4-digit number. Never records audio.
 */
class CallLogSource(private val context: Context) : InfoSource {

    override val kind: InfoSourceKind = InfoSourceKind.CALL_LOG

    override suspend fun pull(since: Long): List<InfoItem> = withContext(Dispatchers.IO) {
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CALL_LOG
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) return@withContext emptyList()

        val projection = arrayOf(
            CallLog.Calls._ID,
            CallLog.Calls.TYPE,
            CallLog.Calls.DATE,
            CallLog.Calls.DURATION,
            CallLog.Calls.CACHED_NAME,
            CallLog.Calls.NUMBER
        )
        val selection = "${CallLog.Calls.DATE} >= ?"
        val selectionArgs = arrayOf(since.toString())
        val sortOrder = "${CallLog.Calls.DATE} DESC"

        val results = mutableListOf<InfoItem>()
        runCatching {
            context.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                projection,
                selection,
                selectionArgs,
                sortOrder
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex(CallLog.Calls._ID)
                val typeIdx = cursor.getColumnIndex(CallLog.Calls.TYPE)
                val dateIdx = cursor.getColumnIndex(CallLog.Calls.DATE)
                val durIdx = cursor.getColumnIndex(CallLog.Calls.DURATION)
                val nameIdx = cursor.getColumnIndex(CallLog.Calls.CACHED_NAME)
                val numIdx = cursor.getColumnIndex(CallLog.Calls.NUMBER)

                while (cursor.moveToNext() && results.size < 30) {
                    val rowId = if (idIdx >= 0) cursor.getLong(idIdx) else results.size.toLong()
                    val callType = if (typeIdx >= 0) cursor.getInt(typeIdx) else 0
                    val date = if (dateIdx >= 0) cursor.getLong(dateIdx) else System.currentTimeMillis()
                    val duration = if (durIdx >= 0) cursor.getLong(durIdx) else 0L
                    val name = if (nameIdx >= 0) sanitizeContact(cursor.getString(nameIdx)?.trim().orEmpty()) else ""
                    val rawNumber = if (numIdx >= 0) cursor.getString(numIdx)?.trim().orEmpty() else ""
                    val masked = maskNumber(rawNumber)
                    val displayContact = name.ifBlank { masked }
                    val typeLabel = when (callType) {
                        CallLog.Calls.MISSED_TYPE -> "未接来电"
                        CallLog.Calls.INCOMING_TYPE -> "已接来电"
                        CallLog.Calls.OUTGOING_TYPE -> "呼出通话"
                        CallLog.Calls.REJECTED_TYPE -> "已拒来电"
                        else -> "通话记录"
                    }
                    results.add(
                        InfoItem(
                            id = "call:$rowId:$date",
                            kind = InfoSourceKind.CALL_LOG,
                            sourcePkg = "android.calllog",
                            sourceLabel = "电话",
                            title = typeLabel,
                            body = if (duration > 0L) "$displayContact · ${formatCallDuration(duration)}" else displayContact,
                            timestamp = date,
                            threadKey = "call:$displayContact"
                        )
                    )
                }
            }
        }
        results
    }

    private fun formatCallDuration(seconds: Long): String = when {
        seconds < 60L -> "$seconds 秒"
        seconds % 60L == 0L -> "${seconds / 60L} 分"
        else -> "${seconds / 60L} 分 ${seconds % 60L} 秒"
    }

    private fun sanitizeContact(raw: String): String {
        val sb = StringBuilder()
        var lastSpace = false
        for (ch in raw) {
            when {
                ch.isISOControl() || isBidiControl(ch) -> Unit
                ch.isWhitespace() -> if (sb.isNotEmpty() && !lastSpace) {
                    sb.append(' ')
                    lastSpace = true
                }
                else -> {
                    sb.append(ch)
                    lastSpace = false
                }
            }
        }
        val cleaned = sb.toString().trim()
        if (cleaned.length <= MAX_CONTACT_CHARS) return cleaned
        var end = MAX_CONTACT_CHARS
        while (end > 0 && cleaned[end - 1].isHighSurrogate()) end--
        return cleaned.substring(0, end).trimEnd()
    }

    private fun isBidiControl(ch: Char): Boolean = ch == '\u202A' || ch == '\u202B' ||
        ch == '\u202C' || ch == '\u202D' || ch == '\u202E' ||
        ch == '\u2066' || ch == '\u2067' || ch == '\u2068' || ch == '\u2069'

    private fun maskNumber(raw: String): String {
        val digits = raw.filter { it in '0'..'9' }
        return if (digits.length >= 4) {
            "尾号 ${digits.takeLast(4)}"
        } else {
            "未知号码"
        }
    }

    private companion object {
        private const val MAX_CONTACT_CHARS = 60
    }
}
