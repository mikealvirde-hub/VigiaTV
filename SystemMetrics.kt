package com.mike.vigiatv

import android.app.ActivityManager
import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.media.tv.TvInputService
import android.os.Environment
import android.os.Process
import android.os.StatFs
import android.provider.Settings
import java.util.Locale

class SystemMetrics(private val context: Context) {

    fun readRam(): RamSnapshot {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        val totalMb = (info.totalMem / (1024L * 1024L)).toInt().coerceAtLeast(1)
        val availMb = (info.availMem / (1024L * 1024L)).toInt().coerceAtLeast(0)
        val usedMb = (totalMb - availMb).coerceAtLeast(0)
        val pct = ((usedMb.toLong() * 100L) / totalMb.toLong()).toInt().coerceIn(0, 100)
        val thresholdMb = (info.threshold / (1024L * 1024L)).toInt().coerceAtLeast(0)
        return RamSnapshot(
            totalMb = totalMb,
            availMb = availMb,
            usedMb = usedMb,
            usedPercent = pct,
            thresholdMb = thresholdMb,
            lowMemory = info.lowMemory,
            updatedAtMs = System.currentTimeMillis()
        )
    }

    fun readStorageSummary(): String {
        return try {
            val stat = StatFs(Environment.getDataDirectory().path)
            val total = stat.blockCountLong * stat.blockSizeLong
            val avail = stat.availableBlocksLong * stat.blockSizeLong
            val totalGb = total.toDouble() / (1024.0 * 1024.0 * 1024.0)
            val availGb = avail.toDouble() / (1024.0 * 1024.0 * 1024.0)
            String.format(Locale.US, "%.2f GB libres / %.2f GB", availGb, totalGb)
        } catch (_: Exception) {
            "No disponible"
        }
    }

