package ro.dacia.logan3.dashboard

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import ro.dacia.logan3.dashboard.data.TelemetryRepository
import ro.dacia.logan3.dashboard.obd.Obd2BluetoothService
import java.io.File
import java.io.FileOutputStream

class MainActivity : AppCompatActivity() {

    private lateinit var statusText: TextView
    private lateinit var carPreview: ImageView

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        startObdService()
    }

    private val pickLoganPhotoLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) {
            saveAndApplyCutoutLoganPhoto(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        restoreSavedLoganPhoto()
        buildUi()
        requestAllPermissions()

        lifecycleScope.launch {
            TelemetryRepository.state.collectLatest { st ->
                statusText.text = buildString {
                    appendLine("Stare OBD2: ${st.obdStatusText}")
                    appendLine("Viteză: ${st.speedKmh.toInt()} km/h | Turație: ${st.rpm.toInt()} RPM | Treaptă: ${if (st.gear == 0) "N" else "D${st.gear}"}")
                    appendLine("Apă: ${st.coolantTempC}°C | Baterie: ${String.format("%.1f", st.batteryVoltage)}V | Afară: ${String.format("%.1f", st.outsideTempC)}°C [${st.outsideTempSource}]")
                }
                if (st.loganBitmap != null) {
                    carPreview.setImageBitmap(st.loganBitmap)
                }
            }
        }
    }

    private fun buildUi() {
        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#060913"))
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 48, 40, 48)
        }

        val title = TextView(this).apply {
            text = "Dacia Logan 3 (2024) • Digital Cockpit"
            textSize = 20f
            setTextColor(Color.parseColor("#38BDF8"))
        }
        root.addView(title)

        val subtitle = TextView(this).apply {
            text = "Configurare Vgate iCar2 BT3.0 (V-LINK), permisiuni Waze/Maps și poză mașină pentru MediaNav 8\"."
            textSize = 13f
            setTextColor(Color.parseColor("#94A3B8"))
            setPadding(0, 8, 0, 24)
        }
        root.addView(subtitle)

        statusText = TextView(this).apply {
            textSize = 14f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#0F172A"))
            setPadding(28, 24, 28, 24)
        }
        root.addView(statusText)

        carPreview = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                260
            ).apply {
                topMargin = 24
                bottomMargin = 16
            }
            scaleType = ImageView.ScaleType.FIT_CENTER
            gravity = Gravity.CENTER
        }
        root.addView(carPreview)

        fun addActionButton(label: String, bgHex: String, onClick: () -> Unit) {
            val btn = Button(this).apply {
                text = label
                setTextColor(Color.WHITE)
                setBackgroundColor(Color.parseColor(bgHex))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = 16 }
                setOnClickListener { onClick() }
            }
            root.addView(btn)
        }

        addActionButton("1. Conectează / Caută Vgate iCar2 (V-LINK)", "#0284C7") {
            autoBindVLinkDevice()
            startObdService()
        }

        addActionButton("2. Încarcă poza Dacia Logan 3 (decupare automată)", "#0D9488") {
            pickLoganPhotoLauncher.launch("image/*")
        }

        addActionButton("3. Activează indicații Waze / Google Maps pe bord", "#4F46E5") {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }

        addActionButton("4. Deschide setări Bluetooth (împerechere V-LINK PIN 1234)", "#334155") {
            startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
        }

        scroll.addView(root)
        setContentView(scroll)
    }

    @SuppressLint("MissingPermission")
    private fun autoBindVLinkDevice() {
        try {
            val btManager = getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            val vlink = btManager?.adapter?.bondedDevices?.firstOrNull {
                it.name?.contains("V-LINK", ignoreCase = true) == true
            }
            if (vlink != null) {
                getSharedPreferences("logan3_prefs", Context.MODE_PRIVATE)
                    .edit()
                    .putString("obd_mac", vlink.address)
                    .apply()
            }
        } catch (_: Exception) {
        }
    }

    private fun startObdService() {
        val intent = Intent(this, Obd2BluetoothService::class.java).apply {
            action = Obd2BluetoothService.ACTION_START_AUTO
        }
        ContextCompat.startForegroundService(this, intent)
    }

    private fun requestAllPermissions() {
        val perms = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            perms.add(Manifest.permission.BLUETOOTH_CONNECT)
            perms.add(Manifest.permission.BLUETOOTH_SCAN)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        permissionLauncher.launch(perms.toTypedArray())
    }

    private fun saveAndApplyCutoutLoganPhoto(uri: Uri) {
        try {
            contentResolver.openInputStream(uri)?.use { stream ->
                val raw = BitmapFactory.decodeStream(stream) ?: return
                val cutout = removeWhiteBackground(raw)
                val outFile = File(filesDir, "logan3_cutout.png")
                FileOutputStream(outFile).use { fos ->
                    cutout.compress(Bitmap.CompressFormat.PNG, 100, fos)
                }
                TelemetryRepository.update { it.copy(loganBitmap = cutout) }
            }
        } catch (_: Exception) {
        }
    }

    private fun restoreSavedLoganPhoto() {
        val outFile = File(filesDir, "logan3_cutout.png")
        if (outFile.exists()) {
            val bmp = BitmapFactory.decodeFile(outFile.absolutePath)
            if (bmp != null) {
                TelemetryRepository.update { it.copy(loganBitmap = bmp) }
            }
        }
    }

    private fun removeWhiteBackground(src: Bitmap): Bitmap {
        val scaled = Bitmap.createScaledBitmap(src, 640, (src.height * 640f / src.width).toInt().coerceAtLeast(1), true)
        val w = scaled.width
        val h = scaled.height
        val pixels = IntArray(w * h)
        scaled.getPixels(pixels, 0, w, 0, 0, w, h)

        val visited = BooleanArray(w * h)
        val queue = IntArray(w * h)
        var head = 0
        var tail = 0

        fun isBg(idx: Int): Boolean {
            val c = pixels[idx]
            val r = Color.red(c)
            val g = Color.green(c)
            val b = Color.blue(c)
            val minC = minOf(r, g, b)
            val maxC = maxOf(r, g, b)
            return minC >= 228 && (maxC - minC) <= 22
        }

        for (x in 0 until w) {
            if (!visited[x] && isBg(x)) { visited[x] = true; queue[tail++] = x }
            val bIdx = (h - 1) * w + x
            if (!visited[bIdx] && isBg(bIdx)) { visited[bIdx] = true; queue[tail++] = bIdx }
        }
        for (y in 0 until h) {
            val lIdx = y * w
            if (!visited[lIdx] && isBg(lIdx)) { visited[lIdx] = true; queue[tail++] = lIdx }
            val rIdx = y * w + (w - 1)
            if (!visited[rIdx] && isBg(rIdx)) { visited[rIdx] = true; queue[tail++] = rIdx }
        }

        while (head < tail) {
            val curr = queue[head++]
            val cx = curr % w
            val cy = curr / w
            if (cx > 0 && !visited[curr - 1] && isBg(curr - 1)) { visited[curr - 1] = true; queue[tail++] = curr - 1 }
            if (cx + 1 < w && !visited[curr + 1] && isBg(curr + 1)) { visited[curr + 1] = true; queue[tail++] = curr + 1 }
            if (cy > 0 && !visited[curr - w] && isBg(curr - w)) { visited[curr - w] = true; queue[tail++] = curr - w }
            if (cy + 1 < h && !visited[curr + w] && isBg(curr + w)) { visited[curr + w] = true; queue[tail++] = curr + w }
        }

        for (i in pixels.indices) {
            if (visited[i]) {
                pixels[i] = Color.TRANSPARENT
            }
        }

        return Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888).copy(Bitmap.Config.ARGB_8888, false)
    }
}
