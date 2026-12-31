package es.nando.obdinsignia

import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build

/**
 * Vigilancia automática en el móvil: cuando el teléfono se conecta al Bluetooth del coche
 * (el manos libres que eligió el usuario) arranca la vigilancia; al desconectarse, la para.
 */
class BtCarReceiver : BroadcastReceiver() {

    override fun onReceive(ctx: Context, intent: Intent) {
        if (!AutoWatch.enabled(ctx)) return
        val car = ctx.getSharedPreferences("obd", Context.MODE_PRIVATE).getString(AutoWatch.KEY_CAR_BT, null)
        if (car.isNullOrEmpty()) return
        val device: BluetoothDevice? = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        }
        if (device?.address != car) return
        when (intent.action) {
            BluetoothDevice.ACTION_ACL_CONNECTED -> MonitorService.startAuto(ctx)
            BluetoothDevice.ACTION_ACL_DISCONNECTED -> if (AutoWatch.isRunning) MonitorService.stop(ctx)
        }
    }
}
