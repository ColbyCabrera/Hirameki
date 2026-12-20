// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2026 Colby Cabrera <colbycabrera.wd@gmail.com>

package com.ichi2.utils

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.graphics.shapes.Morph
import androidx.graphics.shapes.RoundedPolygon
import androidx.graphics.shapes.rectangle
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MorphShapeTest {
    @Test
    fun `progress lambda is deferred to createOutline and updates outline without reallocating shape`() {
        val start = RoundedPolygon.rectangle(width = 1f, height = 0.5f).normalized()
        val end = RoundedPolygon.rectangle(width = 0.5f, height = 1f).normalized()
        val morph = Morph(start, end)

        var currentProgress = 0f
        var reads = 0
        val shape =
            MorphShape(morph) {
                reads++
                currentProgress
            }

        assertEquals(0, reads)

        val size = Size(100f, 100f)
        val density = Density(1f)
        val startOutline = shape.createOutline(size, LayoutDirection.Ltr, density) as Outline.Generic
        assertEquals(1, reads)

        currentProgress = 1f
        val endOutline = shape.createOutline(size, LayoutDirection.Ltr, density) as Outline.Generic
        assertEquals(2, reads)
        assertNotEquals(startOutline.bounds, endOutline.bounds)

        // Out-of-range progress values clamp cleanly to [0f, 1f]
        currentProgress = -0.5f
        val clampedLow = shape.createOutline(size, LayoutDirection.Ltr, density) as Outline.Generic
        assertEquals(startOutline.bounds, clampedLow.bounds)

        currentProgress = 1.5f
        val clampedHigh = shape.createOutline(size, LayoutDirection.Ltr, density) as Outline.Generic
        assertEquals(endOutline.bounds, clampedHigh.bounds)
        assertTrue(clampedHigh.bounds.width > 0f && clampedHigh.bounds.height > 0f)
    }
}
