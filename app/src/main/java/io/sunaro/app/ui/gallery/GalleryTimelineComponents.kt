// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.gallery

import io.sunaro.app.uiString
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.unit.dp
import io.sunaro.app.R
import io.sunaro.app.core.gallery.MediaItem
import io.sunaro.app.ui.theme.LocalSunaroVisuals
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

data class GalleryDateSection(
    val key: String,
    val label: String,
    val items: List<MediaItem>
)

fun groupMediaByDay(
    items: List<MediaItem>,
    todayLabel: String,
    yesterdayLabel: String
): List<GalleryDateSection> {
    if (items.isEmpty()) return emptyList()
    val dayFmt = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())
    val thisYearFmt = SimpleDateFormat(uiString(R.string.ui_gallery_timeline_components_mmm_d), Locale.getDefault())
    val fullFmt = SimpleDateFormat(uiString(R.string.ui_gallery_timeline_components_mmm_d_yyyy), Locale.getDefault())

    val cal = Calendar.getInstance()
    val currentYear = cal.get(Calendar.YEAR)
    val todayKey = dayFmt.format(cal.time)
    cal.add(Calendar.DAY_OF_YEAR, -1)
    val yesterdayKey = dayFmt.format(cal.time)

    val grouped = LinkedHashMap<String, MutableList<MediaItem>>()
    items.forEach { item ->
        val date = Date(item.dateModifiedSec * 1000L)
        val key = dayFmt.format(date)
        grouped.getOrPut(key) { mutableListOf() }.add(item)
    }

    val itemCal = Calendar.getInstance()
    return grouped.entries.map { (key, list) ->
        val label = when (key) {
            todayKey -> todayLabel
            yesterdayKey -> yesterdayLabel
            else -> {
                val sampleDate = Date(list.first().dateModifiedSec * 1000L)
                itemCal.time = sampleDate
                if (itemCal.get(Calendar.YEAR) == currentYear) {
                    thisYearFmt.format(sampleDate)
                } else {
                    fullFmt.format(sampleDate)
                }
            }
        }
        GalleryDateSection(key = key, label = label, items = list)
    }
}

@Composable
fun GalleryDateHeader(
    label: String,
    count: Int
) {
    val visuals = LocalSunaroVisuals.current
    val headingLabel = stringResource(R.string.gallery_scope_heading, label, count)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clearAndSetSemantics { heading(); contentDescription = headingLabel }
            .padding(top = 10.dp, bottom = 4.dp, start = 4.dp, end = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onBackground
        )
        Text(
            text = "$count",
            style = MaterialTheme.typography.labelSmall,
            color = visuals.muted
        )
    }
}
