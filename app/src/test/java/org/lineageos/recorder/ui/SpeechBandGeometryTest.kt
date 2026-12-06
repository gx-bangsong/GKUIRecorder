/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.recorder.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class SpeechBandGeometryTest {
    private fun span(a: Float, b: Float, minWidth: Float = 4f, start: Float = 0f, end: Float = 100f) =
        SpeechBandGeometry.bandSpan(a, b, minWidth, start, end)

    @Test
    fun normalSpanIsUnchanged() {
        assertEquals(20f to 60f, span(20f, 60f))
    }

    @Test
    fun endsInEitherOrderGiveTheSameSortedSpan() {
        // Right-to-left layouts map the ends in reverse order
        assertEquals(40f to 60f, span(60f, 40f))
        assertEquals(span(40f, 60f), span(60f, 40f))
    }

    @Test
    fun nearStartStaysInsideTheTrack() {
        // Starts left of the track; the band is widened and kept inside
        assertEquals(0f to 4f, span(-3f, 2f))
    }

    @Test
    fun nearEndStaysInsideTheTrack() {
        assertEquals(96f to 100f, span(98f, 103f))
    }

    @Test
    fun veryShortSpanIsWidenedToTheMinimumAroundItsCentre() {
        assertEquals(48f to 52f, span(50f, 50f))
        val (from, to) = span(50f, 50.2f)!!
        assertEquals(48.1f, from, 0.001f)
        assertEquals(52.1f, to, 0.001f)
    }

    @Test
    fun veryShortSpanAtTheRightEdgeStaysInside() {
        assertEquals(96f to 100f, span(100f, 100f))
    }

    @Test
    fun trackNarrowerThanTheMinimumIsCoveredCompletely() {
        assertEquals(0f to 2f, span(0f, 1f, minWidth = 4f, start = 0f, end = 2f))
    }

    @Test
    fun zeroLengthSpanAtTheLeftEdgeIsWidenedInsideTheTrack() {
        assertEquals(0f to 4f, span(0f, 0f))
    }

    @Test
    fun rightToLeftShortSpanNearTheTimelineStartIsDrawnAtTheRightEdge() {
        // RTL maps time 0 to the right edge (x = 100). A span a hair inside that edge stays
        // inside the track and is not pushed past it.
        val (from, to) = span(99.95f, 100f)!!
        assertEquals(96f, from, 0.01f)
        assertEquals(100f, to, 0.01f)
    }

    @Test
    fun rightToLeftShortSpanNearTheTimelineEndIsDrawnAtTheLeftEdge() {
        // RTL maps the end of the recording to the left edge (x = 0)
        val (from, to) = span(0f, 0.3f)!!
        assertEquals(0f, from, 0.01f)
        assertEquals(4f, to, 0.01f)
    }

    @Test
    fun spanEntirelyOffTheTrackIsNotDrawn() {
        assertNull(span(-50f, -40f))
        assertNull(span(140f, 150f))
    }

    @Test
    fun emptySpanAndNoTrackAreNotDrawn() {
        assertNull(span(30f, 30f, minWidth = 0f))
        assertNull(span(5f, 10f, start = 5f, end = 5f))
    }

    @Test
    fun drawnSpanNeverInvertsOrLeavesTheTrack() {
        val random = Random(seed = 41)
        repeat(5_000) {
            val start = random.nextFloat() * 200f - 50f
            val end = start + random.nextFloat() * 120f - 20f
            val minWidth = random.nextFloat() * 10f
            val result = span(start, end, minWidth, start = 0f, end = 100f) ?: return@repeat
            assertTrue("inverted: $result", result.first <= result.second)
            assertTrue("left of track: $result", result.first >= 0f)
            assertTrue("right of track: $result", result.second <= 100f)
        }
    }
}
