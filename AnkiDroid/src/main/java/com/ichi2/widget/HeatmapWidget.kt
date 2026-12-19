// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2025-2026 Colby Cabrera <colbycabrera.wd@gmail.com>

package com.ichi2.widget

import android.content.Context
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalSize
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.PreviewSizeMode
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.color.ColorProviders
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxHeight
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.preview.ExperimentalGlancePreviewApi
import androidx.glance.preview.Preview
import androidx.glance.text.FontFamily
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.ichi2.anki.CollectionManager
import com.ichi2.anki.IntentHandler
import com.ichi2.anki.NoteEditorActivity
import com.ichi2.anki.R
import com.ichi2.anki.common.time.TimeManager
import com.ichi2.anki.noteeditor.NoteEditorCaller
import kotlinx.coroutines.CancellationException
import timber.log.Timber
import java.time.Instant
import java.time.ZoneId
import java.util.Calendar

data class HeatmapData(
    val countsByDaysAgo: Map<Long, Int>,
    val todayDayOfWeek: Int = HeatmapWidget.defaultTodayDayOfWeek(),
)

class HeatmapWidget : GlanceAppWidget() {
    override val previewSizeMode: PreviewSizeMode =
        SizeMode.Responsive(
            setOf(
                DpSize(200.dp, 100.dp), // min size
                DpSize(300.dp, 150.dp), // medium
                DpSize(400.dp, 170.dp), // large
            ),
        )

    override suspend fun provideGlance(
        context: Context,
        id: GlanceId,
    ) {
        // Fetch data before providing content to ensure it's fresh on every update
        val heatmapData = fetchHeatmapData()
        provideContent {
            GlanceTheme {
                HeatmapContent(heatmapData, context)
            }
        }
    }

    override suspend fun providePreview(
        context: Context,
        widgetCategory: Int,
    ) {
        val heatmapData = getDummyHeatmapData()
        provideContent {
            GlanceTheme {
                HeatmapContent(heatmapData, context)
            }
        }
    }

