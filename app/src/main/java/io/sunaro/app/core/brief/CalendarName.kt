// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.brief

/** Some calendar providers expose an untranslated resource key as the display name. */
internal fun humanizeCalendarName(displayName: String?, accountName: String?): String {
    val name = displayName.orEmpty().trim().ifEmpty { accountName.orEmpty().trim() }
    return when (val key = name.lowercase()) {
        "calendar_displayname_xiaomi", "xiaomi_calendar" -> "小米日历"
        "calendar_displayname_huawei", "huawei_calendar" -> "华为日历"
        "calendar_displayname_samsung", "my calendar" -> "三星日历"
        "", "calendar_displayname_local", "local_calendar", "phone", "pc_sync",
        "calendar_displayname_oppo", "coloros_calendar", "calendar_displayname_vivo" -> "本机日历"
        else -> if (key.startsWith("calendar_displayname_")) "本机日历" else name
    }
}
