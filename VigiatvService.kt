package com.mike.vigiatv

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

class VigiatvService : Service() {

    private lateinit var prefs: PrefsStore
    private lateinit var metrics: SystemMetrics
    private lateinit var optimizer: RamOptimizer
    private lateinit var wifiMonitor: WifiMonitor

    private val mainHandler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()

    private var lastObservedFgPkg: String? = null
    private var pendingExitPkg: String? = null
    private var consecutivePingFailures = 0
    private var wifiReceiverRegistered = false
    private var isDestroyed = false

    private fun runAsync(task: () -> Unit) {
        if (isDestroyed || worker.isShutdown) return
        try {
            runAsync {
                if (!isDestroyed) task()
            }
        } catch (_: RejectedExecutionException) {
        }
    }

    private val wifiStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            if (action == WifiManager.NETWORK_STATE_CHANGED_ACTION ||
                action == WifiManager.WIFI_STATE_CHANGED_ACTION
            ) {
                runAsync {
                    val snap = wifiMonitor.sample(runPingProbe = true)
                    latestWifi = snap
                    recordPingPoint(snap)
                    broadcastState()
                }
            }
        }
    }

    private val periodicCleanRunnable = object : Runnable {
        override fun run() {
            if (isDestroyed) return
            val s = prefs.loadSettings()
            if (s.serviceEnabled && s.cycleMinutes > 0) {
                runAsync {
                    val fg = currentForegroundPkg()
                    optimizer.optimizeAllEligible("Ciclo ${s.cycleMinutes} min", fg)
                    latestRam = metrics.readRam()
                    updateNotificationIfNeeded(s)
                    broadcastState()
                }
                scheduleNextCycle(s)
            }
        }
    }

    private val monitorRunnable = object : Runnable {
        override fun run() {
            if (isDestroyed) return
            val s = prefs.loadSettings()
            if (s.serviceEnabled) {
                if (s.wifiLockEnabled) {
                    wifiMonitor.refreshWakeLockIfHeld()
                }
                if (s.autoCleanOnExit && !VigiatvAccessibilityService.isRunning) {
                    pollUsageStatsForExit()
                }
            }
            mainHandler.postDelayed(this, 3500L)
        }
    }

    private val bgWifiWatchRunnable = object : Runnable {
        override fun run() {
            if (isDestroyed) return
            val s = prefs.loadSettings()
            if (s.serviceEnabled) {
                runAsync {
                    val snap = wifiMonitor.sample(runPingProbe = true)
                    latestWifi = snap
                    recordPingPoint(snap)
                    handleWifiRecoveryIfNeeded(s, snap)
                    broadcastState()
                }
            }
            val delay = if (uiVisible) 3000L else 25_000L
            mainHandler.postDelayed(this, delay)
        }
    }

    private val bootOptimizeRunnable = Runnable {
        if (isDestroyed) return@Runnable
        val s = prefs.loadSettings()
        if (!s.serviceEnabled) return@Runnable
        runAsync {
            val fg = currentForegroundPkg()
            optimizer.optimizeAllEligible("Inicio automático TV", fg)
            latestRam = metrics.readRam()
            val wifiSnap = wifiMonitor.sample(runPingProbe = true)
            latestWifi = wifiSnap
            recordPingPoint(wifiSnap)
            updateNotificationIfNeeded(s)
            broadcastState()
        }
    }

    private val delayedExitCleanRunnable = Runnable {
        val targetPkg = pendingExitPkg ?: return@Runnable
        pendingExitPkg = null
        val s = prefs.loadSettings()
        if (!s.serviceEnabled || !s.autoCleanOnExit) return@Runnable
        val currentFg = currentForegroundPkg()
        if (currentFg == targetPkg) return@Runnable

        if (s.assistedForceStop && VigiatvAccessibilityService.isRunning) {
            triggerAssistedForceStop(targetPkg)
        } else {
            runAsync {
                val label = resolveLabel(targetPkg)
                val freed = optimizer.optimizeSinglePackage(targetPkg, label)
                if (freed >= 0) {
                    latestRam = metrics.readRam()
                    updateNotificationIfNeeded(s)
                    broadcastState()
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        prefs = PrefsStore(this)
        metrics = SystemMetrics(this)
        optimizer = RamOptimizer(this, metrics, prefs)
        wifiMonitor = WifiMonitor(this)
        instance = this

        latestRam = metrics.readRam()
        try {
            val filter = IntentFilter().apply {
                addAction(WifiManager.NETWORK_STATE_CHANGED_ACTION)
                addAction(WifiManager.WIFI_STATE_CHANGED_ACTION)
            }
            registerReceiver(wifiStateReceiver, filter)
            wifiReceiverRegistered = true
        } catch (_: Exception) {
        }

        val s = prefs.loadSettings()
        applyWifiLock(s)
        updateNotificationIfNeeded(s)
        scheduleNextCycle(s)
        mainHandler.postDelayed(monitorRunnable, 3000L)
        mainHandler.postDelayed(bgWifiWatchRunnable, 1200L)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        val s = prefs.loadSettings()

        if (action == VigiaActions.ACTION_RELOAD_CONFIG) {
            applyWifiLock(s)
            updateNotificationIfNeeded(s)
            scheduleNextCycle(s)
            broadcastState()
            return START_STICKY
        }

        if (action == VigiaActions.ACTION_RUN_NOW) {
            val reason = intent.getStringExtra(VigiaActions.EXTRA_REASON) ?: "Optimización manual"
            runAsync {
                val fg = currentForegroundPkg()
                optimizer.optimizeAllEligible(reason, fg)
                latestRam = metrics.readRam()
                updateNotificationIfNeeded(prefs.loadSettings())
                broadcastState()
            }
            scheduleNextCycle(s)
            return START_STICKY
        }

        if (action == VigiaActions.ACTION_PING_NOW) {
            runAsync {
                val snap = wifiMonitor.sample(runPingProbe = true)
                latestWifi = snap
                recordPingPoint(snap)
                handleWifiRecoveryIfNeeded(prefs.loadSettings(), snap)
                broadcastState()
            }
            return START_STICKY
        }

        if (action == VigiaActions.ACTION_TOGGLE_SERVICE) {
            val updated = s.copy(serviceEnabled = !s.serviceEnabled)
            prefs.saveSettings(updated)
            prefs.addLog("SYS", if (updated.serviceEnabled) "Servicio activado." else "Servicio en pausa.")
            applyWifiLock(updated)
            updateNotificationIfNeeded(updated)
            scheduleNextCycle(updated)
            broadcastState()
            return START_STICKY
        }

        val fromBoot = intent?.getBooleanExtra(VigiaActions.EXTRA_FROM_BOOT, false) ?: false
        val autoOpen = intent?.getBooleanExtra(VigiaActions.EXTRA_AUTO_OPEN, false) ?: false

        if (fromBoot && s.serviceEnabled) {
            val delayMs = (s.bootDelaySec.coerceIn(5, 180)) * 1000L
            prefs.addLog("BOOT", "TV encendida. Optimización segura en ${s.bootDelaySec} s.")
            mainHandler.removeCallbacks(bootOptimizeRunnable)
            mainHandler.postDelayed(bootOptimizeRunnable, delayMs)
            scheduleNextCycle(s)
            broadcastState()
        } else if (autoOpen && s.serviceEnabled && s.autoStartOnOpen) {
            val sinceLast = System.currentTimeMillis() - prefs.getLastCleanAtMs()
            if (sinceLast > 12_000L) {
                runAsync {
                    val fg = currentForegroundPkg()
                    optimizer.optimizeAllEligible("Activación al abrir", fg)
                    latestRam = metrics.readRam()
                    val wifiSnap = wifiMonitor.sample(runPingProbe = true)
                    latestWifi = wifiSnap
                    recordPingPoint(wifiSnap)
                    updateNotificationIfNeeded(prefs.loadSettings())
                    broadcastState()
                }
            } else {
                runAsync {
                    latestRam = metrics.readRam()
                    val wifiSnap = wifiMonitor.sample(runPingProbe = true)
                    latestWifi = wifiSnap
                    recordPingPoint(wifiSnap)
                    broadcastState()
                }
            }
            scheduleNextCycle(s)
        }

        return START_STICKY
    }

    private fun applyWifiLock(s: AppSettings) {
        val held = wifiMonitor.setLockEnabled(s.serviceEnabled && s.wifiLockEnabled)
        latestWifi = latestWifi.copy(lockHeld = held)
    }

    private fun scheduleNextCycle(s: AppSettings) {
        mainHandler.removeCallbacks(periodicCleanRunnable)
        if (!s.serviceEnabled || s.cycleMinutes <= 0) {
            prefs.setNextCleanAtMs(0L)
            return
        }
        val delayMs = s.cycleMinutes.toLong() * 60_000L
        val nextAt = System.currentTimeMillis() + delayMs
        prefs.setNextCleanAtMs(nextAt)
        mainHandler.postDelayed(periodicCleanRunnable, delayMs)
    }

    private fun pollUsageStatsForExit() {
        val fg = metrics.queryLatestForegroundPackage(90_000L) ?: return
        val prev = lastObservedFgPkg
        lastObservedFgPkg = fg
        if (prev != null && prev != fg) {
            queueExitedPackage(prev)
        }
    }

    private fun queueExitedPackage(pkg: String) {
        if (pkg == packageName || pkg == "com.android.settings" || pkg == "com.android.tv.settings") {
            return
        }
        val excluded = prefs.getExcludedPackages()
        if (excluded.contains(pkg)) return
        val dynProtected = metrics.buildProtectedPackages()
        val info = try {
            packageManager.getApplicationInfo(pkg, 0)
        } catch (_: Exception) {
            return
        }
        if (metrics.getProtectReason(pkg, info, dynProtected) != null) return

        pendingExitPkg = pkg
        mainHandler.removeCallbacks(delayedExitCleanRunnable)
        mainHandler.postDelayed(delayedExitCleanRunnable, 5000L)
    }

    private fun triggerAssistedForceStop(pkg: String) {
        try {
            val excluded = prefs.getExcludedPackages()
            if (excluded.contains(pkg)) return
            val dynProtected = metrics.buildProtectedPackages()
            val info = packageManager.getApplicationInfo(pkg, 0)
            if (metrics.getProtectReason(pkg, info, dynProtected) != null) return

            VigiatvAccessibilityService.armForceStop(pkg)
            val settingsIntent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:$pkg")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            }
            startActivity(settingsIntent)
        } catch (_: Exception) {
        }
    }

    private fun handleWifiRecoveryIfNeeded(s: AppSettings, snap: WifiSnapshot) {
        if (!s.serviceEnabled || !s.wifiAutoReconnect || !snap.wifiEnabled) {
            consecutivePingFailures = 0
            return
        }
        if (!snap.connected || snap.pingMs < 0) {
            consecutivePingFailures += 1
            if (consecutivePingFailures >= 3) {
                consecutivePingFailures = 0
                val ok = wifiMonitor.trySafeReconnect()
                prefs.recordWifiReconnect()
                prefs.addLog(
                    "WIFI",
                    if (ok) "Microcorte detectado: reconexión segura solicitada al router."
                    else "Sin respuesta del router (Wi-Fi sin cambios de fábrica)."
                )
            }
        } else {
            consecutivePingFailures = 0
        }
    }

    private fun recordPingPoint(snap: WifiSnapshot) {
        synchronized(pingHistory) {
            pingHistory.add(
                PingPoint(
                    timestampMs = snap.updatedAtMs,
                    rttMs = if (snap.connected) snap.pingMs else -1,
                    rssiDbm = snap.rssiDbm
                )
            )
            while (pingHistory.size > MAX_PING_HISTORY) {
                pingHistory.removeAt(0)
            }
        }
    }

    private fun currentForegroundPkg(): String? {
        if (VigiatvAccessibilityService.isRunning) {
            return VigiatvAccessibilityService.lastForegroundPkg
        }
        return metrics.queryLatestForegroundPackage(90_000L)
    }

    private fun resolveLabel(pkg: String): String {
        return try {
            val info = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(info)?.toString()?.trim().orEmpty().ifBlank { pkg }
        } catch (_: Exception) {
            pkg
        }
    }

    private fun updateNotificationIfNeeded(s: AppSettings) {
        if (!s.showNotification || !s.serviceEnabled) {
            stopForeground(true)
            return
        }
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channelId = "vigiatv_status"
            if (Build.VERSION.SDK_INT >= 26) {
                val ch = NotificationChannel(
                    channelId,
                    "VigíaTV Servicio",
                    NotificationManager.IMPORTANCE_MIN
                )
                nm.createNotificationChannel(ch)
            }
            val openIntent = Intent(this, MainActivity::class.java)
            val piFlags = if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0
            val pendingIntent = PendingIntent.getActivity(this, 0, openIntent, piFlags)

            @Suppress("DEPRECATION")
            val builder = if (Build.VERSION.SDK_INT >= 26) {
                Notification.Builder(this, channelId)
            } else {
                Notification.Builder(this)
            }
            val wifiLabel = if (latestWifi.connected && latestWifi.pingMs >= 0) {
                "Wi-Fi ${latestWifi.pingMs} ms"
            } else if (latestWifi.connected) {
                "Wi-Fi activo"
            } else {
                "Wi-Fi sin red"
            }
            val notification = builder
                .setSmallIcon(R.drawable.ic_vigiatv_notif)
                .setContentTitle("VigíaTV activo · RAM ${latestRam.usedPercent}%")
                .setContentText("${latestRam.availMb} MB libres · $wifiLabel")
                .setOngoing(true)
                .setContentIntent(pendingIntent)
                .build()
            startForeground(NOTIF_ID, notification)
        } catch (_: Exception) {
        }
    }

    private fun broadcastState() {
        try {
            val i = Intent(VigiaActions.ACTION_STATE_UPDATED)
            i.setPackage(packageName)
            sendBroadcast(i)
        } catch (_: Exception) {
        }
    }

    override fun onBind(intent: Intent?): IBinder? {
        return null
    }

    override fun onDestroy() {
        isDestroyed = true
        instance = null
        mainHandler.removeCallbacksAndMessages(null)
        if (wifiReceiverRegistered) {
            try {
                unregisterReceiver(wifiStateReceiver)
            } catch (_: Exception) {
            }
        }
        wifiMonitor.releaseLocks()
        worker.shutdownNow()
        super.onDestroy()
    }

    companion object {
        private const val NOTIF_ID = 4901
        private const val MAX_PING_HISTORY = 16

        @Volatile
        var instance: VigiatvService? = null

        @Volatile
        var uiVisible: Boolean = false

        @Volatile
        var latestRam: RamSnapshot = RamSnapshot()

        @Volatile
        var latestWifi: WifiSnapshot = WifiSnapshot()

        private val pingHistory = ArrayList<PingPoint>()

        fun getPingHistoryCopy(): List<PingPoint> {
            synchronized(pingHistory) {
                return ArrayList(pingHistory)
            }
        }

        fun onExternalAppExited(context: Context, exitedPkg: String, newPkg: String) {
            val svc = instance
            if (svc != null) {
                svc.lastObservedFgPkg = newPkg
                val s = svc.prefs.loadSettings()
                if (s.serviceEnabled && s.autoCleanOnExit) {
                    svc.queueExitedPackage(exitedPkg)
                }
            } else {
                try {
                    val i = Intent(context, VigiatvService::class.java)
                    if (Build.VERSION.SDK_INT >= 26) {
                        context.startForegroundService(i)
                    } else {
                        context.startService(i)
                    }
                } catch (_: Exception) {
                }
            }
        }
    }
}
