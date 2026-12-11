package ro.dacia.logan3.dashboard.car

import android.content.Intent
import android.content.res.Configuration
import androidx.car.app.CarAppService
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.validation.HostValidator
import ro.dacia.logan3.dashboard.data.TelemetryRepository

class LoganCarAppService : CarAppService() {

    override fun createHostValidator(): HostValidator {
        // Permite rularea pe orice unitate Android Auto (MediaNav Dacia Logan 3) și DHU
        return HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
    }

    override fun onCreateSession(): Session {
        return object : Session() {
            override fun onCreateScreen(intent: Intent): Screen {
                return DashboardScreen(carContext)
            }

            override fun onCarConfigurationChanged(newConfiguration: Configuration) {
                // Detectează automat aprinderea farurilor pe Dacia Logan 3 (AUTO lights)
                TelemetryRepository.setCarHeadlightsDark(carContext.isDarkMode)
            }
        }
    }
}
