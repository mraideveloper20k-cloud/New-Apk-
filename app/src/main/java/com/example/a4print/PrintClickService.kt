package com.example.a4print

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

// Canon PRINT Business-এর প্রিভিউ স্ক্রিনে "Print" বাটন নিজে চেপে দেয়
// (শুধু আমাদের অ্যাপ থেকে পাঠানোর ২৫ সেকেন্ডের মধ্যে)
class PrintClickService : AccessibilityService() {

    private var lastClick = 0L

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val prefs = getSharedPreferences("a4", MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (now > prefs.getLong("arm", 0L) || now - lastClick < 4000L) return
        val root = rootInActiveWindow ?: return
        if (root.packageName?.toString() != "jp.co.canon.oip.android.opal") return
        // শুধু প্রিভিউ স্ক্রিনে চাপবে (সেখানে "Print Range" লেখা থাকে)
        if (root.findAccessibilityNodeInfosByText("Print Range").isNullOrEmpty()) return
        val nodes = root.findAccessibilityNodeInfosByText("Print") ?: return
        for (n in nodes) {
            val t = n.text?.toString()?.trim() ?: continue
            if (!t.equals("Print", ignoreCase = true)) continue
            var c: AccessibilityNodeInfo? = n
            while (c != null && !c.isClickable) c = c.parent
            if (c != null && c.isEnabled && c.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                lastClick = now
                prefs.edit().putLong("arm", 0L).apply()
                return
            }
        }
    }

    override fun onInterrupt() {}
}
