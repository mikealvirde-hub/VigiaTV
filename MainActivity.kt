package com.mike.vigiatv

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.util.DisplayMetrics
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

class MainActivity : Activity() {

    private lateinit var prefs: PrefsStore
    private lateinit var metrics: SystemMetrics

    private lateinit var rootFrame: FrameLayout
    private lateinit var virtualCanvas: FrameLayout
    private lateinit var tabContentContainer: FrameLayout
    private var calibrationView: CalibrationOverlayView? = null

    private var scale: Float = 1f
    private var realWidthPx: Int = 1280
    private var realHeightPx: Int = 720
    private var layoutBuilt: Boolean = false
    private var receiverRegistered: Boolean = false

    private var currentTab: Int = 0
    private var appsPage: Int = 0
    private val appsPerPage: Int = 10
    private var cachedApps: List<AppEntry> = emptyList()
    private val iconCache = HashMap<String, Drawable?>()

    private val uiHandler = Handler(Looper.getMainLooper())
    private val bgLoader = Executors.newSingleThreadExecutor()

    private val tabButtons = ArrayList<TextView>(4)
    private var headerStatusDot: View? = null
    private var headerStatusText: TextView? = null
    private var headerClockText: TextView? = null
    private var footerRightText: TextView? = null

    // Referencias dinámicas de pestaña activa
    private var ramGaugeView: RamGaugeView? = null
    private var ramAvailLabel: TextView? = null
    private var serviceToggleBtn: TextView? = null
    private var countdownLabel: TextView? = null
    private var bootStatusLabel: TextView? = null
    private var exitStatusLabel: TextView? = null
    private var sessionStatsLabel: TextView? = null
    private var wifiCardMainLabel: TextView? = null
    private var wifiCardSubLabel: TextView? = null
    private var latestLogStrip: TextView? = null
    private var wifiChartView: WifiChartView? = null
    private var wifiKpiSsid: TextView? = null
    private var wifiKpiSsidSub: TextView? = null
    private var wifiKpiRssi: TextView? = null
    private var wifiKpiRssiSub: TextView? = null
    private var wifiKpiPing: TextView? = null
    private var wifiKpiPingSub: TextView? = null
    private var wifiKpiGuard: TextView? = null
    private var wifiKpiGuardSub: TextView? = null

    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == VigiaActions.ACTION_STATE_UPDATED) {
                refreshActiveViews()
            }
        }
    }

    private val tickRunnable = object : Runnable {
        override fun run() {
            updateClockAndCountdown()
            if (currentTab == 0) {
                val ram = metrics.readRam()
                VigiatvService.latestRam = ram
                ramGaugeView?.update(ram)
                ramAvailLabel?.text = "${ram.availMb} MB libres · umbral ${ram.thresholdMb} MB"
            }
            uiHandler.postDelayed(this, 1000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = PrefsStore(this)
        metrics = SystemMetrics(this)
        installCrashRecorder()

        rootFrame = FrameLayout(this).apply {
            setBackgroundColor(TvPalette.BG_OUTER)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        setContentView(rootFrame)

        // Medición real del panel antes de construir la interfaz proporcional
        rootFrame.viewTreeObserver.addOnGlobalLayoutListener(object : ViewTreeObserver.OnGlobalLayoutListener {
            override fun onGlobalLayout() {
                val w = rootFrame.width
                val h = rootFrame.height
                if (w > 100 && h > 100) {
                    if (!layoutBuilt || kotlin.math.abs(w - realWidthPx) > 4 || kotlin.math.abs(h - realHeightPx) > 4) {
                        realWidthPx = w
                        realHeightPx = h
                        scale = minOf(w.toFloat() / 1280f, h.toFloat() / 720f).coerceAtLeast(0.4f)
                        layoutBuilt = true
                        buildFullInterface()
                        rootFrame.post {
                            if (!isFinishing && !isDestroyed) {
                                startServiceAuto()
                                reloadAppsAsync(renderAfter = false)
                            }
                        }
                    }
                    rootFrame.viewTreeObserver.removeOnGlobalLayoutListener(this)
                }
            }
        })
    }

    override fun onStart() {
        super.onStart()
        val filter = IntentFilter(VigiaActions.ACTION_STATE_UPDATED)
        if (!receiverRegistered) {
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(stateReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(stateReceiver, filter)
            }
            receiverRegistered = true
        }
    }

    override fun onResume() {
        super.onResume()
        VigiatvService.uiVisible = true
        uiHandler.removeCallbacks(tickRunnable)
        uiHandler.post(tickRunnable)
        if (layoutBuilt) {
            sendServiceCommand(VigiaActions.ACTION_PING_NOW)
        }
        if (layoutBuilt) {
            refreshActiveViews()
        }
    }

    override fun onPause() {
        VigiatvService.uiVisible = false
        uiHandler.removeCallbacks(tickRunnable)
        super.onPause()
    }

    override fun onStop() {
        if (receiverRegistered) {
            try {
                unregisterReceiver(stateReceiver)
            } catch (_: Exception) {
            }
            receiverRegistered = false
        }
        super.onStop()
    }

    override fun onDestroy() {
        bgLoader.shutdownNow()
        super.onDestroy()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            val code = event.keyCode
            if (code == KeyEvent.KEYCODE_M || code == KeyEvent.KEYCODE_MENU) {
                toggleCalibrationOverlay()
                return true
            }
            if (calibrationView != null) {
                if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) {
                    toggleCalibrationOverlay()
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun startServiceAuto() {
        try {
            val intent = Intent(this, VigiatvService::class.java).apply {
                putExtra(VigiaActions.EXTRA_AUTO_OPEN, true)
            }
            if (Build.VERSION.SDK_INT >= 26) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
        } catch (_: Exception) {
        }
    }

    private fun sendServiceCommand(action: String, reason: String? = null) {
        try {
            val intent = Intent(this, VigiatvService::class.java).apply {
                this.action = action
                if (reason != null) putExtra(VigiaActions.EXTRA_REASON, reason)
            }
            if (Build.VERSION.SDK_INT >= 26) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
        } catch (_: Exception) {
        }
    }

    private fun px(v: Int): Int {
        return (v * scale).toInt()
    }

    private fun pxf(v: Float): Float {
        return v * scale
    }

    private fun makeText(
        text: String,
        sizePx: Float,
        color: Int = TvPalette.TEXT_PRIMARY,
        bold: Boolean = false
    ): TextView {
        return TextView(this).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_PX, pxf(sizePx))
            setTextColor(color)
            typeface = Typeface.create("sans-serif", if (bold) Typeface.BOLD else Typeface.NORMAL)
            includeFontPadding = false
        }
    }

    private fun buildFullInterface() {
        rootFrame.removeAllViews()
        tabButtons.clear()

        val canvasW = px(1280)
        val canvasH = px(720)
        virtualCanvas = FrameLayout(this).apply {
            setBackgroundColor(TvPalette.BG_CANVAS)
            layoutParams = FrameLayout.LayoutParams(canvasW, canvasH, Gravity.CENTER)
        }
        rootFrame.addView(virtualCanvas)

        // Área segura overscan exacta: 1184 × 670 centrada
        val safeColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(px(1184), px(670), Gravity.CENTER)
        }
        virtualCanvas.addView(safeColumn)

        safeColumn.addView(buildHeader())
        safeColumn.addView(spacerV(6))

        tabContentContainer = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(px(1184), px(566))
        }
        safeColumn.addView(tabContentContainer)

        safeColumn.addView(spacerV(6))
        safeColumn.addView(buildFooter())

        renderCurrentTab()
        updateHeaderAndFooter()
        if (tabButtons.isNotEmpty()) {
            tabButtons[currentTab.coerceIn(0, tabButtons.size - 1)].requestFocus()
        }
    }

    private fun buildHeader(): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = UiKit.rounded(TvPalette.SURFACE, pxf(14f), TvPalette.BORDER, px(1).coerceAtLeast(1))
            setPadding(px(16), px(8), px(16), px(8))
            layoutParams = LinearLayout.LayoutParams(px(1184), px(56))
        }

        // Icono vectorial cuadrado (sin deformación)
        val icon = ImageView(this).apply {
            setImageResource(R.drawable.ic_vigiatv_launcher)
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(px(38), px(38))
        }
        bar.addView(icon)
        bar.addView(spacerH(12))

        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(px(180), LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        titleCol.addView(makeText("VigíaTV", 20f, TvPalette.TEXT_PRIMARY, true))
        titleCol.addView(makeText("JVC SI49US · En vivo", 11.5f, TvPalette.TEXT_MUTED, false))
        bar.addView(titleCol)

        bar.addView(spacerH(10))

        val tabsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val names = arrayOf("Resumen", "Apps y Exclusiones", "Estabilidad Wi-Fi", "Registro y TV")
        for (idx in names.indices) {
            val btn = makeText(names[idx], 13.5f, TvPalette.TEXT_PRIMARY, true).apply {
                gravity = Gravity.CENTER
                setPadding(px(14), px(10), px(14), px(10))
                isFocusable = true
                isClickable = true
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    px(38)
                ).apply {
                    rightMargin = px(8)
                }
                setOnClickListener {
                    if (currentTab != idx) {
                        currentTab = idx
                        updateTabBarStyles()
                        renderCurrentTab()
                    }
                }
            }
            tabButtons.add(btn)
            tabsRow.addView(btn)
        }
        bar.addView(tabsRow)

        val statusPill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = UiKit.rounded(TvPalette.SURFACE_ALT, pxf(12f), TvPalette.BORDER, 1)
            setPadding(px(12), px(6), px(12), px(6))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, px(34))
        }
        val dot = View(this).apply {
            background = UiKit.rounded(TvPalette.OK, pxf(6f))
            layoutParams = LinearLayout.LayoutParams(px(9), px(9))
        }
        headerStatusDot = dot
        statusPill.addView(dot)
        statusPill.addView(spacerH(7))

        val stTxt = makeText("ACTIVO", 12f, TvPalette.OK, true)
        headerStatusText = stTxt
        statusPill.addView(stTxt)
        bar.addView(statusPill)
        bar.addView(spacerH(12))

        val clk = makeText("--:--", 16f, TvPalette.TEXT_PRIMARY, true)
        headerClockText = clk
        bar.addView(clk)

        updateTabBarStyles()
        return bar
    }

    private fun updateTabBarStyles() {
        for (i in tabButtons.indices) {
            val active = (i == currentTab)
            val b = tabButtons[i]
            b.background = UiKit.focusableButton(
                normalFill = if (active) TvPalette.ACCENT_SOFT else TvPalette.SURFACE_ALT,
                focusedFill = 0xFF1A3254.toInt(),
                radiusPx = pxf(10f),
                normalStroke = if (active) TvPalette.ACCENT else TvPalette.BORDER,
                focusStroke = TvPalette.ACCENT,
                strokeNormalPx = if (active) px(2).coerceAtLeast(2) else 1,
                strokeFocusPx = px(3).coerceAtLeast(3)
            )
            b.setTextColor(if (active) TvPalette.ACCENT else TvPalette.TEXT_PRIMARY)
        }
    }

    private fun buildFooter(): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = UiKit.rounded(TvPalette.SURFACE, pxf(10f), TvPalette.BORDER, 1)
            setPadding(px(16), px(0), px(16), px(0))
            layoutParams = LinearLayout.LayoutParams(px(1184), px(36))
        }
        val hints = makeText(
            "◀ ▶ ▲ ▼ Navegar   ·   OK Activar / Cambiar   ·   M Calibrar pantalla   ·   VOLVER Salir",
            12f,
            TvPalette.TEXT_MUTED,
            false
        )
        bar.addView(hints, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        val right = makeText("creador: Mike \uD83D\uDC3B", 12f, TvPalette.TEXT_PRIMARY, true)
        footerRightText = right
        bar.addView(right)
        return bar
    }

    private fun renderCurrentTab() {
        clearTabRefs()
        tabContentContainer.removeAllViews()
        val view = when (currentTab) {
            0 -> buildResumenTab()
            1 -> buildAppsTab()
            2 -> buildWifiTab()
            else -> buildLogsTvTab()
        }
        tabContentContainer.addView(view, FrameLayout.LayoutParams(px(1184), px(566)))
        refreshActiveViews()
    }

    private fun clearTabRefs() {
        ramGaugeView = null
        ramAvailLabel = null
        serviceToggleBtn = null
        countdownLabel = null
        bootStatusLabel = null
        exitStatusLabel = null
        sessionStatsLabel = null
        wifiCardMainLabel = null
        wifiCardSubLabel = null
        latestLogStrip = null
        wifiChartView = null
        wifiKpiSsid = null
        wifiKpiSsidSub = null
        wifiKpiRssi = null
        wifiKpiRssiSub = null
        wifiKpiPing = null
        wifiKpiPingSub = null
        wifiKpiGuard = null
        wifiKpiGuardSub = null
    }

    // -----------------------------------------------------------------------
    // TAB 1: RESUMEN
    // -----------------------------------------------------------------------
    private fun buildResumenTab(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(px(1184), px(504))
        }

        // Columna izquierda: medidor circular RAM real + acciones directas
        val leftCard = cardContainer(406, 504).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(px(22), px(20), px(22), px(20))
        }
        leftCard.addView(makeText("MEMORIA RAM EN TIEMPO REAL", 13f, TvPalette.ACCENT, true))
        leftCard.addView(spacerV(6))

        val gauge = RamGaugeView(this, scale).apply {
            layoutParams = LinearLayout.LayoutParams(px(252), px(252))
        }
        ramGaugeView = gauge
        leftCard.addView(gauge)

        val avail = makeText("Leyendo memoria...", 13.5f, TvPalette.TEXT_MUTED, false).apply {
            gravity = Gravity.CENTER
        }
        ramAvailLabel = avail
        leftCard.addView(avail)
        leftCard.addView(spacerV(18))

        val cleanBtn = actionButton("Optimizar RAM ahora", true) {
            Toast.makeText(this, "Optimizando procesos en segundo plano...", Toast.LENGTH_SHORT).show()
            sendServiceCommand(VigiaActions.ACTION_RUN_NOW, "Optimización manual")
        }
        cleanBtn.layoutParams = LinearLayout.LayoutParams(px(330), px(50))
        leftCard.addView(cleanBtn)
        leftCard.addView(spacerV(10))

        val svcBtn = actionButton("Servicio automático: ACTIVO", false) {
            sendServiceCommand(VigiaActions.ACTION_TOGGLE_SERVICE)
        }
        svcBtn.layoutParams = LinearLayout.LayoutParams(px(330), px(46))
        serviceToggleBtn = svcBtn
        leftCard.addView(svcBtn)

        topRow.addView(leftCard)
        topRow.addView(spacerH(18))

        // Columna derecha: cuadrícula 2x2 de módulos automáticos
        val rightCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(px(760), px(504))
        }
        val row1 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(px(760), px(244))
        }
        row1.addView(buildBootCard())
        row1.addView(spacerH(16))
        row1.addView(buildCycleCard())

        val row2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(px(760), px(244))
        }
        row2.addView(buildExitCleanCard())
        row2.addView(spacerH(16))
        row2.addView(buildWifiSummaryCard())

        rightCol.addView(row1)
        rightCol.addView(spacerV(16))
        rightCol.addView(row2)
        topRow.addView(rightCol)

        root.addView(topRow)
        root.addView(spacerV(12))

        // Franja inferior con último evento real
        val strip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = UiKit.rounded(TvPalette.SURFACE, pxf(12f), TvPalette.BORDER, 1)
            setPadding(px(16), px(0), px(16), px(0))
            layoutParams = LinearLayout.LayoutParams(px(1184), px(50))
        }
        strip.addView(makeText("ÚLTIMO EVENTO REAL", 11.5f, TvPalette.ACCENT, true))
        strip.addView(spacerH(14))
        val stripText = makeText("Iniciando lectura de sistema...", 13f, TvPalette.TEXT_PRIMARY, false).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        latestLogStrip = stripText
        strip.addView(stripText, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(strip)

        return root
    }

    private fun buildBootCard(): View {
        val card = cardContainer(372, 244).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(20), px(18), px(20), px(18))
        }
        card.addView(makeText("AUTO-INICIO AL ENCENDER TV", 12.5f, TvPalette.ACCENT, true))
        card.addView(spacerV(6))
        card.addView(makeText("Retraso seguro tras el arranque del sistema:", 13f, TvPalette.TEXT_MUTED, false))
        card.addView(spacerV(14))

        val s = prefs.loadSettings()
        val chipsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val delays = intArrayOf(15, 30, 60, 90)
        for (d in delays) {
            val active = (s.bootDelaySec == d)
            val chip = chipButton("${d} s", active) {
                val updated = prefs.loadSettings().copy(bootDelaySec = d)
                prefs.saveSettings(updated)
                prefs.addLog("SYS", "Retraso post-encendido ajustado a ${d} s.")
                renderCurrentTab()
            }
            chip.layoutParams = LinearLayout.LayoutParams(px(74), px(42)).apply { rightMargin = px(8) }
            chipsRow.addView(chip)
        }
        card.addView(chipsRow)
        card.addView(spacerV(18))

        val status = makeText("BootReceiver activo · espera segura para firmware JVC", 12.5f, TvPalette.OK, false)
        bootStatusLabel = status
        card.addView(status)
        card.addView(spacerV(8))
        card.addView(makeText("También activa la optimización al abrir VigíaTV.", 12f, TvPalette.TEXT_MUTED, false))
        return card
    }

    private fun buildCycleCard(): View {
        val card = cardContainer(372, 244).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(20), px(18), px(20), px(18))
        }
        card.addView(makeText("LIMPIEZA PERIÓDICA", 12.5f, TvPalette.ACCENT, true))
        card.addView(spacerV(8))

        val cd = makeText("--:--", 40f, TvPalette.TEXT_PRIMARY, true)
        countdownLabel = cd
        card.addView(cd)
        card.addView(makeText("Cuenta regresiva real al próximo ciclo", 12f, TvPalette.TEXT_MUTED, false))
        card.addView(spacerV(14))

        val s = prefs.loadSettings()
        val chips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val options = arrayOf(15 to "15m", 30 to "30m", 45 to "45m", 60 to "60m", 0 to "Off")
        for ((min, label) in options) {
            val active = (s.cycleMinutes == min)
            val chip = chipButton(label, active) {
                val updated = prefs.loadSettings().copy(cycleMinutes = min)
                prefs.saveSettings(updated)
                sendServiceCommand(VigiaActions.ACTION_RELOAD_CONFIG)
                prefs.addLog("SYS", if (min > 0) "Ciclo automático fijado cada $min min." else "Ciclo periódico desactivado.")
                renderCurrentTab()
            }
            chip.layoutParams = LinearLayout.LayoutParams(px(60), px(40)).apply { rightMargin = px(6) }
            chips.addView(chip)
        }
        card.addView(chips)
        return card
    }

    private fun buildExitCleanCard(): View {
        val s = prefs.loadSettings()
        val card = cardContainer(372, 244).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(20), px(18), px(20), px(18))
        }
        card.addView(makeText("AUTO-LIMPIEZA AL SALIR DE APPS", 12.5f, TvPalette.ACCENT, true))
        card.addView(spacerV(10))

        val st = makeText("", 13.5f, TvPalette.OK, true)
        exitStatusLabel = st
        card.addView(st)
        card.addView(spacerV(8))

        val stats = makeText("", 12.5f, TvPalette.TEXT_MUTED, false)
        sessionStatsLabel = stats
        card.addView(stats)
        card.addView(spacerV(18))

        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val toggleBtn = chipButton(if (s.autoCleanOnExit) "Activado" else "Pausado", s.autoCleanOnExit) {
            val updated = prefs.loadSettings().copy(autoCleanOnExit = !s.autoCleanOnExit)
            prefs.saveSettings(updated)
            sendServiceCommand(VigiaActions.ACTION_RELOAD_CONFIG)
            renderCurrentTab()
        }
        toggleBtn.layoutParams = LinearLayout.LayoutParams(px(140), px(44)).apply { rightMargin = px(10) }
        btnRow.addView(toggleBtn)

        val permBtn = chipButton("Permiso de uso", false) {
            openSystemSettings(Settings.ACTION_USAGE_ACCESS_SETTINGS)
        }
        permBtn.layoutParams = LinearLayout.LayoutParams(px(176), px(44))
        btnRow.addView(permBtn)
        card.addView(btnRow)
        return card
    }

    private fun buildWifiSummaryCard(): View {
        val card = cardContainer(372, 244).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(20), px(18), px(20), px(18))
        }
        card.addView(makeText("ESTABILIDAD WI-FI (NO INVASIVA)", 12.5f, TvPalette.ACCENT, true))
        card.addView(spacerV(12))

        val main = makeText("Leyendo red...", 24f, TvPalette.TEXT_PRIMARY, true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        wifiCardMainLabel = main
        card.addView(main)
        card.addView(spacerV(6))

        val sub = makeText("— dBm · — ms al router", 13.5f, TvPalette.TEXT_MUTED, false)
        wifiCardSubLabel = sub
        card.addView(sub)
        card.addView(spacerV(22))

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val pingBtn = chipButton("Probar ping", false) {
            sendServiceCommand(VigiaActions.ACTION_PING_NOW)
            Toast.makeText(this, "Midiendo latencia real...", Toast.LENGTH_SHORT).show()
        }
        pingBtn.layoutParams = LinearLayout.LayoutParams(px(155), px(44)).apply { rightMargin = px(10) }
        row.addView(pingBtn)

        val openBtn = chipButton("Ver gráfica", true) {
            currentTab = 2
            updateTabBarStyles()
            renderCurrentTab()
        }
        openBtn.layoutParams = LinearLayout.LayoutParams(px(160), px(44))
        row.addView(openBtn)
        card.addView(row)
        card.addView(spacerV(12))
        card.addView(makeText("Conserva intactas las configuraciones de fábrica.", 11.5f, TvPalette.TEXT_LOCKED, false))
        return card
    }

    // -----------------------------------------------------------------------
    // TAB 2: APPS Y EXCLUSIONES
    // -----------------------------------------------------------------------
    private fun buildAppsTab(): View {
        val s = prefs.loadSettings()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        // Barra superior de modo
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = UiKit.rounded(TvPalette.SURFACE, pxf(14f), TvPalette.BORDER, 1)
            setPadding(px(16), px(8), px(16), px(8))
            layoutParams = LinearLayout.LayoutParams(px(1184), px(56))
        }

        val safeMode = chipButton("Silencioso seguro", !s.assistedForceStop) {
            val updated = prefs.loadSettings().copy(assistedForceStop = false)
            prefs.saveSettings(updated)
            prefs.addLog("SYS", "Modo cambiado a Silencioso seguro.")
            renderCurrentTab()
        }
        safeMode.layoutParams = LinearLayout.LayoutParams(px(210), px(42)).apply { rightMargin = px(10) }
        bar.addView(safeMode)

        val assistMode = chipButton(
            "Forzar detención asistido",
            s.assistedForceStop,
            activeAccent = TvPalette.WARN
        ) {
            val updated = prefs.loadSettings().copy(assistedForceStop = true)
            prefs.saveSettings(updated)
            prefs.addLog("SYS", "Modo Forzar detención asistido seleccionado.")
            renderCurrentTab()
        }
        assistMode.layoutParams = LinearLayout.LayoutParams(px(260), px(42)).apply { rightMargin = px(10) }
        bar.addView(assistMode)

        bar.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))

        val reloadBtn = chipButton("Recargar apps", false) {
            reloadAppsAsync(renderAfter = true)
        }
        reloadBtn.layoutParams = LinearLayout.LayoutParams(px(168), px(42)).apply { rightMargin = px(10) }
        bar.addView(reloadBtn)

        val cleanBtn = actionButton("Limpiar elegibles", true) {
            sendServiceCommand(VigiaActions.ACTION_RUN_NOW, "Limpieza desde Apps")
            Toast.makeText(this, "Limpiando apps no excluidas...", Toast.LENGTH_SHORT).show()
        }
        cleanBtn.layoutParams = LinearLayout.LayoutParams(px(200), px(42))
        bar.addView(cleanBtn)

        root.addView(bar)
        root.addView(spacerV(8))

        // Aviso de modo asistido o resumen
        val warnBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val bgColor = if (s.assistedForceStop) TvPalette.WARN_SOFT else TvPalette.SURFACE_ALT
            val bdColor = if (s.assistedForceStop) TvPalette.WARN else TvPalette.BORDER
            background = UiKit.rounded(bgColor, pxf(10f), bdColor, 1)
            setPadding(px(14), px(6), px(14), px(6))
            layoutParams = LinearLayout.LayoutParams(px(1184), px(38))
        }
        val infoMsg = if (s.assistedForceStop) {
            if (VigiatvAccessibilityService.isRunning) {
                "Modo asistido listo: al salir de una app elegible abrirá su ficha y pulsará Forzar detención."
            } else {
                "Aviso: para Forzar detención asistido debes activar 'VigíaTV Asistente' en Accesibilidad."
            }
        } else {
            "Pulsa OK en una app para alternar entre Optimizar / Excluida. Sistema, Launcher JVC y Coaxial están bloqueados."
        }
        val infoTxt = makeText(
            infoMsg,
            12.2f,
            if (s.assistedForceStop) TvPalette.WARN else TvPalette.TEXT_MUTED,
            s.assistedForceStop
        )
        warnBar.addView(infoTxt, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        if (s.assistedForceStop && !VigiatvAccessibilityService.isRunning) {
            val accBtn = chipButton("Abrir Accesibilidad", true, activeAccent = TvPalette.WARN) {
                openSystemSettings(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            }
            accBtn.layoutParams = LinearLayout.LayoutParams(px(184), px(30))
            warnBar.addView(accBtn)
        }
        root.addView(warnBar)
        root.addView(spacerV(8))

        // Cuadrícula 2×5 de apps reales (sin scroll vertical incómodo en TV)
        val total = cachedApps.size
        val maxPages = ((total + appsPerPage - 1) / appsPerPage).coerceAtLeast(1)
        if (appsPage >= maxPages) appsPage = maxPages - 1
        val startIdx = appsPage * appsPerPage
        val endIdx = minOf(startIdx + appsPerPage, total)

        val grid = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(px(1184), px(402))
        }

        if (total == 0) {
            val loading = makeText("Cargando aplicaciones instaladas en la JVC SI49US...", 16f, TvPalette.TEXT_MUTED, false).apply {
                gravity = Gravity.CENTER
            }
            grid.addView(loading, LinearLayout.LayoutParams(px(1184), px(380)))
        } else {
            for (r in 0 until 5) {
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(px(1184), px(74)).apply {
                        bottomMargin = if (r < 4) px(8) else 0
                    }
                }
                for (c in 0 until 2) {
                    val idx = startIdx + (r * 2) + c
                    if (idx < endIdx) {
                        val entry = cachedApps[idx]
                        row.addView(buildAppRowCard(entry))
                    } else {
                        row.addView(View(this), LinearLayout.LayoutParams(px(583), px(74)))
                    }
                    if (c == 0) row.addView(spacerH(18))
                }
                grid.addView(row)
            }
        }
        root.addView(grid)
        root.addView(spacerV(10))

        // Paginación TV D-pad
        val pager = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(px(1184), px(44))
        }
        val prevBtn = chipButton("◀ Anterior", false) {
            if (appsPage > 0) {
                appsPage -= 1
                renderCurrentTab()
            }
        }
        prevBtn.layoutParams = LinearLayout.LayoutParams(px(160), px(40))
        pager.addView(prevBtn)

        val pageLabel = makeText(
            "Página ${appsPage + 1} de $maxPages  ·  $total apps reales detectadas",
            13.5f,
            TvPalette.TEXT_PRIMARY,
            true
        ).apply { gravity = Gravity.CENTER }
        pager.addView(pageLabel, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        val nextBtn = chipButton("Siguiente ▶", false) {
            if (appsPage + 1 < maxPages) {
                appsPage += 1
                renderCurrentTab()
            }
        }
        nextBtn.layoutParams = LinearLayout.LayoutParams(px(160), px(40))
        pager.addView(nextBtn)
        root.addView(pager)

        return root
    }

    private fun buildAppRowCard(entry: AppEntry): View {
        val fillNormal = if (entry.isProtected) 0xFF0E1626.toInt() else TvPalette.SURFACE
        val strokeNormal = when {
            entry.isProtected -> TvPalette.BORDER
            entry.excluded -> TvPalette.WARN
            else -> TvPalette.BORDER
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(14), px(8), px(14), px(8))
            isFocusable = true
            isClickable = true
            background = UiKit.focusableButton(
                normalFill = fillNormal,
                focusedFill = 0xFF1A2A46.toInt(),
                radiusPx = pxf(12f),
                normalStroke = strokeNormal,
                focusStroke = TvPalette.ACCENT,
                strokeNormalPx = 1,
                strokeFocusPx = px(3).coerceAtLeast(3)
            )
            layoutParams = LinearLayout.LayoutParams(px(583), px(74))
            setOnClickListener {
                if (entry.isProtected) {
                    Toast.makeText(
                        this@MainActivity,
                        "Protegida (${entry.protectReason}): necesaria para la TV.",
                        Toast.LENGTH_SHORT
                    ).show()
                } else {
                    val nowExcluded = prefs.toggleExcluded(entry.packageName)
                    prefs.addLog(
                        "APP",
                        if (nowExcluded) "Excluida de optimización: ${entry.label}" else "Reactivada en optimización: ${entry.label}"
                    )
                    reloadAppsAsync(renderAfter = true)
                }
            }
        }

        val iconView = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            val cached = getAppIcon(entry.packageName)
            if (cached != null) setImageDrawable(cached) else setImageResource(R.drawable.ic_vigiatv_launcher)
            layoutParams = LinearLayout.LayoutParams(px(40), px(40))
        }
        row.addView(iconView)
        row.addView(spacerH(12))

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        col.addView(makeText(entry.label, 14.5f, if (entry.isProtected) TvPalette.TEXT_MUTED else TvPalette.TEXT_PRIMARY, true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        val sub = "${entry.packageName} · ${metrics.formatRelativeAge(entry.lastUsedMs)}"
        col.addView(makeText(sub, 11f, TvPalette.TEXT_LOCKED, false).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        row.addView(col)
        row.addView(spacerH(10))

        val badgeText: String
        val badgeColor: Int
        val badgeBg: Int
        if (entry.isProtected) {
            badgeText = "🔒 ${entry.protectReason}"
            badgeColor = TvPalette.TEXT_LOCKED
            badgeBg = 0xFF131D30.toInt()
        } else if (entry.excluded) {
            badgeText = "Excluida"
            badgeColor = TvPalette.WARN
            badgeBg = TvPalette.WARN_SOFT
        } else {
            badgeText = "Optimizar"
            badgeColor = TvPalette.OK
            badgeBg = TvPalette.OK_SOFT
        }
        val badge = makeText(badgeText, 11.5f, badgeColor, true).apply {
            background = UiKit.rounded(badgeBg, pxf(8f), badgeColor, 1)
            setPadding(px(10), px(6), px(10), px(6))
        }
        row.addView(badge)
        return row
    }

    // -----------------------------------------------------------------------
    // TAB 3: ESTABILIDAD WI-FI
    // -----------------------------------------------------------------------
    private fun buildWifiTab(): View {
        val s = prefs.loadSettings()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        // 4 KPI reales
        val kpiRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(px(1184), px(108))
        }
        val c1 = buildKpiCard("RED WI-FI CONECTADA").also {
            wifiKpiSsid = it.second
            wifiKpiSsidSub = it.third
        }
        val c2 = buildKpiCard("SEÑAL RSSI").also {
            wifiKpiRssi = it.second
            wifiKpiRssiSub = it.third
        }
        val c3 = buildKpiCard("LATENCIA AL ROUTER").also {
            wifiKpiPing = it.second
            wifiKpiPingSub = it.third
        }
        val c4 = buildKpiCard("GUARDIA ACTIVA").also {
            wifiKpiGuard = it.second
            wifiKpiGuardSub = it.third
        }
        kpiRow.addView(c1.first)
        kpiRow.addView(spacerH(16))
        kpiRow.addView(c2.first)
        kpiRow.addView(spacerH(16))
        kpiRow.addView(c3.first)
        kpiRow.addView(spacerH(16))
        kpiRow.addView(c4.first)
        root.addView(kpiRow)
        root.addView(spacerV(12))

        // Gráfica en vivo real
        val chartCard = cardContainer(1184, 312).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(20), px(16), px(20), px(14))
        }
        val chartHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        chartHeader.addView(makeText("LATENCIA REAL AL ROUTER (PING ICMP / TCP)", 13f, TvPalette.ACCENT, true))
        chartHeader.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        chartHeader.addView(makeText("Verde ≤25 ms · Cian ≤70 ms · Ámbar >70 ms · Rojo sin respuesta", 11.5f, TvPalette.TEXT_MUTED, false))
        chartCard.addView(chartHeader)
        chartCard.addView(spacerV(8))

        val chart = WifiChartView(this, scale).apply {
            layoutParams = LinearLayout.LayoutParams(px(1144), px(248))
        }
        wifiChartView = chart
        chartCard.addView(chart)
        root.addView(chartCard)
        root.addView(spacerV(12))

        // Fila inferior de controles reales
        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = UiKit.rounded(TvPalette.SURFACE, pxf(14f), TvPalette.BORDER, 1)
            setPadding(px(16), px(12), px(16), px(12))
            layoutParams = LinearLayout.LayoutParams(px(1184), px(122))
        }

        val leftBtns = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
        }
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val lockBtn = chipButton(
            if (s.wifiLockEnabled) "WifiLock alto rendimiento: ON" else "WifiLock alto rendimiento: OFF",
            s.wifiLockEnabled
        ) {
            val updated = prefs.loadSettings().copy(wifiLockEnabled = !s.wifiLockEnabled)
            prefs.saveSettings(updated)
            sendServiceCommand(VigiaActions.ACTION_RELOAD_CONFIG)
            prefs.addLog("WIFI", if (updated.wifiLockEnabled) "WifiLock activado." else "WifiLock liberado.")
            renderCurrentTab()
        }
        lockBtn.layoutParams = LinearLayout.LayoutParams(px(270), px(46)).apply { rightMargin = px(12) }
        btnRow.addView(lockBtn)

        val reconnBtn = chipButton(
            if (s.wifiAutoReconnect) "Reconexión pasiva: ON" else "Reconexión pasiva: OFF",
            s.wifiAutoReconnect
        ) {
            val updated = prefs.loadSettings().copy(wifiAutoReconnect = !s.wifiAutoReconnect)
            prefs.saveSettings(updated)
            sendServiceCommand(VigiaActions.ACTION_RELOAD_CONFIG)
            renderCurrentTab()
        }
        reconnBtn.layoutParams = LinearLayout.LayoutParams(px(230), px(46)).apply { rightMargin = px(12) }
        btnRow.addView(reconnBtn)

        val pingBtn = actionButton("Probar ping ahora", true) {
            sendServiceCommand(VigiaActions.ACTION_PING_NOW)
            Toast.makeText(this, "Ejecutando ping real al gateway...", Toast.LENGTH_SHORT).show()
        }
        pingBtn.layoutParams = LinearLayout.LayoutParams(px(195), px(46)).apply { rightMargin = px(12) }
        btnRow.addView(pingBtn)

        val wifiSettingsBtn = chipButton("Abrir Wi-Fi TV", false) {
            openSystemSettings(Settings.ACTION_WIFI_SETTINGS)
        }
        wifiSettingsBtn.layoutParams = LinearLayout.LayoutParams(px(165), px(46))
        btnRow.addView(wifiSettingsBtn)

        leftBtns.addView(btnRow)
        leftBtns.addView(spacerV(10))
        leftBtns.addView(
            makeText(
                "Seguridad de fábrica: VigíaTV NO altera DNS, IP estática, claves guardadas ni parámetros de red de tu JVC.",
                12.5f,
                TvPalette.TEXT_MUTED,
                false
            )
        )
        controls.addView(leftBtns)
        root.addView(controls)

        return root
    }

    private fun buildKpiCard(title: String): Triple<View, TextView, TextView> {
        val card = cardContainer(284, 108).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(16), px(14), px(16), px(12))
        }
        card.addView(makeText(title, 11f, TvPalette.ACCENT, true))
        card.addView(spacerV(8))
        val big = makeText("—", 22f, TvPalette.TEXT_PRIMARY, true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        card.addView(big)
        card.addView(spacerV(5))
        val sub = makeText("—", 12f, TvPalette.TEXT_MUTED, false).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        card.addView(sub)
        return Triple(card, big, sub)
    }

    // -----------------------------------------------------------------------
    // TAB 4: REGISTRO Y TV
    // -----------------------------------------------------------------------
    private fun buildLogsTvTab(): View {
        val s = prefs.loadSettings()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }

        // Panel izquierdo: ajustes reales, permisos y telemetría JVC
        val left = cardContainer(448, 566).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(20), px(18), px(20), px(18))
        }
        left.addView(makeText("AJUSTES Y PERMISOS REALES", 13f, TvPalette.ACCENT, true))
        left.addView(spacerV(12))

        val autoOpenBtn = chipButton(
            if (s.autoStartOnOpen) "Optimizar al abrir app: SÍ" else "Optimizar al abrir app: NO",
            s.autoStartOnOpen
        ) {
            val updated = prefs.loadSettings().copy(autoStartOnOpen = !s.autoStartOnOpen)
            prefs.saveSettings(updated)
            renderCurrentTab()
        }
        autoOpenBtn.layoutParams = LinearLayout.LayoutParams(px(408), px(40))
        left.addView(autoOpenBtn)
        left.addView(spacerV(8))

        val notifBtn = chipButton(
            if (s.showNotification) "Notificación residente: SÍ" else "Notificación residente: NO",
            s.showNotification
        ) {
            val updated = prefs.loadSettings().copy(showNotification = !s.showNotification)
            prefs.saveSettings(updated)
            sendServiceCommand(VigiaActions.ACTION_RELOAD_CONFIG)
            renderCurrentTab()
        }
        notifBtn.layoutParams = LinearLayout.LayoutParams(px(408), px(40))
        left.addView(notifBtn)
        left.addView(spacerV(14))

        val hasUsage = metrics.hasUsageStatsPermission()
        val usageBtn = chipButton(
            if (hasUsage) "Acceso a uso: CONCEDIDO" else "Acceso a uso: PENDIENTE (abrir)",
            hasUsage,
            activeAccent = if (hasUsage) TvPalette.OK else TvPalette.WARN
        ) {
            openSystemSettings(Settings.ACTION_USAGE_ACCESS_SETTINGS)
        }
        usageBtn.layoutParams = LinearLayout.LayoutParams(px(408), px(40))
        left.addView(usageBtn)
        left.addView(spacerV(8))

        val hasAcc = VigiatvAccessibilityService.isRunning
        val accBtn = chipButton(
            if (hasAcc) "Accesibilidad: ACTIVA" else "Accesibilidad opcional: INACTIVA",
            hasAcc,
            activeAccent = TvPalette.OK
        ) {
            openSystemSettings(Settings.ACTION_ACCESSIBILITY_SETTINGS)
        }
        accBtn.layoutParams = LinearLayout.LayoutParams(px(408), px(40))
        left.addView(accBtn)
        left.addView(spacerV(8))

        val sysBtn = chipButton("Abrir Ajustes de Android TV", false) {
            openSystemSettings(Settings.ACTION_SETTINGS)
        }
        sysBtn.layoutParams = LinearLayout.LayoutParams(px(408), px(40))
        left.addView(sysBtn)
        left.addView(spacerV(8))

        val calBtn = actionButton("Guía de calibración (Tecla M)", true) {
            toggleCalibrationOverlay()
        }
        calBtn.layoutParams = LinearLayout.LayoutParams(px(408), px(42))
        left.addView(calBtn)
        left.addView(spacerV(12))

        val dm: DisplayMetrics = resources.displayMetrics
        val hwBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = UiKit.rounded(TvPalette.SURFACE_ALT, pxf(12f), TvPalette.BORDER, 1)
            setPadding(px(14), px(12), px(14), px(12))
            layoutParams = LinearLayout.LayoutParams(px(408), px(158))
        }
        hwBox.addView(makeText("DATOS REALES DEL EQUIPO", 11.5f, TvPalette.ACCENT, true))
        hwBox.addView(spacerV(6))
        hwBox.addView(makeText("Modelo: ${Build.MANUFACTURER} ${Build.MODEL}", 12f, TvPalette.TEXT_PRIMARY, false))
        hwBox.addView(makeText("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})", 12f, TvPalette.TEXT_PRIMARY, false))
        hwBox.addView(makeText("Pantalla real: ${realWidthPx} × ${realHeightPx} px · ${dm.densityDpi} dpi", 12f, TvPalette.TEXT_PRIMARY, false))
        hwBox.addView(makeText("Almacenamiento: ${metrics.readStorageSummary()}", 12f, TvPalette.TEXT_PRIMARY, false))
        hwBox.addView(spacerV(8))
        hwBox.addView(makeText("VigíaTV v1.0.1 · creador: Mike \uD83D\uDC3B", 12f, TvPalette.OK, true))
        left.addView(hwBox)

        root.addView(left)
        root.addView(spacerH(18))

        // Panel derecho: registro real persistente
        val right = cardContainer(718, 566).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(20), px(18), px(20), px(18))
        }
        val hdr = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(px(678), px(42))
        }
        val logs = prefs.getLogs()
        hdr.addView(makeText("REGISTRO REAL (${logs.size} eventos)", 13f, TvPalette.ACCENT, true))
        hdr.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))

        val expBtn = chipButton("Exportar .txt", false) {
            try {
                val path = prefs.exportLogsToTxt()
                Toast.makeText(this, "Guardado en: $path", Toast.LENGTH_LONG).show()
            } catch (_: Exception) {
                Toast.makeText(this, "No se pudo exportar el registro.", Toast.LENGTH_SHORT).show()
            }
        }
        expBtn.layoutParams = LinearLayout.LayoutParams(px(140), px(38)).apply { rightMargin = px(8) }
        hdr.addView(expBtn)

        val clrBtn = chipButton("Limpiar", false) {
            prefs.clearLogs()
            prefs.addLog("SYS", "Registro reiniciado por el usuario.")
            renderCurrentTab()
        }
        clrBtn.layoutParams = LinearLayout.LayoutParams(px(110), px(38))
        hdr.addView(clrBtn)
        right.addView(hdr)
        right.addView(spacerV(10))

        val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)
        val shown = minOf(logs.size, 10)
        if (shown == 0) {
            right.addView(makeText("Aún no hay eventos registrados.", 14f, TvPalette.TEXT_MUTED, false))
        } else {
            for (i in 0 until shown) {
                val e = logs[i]
                val catColor = when (e.category) {
                    "RAM" -> TvPalette.OK
                    "BOOT" -> TvPalette.ACCENT
                    "WIFI" -> TvPalette.WARN
                    "APP" -> 0xFFA78BFA.toInt()
                    else -> TvPalette.TEXT_MUTED
                }
                val item = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = UiKit.rounded(TvPalette.SURFACE_ALT, pxf(9f), TvPalette.BORDER, 1)
                    setPadding(px(12), px(7), px(12), px(7))
                    layoutParams = LinearLayout.LayoutParams(px(678), px(40)).apply {
                        bottomMargin = px(6)
                    }
                }
                val tsTxt = makeText(fmt.format(Date(e.timestampMs)), 11.5f, TvPalette.TEXT_LOCKED, false)
                item.addView(tsTxt, LinearLayout.LayoutParams(px(68), LinearLayout.LayoutParams.WRAP_CONTENT))

                val catTxt = makeText(e.category, 11f, catColor, true).apply {
                    gravity = Gravity.CENTER
                    background = UiKit.rounded(0xFF0E1728.toInt(), pxf(6f), catColor, 1)
                    setPadding(px(6), px(2), px(6), px(2))
                }
                item.addView(catTxt, LinearLayout.LayoutParams(px(58), LinearLayout.LayoutParams.WRAP_CONTENT))
                item.addView(spacerH(10))

                val msgTxt = makeText(e.message, 12.2f, TvPalette.TEXT_PRIMARY, false).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
                item.addView(msgTxt, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                right.addView(item)
            }
        }
        root.addView(right)

        return root
    }

    // -----------------------------------------------------------------------
    // ACTUALIZACIONES REALES EN VIVO
    // -----------------------------------------------------------------------
    private fun refreshActiveViews() {
        updateHeaderAndFooter()
        val s = prefs.loadSettings()
        val ram = VigiatvService.latestRam
        val wifi = VigiatvService.latestWifi

        if (currentTab == 0) {
            ramGaugeView?.update(ram)
            ramAvailLabel?.text = if (ram.totalMb > 0) {
                "${ram.availMb} MB libres · umbral ${ram.thresholdMb} MB"
            } else {
                "Leyendo memoria..."
            }
            serviceToggleBtn?.text = if (s.serviceEnabled) {
                "Servicio automático: ACTIVO"
            } else {
                "Servicio automático: EN PAUSA"
            }
            val hasUsage = metrics.hasUsageStatsPermission()
            val hasAcc = VigiatvAccessibilityService.isRunning
            exitStatusLabel?.text = when {
                !s.autoCleanOnExit -> "Auto-limpieza al salir: Pausada"
                hasAcc -> "Activa vía Accesibilidad (instantánea)"
                hasUsage -> "Activa vía Acceso a uso (automática)"
                else -> "Requiere conceder Acceso a uso"
            }
            exitStatusLabel?.setTextColor(
                if (s.autoCleanOnExit && (hasAcc || hasUsage)) TvPalette.OK else TvPalette.WARN
            )
            sessionStatsLabel?.text = "Limpiezas acumuladas: ${prefs.getCleanCount()} · Total liberado: ${prefs.getTotalFreedMb()} MB"

            wifiCardMainLabel?.text = if (wifi.connected) wifi.ssid else wifi.signalQuality()
            val pingStr = if (wifi.connected && wifi.pingMs >= 0) "${wifi.pingMs} ms" else "Sin resp."
            val rssiStr = if (wifi.connected) "${wifi.rssiDbm} dBm (${wifi.bandLabel()})" else "Sin señal"
            wifiCardSubLabel?.text = "$rssiStr · $pingStr"

            val logs = prefs.getLogs()
            latestLogStrip?.text = if (logs.isNotEmpty()) {
                val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)
                "${fmt.format(Date(logs[0].timestampMs))} [${logs[0].category}] ${logs[0].message}"
            } else {
                "Sin eventos aún."
            }
            updateClockAndCountdown()
        } else if (currentTab == 2) {
            wifiKpiSsid?.text = if (wifi.connected) wifi.ssid else wifi.signalQuality()
            wifiKpiSsidSub?.text = if (wifi.connected) "${wifi.bandLabel()} · ${wifi.linkSpeedMbps} Mbps" else "IP: —"

            wifiKpiRssi?.text = if (wifi.connected) "${wifi.rssiDbm} dBm" else "—"
            wifiKpiRssiSub?.text = wifi.signalQuality()

            wifiKpiPing?.text = if (wifi.connected && wifi.pingMs >= 0) "${wifi.pingMs} ms" else "—"
            wifiKpiPingSub?.text = if (wifi.gatewayIp.isNotBlank()) "Router: ${wifi.gatewayIp}" else "Gateway no detectado"

            wifiKpiGuard?.text = if (wifi.lockHeld) "WifiLock ON" else "WifiLock OFF"
            wifiKpiGuardSub?.text = "Reconexiones seguras: ${prefs.getWifiReconnectCount()}"
            wifiChartView?.update(VigiatvService.getPingHistoryCopy())
        }
    }

    private fun updateHeaderAndFooter() {
        val s = prefs.loadSettings()
        headerStatusDot?.background = UiKit.rounded(if (s.serviceEnabled) TvPalette.OK else TvPalette.WARN, pxf(6f))
        headerStatusText?.text = if (s.serviceEnabled) "ACTIVO" else "PAUSA"
        headerStatusText?.setTextColor(if (s.serviceEnabled) TvPalette.OK else TvPalette.WARN)

        val lastMs = prefs.getLastCleanAtMs()
        val lastStr = if (lastMs > 0L) {
            val fmt = SimpleDateFormat("HH:mm", Locale.US)
            "Última: ${fmt.format(Date(lastMs))} (${prefs.getLastFreedMb()} MB)  ·  "
        } else {
            ""
        }
        footerRightText?.text = "${lastStr}creador: Mike \uD83D\uDC3B"
    }

    private fun updateClockAndCountdown() {
        val fmt = SimpleDateFormat("HH:mm", Locale.US)
        headerClockText?.text = fmt.format(Date())

        val cd = countdownLabel ?: return
        val s = prefs.loadSettings()
        if (!s.serviceEnabled || s.cycleMinutes <= 0) {
            cd.text = "Manual"
            return
        }
        val nextAt = prefs.getNextCleanAtMs()
        if (nextAt <= 0L) {
            cd.text = String.format(Locale.US, "%02d:00", s.cycleMinutes)
            return
        }
        val remainSec = ((nextAt - System.currentTimeMillis()) / 1000L).coerceAtLeast(0L)
        val mins = remainSec / 60L
        val secs = remainSec % 60L
        cd.text = String.format(Locale.US, "%02d:%02d", mins, secs)
    }

    private fun installCrashRecorder() {
        try {
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
                try {
                    val cause = throwable.cause?.javaClass?.simpleName ?: ""
                    val top = throwable.stackTrace.firstOrNull()?.let { "${it.fileName}:${it.lineNumber}" } ?: ""
                    prefs.addLog("SYS", "Fallo: ${throwable.javaClass.simpleName} ${cause} ${top}".trim())
                } catch (_: Throwable) {
                }
                previous?.uncaughtException(thread, throwable)
            }
        } catch (_: Throwable) {
        }
    }

    private fun reloadAppsAsync(renderAfter: Boolean) {
        if (bgLoader.isShutdown) return
        try {
            bgLoader.execute {
                val list = metrics.listManagedApps(prefs.getExcludedPackages())
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        cachedApps = list
                        if (renderAfter && currentTab == 1) {
                            renderCurrentTab()
                        }
                    }
                }
            }
        } catch (_: RejectedExecutionException) {
        }
    }

    private fun getAppIcon(pkg: String): Drawable? {
        if (iconCache.containsKey(pkg)) return iconCache[pkg]
        val d = try {
            packageManager.getApplicationIcon(pkg)
        } catch (_: Exception) {
            null
        }
        iconCache[pkg] = d
        return d
    }

    private fun toggleCalibrationOverlay() {
        val existing = calibrationView
        if (existing != null) {
            virtualCanvas.removeView(existing)
            calibrationView = null
        } else {
            val dm = resources.displayMetrics
            val ov = CalibrationOverlayView(
                this,
                realWidthPx,
                realHeightPx,
                dm.densityDpi,
                resources.configuration.fontScale
            )
            calibrationView = ov
            virtualCanvas.addView(ov, FrameLayout.LayoutParams(px(1280), px(720)))
        }
    }

    private fun openSystemSettings(action: String) {
        try {
            val i = Intent(action).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            startActivity(i)
        } catch (_: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_SETTINGS).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
            } catch (_: Exception) {
                Toast.makeText(this, "Este firmware ocultó esa pantalla de ajustes.", Toast.LENGTH_SHORT).show()
            }
        }
    }

    // -----------------------------------------------------------------------
    // UTILIDADES DE LAYOUT
    // -----------------------------------------------------------------------
    private fun cardContainer(w: Int, h: Int): LinearLayout {
        return LinearLayout(this).apply {
            background = UiKit.rounded(TvPalette.SURFACE, pxf(14f), TvPalette.BORDER, px(1).coerceAtLeast(1))
            layoutParams = LinearLayout.LayoutParams(px(w), px(h))
        }
    }

    private fun actionButton(label: String, primary: Boolean, onClick: () -> Unit): TextView {
        val normalFill = if (primary) TvPalette.ACCENT else TvPalette.SURFACE_ALT
        val focusedFill = if (primary) 0xFF7DD3FC.toInt() else 0xFF1F3456.toInt()
        val txtColor = if (primary) TvPalette.BG_CANVAS else TvPalette.TEXT_PRIMARY
        return makeText(label, 14f, txtColor, true).apply {
            gravity = Gravity.CENTER
            isFocusable = true
            isClickable = true
            background = UiKit.focusableButton(
                normalFill = normalFill,
                focusedFill = focusedFill,
                radiusPx = pxf(10f),
                normalStroke = if (primary) TvPalette.ACCENT else TvPalette.BORDER,
                focusStroke = if (primary) TvPalette.TEXT_PRIMARY else TvPalette.ACCENT,
                strokeNormalPx = 1,
                strokeFocusPx = px(3).coerceAtLeast(3)
            )
            setOnClickListener { onClick() }
        }
    }

    private fun chipButton(
        label: String,
        active: Boolean,
        activeAccent: Int = TvPalette.ACCENT,
        onClick: () -> Unit
    ): TextView {
        val fill = if (active) (activeAccent and 0x00FFFFFF) or 0x26000000 else TvPalette.SURFACE_CHIP
        val stroke = if (active) activeAccent else TvPalette.BORDER
        val txtColor = if (active) activeAccent else TvPalette.TEXT_PRIMARY
        return makeText(label, 12.5f, txtColor, true).apply {
            gravity = Gravity.CENTER
            isFocusable = true
            isClickable = true
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(px(10), px(0), px(10), px(0))
            background = UiKit.focusableButton(
                normalFill = fill,
                focusedFill = 0xFF1F3456.toInt(),
                radiusPx = pxf(9f),
                normalStroke = stroke,
                focusStroke = TvPalette.TEXT_PRIMARY,
                strokeNormalPx = if (active) px(2).coerceAtLeast(2) else 1,
                strokeFocusPx = px(3).coerceAtLeast(3)
            )
            setOnClickListener { onClick() }
        }
    }

    private fun spacerV(dpVirtual: Int): View {
        return View(this).apply {
            layoutParams = LinearLayout.LayoutParams(1, px(dpVirtual))
        }
    }

    private fun spacerH(dpVirtual: Int): View {
        return View(this).apply {
            layoutParams = LinearLayout.LayoutParams(px(dpVirtual), 1)
        }
    }
}
