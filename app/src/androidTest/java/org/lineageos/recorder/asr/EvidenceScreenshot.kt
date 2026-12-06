/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.recorder.asr

import android.app.Instrumentation
import android.content.Context
import android.graphics.Bitmap
import android.view.accessibility.AccessibilityNodeInfo
import java.io.File

private const val DIALOG_PATTERN = "isn['\u2019]t responding"
private const val SETTLE_MS = 500L
private const val MAX_DISMISSALS = 3

/**
 * Saves the current screen to the app's files, for emulator-evidence.sh.
 *
 * On the emulator a system "isn't responding" dialog (for the launcher) can cover the screen. It is
 * dismissed with its Wait button only. Close app is never pressed. If a dialog is still shown after
 * the dismissals, or it appears during the capture, the test fails: a screenshot with a system dialog
 * over the app is not saved as evidence.
 */
internal fun saveEvidenceScreenshot(instrumentation: Instrumentation, context: Context, name: String) {
    instrumentation.waitForIdleSync()
    var dismissals = 0
    while (systemDialogShown(instrumentation)) {
        if (dismissals++ >= MAX_DISMISSALS) {
            throw AssertionError("$name: a system dialog is still shown after $MAX_DISMISSALS dismissals")
        }
        clickWaitButton(instrumentation)
        Thread.sleep(SETTLE_MS)
        instrumentation.waitForIdleSync()
    }
    Thread.sleep(SETTLE_MS)
    val bitmap: Bitmap = instrumentation.uiAutomation.takeScreenshot()
        ?: throw AssertionError("$name: no screenshot")
    if (systemDialogShown(instrumentation)) {
        throw AssertionError("$name: a system dialog appeared during the capture")
    }
    File(context.filesDir, "$name.png").outputStream().use {
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
    }
}

/** The roots of the active window and of every window the accessibility layer reports. */
private fun windowRoots(instrumentation: Instrumentation): List<AccessibilityNodeInfo> {
    val roots = mutableListOf<AccessibilityNodeInfo>()
    instrumentation.uiAutomation.rootInActiveWindow?.let { roots += it }
    instrumentation.uiAutomation.windows.orEmpty().forEach { window -> window.root?.let { roots += it } }
    return roots
}

private fun systemDialogShown(instrumentation: Instrumentation): Boolean {
    val pattern = Regex(DIALOG_PATTERN)
    return windowRoots(instrumentation).any { root ->
        root.findAccessibilityNodeInfosByText("responding").any { node ->
            node.text?.toString()?.let { pattern.containsMatchIn(it) } == true
        }
    }
}

/** Clicks the node whose text is exactly "Wait", or its clickable parent. Returns whether it clicked. */
private fun clickWaitButton(instrumentation: Instrumentation): Boolean {
    for (root in windowRoots(instrumentation)) {
        for (node in root.findAccessibilityNodeInfosByText("Wait")) {
            if (node.text?.toString() != "Wait") continue
            var target: AccessibilityNodeInfo? = node
            while (target != null && !target.isClickable) target = target.parent
            if (target != null && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        }
    }
    return false
}
