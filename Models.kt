package com.mike.vigiatv

data class AppSettings(
    val serviceEnabled: Boolean = true,
    val autoStartOnOpen: Boolean = true,
    val autoCleanOnExit: Boolean = true,
    val bootDelaySec: Int = 30,
    val cycleMinutes: Int = 30,
    val assistedForceStop: Boolean = false,
    val wifiLockEnabled: Boolean = true,
    val wifiAutoReconnect: Boolean = true,
    val showNotification: Boolean = true
)

data class RamSnapshot(
    val totalMb: Int = 0,
    val availMb: Int = 0,
    val usedMb: Int = 0,
    val usedPercent: Int = 0,
    val thresholdMb: Int = 0,
    val lowMemory: Boolean = false,
    val updatedAtMs: Long = 0L
)

data class WifiSnapshot(
    val wifiEnabled: Boolean = false,
    val connected: Boolean = false,
    val ssid: String = "Sin red",
    val gatewayIp: String = "",
    val localIp: String = "",
    val rssiDbm: Int = -127,
    val linkSpeedMbps: Int = 0,
    val freqMhz: Int = 0,
    val pingMs: Int = -1,
    val lockHeld: Boolean = false,
    val updatedAtMs: Long = 0L
) {
    fun bandLabel(): String {
        if (freqMhz >= 4900) return "5 GHz"
        if (freqMhz >= 2400) return "2.4 GHz"
        return "—"
    }

    fun signalQuality(): String {
        if (!wifiEnabled) return "Wi-Fi apagado"
        if (!connected) return "Desconectado"
        if (rssiDbm >= -55) return "Excelente"
        if (rssiDbm >= -67) return "Buena"
        if (rssiDbm >= -78) return "Regular"
        return "Débil"
    }
}

data class PingPoint(
    val timestampMs: Long,
    val rttMs: Int,
    val rssiDbm: Int
)

data class AppEntry(
    val packageName: String,
    val label: String,
    val isSystem: Boolean,
    val isProtected: Boolean,
    val protectReason: String,
    val lastUsedMs: Long,
    val excluded: Boolean
)

data class LogEntry(
    val timestampMs: Long,
    val category: String,
    val message: String
)

data class OptimizationResult(
    val killedCandidates: Int,
    val freedMb: Int,
    val beforePercent: Int,
    val afterPercent: Int,
    val availAfterMb: Int,
    val skippedForeground: String
)

object VigiaActions {
    const val ACTION_STATE_UPDATED = "com.mike.vigiatv.STATE_UPDATED"
    const val ACTION_RUN_NOW = "com.mike.vigiatv.RUN_NOW"
    const val ACTION_PING_NOW = "com.mike.vigiatv.PING_NOW"
    const val ACTION_RELOAD_CONFIG = "com.mike.vigiatv.RELOAD_CONFIG"
    const val ACTION_TOGGLE_SERVICE = "com.mike.vigiatv.TOGGLE_SERVICE"
    const val EXTRA_FROM_BOOT = "from_boot"
    const val EXTRA_AUTO_OPEN = "auto_open"
    const val EXTRA_REASON = "reason"
}
