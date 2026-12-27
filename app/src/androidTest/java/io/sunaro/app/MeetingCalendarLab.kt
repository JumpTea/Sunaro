// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.CalendarContract
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.ActivityOptionsCompat

/** Catch the real calendar intent before it can leave the preview lab. */
internal class MeetingCalendarLab : ActivityResultRegistryOwner {
    @Volatile var attempts = 0
        private set
    @Volatile var pending: Int? = null
        private set
    override val activityResultRegistry = object : ActivityResultRegistry() {
        override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
            input: I, options: ActivityOptionsCompat?) {
            check(contract is ActivityResultContracts.StartActivityForResult && input is Intent)
            check(pending == null && input.action == Intent.ACTION_INSERT && input.data == CalendarContract.Events.CONTENT_URI)
            check(input.getStringExtra(CalendarContract.Events.TITLE) == "项目评审会")
            val begin = input.getLongExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, 0)
            check(begin > System.currentTimeMillis())
            check(input.getLongExtra(CalendarContract.EXTRA_EVENT_END_TIME, 0) == begin + 3_600_000)
            attempts++
            if (attempts == 1) throw ActivityNotFoundException()
            pending = requestCode
        }
    }

    fun returnToApp(saved: Boolean) {
        val code = checkNotNull(pending)
        pending = null
        check(activityResultRegistry.dispatchResult(code, if (saved) Activity.RESULT_OK else Activity.RESULT_CANCELED, null))
    }
}
