package com.poise.android.rek

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityButtonController
import android.content.Intent
import android.view.accessibility.AccessibilityEvent

/** User-invoked assistive shortcut. No window inspection, gestures, keys or audio capture. */
class RekControlAccessibilityService : AccessibilityService() {
    private var controller: AccessibilityButtonController? = null
    private val callback = object : AccessibilityButtonController.AccessibilityButtonCallback() {
        override fun onClicked(controller: AccessibilityButtonController) {
            val state = MicService.state.value
            if (state.active && state.screenReady && !state.finalizing) {
                startService(Intent(this@RekControlAccessibilityService, MicService::class.java).setAction(MicService.PAUSE))
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        controller?.unregisterAccessibilityButtonCallback(callback)
        controller = accessibilityButtonController
        controller?.registerAccessibilityButtonCallback(callback)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit
    override fun onDestroy() {
        controller?.unregisterAccessibilityButtonCallback(callback)
        controller = null
        super.onDestroy()
    }
}
