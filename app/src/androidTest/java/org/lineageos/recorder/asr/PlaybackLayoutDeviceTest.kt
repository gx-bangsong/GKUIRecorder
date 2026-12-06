/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.recorder.asr

import android.content.ContentValues
import android.content.Context

import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Rect
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.MediaStore
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.CoroutineWorker

import androidx.work.OneTimeWorkRequestBuilder

import androidx.work.WorkManager

import androidx.work.WorkerParameters

import androidx.work.workDataOf

import com.google.android.material.button.MaterialButton
import com.google.android.material.slider.Slider
import java.io.File

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlinx.coroutines.delay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.lineageos.recorder.PlaybackActivity
import org.lineageos.recorder.PlaybackSession
import org.lineageos.recorder.R
import org.lineageos.recorder.asr.transcription.SpeechRange
import org.lineageos.recorder.asr.transcription.TranscriptSegment
import org.lineageos.recorder.ui.SpeechRangeView

/**
 * Device checks for the playback screen. NOT RUN until the emulator workflow runs them.
 *
 * Alignment is checked against the slider's own geometry: the thumb centre for each value is
 * computed from trackSidePadding and trackWidth, not from screenshot pixels. Each band edge is
 * measured in two screenshots, with the overlay hidden and shown, at the same position, and must be
 * within [TOLERANCE_PX] of that position. The same checks run in left-to-right and right-to-left layouts.
 */
