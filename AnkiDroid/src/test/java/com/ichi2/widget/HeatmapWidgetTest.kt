// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2025-2026 Colby Cabrera <colbycabrera.wd@gmail.com>

package com.ichi2.widget

import androidx.glance.color.ColorProviders
import androidx.glance.unit.ColorProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ichi2.anki.RobolectricTest
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.DayOfWeek
import java.time.ZoneId
import java.time.ZonedDateTime

@RunWith(AndroidJUnit4::class)
class HeatmapWidgetTest : RobolectricTest() {
    @Test
    fun testGetColorForCount() {
        val colors = mockk<ColorProviders>()
        val surfaceVariant = mockk<ColorProvider>()
        val primary = mockk<ColorProvider>()

        every { colors.surfaceVariant } returns surfaceVariant
        every { colors.primary } returns primary

        // 0 -> surfaceVariant, 0.5f
        var result = HeatmapWidget.getColorForCount(0, colors)
        assertEquals(surfaceVariant, result.first)
        assertEquals(0.5f, result.second, 0.01f)

        // 1 -> primary, 0.25f
        result = HeatmapWidget.getColorForCount(1, colors)
        assertEquals(primary, result.first)
        assertEquals(0.25f, result.second, 0.01f)

        // 5 -> primary, 0.25f
        result = HeatmapWidget.getColorForCount(5, colors)
        assertEquals(primary, result.first)
        assertEquals(0.25f, result.second, 0.01f)

        // 6 -> primary, 0.5f
        result = HeatmapWidget.getColorForCount(6, colors)
        assertEquals(primary, result.first)
        assertEquals(0.5f, result.second, 0.01f)

        // 20 -> primary, 0.5f
        result = HeatmapWidget.getColorForCount(20, colors)
        assertEquals(primary, result.first)
        assertEquals(0.5f, result.second, 0.01f)

        // 21 -> primary, 0.8f
        result = HeatmapWidget.getColorForCount(21, colors)
        assertEquals(primary, result.first)
        assertEquals(0.8f, result.second, 0.01f)

        // 40 -> primary, 0.8f
        result = HeatmapWidget.getColorForCount(40, colors)
        assertEquals(primary, result.first)
        assertEquals(0.8f, result.second, 0.01f)

        // 41 -> primary, 1f
        result = HeatmapWidget.getColorForCount(41, colors)
        assertEquals(primary, result.first)
        assertEquals(1f, result.second, 0.01f)
    }

    @Test
    fun testFetchHeatmapDataBucketsByCollectionDayCutoff() =
        runTest {
            val dayMillis = HeatmapWidget.DAY_IN_MILLIS
            val dayCutoffMillis = col.sched.dayCutoff * 1000L

            fun insertRevlog(idMillis: Long) {
                col.db.execute(
                    "INSERT INTO revlog (id, cid, usn, ease, ivl, lastIvl, factor, time, type) VALUES (?, 1, -1, 3, 1, 0, 2500, 1000, 1)",
                    idMillis,
                )
            }

            // Today (daysAgo = 0): [dayCutoff - DAY, dayCutoff)
            // Includes both sides of midnight when rollover != 0 or timezone != UTC
            insertRevlog(dayCutoffMillis - 1L)
            insertRevlog(dayCutoffMillis - 2 * 3_600_000L)
            insertRevlog(dayCutoffMillis - 6 * 3_600_000L)
            insertRevlog(dayCutoffMillis - dayMillis)

            // Yesterday (daysAgo = 1): [dayCutoff - 2 * DAY, dayCutoff - DAY)
            insertRevlog(dayCutoffMillis - dayMillis - 1L)
            insertRevlog(dayCutoffMillis - (2L * dayMillis))

            // 2 days ago (daysAgo = 2)
            insertRevlog(dayCutoffMillis - (2L * dayMillis) - 1L)

            // Oldest included day (daysAgo = 364)
            insertRevlog(dayCutoffMillis - (365L * dayMillis))

            // Out of bounds: at/after cutoff (future) and older than 365-day window
            insertRevlog(dayCutoffMillis)
            insertRevlog(dayCutoffMillis - (365L * dayMillis) - 1L)

            val result = HeatmapWidget.fetchHeatmapData()

            assertEquals(
                mapOf(
                    0L to 4,
                    1L to 2,
                    2L to 1,
                    364L to 1,
                ),
                result.countsByDaysAgo,
            )
            assertEquals(
                HeatmapWidget.dayOfWeekForCutoff(dayCutoffMillis),
                result.todayDayOfWeek,
            )
        }

    @Test
    fun testDayOfWeekForCutoffHandlesRolloverAndDst() {
        val nyZone = ZoneId.of("America/New_York")

        // Wed 04:00 EST cutoff means the current study day is Tuesday (even at Wed 01:30 AM)
        val wedRolloverCutoff = ZonedDateTime.of(2026, 12, 16, 4, 0, 0, 0, nyZone).toInstant().toEpochMilli()
        assertEquals(DayOfWeek.TUESDAY.value - 1, HeatmapWidget.dayOfWeekForCutoff(wedRolloverCutoff, nyZone))

        // DST spring-forward Sunday (23h day): Mon 00:00 EDT cutoff still belongs to Sunday, not Saturday
        val springForwardCutoff = ZonedDateTime.of(2026, 3, 9, 0, 0, 0, 0, nyZone).toInstant().toEpochMilli()
        assertEquals(DayOfWeek.SUNDAY.value - 1, HeatmapWidget.dayOfWeekForCutoff(springForwardCutoff, nyZone))

        // DST fall-back Sunday (25h day): Mon 00:00 EST cutoff belongs to Sunday
        val fallBackCutoff = ZonedDateTime.of(2026, 11, 2, 0, 0, 0, 0, nyZone).toInstant().toEpochMilli()
        assertEquals(DayOfWeek.SUNDAY.value - 1, HeatmapWidget.dayOfWeekForCutoff(fallBackCutoff, nyZone))
    }

    @Test
    fun testGetDummyHeatmapDataUsesRelativeDaysAgoKeys() {
        val dummy = HeatmapWidget.getDummyHeatmapData()
        assertEquals(294, dummy.countsByDaysAgo[0L])
        assertTrue(dummy.countsByDaysAgo.keys.all { it >= 0L })
    }
}
