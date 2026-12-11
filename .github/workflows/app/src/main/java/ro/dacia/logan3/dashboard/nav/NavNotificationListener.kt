package ro.dacia.logan3.dashboard.nav

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import ro.dacia.logan3.dashboard.data.NavTurnInfo
import ro.dacia.logan3.dashboard.data.TelemetryRepository

class NavNotificationListener : NotificationListenerService() {

    private val supportedPackages = setOf(
        "com.google.android.apps.maps",
        "com.waze"
    )

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val pkg = sbn?.packageName ?: return
        if (pkg !in supportedPackages) return

        val extras = sbn.notification?.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim().orEmpty()

        if (title.isEmpty() && text.isEmpty()) return

        val sourceLabel = if (pkg == "com.waze") "Waze" else "Google Maps"
        val dist = if (title.isNotEmpty()) title else "Înainte"
        val street = if (text.isNotEmpty()) text else "Urmează traseul activ"
        val eta = if (subText.isNotEmpty()) subText else sourceLabel

        TelemetryRepository.update { st ->
            st.copy(
                navTurn = NavTurnInfo(
                    active = true,
                    distanceText = dist,
                    instructionText = street,
                    etaText = eta,
                    sourceApp = sourceLabel
                )
            )
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        val pkg = sbn?.packageName ?: return
        if (pkg in supportedPackages) {
            TelemetryRepository.update { st ->
                st.copy(navTurn = NavTurnInfo(active = false))
            }
        }
    }
}
