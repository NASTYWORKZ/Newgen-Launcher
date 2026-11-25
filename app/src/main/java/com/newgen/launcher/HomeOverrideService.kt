package com.newgen.launcher

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent

/**
 * For devices that won't let another app be the default Home (Fire OS): whenever the stock
 * launcher comes to the front, open NewGen instead. Only does anything once the user (or adb)
 * enables it under Accessibility.
 */
class HomeOverrideService : AccessibilityService() {

    private val stockLaunchers by lazy {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        packageManager.queryIntentActivities(home, 0)
            .filter { it.priority > 0 }
            .map { it.activityInfo.packageName }
            .filter { it != packageName }
            .toSet()
    }

    /** Set by a long-press of Home: the user asked for the stock launcher, so leave it alone. */
    private var allowStock = false

    /**
     * Take the Home key before the system sees it (a system-handled Home press blocks other apps
     * from opening for 5 seconds). Short press opens NewGen; holding Home opens the stock launcher.
     */
    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode != KeyEvent.KEYCODE_HOME) return false
        if (event.action == KeyEvent.ACTION_UP) {
            if (event.eventTime - event.downTime >= LONG_PRESS_MS) {
                allowStock = true
                performGlobalAction(GLOBAL_ACTION_HOME)
            } else {
                allowStock = false
                openNewGen()
            }
        }
        return true
    }

    /** Covers boot and anything else that brings the stock launcher forward without a Home press. */
    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        if (allowStock || pkg !in stockLaunchers) return
        openNewGen()
    }

    private fun openNewGen() {
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        )
    }

    private companion object { const val LONG_PRESS_MS = 600L }

    override fun onInterrupt() {}
}
