package com.mike.vigiatv

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkInfo
import android.net.wifi.WifiManager
import android.os.PowerManager
import android.os.SystemClock
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.Socket

class WifiMonitor(context: Context) {

    private val appContext: Context = context.applicationContext
    private val wifiManager: WifiManager? =
        appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private val connectivityManager: ConnectivityManager? =
        appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private val powerManager: PowerManager? =
        appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager

    private var wifiLock: WifiManager.WifiLock? = null
    private var wakeLock: PowerManager.WakeLock? = null

    fun setLockEnabled(enabled: Boolean): Boolean {
        val wm = wifiManager ?: return false
        return try {
            if (enabled) {
                if (wifiLock == null) {
                    @Suppress("DEPRECATION")
                    wifiLock = wm.createWifiLock(
                        WifiManager.WIFI_MODE_FULL_HIGH_PERF,
                        "VigiaTV:WifiGuardLock"
                    ).apply {
                        setReferenceCounted(false)
                    }
                }
                if (wifiLock?.isHeld != true) {
                    wifiLock?.acquire()
                }
                if (wakeLock == null && powerManager != null) {
                    wakeLock = powerManager.newWakeLock(
                        PowerManager.PARTIAL_WAKE_LOCK,
                        "VigiaTV:CpuGuardLock"
                    ).apply {
                        setReferenceCounted(false)
                    }
                }
                if (wakeLock?.isHeld != true) {
                    wakeLock?.acquire(10L * 60L * 1000L)
                }
                wifiLock?.isHeld == true
            } else {
                releaseLocks()
                false
            }
        } catch (_: Exception) {
            false
        }
    }

    fun isLockHeld(): Boolean {
        return try {
            wifiLock?.isHeld == true
        } catch (_: Exception) {
            false
        }
    }

    fun refreshWakeLockIfHeld() {
        try {
            if (wifiLock?.isHeld == true && wakeLock != null && wakeLock?.isHeld != true) {
                wakeLock?.acquire(10L * 60L * 1000L)
            }
        } catch (_: Exception) {
        }
    }

    fun releaseLocks() {
        try {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        } catch (_: Exception) {
        }
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) {
        }
    }

    fun sample(runPingProbe: Boolean): WifiSnapshot {
        val wm = wifiManager ?: return WifiSnapshot(updatedAtMs = System.currentTimeMillis())
        val enabled = try {
            wm.isWifiEnabled
        } catch (_: Exception) {
            false
        }
        @Suppress("DEPRECATION")
        val netInfo: NetworkInfo? = try {
            connectivityManager?.getNetworkInfo(ConnectivityManager.TYPE_WIFI)
        } catch (_: Exception) {
            null
        }
        @Suppress("DEPRECATION")
        val connected = enabled && (netInfo?.isConnected == true)
        if (!connected) {
            return WifiSnapshot(
                wifiEnabled = enabled,
                connected = false,
                ssid = if (enabled) "Sin conexión" else "Wi-Fi apagado",
                gatewayIp = "",
                localIp = "",
                rssiDbm = -127,
                linkSpeedMbps = 0,
                freqMhz = 0,
                pingMs = -1,
                lockHeld = isLockHeld(),
                updatedAtMs = System.currentTimeMillis()
            )
        }

        val info = try {
            wm.connectionInfo
        } catch (_: Exception) {
            null
        }
        val dhcp = try {
            wm.dhcpInfo
        } catch (_: Exception) {
            null
        }

        val rawSsid = info?.ssid ?: ""
        val cleanSsid = rawSsid.trim('"').let {
            if (it.isBlank() || it == "<unknown ssid>" || it == "0x") "Red Wi-Fi conectada" else it
        }
        val gatewayIp = if (dhcp != null && dhcp.gateway != 0) formatIpv4(dhcp.gateway) else ""
        val localIp = if (info != null && info.ipAddress != 0) formatIpv4(info.ipAddress) else ""
        val rssi = info?.rssi ?: -127
        val speed = info?.linkSpeed ?: 0
        val freq = info?.frequency ?: 0

        val pingMs = if (runPingProbe && gatewayIp.isNotBlank()) {
            measureRouterLatencyMs(gatewayIp)
        } else {
            -1
        }

        return WifiSnapshot(
            wifiEnabled = true,
            connected = true,
            ssid = cleanSsid,
            gatewayIp = gatewayIp,
            localIp = localIp,
            rssiDbm = rssi,
            linkSpeedMbps = speed,
            freqMhz = freq,
            pingMs = pingMs,
            lockHeld = isLockHeld(),
            updatedAtMs = System.currentTimeMillis()
        )
    }

    fun trySafeReconnect(): Boolean {
        val wm = wifiManager ?: return false
        return try {
            if (!wm.isWifiEnabled) return false
            wm.reconnect()
        } catch (_: Exception) {
            false
        }
    }

    private fun measureRouterLatencyMs(ip: String): Int {
        val icmp = pingIcmpSafe(ip, 1400L)
        if (icmp >= 0) return icmp
        return tcpProbeMs(ip, 80, 1000)
    }

    // Timeout seguro compatible con Android 7.1.2 (API 25) usando Thread.join
    private fun pingIcmpSafe(ip: String, timeoutMs: Long): Int {
        var process: Process? = null
        var parsedMs = -1
        try {
            process = ProcessBuilder("/system/bin/ping", "-c", "1", "-W", "1", ip)
                .redirectErrorStream(true)
                .start()
            val p = process
            val output = StringBuilder()
            val readerThread = Thread {
                try {
                    BufferedReader(InputStreamReader(p.inputStream)).use { br ->
                        var line: String? = br.readLine()
                        while (line != null) {
                            output.append(line).append(' ')
                            line = br.readLine()
                        }
                    }
                } catch (_: Exception) {
                }
            }
            readerThread.start()
            readerThread.join(timeoutMs)
            if (readerThread.isAlive) {
                p.destroy()
                readerThread.join(200L)
                return -1
            }
            val text = output.toString()
            val match = PING_TIME_REGEX.find(text)
            if (match != null) {
                val value = match.groupValues[1].toFloatOrNull()
                if (value != null && value >= 0f) {
                    parsedMs = value.toInt().coerceAtLeast(1)
                }
            }
        } catch (_: Exception) {
            parsedMs = -1
        } finally {
            try {
                process?.destroy()
            } catch (_: Exception) {
            }
        }
        return parsedMs
    }

    private fun tcpProbeMs(ip: String, port: Int, timeoutMs: Int): Int {
        val start = SystemClock.elapsedRealtime()
        var socket: Socket? = null
        return try {
            socket = Socket()
            socket.connect(InetSocketAddress(ip, port), timeoutMs)
            (SystemClock.elapsedRealtime() - start).toInt().coerceAtLeast(1)
        } catch (_: ConnectException) {
            // El router respondió RST: conectividad real presente
            (SystemClock.elapsedRealtime() - start).toInt().coerceAtLeast(1)
        } catch (_: Exception) {
            -1
        } finally {
            try {
                socket?.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun formatIpv4(ip: Int): String {
        val b1 = ip and 0xff
        val b2 = (ip shr 8) and 0xff
        val b3 = (ip shr 16) and 0xff
        val b4 = (ip shr 24) and 0xff
        return "$b1.$b2.$b3.$b4"
    }

    companion object {
        private val PING_TIME_REGEX = Regex("time[=<]([0-9]+(?:\\.[0-9]+)?)")
    }
}
