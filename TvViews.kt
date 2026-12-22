package com.mike.vigiatv

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.view.View

object TvPalette {
    const val BG_OUTER = 0xFF070B14.toInt()
    const val BG_CANVAS = 0xFF0B1220.toInt()
    const val SURFACE = 0xFF111A2C.toInt()
    const val SURFACE_ALT = 0xFF162238.toInt()
    const val SURFACE_CHIP = 0xFF18253C.toInt()
    const val BORDER = 0xFF1E2C45.toInt()
    const val ACCENT = 0xFF38BDF8.toInt()
    const val ACCENT_SOFT = 0x2638BDF8
    const val OK = 0xFF22C55E.toInt()
    const val OK_SOFT = 0x2422C55E
    const val WARN = 0xFFF59E0B.toInt()
    const val WARN_SOFT = 0x24F59E0B
    const val BAD = 0xFFF43F5E.toInt()
    const val BAD_SOFT = 0x24F43F5E
    const val TEXT_PRIMARY = 0xFFF1F5F9.toInt()
    const val TEXT_MUTED = 0xFF94A3B8.toInt()
    const val TEXT_LOCKED = 0xFF64748B.toInt()
}

object UiKit {
    fun rounded(fill: Int, radiusPx: Float, strokeColor: Int = 0, strokeWidthPx: Int = 0): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(fill)
            if (strokeWidthPx > 0) {
                setStroke(strokeWidthPx, strokeColor)
            }
        }
    }

    fun focusableButton(
        normalFill: Int,
        focusedFill: Int,
        radiusPx: Float,
        normalStroke: Int = TvPalette.BORDER,
        focusStroke: Int = TvPalette.ACCENT,
        strokeNormalPx: Int = 1,
        strokeFocusPx: Int = 3
    ): StateListDrawable {
        val focused = rounded(focusedFill, radiusPx, focusStroke, strokeFocusPx)
        val pressed = rounded(focusedFill, radiusPx, focusStroke, strokeFocusPx)
        val normal = rounded(normalFill, radiusPx, normalStroke, strokeNormalPx)
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), focused)
            addState(intArrayOf(android.R.attr.state_pressed), pressed)
            addState(intArrayOf(), normal)
        }
    }
}

class RamGaugeView(context: Context, private val scale: Float) : View(context) {

    private var ram = RamSnapshot()

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = 0xFF1C2A44.toInt()
    }
    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = TvPalette.OK
    }
    private val pctPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = TvPalette.TEXT_PRIMARY
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
    }
    private val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = TvPalette.TEXT_MUTED
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    }
    private val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }
    private val rect = RectF()

    fun update(snapshot: RamSnapshot) {
        ram = snapshot
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val stroke = 22f * scale
        val radius = (minOf(width, height) / 2f) - stroke
        if (radius <= 0f) return

        rect.set(cx - radius, cy - radius, cx + radius, cy + radius)
        trackPaint.strokeWidth = stroke
        arcPaint.strokeWidth = stroke

        val color = when {
            ram.lowMemory || ram.usedPercent >= 82 -> TvPalette.BAD
            ram.usedPercent >= 68 -> TvPalette.WARN
            else -> TvPalette.OK
        }
        arcPaint.color = color

        // Arco de fondo 270 grados
        canvas.drawArc(rect, 135f, 270f, false, trackPaint)
        val sweep = (270f * (ram.usedPercent.coerceIn(0, 100) / 100f))
        if (sweep > 0f) {
            canvas.drawArc(rect, 135f, sweep, false, arcPaint)
        }

        pctPaint.textSize = 54f * scale
        canvas.drawText("${ram.usedPercent}%", cx, cy + (12f * scale), pctPaint)

        subPaint.textSize = 15f * scale
        val detail = if (ram.totalMb > 0) "${ram.usedMb} / ${ram.totalMb} MB" else "Leyendo RAM..."
        canvas.drawText(detail, cx, cy + (40f * scale), subPaint)

        val status = when {
            ram.lowMemory -> "MEMORIA BAJA"
            ram.usedPercent >= 82 -> "SATURADA"
            ram.usedPercent >= 68 -> "MODERADA"
            else -> "ÓPTIMA"
        }
        badgePaint.color = color
        badgePaint.textSize = 15f * scale
        canvas.drawText(status, cx, cy + (68f * scale), badgePaint)
    }
}

class WifiChartView(context: Context, private val scale: Float) : View(context) {