    @Composable
    internal fun HeatmapContent(
        data: HeatmapData,
        context: Context,
    ) {
        val size = LocalSize.current

        // Approximate layout calculations
        // Left Labels: ~25dp
        // Right Panel: ~120dp
        // Padding: 16dp (8 start + 8 end)
        // Gap between sections: 16dp
        // Total reserved width: 25 + 120 + 16 + 16 = ~177dp
        val availableWidth = size.width - RESERVED_WIDTH_FOR_LABELS_AND_PANEL

        // Cell width 10.dp + 2.dp gap = 12.dp
        val numWeeks = (availableWidth.value / WEEK_COLUMN_WIDTH).toInt().coerceAtLeast(8)

        val todayDoW = data.todayDayOfWeek
        val todayCount = data.countsByDaysAgo[0L] ?: 0

        Row(
            modifier =
                GlanceModifier
                    .fillMaxSize()
                    .background(GlanceTheme.colors.background)
                    .padding(16.dp)
                    .clickable(actionStartActivity<IntentHandler>()),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // --- Left Section: Heatmap ---
            Column(
                modifier = GlanceModifier.fillMaxHeight(),
                verticalAlignment = Alignment.Top,
            ) {
                Text(
                    text = context.getString(R.string.history),
                    style =
                        TextStyle(
                            color = GlanceTheme.colors.onBackground,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                )

                Spacer(GlanceModifier.height(8.dp))

                Row(
                    modifier = GlanceModifier.defaultWeight(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // Day Labels
                    // Note: Using wrapper Boxes instead of Spacers to reduce child count.
                    // Glance/RemoteViews has a per-container child limit (~10), so we embed
                    // spacing in the Box height (12.dp = 10.dp content + 2.dp gap).
                    Column(
                        modifier = GlanceModifier.padding(end = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // Get localized short weekday names in Mon-Sun order
                        // DateFormatSymbols.shortWeekdays is 1-indexed: [0]="", [1]=Sun, [2]=Mon, ..., [7]=Sat
                        val dateSymbols = java.text.DateFormatSymbols.getInstance()
                        val shortWeekdays = dateSymbols.shortWeekdays
                        val days =
                            listOf(
                                shortWeekdays[Calendar.MONDAY],
                                shortWeekdays[Calendar.TUESDAY],
                                shortWeekdays[Calendar.WEDNESDAY],
                                shortWeekdays[Calendar.THURSDAY],
                                shortWeekdays[Calendar.FRIDAY],
                                shortWeekdays[Calendar.SATURDAY],
                                shortWeekdays[Calendar.SUNDAY],
                            )
                        days.forEachIndexed { _, day ->
                            Box(
                                modifier = GlanceModifier.height(16.dp),
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                Text(
                                    text = day,
                                    style =
                                        TextStyle(
                                            color = GlanceTheme.colors.onSurfaceVariant,
                                            fontSize = 10.sp,
                                        ),
                                )
                            }
                        }
                    }

                    // Grid
                    // Note: Same wrapper Box approach as day labels to reduce child count
                    Row {
                        for (w in (numWeeks - 1) downTo 0) {
                            Column(
                                modifier = GlanceModifier.padding(end = 2.dp),
                            ) {
                                for (d in 0..6) {
                                    val daysAgo = ((w * 7) + (todayDoW - d)).toLong()
                                    val count = data.countsByDaysAgo[daysAgo] ?: 0
                                    val (colorProvider, alpha) =
                                        getColorForCount(
                                            count,
                                            GlanceTheme.colors,
                                        )

                                    // Wrapper Box with built-in spacing (12.dp = 10.dp cell + 2.dp gap)
                                    Box(
                                        modifier = GlanceModifier.height(if (d < 6) 16.dp else 14.dp),
                                        contentAlignment = Alignment.TopCenter,
                                    ) {
                                        Box(
                                            modifier =
                                                GlanceModifier
                                                    .size(14.dp)
                                                    .background(
                                                        colorProvider.getColor(context).copy(alpha = alpha),
                                                    ).cornerRadius(2.dp),
                                        ) {}
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Spacer(GlanceModifier.defaultWeight())

            // --- Right Section: Info & Action ---
            Column(
                horizontalAlignment = Alignment.End,
                modifier = GlanceModifier.fillMaxHeight(),
            ) {
                Column {
                    Text(
                        text =
                            context.resources.getQuantityString(
                                R.plurals.heatmap_widget_reviewed_count,
                                todayCount,
                                todayCount,
                            ),
                        style =
                            TextStyle(
                                color = GlanceTheme.colors.onSurfaceVariant,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                            ),
                    )
                }

                Spacer(GlanceModifier.defaultWeight())

                // Add Card Button
                Box(
                    modifier =
                        GlanceModifier
                            .size(56.dp)
                            .background(GlanceTheme.colors.tertiary)
                            .cornerRadius(200.dp)
                            .clickable(
                                actionStartActivity(
                                    NoteEditorActivity::class.java,
                                    actionParametersOf(
                                        ActionParameters.Key<Int>(NoteEditorActivity.EXTRA_CALLER) to NoteEditorCaller.DECKPICKER.value,
                                    ),
                                ),
                            ),
                    contentAlignment = Alignment.Center,
                ) {
                    Image(
                        provider = ImageProvider(R.drawable.add_24px),
                        contentDescription = context.getString(R.string.widget_add_note_button),
                        modifier = GlanceModifier.size(24.dp),
                        colorFilter = ColorFilter.tint(GlanceTheme.colors.onTertiary),
                    )
                }
            }
        }
    }

    companion object {
        private val RESERVED_WIDTH_FOR_LABELS_AND_PANEL = 180.dp
        private const val WEEK_COLUMN_WIDTH = 16
        const val DAY_IN_MILLIS = 86_400_000L

        private const val HEATMAP_LEVEL_1_MAX_COUNT = 5
        private const val HEATMAP_LEVEL_2_MAX_COUNT = 20
        private const val HEATMAP_LEVEL_3_MAX_COUNT = 40

        /**
         * Maximum days of history to query for the heatmap.
         * This limits the revlog scan to a reasonable window for performance.
         * The widget typically displays ~20 weeks max, so 365 days provides
         * ample buffer while avoiding full table scans on large collections.
         */
        private const val MAX_HEATMAP_DAYS = 365

        /**
         * Returns the base color and alpha for the heatmap cell.
         */
        fun getColorForCount(
            count: Int,
            colors: ColorProviders,
        ): Pair<ColorProvider, Float> =
            when {
                count == 0 -> colors.surfaceVariant to 0.5f
                count <= HEATMAP_LEVEL_1_MAX_COUNT -> colors.primary to 0.25f
                count <= HEATMAP_LEVEL_2_MAX_COUNT -> colors.primary to 0.5f
                count <= HEATMAP_LEVEL_3_MAX_COUNT -> colors.primary to 0.8f
                else -> colors.primary to 1f
            }

        /**
         * Returns the ISO day-of-week index (0 = Monday, ..., 6 = Sunday) for the study day
         * ending at [dayCutoffMillis] in [zoneId].
         */
        internal fun dayOfWeekForCutoff(
            dayCutoffMillis: Long,
            zoneId: ZoneId = ZoneId.systemDefault(),
        ): Int =
            Instant
                .ofEpochMilli(dayCutoffMillis)
                .atZone(zoneId)
                .minusDays(1)
                .dayOfWeek
                .value - 1

        internal fun defaultTodayDayOfWeek(zoneId: ZoneId = ZoneId.systemDefault()): Int =
            Instant
                .ofEpochMilli(TimeManager.time.intTimeMS())
                .atZone(zoneId)
                .dayOfWeek
                .value - 1

        suspend fun fetchHeatmapData(zoneId: ZoneId = ZoneId.systemDefault()): HeatmapData =
            try {
                CollectionManager.withCol {
                    val dayCutoffMillis = sched.dayCutoff * 1000L
                    val startMillis = dayCutoffMillis - (MAX_HEATMAP_DAYS * DAY_IN_MILLIS)
                    // Limit query to recent history for performance.
                    // revlog.id is the primary key (timestamp in ms), so the WHERE clause
                    // enables an efficient index range scan instead of a full table scan.
                    // Bucket relative to sched.dayCutoff so reviews align with Anki's configured
                    // local day rollover rather than UTC midnight. Subtracting 1 ms maps
                    // half-open day windows [dayCutoff - (n + 1) * DAY, dayCutoff - n * DAY) to n.
                    val query =
                        """
                        SELECT CAST((? - 1 - id) / ? AS INTEGER) AS days_ago, count()
                        FROM revlog
                        WHERE id >= ? AND id < ?
                        GROUP BY days_ago
                        """.trimIndent()

                    val counts =
                        buildMap {
                            this@withCol
                                .db
                                .query(query, dayCutoffMillis, DAY_IN_MILLIS, startMillis, dayCutoffMillis)
                                .use { c ->
                                    while (c.moveToNext()) {
                                        put(c.getLong(0), c.getInt(1))
                                    }
                                }
                        }

                    HeatmapData(
                        countsByDaysAgo = counts,
                        todayDayOfWeek = dayOfWeekForCutoff(dayCutoffMillis, zoneId),
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.e(e, "Failed to fetch heatmap data")
                HeatmapData(
                    countsByDaysAgo = emptyMap(),
                    todayDayOfWeek = defaultTodayDayOfWeek(zoneId),
                )
            }

        fun getDummyHeatmapData(): HeatmapData =
            HeatmapData(
                countsByDaysAgo =
                    buildMap {
                        // Fill some days (0 = today, 1 = yesterday, ...)
                        for (i in 0L..100L) {
                            // Use when to explicitly define precedence (first matching condition wins)
                            when {
                                i % 11L == 0L -> put(i, 21)
                                i % 5L == 0L -> put(i, 11)
                                i % 13L == 0L -> put(i, 6)
                                i % 2L == 0L -> put(i, 1)
                                i % 3L == 0L -> put(i, 0)
                            }
                        }
                        put(0L, 294)
                    },
            )

        suspend fun updateHeatmapWidgetPreview(context: Context) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                    val manager = GlanceAppWidgetManager(context)
                    val result = manager.setWidgetPreviews(HeatmapWidgetReceiver::class)
                    if (result != GlanceAppWidgetManager.SET_WIDGET_PREVIEWS_RESULT_SUCCESS) {
                        Timber.w("Failed to update heatmap widget preview: %d", result)
                    }
                }
            } catch (e: Exception) {
                Timber.e(e, "Failed to update heatmap widget preview")
            }
        }
    }
}

@Suppress("unused")
@Preview(widthDp = 300, heightDp = 180)
@OptIn(ExperimentalGlancePreviewApi::class)
@Composable
fun HeatmapWidgetPreview() {
    val context = androidx.glance.LocalContext.current
    val dummyData = HeatmapWidget.getDummyHeatmapData()

    CompositionLocalProvider(
        LocalSize provides DpSize(300.dp, 180.dp),
    ) {
        HeatmapWidget().HeatmapContent(dummyData, context)
    }
}
