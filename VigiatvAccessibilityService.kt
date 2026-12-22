package com.mike.vigiatv

import android.accessibilityservice.AccessibilityService
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.Locale

class VigiatvAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        isRunning = true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return

        // Si el asistente tiene una petición explícita y temporal de Forzar detención
        val pendingPkg = pendingForceStopPkg
        val nowElapsed = SystemClock.elapsedRealtime()
        if (pendingPkg != null && nowElapsed <= pendingUntilElapsedMs) {
            if (pkg == "com.android.settings" || pkg == "com.android.tv.settings") {
                handleAssistedForceStop(pendingPkg)
                return
            }
        } else if (pendingPkg != null && nowElapsed > pendingUntilElapsedMs) {
            pendingForceStopPkg = null
            pendingStep = 0
        }

        if (pkg != "com.android.settings" &&
            pkg != "com.android.tv.settings" &&
            pkg != "com.android.systemui"
        ) {
            val prev = lastForegroundPkg
            lastForegroundPkg = pkg
            if (prev != null && prev != pkg) {
                VigiatvService.onExternalAppExited(applicationContext, prev, pkg)
            }
        }
    }

    private fun handleAssistedForceStop(targetPkg: String) {
        val root = rootInActiveWindow ?: return
        if (pendingStep == 1) {
            val forceNode = findClickableNodeByLabels(
                root,
                arrayOf("forzar detención", "forzar detencion", "force stop")
            )
            if (forceNode != null) {
                if (forceNode.isEnabled) {
                    val clicked = forceNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    if (clicked) {
                        pendingStep = 2
                    } else {
                        clearPendingAndReturn(targetPkg, "No se pudo pulsar Forzar detención")
                    }
                } else {
                    clearPendingAndReturn(targetPkg, "App ya estaba detenida")
                }
            }
        } else if (pendingStep == 2) {
            val okNode = findClickableNodeByLabels(
                root,
                arrayOf("aceptar", "ok")
            )
            if (okNode != null && okNode.isEnabled) {
                okNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                clearPendingAndReturn(targetPkg, "Forzado asistido aplicado")
            }
        }
    }

    private fun clearPendingAndReturn(targetPkg: String, note: String) {
        pendingForceStopPkg = null
        pendingStep = 0
        pendingUntilElapsedMs = 0L
        try {
            PrefsStore(applicationContext).addLog("APP", "$note: $targetPkg")
        } catch (_: Exception) {
        }
        try {
            performGlobalAction(GLOBAL_ACTION_BACK)
        } catch (_: Exception) {
        }
    }

    private fun findClickableNodeByLabels(
        root: AccessibilityNodeInfo,
        labels: Array<String>
    ): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < 120) {
            val node = queue.removeFirst()
            visited += 1
            val txt = (node.text?.toString() ?: "").trim().lowercase(Locale.US)
            val desc = (node.contentDescription?.toString() ?: "").trim().lowercase(Locale.US)
            for (label in labels) {
                if (txt == label || desc == label) {
                    var candidate: AccessibilityNodeInfo? = node
                    var depth = 0
                    while (candidate != null && !candidate.isClickable && depth < 4) {
                        candidate = candidate.parent
                        depth += 1
                    }
                    if (candidate != null) return candidate
                    return node
                }
            }
            for (i in 0 until node.childCount) {
                val child = node.getChild(i)
                if (child != null) queue.add(child)
            }
        }
        return null
    }

    override fun onInterrupt() {
    }

    override fun onDestroy() {
        isRunning = false
        instance = null
        super.onDestroy()
    }

    companion object {
        @Volatile
        var isRunning: Boolean = false

        @Volatile
        var instance: VigiatvAccessibilityService? = null

        @Volatile
        var lastForegroundPkg: String? = null

        @Volatile
        private var pendingForceStopPkg: String? = null

        @Volatile
        private var pendingStep: Int = 0

        @Volatile
        private var pendingUntilElapsedMs: Long = 0L

        fun armForceStop(pkg: String) {
            pendingForceStopPkg = pkg
            pendingStep = 1
            pendingUntilElapsedMs = SystemClock.elapsedRealtime() + 6500L
        }
    }
}
