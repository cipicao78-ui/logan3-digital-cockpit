package ro.dacia.logan3.dashboard.car

import android.content.Intent
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import ro.dacia.logan3.dashboard.data.TelemetryRepository
import ro.dacia.logan3.dashboard.obd.Obd2BluetoothService

class DashboardScreen(carContext: CarContext) : Screen(carContext) {

    private val screenScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var stateJob: Job? = null
    private val surfaceRenderer = DashboardSurfaceRenderer(carContext)

    init {
        // Sincronizare inițială cu senzorul de lumină / farurile automate ale mașinii
        TelemetryRepository.setCarHeadlightsDark(carContext.isDarkMode)

        // Pornire automată a serviciului OBD2 + GPS la deschiderea pe MediaNav
        val serviceIntent = Intent(carContext, Obd2BluetoothService::class.java).apply {
            action = Obd2BluetoothService.ACTION_START_AUTO
        }
        ContextCompat.startForegroundService(carContext, serviceIntent)

        stateJob = screenScope.launch {
            var lastHeaderSignature = ""
            TelemetryRepository.state.collectLatest { st ->
                val sig = "${st.theme.name}_${st.mapStyle.name}_${st.dayNightMode.name}_${st.obdInSleep}"
                if (sig != lastHeaderSignature) {
                    lastHeaderSignature = sig
                    invalidate()
                }
            }
        }

        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                stateJob?.cancel()
                surfaceRenderer.release()
                screenScope.cancel()
            }
        })
    }

    override fun onGetTemplate(): Template {
        val st = TelemetryRepository.state.value

        val stripBuilder = ActionStrip.Builder()
            // 1. Schimbare între cele 5 cadrane 3D rotunde
            .addAction(
                Action.Builder()
                    .setTitle(st.theme.shortTitle)
                    .setOnClickListener {
                        TelemetryRepository.cycleTheme()
                    }
                    .build()
            )
            // 2. Schimbare mod hartă (Street / Satelit / Relief)
            .addAction(
                Action.Builder()
                    .setTitle(st.mapStyle.label)
                    .setOnClickListener {
                        TelemetryRepository.cycleMapStyle()
                    }
                    .build()
            )
            // 3. Mod Zi / Noapte (Faruri Auto / Apus GPS / Manual)
            .addAction(
                Action.Builder()
                    .setTitle(st.dayNightMode.label)
                    .setOnClickListener {
                        TelemetryRepository.cycleDayNightMode()
                    }
                    .build()
            )

        // 4. Buton de trezire Vgate iCar2 dacă adaptorul a intrat în sleep după 30 min
        if (st.obdInSleep) {
            stripBuilder.addAction(
                Action.Builder()
                    .setTitle("Trezește OBD")
                    .setOnClickListener {
                        val wakeIntent = Intent(carContext, Obd2BluetoothService::class.java).apply {
                            action = Obd2BluetoothService.ACTION_WAKE_RECONNECT
                        }
                        ContextCompat.startForegroundService(carContext, wakeIntent)
                    }
                    .build()
            )
        }

        return NavigationTemplate.Builder()
            .setActionStrip(stripBuilder.build())
            .build()
    }
}
