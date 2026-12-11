package ro.dacia.logan3.dashboard.car

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.Surface
import androidx.car.app.AppManager
import androidx.car.app.CarContext
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import ro.dacia.logan3.dashboard.data.DashboardState
import ro.dacia.logan3.dashboard.data.DashboardTheme
import ro.dacia.logan3.dashboard.data.TelemetryRepository
import ro.dacia.logan3.dashboard.nav.MapTileManager
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

class DashboardSurfaceRenderer(private val carContext: CarContext) : SurfaceCallback {

    private val renderScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var renderJob: Job? = null
    private var surface: Surface? = null
    private var visibleArea: Rect? = null

    private val mapTileManager = MapTileManager()

    private var smoothSpeed = 0f
    private var smoothRpm = 0f

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        carContext.getCarService(AppManager::class.java).setSurfaceCallback(this)
    }

    override fun onSurfaceAvailable(surfaceContainer: SurfaceContainer) {
        surface = surfaceContainer.surface
        startRenderLoop()
    }

    override fun onVisibleAreaChanged(visibleArea: Rect) {
        this.visibleArea = visibleArea
    }

    override fun onStableAreaChanged(stableArea: Rect) {}

    override fun onSurfaceDestroyed(surfaceContainer: SurfaceContainer) {
        renderJob?.cancel()
        surface = null
    }

    fun release() {
        renderJob?.cancel()
        renderScope.cancel()
    }

    private fun startRenderLoop() {
        renderJob?.cancel()
        renderJob = renderScope.launch {
            while (isActive) {
                val activeSurface = surface
                if (activeSurface != null && activeSurface.isValid) {
                    val canvas = try {
                        activeSurface.lockHardwareCanvas()
                    } catch (_: Exception) {
                        activeSurface.lockCanvas(null)
                    }
                    if (canvas != null) {
                        try {
                            drawFrame(canvas)
                        } finally {
                            activeSurface.unlockCanvasAndPost(canvas)
                        }
                    }
                }
                delay(16L) // ~60 FPS
            }
        }
    }

    private fun drawFrame(canvas: Canvas) {
        val state = TelemetryRepository.state.value
        val isNight = state.resolveIsNight() || state.theme == DashboardTheme.STEALTH

        // Interpolare lină pentru mișcarea acelor la 60 FPS
        smoothSpeed += (state.speedKmh - smoothSpeed) * 0.22f
        smoothRpm += (state.rpm - smoothRpm) * 0.24f

        val area = visibleArea ?: Rect(0, 0, canvas.width, canvas.height)
        val left = area.left.toFloat()
        val top = area.top.toFloat()
        val W = area.width().toFloat().coerceAtLeast(320f)
        val H = area.height().toFloat().coerceAtLeast(200f)

        val bgColor = if (isNight) Color.parseColor("#04070F") else Color.parseColor("#09111F")
        canvas.drawColor(bgColor)

        val accentColor = when (state.theme) {
            DashboardTheme.R_SPORT -> Color.parseColor("#F97316")
            DashboardTheme.REACTOR -> Color.parseColor("#10B981")
            DashboardTheme.STEALTH -> Color.parseColor("#6366F1")
            else -> Color.parseColor("#38BDF8")
        }

        // 1. Harta de navigație reală în centru (cu estompare difuză pe laterale sub ceasuri)
        val mapRatio = if (state.theme == DashboardTheme.REACTOR) 0.82f else 0.86f
        val mapW = W * mapRatio
        val mapLeft = left + (W - mapW) / 2f

        mapTileManager.drawMapArea(
            canvas = canvas,
            left = mapLeft,
            top = top,
            width = mapW,
            height = H,
            lat = state.latitude,
            lon = state.longitude,
            bearingDeg = state.bearingDeg,
            style = state.mapStyle,
            isNight = isNight
        )

        // Estompare difuză pe marginile stânga/dreapta ale hărții
        val fadeW = min(90f, mapW * 0.22f)
        paint.shader = LinearGradient(
            mapLeft, top, mapLeft + fadeW, top,
            bgColor, Color.TRANSPARENT, Shader.TileMode.CLAMP
        )
        canvas.drawRect(mapLeft, top, mapLeft + fadeW, top + H, paint)

        paint.shader = LinearGradient(
            mapLeft + mapW - fadeW, top, mapLeft + mapW, top,
            Color.TRANSPARENT, bgColor, Shader.TileMode.CLAMP
        )
        canvas.drawRect(mapLeft + mapW - fadeW, top, mapLeft + mapW, top + H, paint)
        paint.shader = null

        // 2. Cursor GPS / Poza decupată Dacia Logan 3 pe hartă
        drawCenterCarOrCursor(canvas, left + W / 2f, top + H * 0.58f, state, accentColor)

        // 3. Banner indicații Turn-by-Turn Waze / Google Maps sus peste hartă
        drawNavTurnBanner(canvas, left + W / 2f, top + 8f, mapW * 0.72f, state, accentColor)

        // 4. Randarea celor 5 variante de cadrane 100% rotunde fără margini conturate
        when (state.theme) {
            DashboardTheme.VIRTUAL -> {
                val r = min(132f, H * 0.31f)
                val cy = top + H * 0.47f
                drawBorderlessRoundDial(canvas, left + r + 18f, cy, r, smoothSpeed, 0f, 220f, 20f, "KM/H", "VITEZĂ", accentColor)
                drawBorderlessRoundDial(canvas, left + W - r - 18f, cy, r, smoothRpm, 0f, 7000f, 1000f, "RPM", "TURAȚIE", Color.parseColor("#34D399"))
            }
            DashboardTheme.R_SPORT -> {
                val r = min(130f, H * 0.305f)
                val cy = top + H * 0.48f
                drawBorderlessRoundDial(canvas, left + r + 18f, cy, r, smoothRpm, 0f, 7000f, 1000f, "RPM", "R-SPORT", Color.parseColor("#F97316"))
                drawBorderlessRoundDial(canvas, left + W - r - 18f, cy, r, smoothSpeed, 0f, 220f, 20f, "KM/H", "BOOST ${String.format(Locale.US, "%.2f", state.boostBar)}b", Color.parseColor("#EF4444"))
                drawShiftLightBar(canvas, left + W / 2f, top + 56f, 210f, smoothRpm)
            }
            DashboardTheme.AERO_HUD -> {
                val r = min(126f, H * 0.295f)
                val cy = top + H * 0.47f
                drawBorderlessRoundDial(canvas, left + r + 20f, cy, r, smoothSpeed, 0f, 220f, 20f, "KM/H", "ALT ${state.altitudeMeters}M", Color.parseColor("#38BDF8"))
                drawBorderlessRoundDial(canvas, left + W - r - 20f, cy, r, smoothRpm, 0f, 7000f, 1000f, "RPM", "SARCINĂ ${state.engineLoadPct}%", Color.parseColor("#06B6D4"))
            }
            DashboardTheme.REACTOR -> {
                val rSmall = min(82f, H * 0.19f)
                val lx = left + rSmall + 18f
                val rx = left + W - rSmall - 18f
                val coolCol = if (state.coolantTempC > 98) Color.parseColor("#EF4444") else Color.parseColor("#10B981")
                drawBorderlessRoundDial(canvas, lx, top + H * 0.27f, rSmall, state.coolantTempC.toFloat(), 50f, 120f, 15f, "°C APĂ", "PID 05", coolCol)
                drawBorderlessRoundDial(canvas, lx, top + H * 0.68f, rSmall, state.engineLoadPct.toFloat(), 0f, 100f, 25f, "% LOAD", "PID 04", Color.parseColor("#38BDF8"))
                drawBorderlessRoundDial(canvas, rx, top + H * 0.27f, rSmall, smoothSpeed, 0f, 220f, 40f, "KM/H", "VITEZĂ", Color.parseColor("#34D399"))
                drawBorderlessRoundDial(canvas, rx, top + H * 0.68f, rSmall, state.intakeTempC.toFloat(), 10f, 70f, 15f, "°C AER", "PID 0F", Color.parseColor("#F59E0B"))
            }
            DashboardTheme.STEALTH -> {
                val r = min(124f, H * 0.29f)
                val cy = top + H * 0.48f
                drawBorderlessRoundDial(canvas, left + r + 20f, cy, r, smoothSpeed, 0f, 220f, 20f, "KM/H", "STEALTH", Color.parseColor("#38BDF8"))
                drawBorderlessRoundDial(canvas, left + W - r - 20f, cy, r, smoothRpm, 0f, 7000f, 1000f, "RPM", "NIGHT", Color.parseColor("#6366F1"))
            }
        }

        // 5. Banda inferioară permanentă cu EXT °C [OBD/TEL], APĂ, TREAPTĂ 1-6, BATERIE, CONSUM
        drawBottomTelemetryStrip(canvas, left + W / 2f, top + H - 38f, min(680f, W - 24f), state, accentColor)
    }

    private fun drawBorderlessRoundDial(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        radius: Float,
        value: Float,
        minVal: Float,
        maxVal: Float,
        majorStep: Float,
        unit: String,
        subLabel: String,
        accentColor: Int
    ) {
        val startDeg = 135f
        val sweepDeg = 270f
        val ratio = ((value - minVal) / (maxVal - minVal)).coerceIn(0f, 1f)
        val valAngleRad = Math.toRadians((startDeg + ratio * sweepDeg).toDouble())

        // Dom 3D concav fără margini conturate (se topește lin spre transparență)
        paint.style = Paint.Style.FILL
        paint.shader = RadialGradient(
            cx - radius * 0.14f,
            cy - radius * 0.14f,
            radius * 1.15f,
            intArrayOf(
                Color.argb(235, 15, 23, 42),
                Color.argb(210, 6, 11, 22),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.68f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, radius * 1.15f, paint)
        paint.shader = null

        // Arc bază + arc luminos progresiv
        val trackR = radius * 0.78f
        val oval = RectF(cx - trackR, cy - trackR, cx + trackR, cy + trackR)

        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeWidth = 8f
        paint.color = Color.argb(42, 148, 163, 184)
        canvas.drawArc(oval, startDeg, sweepDeg, false, paint)

        paint.color = accentColor
        canvas.drawArc(oval, startDeg, ratio * sweepDeg, false, paint)

        // Gradații circulare strict 1:1
        val steps = ((maxVal - minVal) / majorStep).roundToInt()
        textPaint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textPaint.textSize = 11f
        textPaint.textAlign = Paint.Align.CENTER

        for (i in 0..steps) {
            val t = i.toFloat() / steps
            val angRad = Math.toRadians((startDeg + t * sweepDeg).toDouble())
            val isHot = t >= 0.82f && maxVal > 1000f
            val tickColor = when {
                isHot -> Color.parseColor("#EF4444")
                t <= ratio -> Color.WHITE
                else -> Color.parseColor("#64748B")
            }

            paint.strokeWidth = 2.2f
            paint.color = tickColor
            val x1 = cx + cos(angRad).toFloat() * (trackR - 6f)
            val y1 = cy + sin(angRad).toFloat() * (trackR - 6f)
            val x2 = cx + cos(angRad).toFloat() * (trackR - 16f)
            val y2 = cy + sin(angRad).toFloat() * (trackR - 16f)
            canvas.drawLine(x1, y1, x2, y2, paint)

            val lblVal = ((minVal + i * majorStep) / (if (maxVal >= 1000f) 1000f else 1f)).roundToInt()
            val lx = cx + cos(angRad).toFloat() * (trackR - 28f)
            val ly = cy + sin(angRad).toFloat() * (trackR - 28f) + 4f
            textPaint.color = tickColor
            canvas.drawText(lblVal.toString(), lx, ly, textPaint)
        }

        // Ac indicator laser 3D
        canvas.save()
        canvas.translate(cx, cy)
        canvas.rotate(Math.toDegrees(valAngleRad).toFloat())
        paint.style = Paint.Style.FILL
        paint.color = accentColor
        val needlePath = Path().apply {
            moveTo(-12f, -2.5f)
            lineTo(trackR - 8f, -0.8f)
            lineTo(trackR - 8f, 0.8f)
            lineTo(-12f, 2.5f)
            close()
        }
        canvas.drawPath(needlePath, paint)
        canvas.restore()

        // Nucleu digital central
        paint.style = Paint.Style.FILL
        paint.color = Color.argb(230, 8, 13, 25)
        canvas.drawCircle(cx, cy, radius * 0.42f, paint)

        textPaint.color = Color.WHITE
        textPaint.textSize = if (maxVal >= 1000f) 21f else 27f
        canvas.drawText(value.roundToInt().toString(), cx, cy + 4f, textPaint)

        textPaint.color = accentColor
        textPaint.textSize = 9.5f
        canvas.drawText(unit, cx, cy + 19f, textPaint)

        textPaint.color = Color.parseColor("#94A3B8")
        textPaint.textSize = 9f
        canvas.drawText(subLabel, cx, cy + 31f, textPaint)
    }

    private fun drawShiftLightBar(canvas: Canvas, cx: Float, y: Float, totalW: Float, rpm: Float) {
        val segs = 14
        val ratio = (rpm / 6500f).coerceIn(0f, 1f)
        val startX = cx - totalW / 2f
        val segW = totalW / segs
        paint.style = Paint.Style.FILL

        for (i in 0 until segs) {
            val active = (i.toFloat() / segs) <= ratio
            paint.color = when {
                !active -> Color.argb(120, 30, 41, 59)
                i < 8 -> Color.parseColor("#10B981")
                i < 11 -> Color.parseColor("#F59E0B")
                else -> Color.parseColor("#EF4444")
            }
            canvas.drawRect(startX + i * segW, y, startX + (i + 1) * segW - 3f, y + 6f, paint)
        }
    }

    private fun drawCenterCarOrCursor(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        state: DashboardState,
        accentColor: Int
    ) {
        val bmp = state.loganBitmap
        if (bmp != null && !bmp.isRecycled) {
            val aspect = bmp.width.toFloat() / bmp.height.coerceAtLeast(1).toFloat()
            val drawW = 165f
            val drawH = drawW / aspect
            canvas.save()
            canvas.translate(cx, cy)
            if (state.mirrorLoganBitmap) canvas.scale(-1f, 1f)
            val dst = RectF(-drawW / 2f, -drawH / 2f, drawW / 2f, drawH / 2f)
            canvas.drawBitmap(bmp, null, dst, paint)
            canvas.restore()
        } else {
            // Săgeată navigație GPS curată pe traseu
            paint.style = Paint.Style.FILL
            paint.color = accentColor
            val arrow = Path().apply {
                moveTo(cx, cy - 16f)
                lineTo(cx + 13f, cy + 12f)
                lineTo(cx, cy + 6f)
                lineTo(cx - 13f, cy + 12f)
                close()
            }
            canvas.drawPath(arrow, paint)
        }
    }

    private fun drawNavTurnBanner(
        canvas: Canvas,
        cx: Float,
        topY: Float,
        width: Float,
        state: DashboardState,
        accentColor: Int
    ) {
        val leftX = cx - width / 2f
        val rect = RectF(leftX, topY, leftX + width, topY + 40f)
        paint.style = Paint.Style.FILL
        paint.color = Color.argb(220, 6, 12, 24)
        canvas.drawRoundRect(rect, 12f, 12f, paint)

        textPaint.textAlign = Paint.Align.LEFT
        textPaint.color = accentColor
        textPaint.textSize = 13f
        canvas.drawText(state.navTurn.distanceText, leftX + 12f, topY + 17f, textPaint)

        textPaint.color = Color.parseColor("#CBD5E1")
        textPaint.textSize = 10.5f
        val maxChars = (width / 6.2f).toInt().coerceAtLeast(18)
        val street = state.navTurn.instructionText.take(maxChars)
        canvas.drawText(street, leftX + 12f, topY + 32f, textPaint)

        textPaint.textAlign = Paint.Align.RIGHT
        textPaint.color = Color.parseColor("#94A3B8")
        textPaint.textSize = 10f
        canvas.drawText(state.navTurn.etaText, leftX + width - 10f, topY + 17f, textPaint)
    }

    private fun drawBottomTelemetryStrip(
        canvas: Canvas,
        cx: Float,
        topY: Float,
        width: Float,
        state: DashboardState,
        accentColor: Int
    ) {
        val leftX = cx - width / 2f
        val h = 34f
        paint.style = Paint.Style.FILL
        paint.shader = LinearGradient(
            leftX, topY, leftX + width, topY,
            intArrayOf(Color.TRANSPARENT, Color.argb(225, 6, 11, 22), Color.argb(225, 6, 11, 22), Color.TRANSPARENT),
            floatArrayOf(0f, 0.15f, 0.85f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(leftX, topY, leftX + width, topY + h, paint)
        paint.shader = null

        val gearTxt = if (state.gear == 0) "N" else "D${state.gear}"
        val coolColor = when {
            state.coolantTempC > 98 -> Color.parseColor("#EF4444")
            state.coolantTempC < 60 -> Color.parseColor("#38BDF8")
            else -> Color.parseColor("#34D399")
        }
        val voltColor = if (state.batteryVoltage < 13.2f) Color.parseColor("#EF4444") else Color.parseColor("#34D399")
        val icePrefix = if (state.outsideTempC <= 3.0f) "❄ " else ""
        val extColor = if (state.outsideTempC <= 3.0f) Color.parseColor("#38BDF8") else Color.parseColor("#E2E8F0")

        val cols = listOf(
            Triple("EXT [${state.outsideTempSource}]", "$icePrefix${String.format(Locale.US, "%.1f", state.outsideTempC)}°C", extColor),
            Triple("APĂ PID 05", "${state.coolantTempC}°C", coolColor),
            Triple("TREAPTĂ", gearTxt, accentColor),
            Triple("BATERIE", "${String.format(Locale.US, "%.1f", state.batteryVoltage)}V", voltColor),
            Triple("CONSUM", "${String.format(Locale.US, "%.1f", state.instantFuelL100)} L", Color.parseColor("#CBD5E1"))
        )

        val colW = width / cols.size
        textPaint.textAlign = Paint.Align.CENTER

        cols.forEachIndexed { idx, (lbl, valueTxt, col) ->
            val colCx = leftX + colW * (idx + 0.5f)
            textPaint.color = Color.parseColor("#64748B")
            textPaint.textSize = 8.5f
            canvas.drawText(lbl, colCx, topY + 12f, textPaint)

            textPaint.color = col
            textPaint.textSize = 12f
            canvas.drawText(valueTxt, colCx, topY + 27f, textPaint)
        }
    }
}