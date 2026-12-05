/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.recorder.ui

import kotlin.math.max
import kotlin.math.min

/**
 * Horizontal extent of one speech band on the slider track, in screen pixels. Pure arithmetic with
 * no Android types, so it can be unit tested on the JVM. The time values are never changed here:
 * only the drawn span is adjusted.
 */
internal object SpeechBandGeometry {
    /**
     * The span [from, to] to draw for a band whose two ends are at [aX] and [bX], with the track
     * running from [trackStart] to [trackEnd]. The ends may come in either order (right-to-left
     * layouts mirror them), and the result is always sorted.
     *
     * - The span never leaves the track: each end is clamped to it first.
     * - A span narrower than [minWidth] is widened to [minWidth] around its centre, then shifted
     *   back inside the track if it touches an edge. A track narrower than [minWidth] is covered
     *   completely.
     *
     * Returns null when the track has no width, the span lies entirely off the track, or it is empty.
     */
    fun bandSpan(aX: Float, bX: Float, minWidth: Float, trackStart: Float, trackEnd: Float): Pair<Float, Float>? {
        if (trackEnd <= trackStart) return null
        val lo = min(aX, bX)
        val hi = max(aX, bX)
        // A range entirely off the track is not drawn: clamping it would show a band that is not there
        if (hi < trackStart || lo > trackEnd) return null
        var from = lo.coerceIn(trackStart, trackEnd)
        var to = hi.coerceIn(trackStart, trackEnd)
        if (to - from < minWidth) {
            val wanted = min(minWidth, trackEnd - trackStart)
            val centre = (from + to) / 2f
            from = centre - wanted / 2f
            to = centre + wanted / 2f
            if (from < trackStart) {
                to += trackStart - from
                from = trackStart
            }
            if (to > trackEnd) {
                from -= to - trackEnd
                to = trackEnd
            }
        }
        return if (to > from) from to to else null
    }
}