    fun hasUsageStatsPermission(): Boolean {
        return try {
            val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
            val mode = appOps.checkOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            )
            mode == AppOpsManager.MODE_ALLOWED
        } catch (_: Exception) {
            false
        }
    }

    fun queryLatestForegroundPackage(lookbackMs: Long = 120_000L): String? {
        if (!hasUsageStatsPermission()) return null
        return try {
            val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
            val end = System.currentTimeMillis()
            val start = end - lookbackMs
            val events = usm.queryEvents(start, end)
            val event = UsageEvents.Event()
            var latestPkg: String? = null
            var latestTime = 0L
            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                if (event.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND) {
                    if (event.timeStamp >= latestTime && !event.packageName.isNullOrBlank()) {
                        latestTime = event.timeStamp
                        latestPkg = event.packageName
                    }
                }
            }
            latestPkg
        } catch (_: Exception) {
            null
        }
    }

    fun queryRecentUsageMap(): Map<String, Long> {
        val map = HashMap<String, Long>()
        if (!hasUsageStatsPermission()) return map
        return try {
            val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
            val end = System.currentTimeMillis()
            val start = end - (7L * 24L * 60L * 60L * 1000L)
            val stats = usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, start, end)
            if (stats != null) {
                for (item in stats) {
                    val pkg = item.packageName ?: continue
                    val prev = map[pkg] ?: 0L
                    if (item.lastTimeUsed > prev) {
                        map[pkg] = item.lastTimeUsed
                    }
                }
            }
            map
        } catch (_: Exception) {
            map
        }
    }

    fun buildProtectedPackages(): Map<String, String> {
        val protectedMap = HashMap<String, String>()
        protectedMap[context.packageName] = "VigíaTV"

        val pm = context.packageManager

        // Launchers de inicio predeterminados
        try {
            val homeIntent = Intent(Intent.ACTION_MAIN)
            homeIntent.addCategory(Intent.CATEGORY_HOME)
            val homes = pm.queryIntentActivities(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
            for (ri in homes) {
                val pkg = ri.activityInfo?.packageName
                if (!pkg.isNullOrBlank()) {
                    protectedMap[pkg] = "Launcher"
                }
            }
        } catch (_: Exception) {
        }

        // Servicios de entrada de TV (coaxial / HDMI / DroidLogic)
        try {
            val tvIntent = Intent(TvInputService.SERVICE_INTERFACE)
            val inputs = pm.queryIntentServices(tvIntent, 0)
            for (ri in inputs) {
                val pkg = ri.serviceInfo?.packageName
                if (!pkg.isNullOrBlank()) {
                    protectedMap[pkg] = "Entrada TV"
                }
            }
        } catch (_: Exception) {
        }

        // Teclado predeterminado activo
        try {
            val ime = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.DEFAULT_INPUT_METHOD
            )
            if (!ime.isNullOrBlank() && ime.contains("/")) {
                val imePkg = ime.substringBefore("/")
                if (imePkg.isNotBlank()) {
                    protectedMap[imePkg] = "Teclado"
                }
            }
        } catch (_: Exception) {
        }

        return protectedMap
    }

    fun getProtectReason(
        pkg: String,
        appInfo: ApplicationInfo,
        dynamicProtected: Map<String, String>
    ): String? {
        val dyn = dynamicProtected[pkg]
        if (dyn != null) return dyn
        if (pkg == "android") return "Sistema"
        if ((appInfo.flags and ApplicationInfo.FLAG_PERSISTENT) != 0) return "Crítica"

        for (prefix in PROTECTED_PREFIXES) {
            if (pkg.startsWith(prefix)) {
                if (prefix.contains("droidlogic") || prefix.contains("amlogic") ||
                    prefix.contains("mstar") || prefix.contains("cvte")
                ) {
                    return "TV / Coaxial"
                }
                if (prefix.contains("wisdomshare") || prefix.contains("nebula") || prefix.contains("jvc")) {
                    return "Launcher JVC"
                }
                if (prefix.contains("bluetooth") || prefix.contains("wifi")) {
                    return "Red / Control"
                }
                return "Sistema"
            }
        }
        return null
    }

    fun listManagedApps(excluded: Set<String>): List<AppEntry> {
        val pm = context.packageManager
        val dynamicProtected = buildProtectedPackages()
        val usageMap = queryRecentUsageMap()
        val installed = try {
            pm.getInstalledApplications(0)
        } catch (_: Exception) {
            emptyList<ApplicationInfo>()
        }

        val results = ArrayList<AppEntry>()
        for (info in installed) {
            val pkg = info.packageName ?: continue
            val isSys = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            val hasLaunch = pm.getLaunchIntentForPackage(pkg) != null
            val reason = getProtectReason(pkg, info, dynamicProtected)
            val isImportantTvPkg = reason != null && (
                reason == "Launcher" || reason == "Entrada TV" ||
                    reason == "TV / Coaxial" || reason == "Launcher JVC" ||
                    pkg == context.packageName
                )

            // Mostrar todas las apps de usuario / lanzables + críticos de TV visibles
            if (isSys && !hasLaunch && !isImportantTvPkg) continue

            val label = try {
                pm.getApplicationLabel(info)?.toString()?.trim().orEmpty().ifBlank { pkg }
            } catch (_: Exception) {
                pkg
            }

            results.add(
                AppEntry(
                    packageName = pkg,
                    label = label,
                    isSystem = isSys,
                    isProtected = reason != null,
                    protectReason = reason ?: "",
                    lastUsedMs = usageMap[pkg] ?: 0L,
                    excluded = excluded.contains(pkg)
                )
            )
        }

        // Orden: apps de usuario activas primero, luego excluidas, luego protegidas
        results.sortWith(compareBy<AppEntry>({ if (it.isProtected) 2 else if (it.excluded) 1 else 0 }, { it.label.lowercase(Locale.US) }))
        return results
    }

    fun formatRelativeAge(timestampMs: Long): String {
        if (timestampMs <= 0L) return "Sin registro de uso"
        val diffMin = ((System.currentTimeMillis() - timestampMs) / 60_000L).coerceAtLeast(0L)
        if (diffMin < 1L) return "Usada recién"
        if (diffMin < 60L) return "Hace ${diffMin} min"
        val hours = diffMin / 60L
        if (hours < 24L) return "Hace ${hours} h"
        val days = hours / 24L
        return "Hace ${days} d"
    }

    companion object {
        private val PROTECTED_PREFIXES = arrayOf(
            "com.android.systemui",
            "com.android.settings",
            "com.android.tv.settings",
            "com.android.providers.",
            "com.android.inputmethod.",
            "com.android.keychain",
            "com.android.packageinstaller",
            "com.android.defcontainer",
            "com.android.bluetooth",
            "com.android.wifi",
            "com.android.shell",
            "com.droidlogic.",
            "com.amlogic.",
            "com.wisdomshare.",
            "com.nebula.",
            "com.jvc.",
            "com.cvte.",
            "com.mstar.",
            "com.realtek.",
            "com.google.android.gms",
            "com.google.android.gsf",
            "com.google.android.inputmethod.",
            "com.google.android.tts",
            "com.google.android.leanbacklauncher",
            "com.google.android.tvlauncher",
            "com.android.tv",
            "com.droidlivetv",
            "com.mediatek.",
            "com.hisilicon.",
            "com.allwinner."
        )
    }
}
