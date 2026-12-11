package ro.dacia.logan3.dashboard.obd

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.Intent
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import ro.dacia.logan3.dashboard.data.DtcItem
import ro.dacia.logan3.dashboard.data.TelemetryRepository
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale
import java.util.UUID

class Obd2BluetoothService : Service(), TextToSpeech.OnInitListener, LocationListener {

    companion object {
        const val ACTION_START_AUTO = "ro.dacia.logan3.ACTION_START_AUTO"
        const val ACTION_WAKE_RECONNECT = "ro.dacia.logan3.ACTION_WAKE_RECONNECT"
        const val ACTION_READ_DTC = "ro.dacia.logan3.ACTION_READ_DTC"
        const val ACTION_CLEAR_DTC = "ro.dacia.logan3.ACTION_CLEAR_DTC"

        private const val CHANNEL_ID = "logan3_obd2_channel"
        private const val NOTIF_ID = 3001
        private val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var pollingJob: Job? = null
    private var socket: BluetoothSocket? = null
    private var inputStream: InputStream? = null
    private var outputStream: OutputStream? = null

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var lastThermalAlertMs = 0L
    private var lastBatteryAlertMs = 0L

    private lateinit var locationManager: LocationManager
    private lateinit var audioManager: AudioManager

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        startForeground(NOTIF_ID, buildNotification("Pornire telemetrie Dacia Logan 3..."))

        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        tts = TextToSpeech(this, this)

        startGpsFallback()
        startConnectionLoop()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_WAKE_RECONNECT -> startConnectionLoop()
            ACTION_READ_DTC -> serviceScope.launch { readDiagnosticCodes() }
            ACTION_CLEAR_DTC -> serviceScope.launch { clearDiagnosticCodes() }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val res = tts?.setLanguage(Locale("ro", "RO"))
            ttsReady = res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED
        }
    }

    private fun startConnectionLoop() {
        pollingJob?.cancel()
        pollingJob = serviceScope.launch {
            var retryAttempts = 0
            while (isActive) {
                val connected = connectToVLink()
                if (connected) {
                    retryAttempts = 0
                    TelemetryRepository.update {
                        it.copy(
                            obdConnected = true,
                            obdInSleep = false,
                            obdStatusText = "V-LINK OBD2"
                        )
                    }
                    updateNotification("Conectat la Vgate iCar2 (V-LINK)")
                    runObdPollingLoop()
                } else {
                    retryAttempts++
                    // După ~20 secunde fără răspuns, Vgate iCar2 BT3.0 este probabil în Sleep (30 min)
                    val isLikelySleeping = retryAttempts >= 4
                    TelemetryRepository.update {
                        it.copy(
                            obdConnected = false,
                            obdInSleep = isLikelySleeping,
                            obdStatusText = if (isLikelySleeping) "OBD SLEEP" else "Căutare V-LINK..."
                        )
                    }
                    updateNotification(
                        if (isLikelySleeping) "Vgate iCar2 în sleep – apasă butonul fizic"
                        else "Căutare adaptor V-LINK..."
                    )
                    delay(5000)
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun connectToVLink(): Boolean {
        return try {
            closeSocket()
            val btManager = getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            val adapter: BluetoothAdapter = btManager?.adapter ?: return false
            if (!adapter.isEnabled) return false

            val prefs = getSharedPreferences("logan3_prefs", Context.MODE_PRIVATE)
            val savedMac = prefs.getString("obd_mac", null)

            val pairedDevices = adapter.bondedDevices ?: emptySet()
            val targetDevice: BluetoothDevice? = pairedDevices.firstOrNull { dev ->
                (savedMac != null && dev.address == savedMac) ||
                    (dev.name?.contains("V-LINK", ignoreCase = true) == true) ||
                    (dev.name?.contains("OBD", ignoreCase = true) == true)
            }

            if (targetDevice == null) return false

            val btSocket = targetDevice.createRfcommSocketToServiceRecord(SPP_UUID)
            adapter.cancelDiscovery()
            btSocket.connect()

            socket = btSocket
            inputStream = btSocket.inputStream
            outputStream = btSocket.outputStream

            // Inițializare ELM327 / Vgate iCar2 BT3.0
            sendAtCommand("AT Z")
            delay(350)
            sendAtCommand("AT E0") // Dezactivare echo
            sendAtCommand("AT L0") // Fără linefeeds suplimentare
            sendAtCommand("AT S0") // Fără spații în hex pentru viteză maximă
            sendAtCommand("AT SP 0") // Detectare automată protocol CAN ISO 15765-4
            true
        } catch (_: Exception) {
            closeSocket()
            false
        }
    }

    private suspend fun runObdPollingLoop() {
        var slowCycleCounter = 0
        while (socket?.isConnected == true) {
            try {
                // BUCLA RAPIDĂ (~100 ms): Viteză (010D) + Turație (010C) pentru ace fluide la 60 FPS
                val speedResp = sendAtCommand("010D1")
                val rpmResp = sendAtCommand("010C1")

                val speedKmh = parseSpeed(speedResp)
                val rpmVal = parseRpm(rpmResp)

                if (speedKmh != null && rpmVal != null) {
                    val gear = TelemetryRepository.calculateGear(speedKmh, rpmVal)
                    TelemetryRepository.update { st ->
                        val fuel = if (speedKmh < 3f) 0.7f else 3.6f + (st.engineLoadPct / 100f) * 5.8f
                        st.copy(
                            speedKmh = speedKmh,
                            speedFromGps = false,
                            rpm = rpmVal,
                            gear = gear,
                            instantFuelL100 = (kotlin.math.round(fuel * 10f) / 10f)
                        )
                    }
                }

                // BUCLA LENTĂ (la fiecare ~2.5 secunde): Apă, Baterie, Sarcină, Admisie, Boost, Temp. Exterioară
                if (slowCycleCounter % 20 == 0) {
                    val coolant = parseCoolant(sendAtCommand("01051"))
                    val volt = parseVoltage(sendAtCommand("AT RV"))
                    val load = parseLoad(sendAtCommand("01041"))
                    val intake = parseIntakeTemp(sendAtCommand("010F1"))
                    val boost = parseBoost(sendAtCommand("010B1"))
                    val ambient = parseAmbientTemp(sendAtCommand("01461"))

                    TelemetryRepository.update { st ->
                        st.copy(
                            coolantTempC = coolant ?: st.coolantTempC,
                            batteryVoltage = volt ?: st.batteryVoltage,
                            engineLoadPct = load ?: st.engineLoadPct,
                            intakeTempC = intake ?: st.intakeTempC,
                            boostBar = boost ?: st.boostBar,
                            outsideTempC = ambient ?: st.outsideTempC,
                            outsideTempSource = if (ambient != null) "OBD" else "TEL"
                        )
                    }

                    checkSafetyVoiceAlerts()
                }

                slowCycleCounter++
                delay(95)
            } catch (_: Exception) {
                closeSocket()
                break
            }
        }
    }

    private fun checkSafetyVoiceAlerts() {
        val st = TelemetryRepository.state.value
        if (!st.ttsEnabled || !st.obdConnected) return
        val now = System.currentTimeMillis()

        if (st.coolantTempC > 98 && now - lastThermalAlertMs > 45_000L) {
            lastThermalAlertMs = now
            speakWithAudioDucking("Atenție! Temperatura lichidului de răcire a ajuns la ${st.coolantTempC} grade Celsius.")
        } else if (st.batteryVoltage < 13.2f && st.speedKmh > 10f && now - lastBatteryAlertMs > 45_000L) {
            lastBatteryAlertMs = now
            val vFormatted = String.format(Locale("ro", "RO"), "%.1f", st.batteryVoltage)
            speakWithAudioDucking("Atenție! Tensiunea bateriei în mers este scăzută, $vFormatted volți.")
        }
    }

    private fun speakWithAudioDucking(message: String) {
        if (!ttsReady) return
        val focusRequest = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .build()
        } else null

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && focusRequest != null) {
            audioManager.requestAudioFocus(focusRequest)
        }

        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && focusRequest != null) {
                    audioManager.abandonAudioFocusRequest(focusRequest)
                }
            }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && focusRequest != null) {
                    audioManager.abandonAudioFocusRequest(focusRequest)
                }
            }
        })

        val params = Bundle()
        tts?.speak(message, TextToSpeech.QUEUE_FLUSH, params, "logan3_alert_${System.currentTimeMillis()}")
    }

    private fun sendAtCommand(cmd: String): String {
        val out = outputStream ?: return ""
        val inp = inputStream ?: return ""
        out.write((cmd + "\r").toByteArray(Charsets.US_ASCII))
        out.flush()

        val sb = StringBuilder()
        val start = System.currentTimeMillis()
        while (System.currentTimeMillis() - start < 450) {
            if (inp.available() > 0) {
                val ch = inp.read().toChar()
                if (ch == '>') break
                sb.append(ch)
            } else {
                Thread.sleep(5)
            }
        }
        return sb.toString().replace("\r", "").replace("\n", "").trim()
    }

    // Parsare răspunsuri hexazecimale SAE J1979
    private fun extractHexBytes(raw: String, header: String): List<Int>? {
        val idx = raw.indexOf(header)
        if (idx == -1) return null
        val payload = raw.substring(idx + header.length)
        if (payload.length < 2) return null
        val bytes = mutableListOf<Int>()
        var i = 0
        while (i + 1 < payload.length) {
            val sub = payload.substring(i, i + 2)
            val v = sub.toIntOrNull(16) ?: break
            bytes.add(v)
            i += 2
        }
        return bytes
    }

    private fun parseSpeed(raw: String): Float? =
        extractHexBytes(raw, "410D")?.firstOrNull()?.toFloat()

    private fun parseRpm(raw: String): Float? {
        val b = extractHexBytes(raw, "410C") ?: return null
        if (b.size < 2) return null
        return ((b[0] * 256) + b[1]) / 4f
    }

    private fun parseCoolant(raw: String): Int? =
        extractHexBytes(raw, "4105")?.firstOrNull()?.minus(40)

    private fun parseIntakeTemp(raw: String): Int? =
        extractHexBytes(raw, "410F")?.firstOrNull()?.minus(40)

    private fun parseAmbientTemp(raw: String): Float? =
        extractHexBytes(raw, "4146")?.firstOrNull()?.minus(40)?.toFloat()

    private fun parseLoad(raw: String): Int? =
        extractHexBytes(raw, "4104")?.firstOrNull()?.let { (it * 100) / 255 }

    private fun parseBoost(raw: String): Float? {
        val mapKpa = extractHexBytes(raw, "410B")?.firstOrNull() ?: return null
        val boost = ((mapKpa - 101).coerceAtLeast(0)) / 100f
        return kotlin.math.round(boost * 100f) / 100f
    }

    private fun parseVoltage(raw: String): Float? {
        val cleaned = raw.replace("V", "", ignoreCase = true).trim()
        return cleaned.toFloatOrNull()
    }

    private fun readDiagnosticCodes() {
        if (socket?.isConnected != true) return
        val raw = sendAtCommand("03")
        val bytes = extractHexBytes(raw, "43") ?: emptyList()
        val parsed = mutableListOf<DtcItem>()
        var i = 0
        while (i + 1 < bytes.size) {
            val b1 = bytes[i]
            val b2 = bytes[i + 1]
            if (b1 != 0 || b2 != 0) {
                val code = decodeDtcPair(b1, b2)
                parsed.add(
                    DtcItem(
                        code = code,
                        severity = "Stocat în ECU",
                        descriptionRo = translateDtcToRomanian(code)
                    )
                )
            }
            i += 2
        }
        TelemetryRepository.update { it.copy(dtcCodes = parsed) }
    }

    private fun clearDiagnosticCodes() {
        if (socket?.isConnected != true) return
        sendAtCommand("04")
        TelemetryRepository.update { it.copy(dtcCodes = emptyList()) }
        speakWithAudioDucking("Codurile de eroare au fost șterse din calculatorul motorului.")
    }

    private fun decodeDtcPair(b1: Int, b2: Int): String {
        val prefix = when ((b1 and 0xC0) shr 6) {
            0 -> 'P'
            1 -> 'C'
            2 -> 'B'
            else -> 'U'
        }
        val d2 = (b1 and 0x30) shr 4
        val d3 = b1 and 0x0F
        val d4 = (b2 and 0xF0) shr 4
        val d5 = b2 and 0x0F
        return String.format("%c%d%X%X%X", prefix, d2, d3, d4, d5)
    }

    private fun translateDtcToRomanian(code: String): String = when (code) {
        "P0420" -> "Eficiență scăzută catalizator (Banc 1). Poți continua drumul, dar necesită verificare."
        "P0171" -> "Amestec carburant prea sărac (Banc 1). Verifică furtunurile de admisie sau debitmetrul."
        "P0300" -> "Rateuri aleatorii de aprindere detectate. Verifică bujiile și bobinele."
        "P0123" -> "Tensiune ridicată senzor poziție clapetă accelerație."
        else -> "Cod eroare ECU $code detectat. Verifică senzorul asociat la staționare."
    }

    // Fallback GPS pentru viteză (când iCar2 este în sleep), altitudine și orientare hartă
    @SuppressLint("MissingPermission")
    private fun startGpsFallback() {
        try {
            locationManager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 600L, 1f, this)
        } catch (_: Exception) {
        }
    }

    override fun onLocationChanged(location: Location) {
        val gpsSpeedKmh = location.speed * 3.6f
        TelemetryRepository.update { st ->
            st.copy(
                latitude = location.latitude,
                longitude = location.longitude,
                bearingDeg = if (location.hasBearing()) location.bearing else st.bearingDeg,
                altitudeMeters = if (location.hasAltitude()) location.altitude.toInt() else st.altitudeMeters,
                speedKmh = if (!st.obdConnected) gpsSpeedKmh else st.speedKmh,
                speedFromGps = !st.obdConnected
            )
        }
    }

    private fun closeSocket() {
        try { inputStream?.close() } catch (_: Exception) {}
        try { outputStream?.close() } catch (_: Exception) {}
        try { socket?.close() } catch (_: Exception) {}
        inputStream = null
        outputStream = null
        socket = null
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "Telemetrie OBD2 Dacia Logan 3",
                NotificationManager.IMPORTANCE_LOW
            )
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(text: String): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Dacia Logan 3 Digital Cockpit")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, buildNotification(text))
    }

    override fun onDestroy() {
        pollingJob?.cancel()
        closeSocket()
        tts?.shutdown()
        try { locationManager.removeUpdates(this) } catch (_: Exception) {}
        serviceScope.cancel()
        super.onDestroy()
    }
}