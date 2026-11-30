package com.durak.assistant

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent

class DurakAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: DurakAccessibilityService? = null
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Menține fereastra TYPE_ACCESSIBILITY_OVERLAY activă peste jocuri full-screen pe HyperOS
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }
}