    private var points: List<PingPoint> = emptyList()

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF1D2B46.toInt()
        strokeWidth = 1f * scale
    }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = TvPalette.TEXT_MUTED
        textSize = 13f * scale
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    }
    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = TvPalette.TEXT_PRIMARY
        textSize = 12f * scale
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }
    private val barRect = RectF()

    fun update(history: List<PingPoint>) {
        points = history
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val padLeft = 56f * scale
        val padRight = 24f * scale
        val padTop = 28f * scale
        val padBottom = 30f * scale
        val plotW = (width - padLeft - padRight).coerceAtLeast(10f)
        val plotH = (height - padTop - padBottom).coerceAtLeast(10f)

        var maxRtt = 80
        for (p in points) {
            if (p.rttMs > maxRtt) maxRtt = p.rttMs
        }
        val ceiling = ((maxRtt + 19) / 20) * 20

        // Líneas guía reales
        textPaint.textAlign = Paint.Align.RIGHT
        for (step in 0..3) {
            val frac = step / 3f
            val y = padTop + plotH - (frac * plotH)
            canvas.drawLine(padLeft, y, padLeft + plotW, y, gridPaint)
            val labelMs = (frac * ceiling).toInt()
            canvas.drawText("${labelMs} ms", padLeft - (10f * scale), y + (4f * scale), textPaint)
        }

        if (points.isEmpty()) {
            textPaint.textAlign = Paint.Align.CENTER
            textPaint.textSize = 16f * scale
            canvas.drawText(
                "Midiendo latencia real hacia el router...",
                padLeft + plotW / 2f,
                padTop + plotH / 2f,
                textPaint
            )
            textPaint.textSize = 13f * scale
            return
        }

        val slots = 16
        val slotW = plotW / slots.toFloat()
        val barW = slotW * 0.62f
        val startOffset = (slots - points.size).coerceAtLeast(0)

        for (i in 0 until points.size) {
            val p = points[i]
            val slotIndex = startOffset + i
            val xLeft = padLeft + (slotIndex * slotW) + ((slotW - barW) / 2f)
            val cx = xLeft + (barW / 2f)
            val baseY = padTop + plotH

            if (p.rttMs < 0) {
                barPaint.color = TvPalette.BAD
                val failH = 12f * scale
                barRect.set(xLeft, baseY - failH, xLeft + barW, baseY)
                canvas.drawRoundRect(barRect, 4f * scale, 4f * scale, barPaint)
                valuePaint.color = TvPalette.BAD
                canvas.drawText("×", cx, baseY - failH - (6f * scale), valuePaint)
            } else {
                val ratio = (p.rttMs.toFloat() / ceiling.toFloat()).coerceIn(0.06f, 1f)
                val barH = ratio * plotH
                val topY = baseY - barH
                barPaint.color = when {
                    p.rttMs <= 25 -> TvPalette.OK
                    p.rttMs <= 70 -> TvPalette.ACCENT
                    else -> TvPalette.WARN
                }
                barRect.set(xLeft, topY, xLeft + barW, baseY)
                canvas.drawRoundRect(barRect, 6f * scale, 6f * scale, barPaint)
                valuePaint.color = TvPalette.TEXT_PRIMARY
                canvas.drawText("${p.rttMs}", cx, topY - (6f * scale), valuePaint)
            }
        }

        textPaint.textAlign = Paint.Align.LEFT
        canvas.drawText("Más antiguo", padLeft, height - (8f * scale), textPaint)
        textPaint.textAlign = Paint.Align.RIGHT
        canvas.drawText("Última muestra real (cada 3 s)", padLeft + plotW, height - (8f * scale), textPaint)
    }
}

class CalibrationOverlayView(
    context: Context,
    private val realW: Int,
    private val realH: Int,
    private val dpi: Int,
    private val fontScale: Float
) : View(context) {

    private val bgPaint = Paint().apply {
        color = Color.argb(145, 5, 9, 18)
    }
    private val outerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
        color = TvPalette.ACCENT
        pathEffect = DashPathEffect(floatArrayOf(14f, 8f), 0f)
    }
    private val safePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
        color = TvPalette.OK
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = TvPalette.TEXT_PRIMARY
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
    }
    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xE60B1220.toInt()
    }
    private val boxBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f
        color = TvPalette.OK
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        canvas.drawRect(0f, 0f, w, h, bgPaint)

        // Borde virtual 1280x720
        canvas.drawRect(2f, 2f, w - 2f, h - 2f, outerPaint)

        // Área segura overscan 1184x670
        val mx = w * (48f / 1280f)
        val my = h * (25f / 720f)
        canvas.drawRect(mx, my, w - mx, h - my, safePaint)

        val cx = w / 2f
        val cy = h / 2f
        val scale = minOf(w / 1280f, h / 720f)
        val bw = 540f * scale
        val bh = 180f * scale
        val rect = RectF(cx - bw / 2f, cy - bh / 2f, cx + bw / 2f, cy + bh / 2f)
        canvas.drawRoundRect(rect, 16f * scale, 16f * scale, boxPaint)
        canvas.drawRoundRect(rect, 16f * scale, 16f * scale, boxBorder)

        textPaint.textSize = 22f * scale
        textPaint.color = TvPalette.OK
        canvas.drawText("CALIBRACIÓN DE PANTALLA JVC SI49US", cx, cy - 42f * scale, textPaint)

        textPaint.textSize = 16f * scale
        textPaint.color = TvPalette.TEXT_PRIMARY
        canvas.drawText("Lienzo: 1280 × 720  |  Área segura: 1184 × 670", cx, cy - 8f * scale, textPaint)
        canvas.drawText("Panel real: ${realW} × ${realH} px  |  ${dpi} dpi  |  fontScale ${fontScale}", cx, cy + 22f * scale, textPaint)

        textPaint.color = TvPalette.ACCENT
        textPaint.textSize = 14f * scale
        canvas.drawText("Pulsa M, OK o VOLVER para cerrar esta guía", cx, cy + 60f * scale, textPaint)
    }
}
