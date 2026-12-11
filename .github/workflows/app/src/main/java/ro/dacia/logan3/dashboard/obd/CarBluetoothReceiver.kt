package ro.dacia.logan3.dashboard.obd

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.content.ContextCompat

class CarBluetoothReceiver : BroadcastReceiver() {

    @SuppressLint("MissingPermission")
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val device: BluetoothDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        }

        val deviceName = try {
            device?.name?.uppercase() ?: ""
        } catch (_: SecurityException) {
            ""
        }

        // Pornește automat serviciul OBD2 când se conectează MediaNav / Dacia / V-LINK
        if (action == BluetoothDevice.ACTION_ACL_CONNECTED) {
            if (deviceName.contains("MEDIANAV") ||
                deviceName.contains("DACIA") ||
                deviceName.contains("RENAULT") ||
                deviceName.contains("V-LINK") ||
                deviceName.contains("OBD")
            ) {
                val serviceIntent = Intent(context, Obd2BluetoothService::class.java).apply {
                    this.action = Obd2BluetoothService.ACTION_START_AUTO
                }
                ContextCompat.startForegroundService(context, serviceIntent)
            }
        }
    }
}
