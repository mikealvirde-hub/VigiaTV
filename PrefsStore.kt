package com.mike.vigiatv

import android.content.Context
import android.content.SharedPreferences
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class PrefsStore(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val appContext: Context = context.applicationContext

    @Synchronized
    fun loadSettings(): AppSettings {
        return AppSettings(
            serviceEnabled = prefs.getBoolean("service_enabled", true),
            autoStartOnOpen = prefs.getBoolean("auto_start_open", true),
            autoCleanOnExit = prefs.getBoolean("auto_clean_exit", true),
            bootDelaySec = prefs.getInt("boot_delay_sec", 30),
            cycleMinutes = prefs.getInt("cycle_minutes", 30),
            assistedForceStop = prefs.getBoolean("assisted_force_stop", false),
            wifiLockEnabled = prefs.getBoolean("wifi_lock_enabled", true),
            wifiAutoReconnect = prefs.getBoolean("wifi_auto_reconnect", true),
            showNotification = prefs.getBoolean("show_notification", true)
        )
    }

    @Synchronized
    fun saveSettings(s: AppSettings) {
        prefs.edit()
            .putBoolean("service_enabled", s.serviceEnabled)
            .putBoolean("auto_start_open", s.autoStartOnOpen)
            .putBoolean("auto_clean_exit", s.autoCleanOnExit)
            .putInt("boot_delay_sec", s.bootDelaySec)
            .putInt("cycle_minutes", s.cycleMinutes)
            .putBoolean("assisted_force_stop", s.assistedForceStop)
            .putBoolean("wifi_lock_enabled", s.wifiLockEnabled)
            .putBoolean("wifi_auto_reconnect", s.wifiAutoReconnect)
            .putBoolean("show_notification", s.showNotification)
            .apply()
    }

    @Synchronized
    fun getExcludedPackages(): Set<String> {
        val raw = prefs.getStringSet("excluded_pkgs", emptySet())
        if (raw == null) return emptySet()
        return HashSet(raw)
    }

    @Synchronized
    fun toggleExcluded(pkg: String): Boolean {
        val current = HashSet(getExcludedPackages())
        val nowExcluded: Boolean
        if (current.contains(pkg)) {
            current.remove(pkg)
            nowExcluded = false
        } else {
            current.add(pkg)
            nowExcluded = true
        }
        prefs.edit().putStringSet("excluded_pkgs", current).apply()
        return nowExcluded
    }

    @Synchronized
    fun getNextCleanAtMs(): Long {
        return prefs.getLong("next_clean_at_ms", 0L)
    }

    @Synchronized
    fun setNextCleanAtMs(value: Long) {
        prefs.edit().putLong("next_clean_at_ms", value).apply()
    }

    @Synchronized
    fun getLastCleanAtMs(): Long {
        return prefs.getLong("last_clean_at_ms", 0L)
    }

    @Synchronized
    fun getLastFreedMb(): Int {
        return prefs.getInt("last_freed_mb", 0)
    }

    @Synchronized
    fun getTotalFreedMb(): Long {
        return prefs.getLong("total_freed_mb", 0L)
    }

    @Synchronized
    fun getCleanCount(): Int {
        return prefs.getInt("clean_count", 0)
    }

    @Synchronized
    fun getWifiReconnectCount(): Int {
        return prefs.getInt("wifi_reconnect_count", 0)
    }

    @Synchronized
    fun recordOptimization(freedMb: Int, timestampMs: Long) {
        val prevCount = prefs.getInt("clean_count", 0)
        val prevTotal = prefs.getLong("total_freed_mb", 0L)
        prefs.edit()
            .putLong("last_clean_at_ms", timestampMs)
            .putInt("last_freed_mb", freedMb)
            .putLong("total_freed_mb", prevTotal + freedMb.toLong())
            .putInt("clean_count", prevCount + 1)
            .apply()
    }

    @Synchronized
    fun recordWifiReconnect() {
        val prev = prefs.getInt("wifi_reconnect_count", 0)
        prefs.edit().putInt("wifi_reconnect_count", prev + 1).apply()
    }

    @Synchronized
    fun addLog(category: String, message: String) {
        val now = System.currentTimeMillis()
        val safeMsg = message.replace("\t", " ").replace("\n", " ").replace("\r", " ")
        val line = "$now\t$category\t$safeMsg"
        val current = readRawLogLines()
        val updated = ArrayList<String>(MAX_LOG_ENTRIES + 1)
        updated.add(line)
        for (i in 0 until current.size) {
            if (updated.size >= MAX_LOG_ENTRIES) break
            updated.add(current[i])
        }
        writeRawLogLines(updated)
    }

    @Synchronized
    fun getLogs(): List<LogEntry> {
        val lines = readRawLogLines()
        val list = ArrayList<LogEntry>(lines.size)
        for (line in lines) {
            val parts = line.split("\t", limit = 3)
            if (parts.size == 3) {
                val ts = parts[0].toLongOrNull() ?: 0L
                list.add(LogEntry(ts, parts[1], parts[2]))
            }
        }
        return list
    }

    @Synchronized
    fun clearLogs() {
        try {
            val f = File(appContext.filesDir, LOG_FILE_NAME)
            if (f.exists()) f.delete()
        } catch (_: Exception) {
        }
    }

    @Synchronized
    fun exportLogsToTxt(): String {
        val entries = getLogs()
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        val sb = StringBuilder()
        sb.append("VigíaTV - Registro real de eventos (JVC SI49US)\n")
        sb.append("creador: Mike \uD83D\uDC3B\n")
        sb.append("Total de eventos: ").append(entries.size).append("\n\n")
        for (e in entries) {
            sb.append(fmt.format(Date(e.timestampMs)))
                .append(" [").append(e.category).append("] ")
                .append(e.message).append("\n")
        }
        val dir = appContext.getExternalFilesDir(null) ?: appContext.filesDir
        val file = File(dir, "vigiatv_registro.txt")
        file.writeText(sb.toString(), Charsets.UTF_8)
        return file.absolutePath
    }

    private fun readRawLogLines(): List<String> {
        return try {
            val f = File(appContext.filesDir, LOG_FILE_NAME)
            if (!f.exists()) return emptyList()
            f.readLines(Charsets.UTF_8).filter { it.isNotBlank() }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun writeRawLogLines(lines: List<String>) {
        try {
            val f = File(appContext.filesDir, LOG_FILE_NAME)
            f.writeText(lines.joinToString("\n"), Charsets.UTF_8)
        } catch (_: Exception) {
        }
    }

    companion object {
        private const val PREFS_NAME = "vigiatv_prefs"
        private const val LOG_FILE_NAME = "vigiatv_events.log"
        private const val MAX_LOG_ENTRIES = 80
    }
}
