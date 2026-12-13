package com.poise.android.rek

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityButtonController
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager

/**
 * User-enabled assistive service. It only:
 *  - receives accessibility-shortcut clicks to pause/resume a recording the user started;
 *  - hosts REK's own floating controls as an accessibility overlay (works over games without the
 *    "display over other apps" permission).
 * No window inspection, gestures, key filtering or event content is used. While enabled, Android's
 * audio policy treats this app as an accessibility service when sharing the microphone during calls
 * (developer.android.com/media/platform/sharing-audio-input); it never unlocks the remote call audio.
 */
class RekControlAccessibilityService : AccessibilityService() {
    companion object {
        @Volatile var instance: RekControlAccessibilityService? = null
            private set
        fun isEnabled(context: Context): Boolean {
            val manager = context.getSystemService(AccessibilityManager::class.java) ?: return false
            val component = ComponentName(context, RekControlAccessibilityService::class.java)
            return manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK).any { info ->
                val service = info.resolveInfo.serviceInfo
                ComponentName(service.packageName, service.name) == component
            }
        }
    }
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
        instance = this
        controller?.unregisterAccessibilityButtonCallback(callback)
        controller = accessibilityButtonController
        controller?.registerAccessibilityButtonCallback(callback)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit
    override fun onUnbind(intent: Intent?): Boolean { if (instance === this) instance = null; return super.onUnbind(intent) }
    override fun onDestroy() {
        if (instance === this) instance = null
        controller?.unregisterAccessibilityButtonCallback(callback)
        controller = null
        super.onDestroy()
    }
}
