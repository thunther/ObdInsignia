package es.nando.obdinsignia

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

/**
 * Vigilancia en segundo plano: servicio en primer plano con notificación fija que mantiene viva la app
 * (y la lectura del OBD y de la caja CANbus) mientras se usa otra aplicación. Los avisos (termostato,
 * aceite, temperatura exterior, FAP, ruedas) los sigue generando la pantalla principal.
 */
class MonitorService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, "Vigilancia en segundo plano", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val notification = buildNotification(this)
        // Siempre se pone en primer plano antes de nada (Android lo exige tras startForegroundService),
        // también cuando la orden es pararse.
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            } else {
                startForeground(ID, notification)
            }
        } catch (e: Exception) {
            // Android no deja ponerlo en primer plano (permisos/restricciones): se para sin romper la app
            if (intent?.action != ACTION_STOP) AutoWatch.log(this, "Android no dejó poner el servicio en primer plano: ${e.javaClass.simpleName}")
            running = false
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_STOP) {
            AutoWatch.stop()
            running = false
            stopForegroundCompat()
            stopSelf()
            return START_NOT_STICKY
        }
        // intent == null: Android ha vuelto a crear el servicio tras cerrarlo (p. ej. al dormir la pantalla)
        val auto = intent?.action == ACTION_AUTO || (intent == null && AutoWatch.enabled(this) &&
            getSharedPreferences("obd", MODE_PRIVATE).getString(AutoWatch.KEY_CAR_BT, "").isNullOrEmpty())
        if (intent == null && auto) AutoWatch.log(this, "Android volvió a crear el servicio")
        if (auto && AutoWatch.appOpen) {
            // La app está abierta y ya lleva ella la conexión
            stopForegroundCompat()
            stopSelf()
            return START_NOT_STICKY
        }
        if (auto) {
            running = true
            // Vigilancia automática: este servicio se conecta él mismo al coche, sin abrir la app
            AutoWatch.start(this, intent?.getStringExtra(EXTRA_ORIGIN) ?: "reinicio_servicio") { refresh(this) }
            registerWake()
        }
        if (wakeLock == null) {
            val pm = getSystemService(POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "nando_OBD2:vigilancia").apply {
                setReferenceCounted(false)
                acquire(6 * 60 * 60 * 1000L)   // como mucho 6 h seguidas
            }
        }
        // En vigilancia automática, si Android cierra el servicio, lo vuelve a crear él solo
        return if (auto) START_STICKY else START_NOT_STICKY
    }

    /** Al despertar la pantalla del coche, la vigilancia automática reintenta enseguida la conexión. */
    private var wakeReceiver: android.content.BroadcastReceiver? = null

    private fun registerWake() {
        if (wakeReceiver != null) return
        val r = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) = AutoWatch.wakeUp()
        }
        val filter = android.content.IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(android.bluetooth.BluetoothAdapter.ACTION_STATE_CHANGED)
        }
        try {
            ContextCompat.registerReceiver(this, r, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            wakeReceiver = r
        } catch (e: Exception) {
        }
    }

    @Suppress("DEPRECATION")
    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) stopForeground(STOP_FOREGROUND_REMOVE)
        else stopForeground(true)
    }

    override fun onDestroy() {
        wakeReceiver?.let { try { unregisterReceiver(it) } catch (e: Exception) { } }
        wakeReceiver = null
        AutoWatch.stop()
        running = false
        try { wakeLock?.release() } catch (e: Exception) { }
        wakeLock = null
        super.onDestroy()
    }

    companion object {
        /** Notificación fija, con el botón para dejar libre el vLinker a otra app. */
        fun buildNotification(ctx: Context): Notification {
            val open = PendingIntent.getActivity(
                ctx, 0,
                Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val paused = ObdPause.isPaused(ctx)
            val action = Intent(ctx, ObdPauseReceiver::class.java)
                .setAction(if (paused) ObdPause.ACTION_RESUME else ObdPause.ACTION_PAUSE)
            val button = PendingIntent.getBroadcast(
                ctx, 1, action, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            return NotificationCompat.Builder(ctx, CHANNEL)
                .setSmallIcon(R.drawable.ic_launcher_foreground)
                .setContentTitle("nando_OBD2")
                .setContentText(
                    if (paused) "OBD libre hasta las ${ObdPause.untilText(ctx)} · el resto sigue vigilando"
                    else if (AutoWatch.isRunning) "Vigilancia automática · ${AutoWatch.status}"
                    else "Vigilar en segundo plano avisos y posibles fallos"
                )
                .setStyle(
                    NotificationCompat.BigTextStyle().bigText(
                        if (paused) "OBD libre hasta las ${ObdPause.untilText(ctx)} para usarlo con otra app. " +
                            "La pantalla (temperatura, luces, velocidad…) sigue vigilando."
                        else "Vigilar en segundo plano avisos y posibles fallos.\n" +
                            "Si vas a usar otra app de OBD, pulsa «Liberar OBD ${ObdPause.MINUTES} min»."
                    )
                )
                .addAction(0, if (paused) "Reanudar ya" else "Liberar OBD ${ObdPause.MINUTES} min", button)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(open)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .build()
        }

        /** Actualiza la notificación (p. ej. al pausar o reanudar el OBD). */
        fun refresh(ctx: Context) {
            if (!running) return
            try {
                (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(ID, buildNotification(ctx))
            } catch (e: Exception) {
            }
        }

        private const val CHANNEL = "monitor"
        private const val ID = 4242

        private const val ACTION_STOP = "es.nando.obdinsignia.MONITOR_STOP"
        private const val ACTION_AUTO = "es.nando.obdinsignia.MONITOR_AUTO"
        private const val EXTRA_ORIGIN = "origin"

        /**
         * Vigilancia automática (al encender la pantalla del coche o al conectarse al Bluetooth del coche):
         * el servicio se conecta solo al adaptador. Sin espera previa: lo llama el sistema, no la app.
         */
        fun startAuto(ctx: Context, origin: String) {
            if (!AutoWatch.enabled(ctx)) return
            val app = ctx.applicationContext
            try {
                ContextCompat.startForegroundService(
                    app, Intent(app, MonitorService::class.java).setAction(ACTION_AUTO).putExtra(EXTRA_ORIGIN, origin)
                )
                running = true
            } catch (e: Exception) {
                AutoWatch.log(app, "Android no dejó arrancar el servicio ($origin): ${e.javaClass.simpleName}")
            }
        }
        /** Espera antes de arrancar: al cambiar a pantalla dividida y volver, la app se para y vuelve en un instante. */
        private const val START_DELAY_MS = 1500L

        @Volatile private var running = false
        private val handler = Handler(Looper.getMainLooper())
        private var pendingStart: Runnable? = null

        fun start(ctx: Context) {
            val app = ctx.applicationContext
            pendingStart?.let { handler.removeCallbacks(it) }
            pendingStart = Runnable {
                pendingStart = null
                try {
                    ContextCompat.startForegroundService(app, Intent(app, MonitorService::class.java))
                    running = true
                } catch (e: Exception) {
                }
            }.also { handler.postDelayed(it, START_DELAY_MS) }
        }

        fun stop(ctx: Context) {
            // Si aún no había arrancado, basta con cancelarlo
            pendingStart?.let { handler.removeCallbacks(it) }
            pendingStart = null
            if (!running) return
            // No se usa stopService: si el servicio aún no ha llamado a startForeground, Android cierra la app.
            // Se le manda la orden de parar y él mismo se pone en primer plano y se detiene.
            try {
                ContextCompat.startForegroundService(
                    ctx.applicationContext,
                    Intent(ctx.applicationContext, MonitorService::class.java).setAction(ACTION_STOP)
                )
            } catch (e: Exception) {
                try { ctx.stopService(Intent(ctx, MonitorService::class.java)) } catch (e2: Exception) { }
            }
            running = false
        }
    }
}
