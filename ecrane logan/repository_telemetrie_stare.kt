package ro.dacia.logan3.dashboard.data

import android.graphics.Bitmap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.Calendar
import kotlin.math.cos
import kotlin.math.sin

enum class DashboardTheme(val index: Int, val shortTitle: String) {
    VIRTUAL(0, "1. Virtual"),
    R_SPORT(1, "2. R-Sport"),
    AERO_HUD(2, "3. Aero-HUD"),
    REACTOR(3, "4. Reactor"),
    STEALTH(4, "5. Stealth");

    fun next(): DashboardTheme = entries[(ordinal + 1) % entries.size]
}

enum class MapStyle(val label: String, val tag: String) {
    STREET("🗺️ STREET", "STR"),
    SATELLITE("🛰️ SATELIT", "SAT"),
    TERRAIN("⛰️ RELIEF", "REL");

    fun next(): MapStyle = entries[(ordinal + 1) % entries.size]
}

enum class DayNightMode(val label: String) {
    HEADLIGHTS_AUTO("FARURI AUTO"),
    SUNSET_GPS("APUS GPS"),
    MANUAL_DAY("MANUAL ZI"),
    MANUAL_NIGHT("MANUAL NOAPTE");

    fun next(): DayNightMode = entries[(ordinal + 1) % entries.size]
}

data class DtcItem(
    val code: String,
    val severity: String,
    val descriptionRo: String
)

data class NavTurnInfo(
    val active: Boolean = false,
    val distanceText: String = "350 m",
    val instructionText: String = "Pregătit pentru traseu • Waze / Maps",
    val etaText: String = "--:--",
    val sourceApp: String = ""
)

data class DashboardState(
    val theme: DashboardTheme = DashboardTheme.VIRTUAL,
    val mapStyle: MapStyle = MapStyle.STREET,
    val dayNightMode: DayNightMode = DayNightMode.HEADLIGHTS_AUTO,
    val carHeadlightsDark: Boolean = false,

    // Conexiune Vgate iCar2 BT3.0 ("V-LINK")
    val obdConnected: Boolean = false,
    val obdInSleep: Boolean = false,
    val obdStatusText: String = "Căutare V-LINK...",

    // Telemetrie motor & senzori
    val speedKmh: Float = 0f,
    val speedFromGps: Boolean = false,
    val rpm: Float = 0f,
    val gear: Int = 0, // 0 = N, 1..6 = trepte Dacia Logan 3
    val coolantTempC: Int = 85,
    val batteryVoltage: Float = 14.1f,
    val engineLoadPct: Int = 18,
    val intakeTempC: Int = 24,
    val boostBar: Float = 0.25f,
    val outsideTempC: Float = 14.5f,
    val outsideTempSource: String = "TEL", // "OBD" sau "TEL"
    val instantFuelL100: Float = 0.7f,

    // Poziție GPS pentru hartă reală
    val latitude: Double = 44.7167,
    val longitude: Double = 22.3958,
    val bearingDeg: Float = 0f,
    val altitudeMeters: Int = 120,

    // Navigație Turn-by-Turn interceptată din Waze / Google Maps
    val navTurn: NavTurnInfo = NavTurnInfo(),

    // Diagnoză DTC la staționare
    val dtcCodes: List<DtcItem> = emptyList(),

    // Fotografie decupată Dacia Logan 3
    val loganBitmap: Bitmap? = null,
    val mirrorLoganBitmap: Boolean = false,
    val ttsEnabled: Boolean = true
) {
    fun resolveIsNight(): Boolean {
        return when (dayNightMode) {
            DayNightMode.HEADLIGHTS_AUTO -> carHeadlightsDark
            DayNightMode.MANUAL_DAY -> false
            DayNightMode.MANUAL_NIGHT -> true
            DayNightMode.SUNSET_GPS -> {
                val cal = Calendar.getInstance()
                val hour = cal.get(Calendar.HOUR_OF_DAY)
                hour >= 19 || hour < 6
            }
        }
    }
}

object TelemetryRepository {
    private val _state = MutableStateFlow(DashboardState())
    val state: StateFlow<DashboardState> = _state.asStateFlow()

    // Raport RPM / (km/h) calibrat pentru Dacia Logan 3 cutie manuală 6 trepte
    private val gearFactors = floatArrayOf(0f, 128f, 72f, 48f, 35.5f, 28.5f, 23.2f)

    fun update(block: (DashboardState) -> DashboardState) {
        _state.update(block)
    }

    fun calculateGear(speedKmh: Float, rpm: Float): Int {
        if (speedKmh < 4f || rpm < 950f) return 0
        val ratio = rpm / speedKmh
        var bestGear = 1
        var minDiff = Float.MAX_VALUE
        for (g in 1..6) {
            val diff = kotlin.math.abs(ratio - gearFactors[g])
            if (diff < minDiff) {
                minDiff = diff
                bestGear = g
            }
        }
        return bestGear
    }

    fun cycleTheme() = update { it.copy(theme = it.theme.next()) }
    fun selectTheme(theme: DashboardTheme) = update { it.copy(theme = theme) }
    fun cycleMapStyle() = update { it.copy(mapStyle = it.mapStyle.next()) }
    fun cycleDayNightMode() = update { it.copy(dayNightMode = it.dayNightMode.next()) }
    fun setCarHeadlightsDark(isDark: Boolean) = update { it.copy(carHeadlightsDark = isDark) }
}