package ro.dacia.logan3.dashboard.nav

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.util.LruCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import ro.dacia.logan3.dashboard.data.MapStyle
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.asinh
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.tan

class MapTileManager {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val memoryCache = LruCache<String, Bitmap>(96)
    private val inFlight = ConcurrentHashMap.newKeySet<String>()

    private val nightPaint = Paint().apply {
        // Filtru nocturn odihnitor pentru hartă când sunt aprinse farurile
        val cm = ColorMatrix(
            floatArrayOf(
                -0.65f, 0f, 0f, 0f, 195f,
                0f, -0.62f, 0f, 0f, 200f,
                0f, 0f, -0.45f, 0f, 225f,
                0f, 0f, 0f, 1f, 0f
            )
        )
        colorFilter = ColorMatrixColorFilter(cm)
    }

    fun drawMapArea(
        canvas: Canvas,
        left: Float,
        top: Float,
        width: Float,
        height: Float,
        lat: Double,
        lon: Double,
        bearingDeg: Float,
        style: MapStyle,
        isNight: Boolean
    ) {
        val zoom = 15
        val n = 1 shl zoom
        val exactX = (lon + 180.0) / 360.0 * n
        val latRad = Math.toRadians(lat)
        val exactY = (1.0 - asinh(tan(latRad)) / PI) / 2.0 * n

        val centerTileX = floor(exactX).toInt()
        val centerTileY = floor(exactY).toInt()
        val offsetX = ((exactX - centerTileX) * 256.0).toFloat()
        val offsetY = ((exactY - centerTileY) * 256.0).toFloat()

        val cx = left + width / 2f
        val cy = top + height * 0.56f

        canvas.save()
        canvas.clipRect(left, top, left + width, top + height)
        canvas.translate(cx, cy)
        canvas.rotate(-bearingDeg)

        val paint = if (isNight && style != MapStyle.SATELLITE) nightPaint else null

        for (dx in -2..2) {
            for (dy in -2..2) {
                val tx = ((centerTileX + dx) % n + n) % n
                val ty = (centerTileY + dy).coerceIn(0, n - 1)
                val bmp = getOrFetchTile(style, zoom, tx, ty)
                val drawX = dx * 256f - offsetX
                val drawY = dy * 256f - offsetY
                if (bmp != null) {
                    canvas.drawBitmap(bmp, drawX, drawY, paint)
                }
            }
        }

        canvas.restore()
    }

    private fun getOrFetchTile(style: MapStyle, z: Int, x: Int, y: Int): Bitmap? {
        val key = "${style.name}_${z}_${x}_${y}"
        memoryCache.get(key)?.let { return it }

        if (inFlight.add(key)) {
            scope.launch {
                try {
                    val urlStr = when (style) {
                        MapStyle.STREET -> "https://tile.openstreetmap.org/$z/$x/$y.png"
                        MapStyle.SATELLITE -> "https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/$z/$y/$x"
                        MapStyle.TERRAIN -> "https://tile.opentopomap.org/$z/$x/$y.png"
                    }
                    val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                        setRequestProperty("User-Agent", "DaciaLogan3DigitalCockpit/1.0")
                        connectTimeout = 4000
                        readTimeout = 4000
                    }
                    if (conn.responseCode == 200) {
                        conn.inputStream.use { stream ->
                            val decoded = BitmapFactory.decodeStream(stream)
                            if (decoded != null) {
                                memoryCache.put(key, decoded)
                            }
                        }
                    }
                    conn.disconnect()
                } catch (_: Exception) {
                } finally {
                    inFlight.remove(key)
                }
            }
        }
        return null
    }
}