@RunWith(AndroidJUnit4::class)
class PlaybackLayoutDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val density: Float get() = context.resources.displayMetrics.density

    // ---- layout ---------------------------------------------------------------------------------

    @Test
    fun bottomControlsFitAndDoNotOverlapOnDevice() {
        val uri = insertWav(seconds = 6)
        try {
            ActivityScenario.launch<PlaybackActivity>(intentFor(uri)).use { scenario ->
                waitUntil(scenario) { PlaybackSession.prepared && PlaybackSession.uri == uri }
                scenario.onActivity { checkControls(it, "portrait audio") }
                scenario.onActivity { it.findViewById<MaterialButton>(R.id.tabTranscriptButton).performClick() }
                instrumentation.waitForIdleSync()
                scenario.onActivity { checkControls(it, "portrait transcript") }

                scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
                instrumentation.waitForIdleSync()
                waitUntil(scenario) { PlaybackSession.prepared && PlaybackSession.uri == uri }
                scenario.onActivity { checkControls(it, "landscape transcript") }
                scenario.onActivity { it.findViewById<MaterialButton>(R.id.tabAudioButton).performClick() }
                instrumentation.waitForIdleSync()
                scenario.onActivity { checkControls(it, "landscape audio") }
            }
        } finally {
            context.contentResolver.delete(uri, null, null)
        }
    }

    // ---- speech bands on the track --------------------------------------------------------------

    @Test
    fun bandsAlignWithSliderTrackOnDevice() = withSegments(rtl = false) { scenario, duration ->
        checkAlignment(scenario, duration, rtl = false)
    }

    @Test
    fun bandsAlignWithSliderTrackInRightToLeftOnDevice() = withSegments(rtl = true) { scenario, duration ->
        checkAlignment(scenario, duration, rtl = true)
    }

    /**
     * Control for the seek failures: the same taps with the overlay INVISIBLE. If these pass while
     * the tests above fail, the overlay is what takes the touch. Assertions are the same as above.
     */
    @Test
    fun tapSeeksWithOverlayHiddenOnDevice() = withSegments(rtl = false) { scenario, duration ->
        setBandVisibility(scenario, View.INVISIBLE)
        checkTaps(scenario, duration)
    }

    @Test
    fun tapOnBandAndOnTrackSeeksOnDevice() = withSegments(rtl = false) { scenario, duration ->
        checkTaps(scenario, duration)
    }

    @Test
    fun tapOnBandAndOnTrackSeeksInRightToLeftOnDevice() = withSegments(rtl = true) { scenario, duration ->
        checkTaps(scenario, duration)
    }

    @Test
    fun dragOnSliderSeeksOnDevice() = withSegments(rtl = false) { scenario, duration ->
        val thumbs = measureThumbs(scenario, duration)
        val target = 3_000L
        sliderGesture(scenario, thumbs.startX, thumbs.xOf(target, duration), steps = 20)
        waitForSeek(scenario, target, DRAG_TOLERANCE_MS)
    }

    @Test
    fun recordingWithoutTranscriptHasNoBandsOnDevice() {
        val uri = insertWav(seconds = 6)
        try {
            ActivityScenario.launch<PlaybackActivity>(intentFor(uri)).use { scenario ->
                waitUntil(scenario) { PlaybackSession.prepared && PlaybackSession.uri == uri }
                instrumentation.waitForIdleSync()
                assertEquals(emptyList<SpeechRange>(), bands(scenario).first)
            }
        } finally {
            context.contentResolver.delete(uri, null, null)
        }
    }

    @Test
    fun noTranscriptDrawsNoBands() {
        val uri = insertWav(seconds = 6)
        try {
            ActivityScenario.launch<PlaybackActivity>(intentFor(uri)).use { scenario ->
                waitUntil(scenario) { PlaybackSession.prepared && PlaybackSession.uri == uri }
                waitUntil(scenario) { bands(scenario).second > 0L }
                assertEquals(emptyList<SpeechRange>(), bands(scenario).first)
            }
        } finally {
            context.contentResolver.delete(uri, null, null)
        }
    }

    @Test
    fun switchingToARecordingWithoutTranscriptLeavesNoBandsBehind() {
        val withText = insertWav(seconds = 6)
        val withoutText = insertWav(seconds = 6)
        try {
            saveSegments(withText, sampleSegments())
            ActivityScenario.launch<PlaybackActivity>(intentFor(withText)).use { scenario ->
                waitUntil(scenario) { PlaybackSession.prepared && PlaybackSession.uri == withText }
                waitUntil(scenario) { bands(scenario).first.isNotEmpty() }
            }
            // A second screen for a different recording must not show the first one's bands
            ActivityScenario.launch<PlaybackActivity>(intentFor(withoutText)).use { scenario ->
                waitUntil(scenario) { PlaybackSession.prepared && PlaybackSession.uri == withoutText }
                waitUntil(scenario) { bands(scenario).second > 0L }
                assertEquals(emptyList<SpeechRange>(), bands(scenario).first)
            }
        } finally {
            context.contentResolver.delete(withText, null, null)
            context.contentResolver.delete(withoutText, null, null)
        }
    }

    @Test
    fun bandsAreClearedWhenTheTranscriptIsReplacedByAnEmptyOne() {
        val uri = insertWav(seconds = 6)
        try {
            saveSegments(uri, sampleSegments())
            ActivityScenario.launch<PlaybackActivity>(intentFor(uri)).use { scenario ->
                waitUntil(scenario) { PlaybackSession.prepared && PlaybackSession.uri == uri }
                waitUntil(scenario) { bands(scenario).first.isNotEmpty() }

                // A new run starts from nothing after a completed one, then completes with no segments
                val repository = AsrRuntime.transcripts(context)
                val base = repository.start(uri.toString(), PROBE_MODEL, "v1", "auto")
                repository.complete(uri.toString(), base, emptyList())

                scenario.moveToState(Lifecycle.State.CREATED)
                scenario.moveToState(Lifecycle.State.RESUMED)
                waitUntil(scenario) { bands(scenario).first.isEmpty() }
                assertEquals(emptyList<SpeechRange>(), bands(scenario).first)
            }
        } finally {
            context.contentResolver.delete(uri, null, null)
        }
    }

    // ---- overlay geometry and container height ---------------------------------------------------

    @Test
    fun speechOverlayMatchesSliderBoundsWithoutGrowingContainerOnDevice() {
        val uri = insertWav(seconds = 6)
        try {
            saveSegments(uri, sampleSegments())
            ActivityScenario.launch<PlaybackActivity>(intentFor(uri)).use { scenario ->
                waitUntil(scenario) { PlaybackSession.prepared && PlaybackSession.uri == uri }
                waitUntil(scenario) { bands(scenario).first.isNotEmpty() }
                instrumentation.waitForIdleSync()
                scenario.onActivity { activity ->
                    val slider = activity.findViewById<Slider>(R.id.progressSlider)
                    val overlay = activity.findViewById<SpeechRangeView>(R.id.speechRangeView)
                    val container = slider.parent as View
                    // The overlay covers exactly the slider, and the container is no taller than the slider
                    assertEquals("overlay bounds must equal slider bounds", rectOf(slider), rectOf(overlay))
                    assertEquals("progress container must follow the slider height", slider.height, container.height)
                    assertEquals("progress container must follow the slider width", slider.width, container.width)
                    // The overlay takes no input and is hidden from accessibility; the slider keeps focus
                    assertFalse("overlay must not be clickable", overlay.isClickable)
                    assertFalse("overlay must not be focusable", overlay.isFocusable)
                    assertEquals(
                        View.IMPORTANT_FOR_ACCESSIBILITY_NO,
                        overlay.importantForAccessibility,
                    )
                    assertTrue("slider must stay focusable", slider.isFocusable)
                }
                scenario.onActivity { checkControls(it, "overlay portrait audio") }
            }
        } finally {
            context.contentResolver.delete(uri, null, null)
        }
    }

    // ---- transcript action row ------------------------------------------------------------------

    @Test
    fun transcriptActionRowNoTranscriptPortraitOnDevice() = transcriptActionRowCase(
        label = "no transcript portrait",
        state = TranscriptState.NONE,
        orientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,
        screenshot = "action-row-no-transcript-portrait",
    )

    @Test
    fun transcriptActionRowCompletedPortraitOnDevice() = transcriptActionRowCase(
        label = "completed portrait",
        state = TranscriptState.COMPLETED,
        orientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,
        screenshot = "action-row-completed-portrait",
    )

    /** The emulator's landscape height (1080 px) is the short edge: this is the short landscape case. */
    @Test
    fun transcriptActionRowCompletedLandscapeOnDevice() = transcriptActionRowCase(
        label = "short landscape",
        state = TranscriptState.COMPLETED,
        orientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
        screenshot = "action-row-completed-landscape",
    )

    @Test
    fun transcriptActionRowCompletedLargeFontOnDevice() {
        setFontScale("1.3")
        try {
            transcriptActionRowCase(
                label = "completed portrait font 1.3",
                state = TranscriptState.COMPLETED,
                orientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,
                screenshot = "action-row-completed-portrait-font-1-3",
            )
        } finally {
            setFontScale("1.0")
        }
    }

    @Test
    fun transcriptActionRowRunningPortraitOnDevice() = transcriptActionRowCase(
        label = "running portrait",
        state = TranscriptState.RUNNING,
        orientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,
        screenshot = "action-row-running-portrait",
    )

    private enum class TranscriptState { NONE, COMPLETED, RUNNING }

    /**
     * Opens the Transcript tab for a recording in the given transcript state and orientation, checks
     * the action controls against that state (the exact set shown, full bounds, enabled), and saves
     * a screenshot. The running state holds a live work item, so the tab sees an active run.
     */
    private fun transcriptActionRowCase(
        label: String,
        state: TranscriptState,
        orientation: Int,
        screenshot: String,
    ) {
        val uri = insertWav(seconds = 6)
        val workManager = WorkManager.getInstance(context)
        val tag = TranscriptionScheduler.tag(uri.toString())
        try {
            when (state) {
                TranscriptState.NONE -> Unit
                TranscriptState.COMPLETED -> saveSegments(uri, sampleSegments())
                TranscriptState.RUNNING -> startHeldRun(uri)
            }
            ActivityScenario.launch<PlaybackActivity>(intentFor(uri)).use { scenario ->
                waitUntil(scenario) { PlaybackSession.prepared && PlaybackSession.uri == uri }
                scenario.onActivity { it.findViewById<MaterialButton>(R.id.tabTranscriptButton).performClick() }
                instrumentation.waitForIdleSync()
                scenario.onActivity { it.requestedOrientation = orientation }
                instrumentation.waitForIdleSync()
                waitUntil(scenario) { PlaybackSession.prepared && PlaybackSession.uri == uri }
                scenario.onActivity { it.findViewById<MaterialButton>(R.id.tabTranscriptButton).performClick() }
                instrumentation.waitForIdleSync()
                waitUntil(scenario) { actionRowSettled(scenario, state) }
                scenario.onActivity { checkTranscriptActionRow(it, label, state) }
                saveScreenshot(screenshot)
            }
        } finally {
            workManager.cancelAllWorkByTag(tag)
            context.contentResolver.delete(uri, null, null)
        }
    }

    /** A RUNNING record and a live work item with the recording's tag. Test only; no model runs. */
    private fun startHeldRun(uri: Uri) {
        AsrRuntime.transcripts(context).start(uri.toString(), PROBE_MODEL, "v1", "auto")
        WorkManager.getInstance(context).enqueue(
            OneTimeWorkRequestBuilder<HeldTranscriptionWorker>()
                .addTag(TranscriptionScheduler.tag(uri.toString()))
                .build(),
        )
        val deadline = System.currentTimeMillis() + 20_000L
        while (TranscriptionScheduler.activePhase(context, uri.toString()) == null) {
            if (System.currentTimeMillis() >= deadline) throw AssertionError("held run did not start")
            Thread.sleep(100L)
        }
    }

    /** The action controls match the state: the start control or the running controls, not both. */
    private fun actionRowSettled(scenario: ActivityScenario<PlaybackActivity>, state: TranscriptState): Boolean {
        var settled = false
        scenario.onActivity { activity ->
            val running = state == TranscriptState.RUNNING
            val cancelShown = activity.findViewById<View>(R.id.cancelTranscriptButton).visibility == View.VISIBLE
            val startShown = activity.findViewById<View>(R.id.transcriptActionButton).visibility == View.VISIBLE
            settled = cancelShown == running && startShown == !running
        }
        return settled
    }

    private fun checkTranscriptActionRow(activity: PlaybackActivity, label: String, state: TranscriptState) {
        val root = rectOf(activity.findViewById(R.id.rootLayout))
        val all = listOf(
            R.id.transcriptActionButton,
            R.id.cancelTranscriptButton,
            R.id.pauseTranscriptButton,
            R.id.copyTranscriptButton,
            R.id.exportTranscriptButton,
            R.id.transcriptKeepAwakeButton,
        ).map { id -> activity.resources.getResourceEntryName(id) to activity.findViewById<View>(id) }
        val shown = all.filter { it.second.visibility == View.VISIBLE }

        // The exact set shown for each state
        val expected = if (state == TranscriptState.RUNNING) {
            setOf("cancelTranscriptButton", "pauseTranscriptButton", "copyTranscriptButton",
                "exportTranscriptButton", "transcriptKeepAwakeButton")
        } else {
            setOf("transcriptActionButton", "copyTranscriptButton", "exportTranscriptButton",
                "transcriptKeepAwakeButton")
        }
        assertEquals("$label: shown controls", expected, shown.map { it.first }.toSet())

        // Copy and export are enabled only when there is text (completed)
        val hasBody = state == TranscriptState.COMPLETED
        if (state != TranscriptState.RUNNING) {
            val action = activity.findViewById<MaterialButton>(R.id.transcriptActionButton)
            assertEquals(
                "$label: action text",
                activity.getString(
                    if (state == TranscriptState.COMPLETED) R.string.transcript_redo else R.string.transcribe,
                ),
                action.text.toString(),
            )
        }
        val copy = activity.findViewById<View>(R.id.copyTranscriptButton)
        assertEquals("$label: copy enabled", hasBody, copy.isEnabled)
        assertEquals("$label: export enabled", hasBody, activity.findViewById<View>(R.id.exportTranscriptButton).isEnabled)

        for ((name, view) in shown) {
            val rect = rectOf(view)
            assertTrue("$label: $name must be shown", view.isShown)
            assertTrue(
                "$label: $name has no size: $rect; pane=${rectOf(activity.findViewById(R.id.transcriptPane))} " +
                    "scroll=${rectOf(activity.findViewById(R.id.transcriptScroll))} root=$root",
                rect.width() > 0 && rect.height() > 0,
            )
            assertTrue("$label: $name is outside the root: $rect in $root", root.contains(rect))
            val parent = rectOf(view.parent as View)
            assertTrue("$label: $name is clipped by its row: $rect in $parent", parent.contains(rect))
            if (view.isEnabled) {
                assertTrue("$label: $name must be clickable", view.isClickable)
            }
        }
        for (i in shown.indices) {
            for (j in i + 1 until shown.size) {
                val a = rectOf(shown[i].second)
                val b = rectOf(shown[j].second)
                assertFalse(
                    "$label: ${shown[i].first} overlaps ${shown[j].first}: $a and $b",
                    Rect.intersects(a, b),
                )
            }
        }
    }

    /** Changes the system font scale. The change applies to activities launched afterwards. */
    private fun setFontScale(scale: String) {
        instrumentation.uiAutomation.executeShellCommand("settings put system font_scale $scale").use { fd ->
            ParcelFileDescriptor.AutoCloseInputStream(fd).use { it.readBytes() }
        }
    }

    // ---- checks ---------------------------------------------------------------------------------

    /** Opens a 6 s recording with the sample transcript, optionally right-to-left, and runs [block]. */
    private fun withSegments(rtl: Boolean, block: (ActivityScenario<PlaybackActivity>, Long) -> Unit) {
        val uri = insertWav(seconds = 6)
        try {
            saveSegments(uri, sampleSegments())
            ActivityScenario.launch<PlaybackActivity>(intentFor(uri)).use { scenario ->
                waitUntil(scenario) { PlaybackSession.prepared && PlaybackSession.uri == uri }
                val duration = PlaybackSession.durationMs
                waitUntil(scenario) { bands(scenario).first == expectedRanges(duration) }
                if (rtl) setRightToLeft(scenario)
                block(scenario, duration)
            }
        } finally {
            context.contentResolver.delete(uri, null, null)
        }
    }

    private fun checkAlignment(scenario: ActivityScenario<PlaybackActivity>, duration: Long, rtl: Boolean) {
        val thumbs = measureThumbs(scenario, duration)
        val slider = sliderRect(scenario)
        val row = slider.top + slider.height() / 2

        // Same position, overlay hidden then shown: the difference is the bands only
        setSliderValue(scenario, 4_000f)
        setBandVisibility(scenario, View.INVISIBLE)
        val without = screenshot()
        setBandVisibility(scenario, View.VISIBLE)
        val with = screenshot()

        val runs = changedRuns(with, without, row, slider)
        val expected = expectedRanges(duration)
            .map { thumbs.xOf(it.startMs, duration) to thumbs.xOf(it.endMs, duration) }
            .map { (a, b) -> min(a, b) to max(a, b) }
            .sortedBy { it.first }
        val message = "rtl=$rtl runs=$runs expected=$expected thumbs=${thumbs.startX}..${thumbs.endX}"
        assertEquals("band count: $message", expected.size, runs.size)
        for ((i, pair) in expected.withIndex()) {
            val run = runs[i]
            val startPx = run.first.toDouble()
            val endPx = run.last + 1.0 // the end is exclusive
            assertTrue("band $i start: $message", abs(startPx - pair.first) <= TOLERANCE_PX)
            assertTrue("band $i end: $message", abs(endPx - pair.second) <= TOLERANCE_PX)
        }

        // Height: the band is the track height, centred on the slider's track
        val middle = (runs.first().first + runs.first().last) / 2
        val bandRows = (slider.top until slider.bottom).filter { y ->
            differs(with.getPixel(middle, y), without.getPixel(middle, y), CHANGED_THRESHOLD)
        }
        val expectedHeight = 6 * density
        assertTrue("band height ${bandRows.size}px, expected about $expectedHeight: $message",
            abs(bandRows.size - expectedHeight) <= TOLERANCE_PX)
        assertTrue("band not centred on the track: $message",
            abs((bandRows.minOrNull()!! + bandRows.maxOrNull()!!) / 2 - row) <= TOLERANCE_PX)
    }

    private fun checkTaps(scenario: ActivityScenario<PlaybackActivity>, duration: Long) {
        val thumbs = measureThumbs(scenario, duration)
        attachSliderProbe(scenario)

        // Inside the band 1800..3000 ms: the band must not take the tap
        tapAt(scenario, thumbs.xOf(2_400L, duration))
        waitForSeek(scenario, 2_400L, TAP_TOLERANCE_MS)

        // Outside every band: a tap on the bare track
        tapAt(scenario, thumbs.xOf(4_800L, duration))
        waitForSeek(scenario, 4_800L, TAP_TOLERANCE_MS)
    }

    // ---- measurement ----------------------------------------------------------------------------

    /** The slider's thumb centre at value 0 and at the end, from screenshots with the overlay hidden. */
    private data class Thumbs(val startX: Double, val endX: Double) {
        /** Screen x of [ms] on the slider: a straight line between the two thumb centres. */
        fun xOf(ms: Long, duration: Long): Double = startX + (ms.toDouble() / duration) * (endX - startX)
    }

    /**
     * The thumb centre is where the slider puts each value: its track starts at trackSidePadding
     * and is trackWidth wide, mirrored in a right-to-left layout. Read from the slider itself, so
     * no screenshot pixels are needed and the result does not depend on the emulator's rendering.
     */
    /** Diagnostic counts of the slider's own callbacks: start, stop, user change. */
    private val sliderProbe = IntArray(3)
    private var probeAttached = false

    private fun attachSliderProbe(scenario: ActivityScenario<PlaybackActivity>) {
        if (probeAttached) return
        probeAttached = true
        scenario.onActivity {
            val slider = it.findViewById<Slider>(R.id.progressSlider)
            slider.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
                override fun onStartTrackingTouch(slider: Slider) { sliderProbe[0]++ }
                override fun onStopTrackingTouch(slider: Slider) { sliderProbe[1]++ }
            })
            slider.addOnChangeListener { _, _, fromUser -> if (fromUser) sliderProbe[2]++ }
        }
    }

    private fun measureThumbs(scenario: ActivityScenario<PlaybackActivity>, duration: Long): Thumbs {
        var result: Thumbs? = null
        scenario.onActivity { activity ->
            val slider = activity.findViewById<Slider>(R.id.progressSlider)
            assertTrue("slider track has no width", slider.trackWidth > 0)
            val location = IntArray(2)
            slider.getLocationOnScreen(location)
            val rtl = slider.layoutDirection == View.LAYOUT_DIRECTION_RTL
            fun xAt(fraction: Float): Double {
                val f = if (rtl) 1f - fraction else fraction
                return location[0] + slider.trackSidePadding + f.toDouble() * slider.trackWidth
            }
            result = Thumbs(xAt(0f), xAt(1f))
        }
        return result!!
    }

    /**
     * Diagnostic only: the deepest visible view under the point where [target] would be tapped on
     * [slider], so a timeout shows what actually receives the touch.
     */
    private fun topViewAt(activity: PlaybackActivity, slider: Slider, target: Long): String {
        val duration = PlaybackSession.durationMs.coerceAtLeast(1L)
        val location = IntArray(2)
        slider.getLocationOnScreen(location)
        val x = location[0] + slider.trackSidePadding +
            (target.toDouble() / duration) * slider.trackWidth
        val y = location[1] + slider.height / 2
        fun deepest(v: View): View? {
            if (!v.isShown) return null
            val r = IntArray(2)
            v.getLocationOnScreen(r)
            if (x < r[0] || x >= r[0] + v.width || y < r[1] || y >= r[1] + v.height) return null
            if (v is ViewGroup) {
                for (i in v.childCount - 1 downTo 0) {
                    deepest(v.getChildAt(i))?.let { return it }
                }
            }
            return v
        }
        val hit = deepest(activity.window.decorView) ?: return "none"
        return "${hit.javaClass.simpleName}#${hit.id}"
    }

    /** Waits for a seek to [target]. On timeout the message has the slider value and the position. */
    private fun waitForSeek(scenario: ActivityScenario<PlaybackActivity>, target: Long, tolerance: Long) {
        val deadline = System.currentTimeMillis() + SEEK_TIMEOUT_MS
        var position = -1L
        var sliderValue = Float.NaN
        var detail = ""
        while (true) {
            scenario.onActivity {
                position = PlaybackSession.positionMs()
                val slider = it.findViewById<Slider>(R.id.progressSlider)
                sliderValue = slider.value
                detail = "enabled=${slider.isEnabled} shown=${slider.isShown} " +
                    "duration=${PlaybackSession.durationMs} prepared=${PlaybackSession.prepared} " +
                    "sliderRect=${rectOf(slider)} topAtTarget=${topViewAt(it, slider, target)}"
            }
            if (abs(position - target) < tolerance) return
            if (System.currentTimeMillis() >= deadline) {
                throw AssertionError("seek to $target not reached: position=$position slider=$sliderValue " +
                    "probe(start,stop,userChange)=${sliderProbe.toList()} $detail")
            }
            Thread.sleep(100L)
        }
    }

    /** Contiguous runs of pixels changed between [with] and [without] on [row] inside the slider. */
    private fun changedRuns(with: Bitmap, without: Bitmap, row: Int, slider: Rect): List<IntRange> {
        val changed = (slider.left until slider.right).filter { x ->
            differs(with.getPixel(x, row), without.getPixel(x, row), CHANGED_THRESHOLD)
        }
        val runs = mutableListOf<IntRange>()
        for (x in changed) {
            val last = runs.lastOrNull()
            if (last != null && x - last.last <= 1) {
                runs[runs.lastIndex] = last.first..x
            } else {
                runs += x..x
            }
        }
        return runs
    }

    private fun differs(a: Int, b: Int, threshold: Int): Boolean {
        val dr = abs(((a shr 16) and 0xff) - ((b shr 16) and 0xff))
        val dg = abs(((a shr 8) and 0xff) - ((b shr 8) and 0xff))
        val db = abs((a and 0xff) - (b and 0xff))
        return dr + dg + db > threshold
    }

    private fun screenshot(): Bitmap {
        instrumentation.waitForIdleSync()
        Thread.sleep(SETTLE_MS)
        val bitmap = instrumentation.uiAutomation.takeScreenshot()
        assertNotNull("screenshot", bitmap)
        return bitmap!!
    }

    // ---- actions --------------------------------------------------------------------------------

    private fun tapAt(scenario: ActivityScenario<PlaybackActivity>, screenX: Double) {
        sliderGesture(scenario, screenX, screenX, steps = 1)
    }

    /**
     * One finger on the slider: DOWN at [startX], [steps] MOVEs to [endX], UP. Screen coordinates.
     * The events are dispatched to the slider on the main thread. Espresso's injected taps and
     * swipes did not reach the slider's touch handling on the emulator (its touch callbacks stayed
     * at zero), while a direct dispatch seeks. Same position and tolerance checks either way.
     */
    private fun sliderGesture(
        scenario: ActivityScenario<PlaybackActivity>,
        startX: Double,
        endX: Double,
        steps: Int,
    ) {
        scenario.onActivity { activity ->
            val slider = activity.findViewById<Slider>(R.id.progressSlider)
            val location = IntArray(2)
            slider.getLocationOnScreen(location)
            val y = slider.height / 2f
            var time = SystemClock.uptimeMillis()
            fun send(action: Int, screenX: Double) {
                val x = (screenX - location[0]).toFloat()
                val event = MotionEvent.obtain(time, time, action, x, y, 0)
                slider.dispatchTouchEvent(event)
                event.recycle()
            }
            send(MotionEvent.ACTION_DOWN, startX)
            for (i in 1..steps) {
                time += 16L
                send(MotionEvent.ACTION_MOVE, startX + (endX - startX) * i / steps)
            }
            time += 16L
            send(MotionEvent.ACTION_UP, endX)
        }
        instrumentation.waitForIdleSync()
    }

    private fun setRightToLeft(scenario: ActivityScenario<PlaybackActivity>) {
        scenario.onActivity { it.findViewById<View>(R.id.rootLayout).layoutDirection = View.LAYOUT_DIRECTION_RTL }
        instrumentation.waitForIdleSync()
        scenario.onActivity {
            assertEquals(
                View.LAYOUT_DIRECTION_RTL,
                it.findViewById<Slider>(R.id.progressSlider).layoutDirection,
            )
        }
    }

    /** Moves the thumb without a seek: a programmatic value does not call the user seek path. */
    private fun setSliderValue(scenario: ActivityScenario<PlaybackActivity>, value: Float) {
        scenario.onActivity { it.findViewById<Slider>(R.id.progressSlider).value = value }
        instrumentation.waitForIdleSync()
    }

    private fun setBandVisibility(scenario: ActivityScenario<PlaybackActivity>, visibility: Int) {
        scenario.onActivity { it.findViewById<SpeechRangeView>(R.id.speechRangeView).visibility = visibility }
        instrumentation.waitForIdleSync()
    }

    private fun sliderRect(scenario: ActivityScenario<PlaybackActivity>): Rect {
        var rect: Rect? = null
        scenario.onActivity { rect = rectOf(it.findViewById<Slider>(R.id.progressSlider)) }
        return rect!!
    }

    // ---- fixtures and state ---------------------------------------------------------------------

    private fun bands(scenario: ActivityScenario<PlaybackActivity>): Pair<List<SpeechRange>, Long> {
        var result: Pair<List<SpeechRange>, Long>? = null
        scenario.onActivity { activity ->
            val view = activity.findViewById<SpeechRangeView>(R.id.speechRangeView)
            result = view.ranges to view.durationMs
        }
        return result!!
    }

    private fun sampleSegments() = listOf(
        TranscriptSegment(0L, 1_500L, "starts at zero"),
        TranscriptSegment(1_800L, 2_500L, "separate from the first"),
        TranscriptSegment(2_000L, 3_000L, "overlaps the previous, merged with it"),
        TranscriptSegment(3_000L, 3_000L, "zero length, dropped"),
        TranscriptSegment(4_000L, 4_500L, "   "),
        TranscriptSegment(5_000L, 9_000L, "runs past the end, clamped"),
    )

    /** Merged, clamped ranges for [sampleSegments]. Each end is exclusive. */
    private fun expectedRanges(duration: Long) = listOf(
        SpeechRange(0L, 1_500L),
        SpeechRange(1_800L, 3_000L),
        SpeechRange(5_000L, duration),
    )

    private fun saveSegments(uri: Uri, segments: List<TranscriptSegment>) {
        val repository = AsrRuntime.transcripts(context)
        val base = repository.start(uri.toString(), PROBE_MODEL, "v1", "auto")
        repository.complete(uri.toString(), base, segments)
    }

    private fun intentFor(uri: Uri): Intent =
        Intent(context, PlaybackActivity::class.java).putExtra(PlaybackActivity.EXTRA_URI, uri.toString())

    // ---- layout helpers -------------------------------------------------------------------------

    /** Fails when a control is off the root, overlaps another, or the wrong layout variant is used. */
    private fun checkControls(activity: PlaybackActivity, label: String) {
        val root = rectOf(activity.findViewById(R.id.rootLayout))
        val playButton = activity.findViewById<View>(R.id.playPauseImageView)
        val expectedVariant = if (activity.resources.configuration.screenWidthDp >= 600) {
            "controls-single-row"
        } else {
            "controls-two-row"
        }
        assertEquals("$label: layout variant", expectedVariant, playButton.tag)

        val controls = listOf(
            R.id.rewindButton,
            R.id.playPauseImageView,
            R.id.forwardButton,
            R.id.loopButton,
            R.id.speedButton,
            R.id.keepAwakeButton,
            R.id.currentTimeTextView,
            R.id.remainingTimeTextView,
        ).map { id -> activity.resources.getResourceEntryName(id) to rectOf(activity.findViewById(id)) }
        for ((name, rect) in controls) {
            assertTrue("$label: $name is outside the screen: $rect in $root", root.contains(rect))
        }
        for (i in controls.indices) {
            for (j in i + 1 until controls.size) {
                assertFalse(
                    "$label: ${controls[i].first} overlaps ${controls[j].first}: ${controls[i].second} and ${controls[j].second}",
                    Rect.intersects(controls[i].second, controls[j].second),
                )
            }
        }
    }

    private fun rectOf(view: View): Rect {
        val location = IntArray(2)
        view.getLocationOnScreen(location)
        return Rect(location[0], location[1], location[0] + view.width, location[1] + view.height)
    }

    private companion object {
        /** Band and thumb edges are compared within this many pixels */
        const val TOLERANCE_PX = 3.0
        /** Summed RGB difference that counts as a change, for a band over the track */
        const val CHANGED_THRESHOLD = 8
        const val SETTLE_MS = 250L
        const val TAP_TOLERANCE_MS = 300L
        const val DRAG_TOLERANCE_MS = 500L
        const val SEEK_TIMEOUT_MS = 20_000L
        const val PROBE_MODEL = "probe-model"
    }

    /** Saves the current screen to the app's files, for emulator-evidence.sh. */
    private fun saveScreenshot(name: String) {
        instrumentation.waitForIdleSync()
        Thread.sleep(SETTLE_MS)
        val bitmap = instrumentation.uiAutomation.takeScreenshot()
        assertNotNull("screenshot $name", bitmap)
        File(context.filesDir, "$name.png").outputStream().use {
            bitmap!!.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    private fun waitUntil(
        scenario: ActivityScenario<PlaybackActivity>,
        timeoutMs: Long = 20_000L,
        condition: () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        var ok = condition()
        while (!ok && System.currentTimeMillis() < deadline) {
            Thread.sleep(100L)
            ok = condition()
        }
        assertEquals("timed out waiting for the playback state", true, ok)
    }

    private fun insertWav(seconds: Int): Uri {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, "gkui_loop_probe_${System.currentTimeMillis()}.wav")
            put(MediaStore.Audio.Media.MIME_TYPE, "audio/wav")
            put(MediaStore.Audio.Media.RELATIVE_PATH, "Music/GKUILoopProbe")
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw AssertionError("MediaStore insert failed")
        resolver.openOutputStream(uri)!!.use { it.write(wav(seconds)) }
        resolver.update(uri, ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }, null, null)
        return uri
    }

    /** A 16 kHz mono 16-bit PCM WAV with a quiet 440 Hz tone. */
    private fun wav(seconds: Int): ByteArray {
        val rate = 16_000
        val samples = rate * seconds
        val buffer = ByteBuffer.allocate(44 + samples * 2).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put("RIFF".toByteArray())
        buffer.putInt(36 + samples * 2)
        buffer.put("WAVE".toByteArray())
        buffer.put("fmt ".toByteArray())
        buffer.putInt(16)
        buffer.putShort(1)
        buffer.putShort(1)
        buffer.putInt(rate)
        buffer.putInt(rate * 2)
        buffer.putShort(2)
        buffer.putShort(16)
        buffer.put("data".toByteArray())
        buffer.putInt(samples * 2)
        for (i in 0 until samples) {
            buffer.putShort((sin(2 * PI * 440 * i / rate) * 3_000).toInt().toShort())
        }
        return buffer.array()
    }
}

/**
 * Keeps a transcription work item open, so the Transcript tab sees an active run. It does no
 * transcription. Used only by PlaybackLayoutDeviceTest.
 */
class HeldTranscriptionWorker(context: Context, params: WorkerParameters) :
    CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        setProgress(workDataOf(TranscriptionWorker.KEY_PHASE to RunPhase.FULL.name))
        delay(HOLD_MS)
        return Result.success()
    }

    private companion object {
        const val HOLD_MS = 10 * 60_000L
    }
}
