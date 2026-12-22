package com.mike.vigiatv

import android.app.ActivityManager
import android.content.Context

class RamOptimizer(
    private val context: Context,
    private val metrics: SystemMetrics,
    private val prefs: PrefsStore
) {

    fun optimizeAllEligible(reason: String, foregroundPkg: String?): OptimizationResult {
        val before = metrics.readRam()
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val excluded = prefs.getExcludedPackages()
        val apps = metrics.listManagedApps(excluded)
        var candidates = 0
        var skippedFg = ""

        for (app in apps) {
            if (app.isProtected || app.excluded) continue
            if (foregroundPkg != null && app.packageName == foregroundPkg) {
                skippedFg = app.packageName
                continue
            }
            try {
                am.killBackgroundProcesses(app.packageName)
                candidates += 1
            } catch (_: Exception) {
            }
        }

        try {
            Thread.sleep(260L)
        } catch (_: InterruptedException) {
        }

        val after = metrics.readRam()
        val freedMb = (after.availMb - before.availMb).coerceAtLeast(0)
        val now = System.currentTimeMillis()
        prefs.recordOptimization(freedMb, now)
        val skippedNote = if (skippedFg.isNotBlank()) " (en uso omitida)" else ""
        prefs.addLog(
            if (reason.contains("Inicio")) "BOOT" else "RAM",
            "$reason: $candidates apps gestionadas · ${freedMb} MB liberados (${before.usedPercent}% → ${after.usedPercent}%)$skippedNote"
        )
        return OptimizationResult(
            killedCandidates = candidates,
            freedMb = freedMb,
            beforePercent = before.usedPercent,
            afterPercent = after.usedPercent,
            availAfterMb = after.availMb,
            skippedForeground = skippedFg
        )
    }

    fun optimizeSinglePackage(pkg: String, label: String): Int {
        val excluded = prefs.getExcludedPackages()
        if (excluded.contains(pkg)) return -1
        val dynamicProtected = metrics.buildProtectedPackages()
        val appInfo = try {
            context.packageManager.getApplicationInfo(pkg, 0)
        } catch (_: Exception) {
            return -1
        }
        if (metrics.getProtectReason(pkg, appInfo, dynamicProtected) != null) return -1

        val before = metrics.readRam()
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        try {
            am.killBackgroundProcesses(pkg)
        } catch (_: Exception) {
            return -1
        }

        try {
            Thread.sleep(200L)
        } catch (_: InterruptedException) {
        }

        val after = metrics.readRam()
        val freedMb = (after.availMb - before.availMb).coerceAtLeast(0)
        prefs.recordOptimization(freedMb, System.currentTimeMillis())
        prefs.addLog("APP", "Cierre al salir de $label · ${freedMb} MB liberados")
        return freedMb
    }
}
