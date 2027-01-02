package es.nando.obdinsignia

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.content.res.Configuration
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs

class MainActivity : AppCompatActivity() {

    private lateinit var grid: GridLayout
    private lateinit var statusView: TextView
    private lateinit var connectButton: Button

    private val tiles = LinkedHashMap<String, Tile>()
    private val values = HashMap<String, String>()
    private val colors = HashMap<String, Int>()

    // Testigos de aceite
    private enum class Lamp { UNKNOWN, OK, ALERT }
    private lateinit var lampOilPressure: TextView
    private lateinit var lampOilLevel: TextView
    private lateinit var lampLights: TextView
    private lateinit var blinkLeftView: TextView
    private lateinit var blinkRightView: TextView
    private val blinkAnimators = mutableMapOf<TextView, ObjectAnimator>()
    /** Último momento en que se vio encendido cada intermitente (el bit sigue el parpadeo de la lámpara) */
    private var blinkLeftSeen = 0L
    private var blinkRightSeen = 0L
    private var lightsState: Boolean? = null
    private val lampAnimators = HashMap<TextView, ObjectAnimator>()

    @Volatile private var customPids: List<CustomPid> = emptyList()
    @Volatile private var connection: ObdConnection? = null
    @Volatile private var consoleOpen = false

    // Lectura rápida (prueba): varios PID estándar en una sola petición
    private var fastGood = 0
    private var fastFaults = 0
    private var fastBrokenSession = false
    private var fastVerdictShown = false
    private var currentAdapter = ""     // dirección Bluetooth del adaptador conectado
    // Textos en el cuadro del coche (vLinker + Opel)
    private var dicLastSent = 0L
    private var dicShowing = false
    @Volatile private var dicFinalText: String? = null
    @Volatile private var dicFinalUntil = 0L
    @Volatile private var dicFinalToneDone = true
    private var dicChimed25 = false
    // Avisos sueltos en el cuadro (temperatura, aceite, km): tienen prioridad sobre la regeneración
    @Volatile private var dicAlertText: String? = null
    @Volatile private var dicAlertUntil = 0L
    @Volatile private var dicAlertChimed = true
    @Volatile private var dicAlertKind = ""
    private var dicAlertLast = 0L
    private var coolantDicArmed = true
    // Aviso de embrague pisado en paradas largas (solo cambio manual)
    private var clutchLastCheck = 0L
    private var clutchStopSince = 0L
    private var clutchAlerted = false
    private var gearboxChecked = false
    private var obdConnectedAt = 0L    // para las felicitaciones de Navidad y Año Nuevo
    /** El coche es Opel / Vauxhall / GM (GMLAN): si no, se ocultan las funciones exclusivas de la marca */
    @Volatile private var gmCar = true
    /** Eléctrico o híbrido enchufable con batería que se puede leer (pestaña «Batería EV») */
    @Volatile private var evCar = false
    /** Bastidor leído en esta conexión (para no pedirlo dos veces) */
    private var vinThisConnection: String? = null
    @Volatile private var dicTestText: String? = null
    /** Prueba de longitud: primero un texto largo y, DIC_TEST_GAP_MS después, el de prueba normal */
    @Volatile private var dicTestLongText: String? = null
    @Volatile private var dicTestAt = 0L
    private var adapterName = ""
    @Volatile private var dtcOpen = false
    @Volatile private var scannerOpen = false
    @Volatile private var modulesOpen = false

    // Escáner de PIDs (se guarda mientras la app esté abierta)
    private var scanOff: Map<Int, IntArray> = emptyMap()
    private var scanOn: Map<Int, IntArray> = emptyMap()
    private var scanJob: Job? = null

    // Fuente en tiempo real del testigo de presión (si se ha elegido en el escáner)
    @Volatile private var oilPressureSource: LampSource? = null
    /** true cuando el sensor de presión GM (222345) responde: manda sobre los códigos de avería */
    @Volatile private var oilSensorOk = false

    /** Tipo de sensor de presión de aceite del motor (cada modelo es distinto) */
    private enum class OilSensorType { AUTO, PRESSURE, SWITCH }
    @Volatile private var oilSensorType = OilSensorType.AUTO

    // Regeneraciones del FAP
    private val regen = RegenMonitor()
    @Volatile private var lastRegenEvent: Pair<RegenMonitor.Event, Long>? = null
    private lateinit var regenBanner: TextView
    private lateinit var pinHint: TextView
    /** La abrió el sistema al encender la pantalla (vigilancia automática) */
    private var startedAtBoot = false
    /** El consejo de la pulsación larga solo se enseña en las primeras ejecuciones */
    private var pinHintEnabled = false
    private val hidePinHint = Runnable { pinHint.visibility = View.GONE }
    private var notificationId = 100

    // Elegir un archivo CSV de PIDs
    private val openCsvLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) return@registerForActivityResult
            val text = try {
                contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
            } catch (e: Exception) {
                null
            }
            if (text == null) toast("No se pudo leer el archivo") else importPidsText(text)
        }

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
    private val locationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
            if (r.values.any { it }) refreshSun(true)
        }
    private val lampStates = HashMap<TextView, Lamp>()
    private var pollJob: Job? = null

    private val prefs by lazy { getSharedPreferences("obd", MODE_PRIVATE) }

    private var pendingApk: File? = null

    // Vuelta desde "Instalar apps desconocidas"
    private val unknownSourcesLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            val apk = pendingApk ?: return@registerForActivityResult
            pendingApk = null
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !packageManager.canRequestPackageInstalls()) {
                toast("Sin ese permiso no se puede instalar la actualización")
            } else {
                installApk(apk)
            }
        }

    // Qué hacer cuando el Bluetooth esté listo (permiso concedido y encendido)
    private var afterBluetoothReady: (() -> Unit)? = null

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            val next = afterBluetoothReady
            afterBluetoothReady = null
            if (result.values.all { it }) {
                if (next != null) ensureBluetooth(next)
            } else {
                toast("Sin permiso de Bluetooth no se puede conectar")
            }
        }

    // Vuelta del aviso del sistema "¿Activar Bluetooth?"
    private val enableBluetoothLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val next = afterBluetoothReady
            afterBluetoothReady = null
            if (result.resultCode == RESULT_OK && next != null) {
                setStatus("Activando Bluetooth…")
                // Damos un momento a que el Bluetooth termine de encenderse
                lifecycleScope.launch {
                    delay(2000)
                    next()
                }
            } else {
                setStatus("Bluetooth apagado · v${BuildConfig.VERSION_NAME}")
            }
        }

    /** Pantalla que se está viendo: principal, FAP, batería u otros (y candidatos si se abren) */
    @Volatile private var currentScreen = SCREEN_MAIN

    /** La app no está a la vista: solo se leen los datos de los avisos (FAP, refrigerante, aceite) */
    @Volatile private var inBackground = false

    /** Fondos especiales de casillas (p. ej. helada) y estado de los avisos de temperatura exterior */
    private val tileBackgrounds = mutableMapOf<String, Int>()
    private var outsideColdBeeped = false
    /** Lecturas seguidas sospechosas por rueda y ruedas ya avisadas en este arranque */
    private val wheelSuspect = IntArray(4)
    private val wheelWarned = mutableSetOf<Int>()
    private var outsideHotBeeped = false
    @Volatile private var heatAlert: String? = null

    /** Textos pequeños de las casillas (para conservarlos al cambiar de pestaña) */
    private val hints = mutableMapOf<String, String>()

    /** Termostato: si ya pasó de THERMO_HOT_C en este viaje y desde cuándo está por debajo de THERMO_DROP_C */
    @Volatile private var thermoReached75 = false
    private var thermoBelowSince = 0L
    /** Etapa de calentamiento ya anunciada en este viaje (-1 = ninguna, 0 frío, 1 templando, 2 óptima) */
    @Volatile private var coolantStage = -1
    @Volatile private var lastBgCoolantRead = 0L

    /** Control de pinchazos (comparando la velocidad de las ruedas) */
    private val tire by lazy { TireMonitor(this) }
    private var tireStatusView: TextView? = null
    @Volatile private var lastTireWindow = 0L
    /** Última temperatura del refrigerante conocida (para los colores del cuentarrevoluciones) */
    @Volatile private var lastCoolantTemp: Double? = null
    private var rpmTileRed = false
    @Volatile private var thermostatAlert: String? = null
    @Volatile private var lastCoolantRead = 0L
    @Volatile private var lastBannerActive = false
    @Volatile private var lastBannerSoot: Double? = null

    /** Para enviar «canbus_conectado» a las estadísticas solo una vez por arranque */
    private var canbusReported = false

    /** Cuentarrevoluciones tipo reloj (marco de la casilla de RPM) y su escala: 5000 diésel / 7000 gasolina */
    private val rpmGauge by lazy { RpmGaugeDrawable(resources.displayMetrics.density) }
    /** Reloj (marco) de la temperatura del refrigerante */
    private val coolantGauge by lazy { RpmGaugeDrawable(resources.displayMetrics.density) }
    @Volatile private var rpmMax = 5000

    /** Casillas que se ven en la principal (además de en su sección) */
    @Volatile private var pinned: List<String> = emptyList()

    /** Dónde ha colocado el usuario cada casilla: clave → "main" o "more" (si no, la posición por defecto) */
    @Volatile private var placements: Map<String, String> = emptyMap()

    /** PIDs personalizados que este coche no da (N/D repetido): se ocultan y no se piden */
    @Volatile private var unsupported: Set<String> = emptySet()
    private val ndCounts = HashMap<String, Int>()
    /** PID estándar que este coche no tiene (no contestan o mandan «sin sensor», p. ej. −40 °C): se ocultan */
    @Volatile private var stdHidden: Set<String> = emptySet()
    private val stdNd = HashMap<String, Int>()
    private val stdNdSince = HashMap<String, Long>()

    /** Consola y escáner desbloqueados hasta cerrar la app */
    private var advancedUnlocked = false

    // Sección «Valores detectados» (antes «Candidatos», ya sin contraseña): datos del escáner por identificar
    @Volatile private var candidates: List<CustomPid> = emptyList()
    @Volatile private var showCandidates = false
    private val candidateValues = HashMap<String, Double>()

    // Datos de la caja CANbus de la pantalla (solo pantallas TopWay)
    @Volatile private var car = TopWayCar.CarData()
    /** El aviso de aceite viene del propio coche: manda sobre el resto de fuentes */
    @Volatile private var oilFromCar = false
    private lateinit var carBanner: TextView

    // Caja CANbus de la pantalla: se ejecuta en el proceso aparte ":canbus" (CanBusService)
    private var canbusRunning = false
    @Volatile private var canStatus = "Esperando datos…"
    @Volatile private var canHistory = ""
    private val canbusConnection = object : android.content.ServiceConnection {
        override fun onServiceConnected(name: android.content.ComponentName?, service: android.os.IBinder?) {}
        override fun onServiceDisconnected(name: android.content.ComponentName?) {
            // el proceso ":canbus" se ha caído: la app sigue funcionando sin esos datos
            runOnUiThread {
                stopCanbus(updateUi = true)
                Stats.canbus = "sin conexión"
                toast("El módulo CANbus de la pantalla se ha detenido. Se volverá a intentar la próxima vez que abras la app")
            }
        }
    }
    private val canbusReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context, intent: Intent) {
            try {
                when (intent.action) {
                    CanBusService.ACTION_CAR_DATA ->
                        intent.extras?.let { applyCarData(TopWayCar.CarData.fromBundle(it)) }
                    CanBusService.ACTION_CAN_STATUS -> {
                        canStatus = intent.getStringExtra(CanBusService.EXTRA_STATUS).orEmpty()
                        canHistory = intent.getStringExtra(CanBusService.EXTRA_HISTORY).orEmpty()
                    }
                }
            } catch (e: Exception) {
                // dato inesperado: se ignora para no cerrar la app
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        CrashReports.install(this, "principal")
        // Pantalla de inicio con el logo durante ~300 ms
        val splashStart = System.currentTimeMillis()
        installSplashScreen().setKeepOnScreenCondition {
            System.currentTimeMillis() - splashStart < 300
        }
        // De extremo a extremo en todas las versiones (lo pide Google Play para Android 15+);
        // el margen de las barras del sistema lo pone el listener de más abajo
        // La app siempre tiene fondo negro: barras del sistema con iconos claros en modo día y noche
        // (con el estilo automático, en modo día los iconos salían oscuros y no se veían)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        // Android 15+ dibuja bajo la barra de estado: dejamos margen para las barras del sistema
        ViewCompat.setOnApplyWindowInsetsListener(findViewById<View>(R.id.root)) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val pad = dp(8)
            v.setPadding(bars.left + pad, bars.top + pad, bars.right + pad, bars.bottom + pad)
            insets
        }

        grid = findViewById(R.id.grid)
        statusView = findViewById(R.id.status)
        lampOilPressure = findViewById(R.id.lampOilPressure)
        oilSensorType = try {
            OilSensorType.valueOf(prefs.getString("oil_sensor_type", OilSensorType.AUTO.name)!!)
        } catch (e: IllegalArgumentException) {
            OilSensorType.AUTO
        }
        lampOilPressure.setOnClickListener { showVehicleSettings() }
        lampOilLevel = findViewById(R.id.lampOilLevel)
        lampLights = findViewById(R.id.lampLights)
        blinkLeftView = findViewById(R.id.blinkLeft)
        blinkRightView = findViewById(R.id.blinkRight)
        resetOilLamps()
        oilPressureSource = LampSource.load(prefs, "oil_pressure")
        regenBanner = findViewById(R.id.regenBanner)
        pinHint = findViewById(R.id.pinHint)
        pinHint.setOnClickListener { pinHint.removeCallbacks(hidePinHint); pinHint.visibility = View.GONE }
        startedAtBoot = intent?.getBooleanExtra(EXTRA_BOOT, false) == true
        if (savedInstanceState == null && !startedAtBoot) {
            val runs = prefs.getInt(KEY_PIN_HINT_RUNS, 0)
            if (runs < PIN_HINT_RUNS) {
                prefs.edit().putInt(KEY_PIN_HINT_RUNS, runs + 1).apply()
                pinHintEnabled = true
            }
        }
        carBanner = findViewById(R.id.carBanner)
        connectButton = findViewById(R.id.btnConnect)

        connectButton.setOnClickListener {
            retryObd = false
            if (pollJob?.isActive == true) disconnect()
            else {
                if (ObdPause.isPaused(this)) ObdPause.resume(this)   // conectar a mano anula la pausa
                requestConnect()
            }
        }
        val moreButton = findViewById<Button>(R.id.btnMore)
        moreButton.setOnClickListener {
            PopupMenu(this, moreButton).apply {
                // Submenús para que la lista no sea tan larga
                menu.addSubMenu(0, MENU_GROUP_VEHICLE, 0, "Vehículo y herramientas  ›").apply {
                    add(0, MENU_VEHICLE, 0, "Ajustes del vehículo")
                    add(0, MENU_VIN, 1, "Datos del vehículo (VIN)")
                    if (gmCar) add(0, MENU_DIC, 2, "Avisos en el cuadro del coche: " + if (dicEnabled()) "ACTIVADOS" else "desactivados")
                    add(0, MENU_BRAND, 5, "Marca del coche…")
                    obdbDiscovery?.takeIf { !it.done }?.let {
                        add(0, MENU_OBDB_NOW, 7, "Buscar ya los datos de tu ${obdbProfile?.title} (${it.progress} %)")
                    }
                    add(0, MENU_AUTO_WATCH, 6, "Vigilancia automática: " + if (AutoWatch.enabled(this@MainActivity)) "ACTIVADA" else "desactivada")
                    add(0, MENU_IMPORT, 3, "Importar / exportar PIDs")
                    add(0, MENU_CONSOLE, 4, "Consola")
                }
                menu.addSubMenu(0, MENU_GROUP_IMPROVE, 1, "Mejorar la aplicación  ›").apply {
                    add(0, MENU_SCANNER, 0, "Escáner de PIDs")
                    add(0, MENU_CANDIDATES, 1, "Valores detectados (ayúdame a identificarlos)")
                    add(0, MENU_CAN_LOG, 2, if (canbusRunning) "Registro CAN: ayúdame a mejorar la app" else "Registro CAN (modo prueba)")
                }
                if (BuildConfig.SELF_UPDATE) menu.add(0, MENU_PLAY_STORE, 1, "📲 Pasarme a la versión de Google Play")
                menu.add(0, MENU_ADD_PID, 2, "Añadir PID")
                menu.add(0, MENU_OBD_PAUSE, 3,
                    if (ObdPause.isPaused(this@MainActivity)) "Reanudar OBD (libre hasta las ${ObdPause.untilText(this@MainActivity)})"
                    else "Liberar OBD ${ObdPause.MINUTES} min (para otra app)")
                menu.add(0, MENU_FAST_READ, 4,
                    "Lectura rápida (prueba): " + if (fastReadEnabled()) "ACTIVADA" else "desactivada")
                menu.add(0, MENU_BG_WATCH, 5,
                    "Vigilar en segundo plano: " + if (backgroundWatchEnabled()) "ACTIVADO" else "desactivado")
                if (Stats.available) menu.add(0, MENU_STATS, 6,
                    "Estadísticas anónimas: " + if (Stats.consent() == true) "ACTIVADAS" else "desactivadas")
                if (unsupported.isNotEmpty() || stdHidden.isNotEmpty()) {
                    menu.add(0, MENU_SHOW_HIDDEN, 7, "Mostrar datos ocultos (${unsupported.size + stdHidden.size} sin respuesta)")
                }
                setOnMenuItemClickListener { item ->
                    when (item.itemId) {
                        MENU_CONSOLE -> withPassword { showConsole() }
                        MENU_ADD_PID -> showAddPidDialog()
                        MENU_SCANNER -> showScanner()   // sin contraseña: así cualquiera puede buscar valores detectados
                        MENU_VEHICLE -> showVehicleSettings()
                        MENU_VIN -> showVehicleInfo()
                        MENU_IMPORT -> showImportExport()
                        MENU_STATS -> {
                            val on = Stats.consent() != true
                            Stats.setConsent(on)
                            if (on) Stats.track("app_iniciada")
                            toast(if (on) "Estadísticas anónimas activadas. ¡Gracias!" else "Estadísticas anónimas desactivadas")
                        }
                        MENU_CANDIDATES -> {   // sin contraseña: cualquiera puede ayudar a identificarlos
                            showCandidates = true
                            selectScreen(SCREEN_CAND)
                            if (!prefs.getBoolean(KEY_DETECTED_INFO, false)) {
                                prefs.edit().putBoolean(KEY_DETECTED_INFO, true).apply()
                                showDetectedInfo()
                            }
                        }
                        MENU_CAN_LOG -> showCanLog()   // sin contraseña: cualquiera puede ayudar enviando registros
                        MENU_OBD_PAUSE -> {
                            if (ObdPause.isPaused(this@MainActivity)) ObdPause.resume(this@MainActivity)
                            else {
                                ObdPause.pause(this@MainActivity)
                                Stats.track("obd_liberado")
                                toast("OBD libre hasta las ${ObdPause.untilText(this@MainActivity)}. Ya puedes abrir la otra app.")
                            }
                        }
                        MENU_FAST_READ -> toggleFastRead()
                        MENU_DIC -> showDicSettings()
                        MENU_BRAND -> showBrandSettings()
                        MENU_OBDB_NOW -> {
                            obdbBoost = true
                            toast("Buscando todos los datos de tu ${obdbProfile?.title}: mejor con el coche parado y el motor en marcha (2–3 min)")
                        }
                        MENU_AUTO_WATCH -> showAutoWatchSettings()
                        MENU_PLAY_STORE -> showPlayStoreInvite(fromMenu = true)
                        MENU_BG_WATCH -> {
                            if (backgroundWatchEnabled()) {
                                confirmDisableBackgroundWatch()
                            } else {
                                prefs.edit().putBoolean(KEY_BG_WATCH, true).putBoolean("overlay_asked", false).apply()
                                askOverlayPermissionOnce()
                                toast("Vigilancia en segundo plano activada: los avisos seguirán aunque uses otra app")
                            }
                        }
                        MENU_SHOW_HIDDEN -> resetUnsupported()
                    }
                    // Los títulos de submenú no se consumen: así Android abre el submenú
                    item.itemId != MENU_GROUP_VEHICLE && item.itemId != MENU_GROUP_IMPROVE
                }
                show()
            }
        }
        findViewById<Button>(R.id.btnDtc).setOnClickListener { showDtcDialog() }
        val credits = findViewById<TextView>(R.id.credits)
        credits.text = "nando_OBD2 v${BuildConfig.VERSION_NAME} · Creado por @nando_agar · Sígueme en TikTok"
        credits.setOnClickListener {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.tiktok.com/@nando_agar")))
            } catch (e: ActivityNotFoundException) {
                toast("No hay navegador instalado")
            }
        }

        statusView.text = "Desconectado · v${BuildConfig.VERSION_NAME}"

        // Modo seguro: si la app se cerró la vez anterior, no se conecta a nada y enseña el informe
        val lastCrash = CrashReports.read(this)
        if (lastCrash != null) {
            showCrashReport(lastCrash)
            return
        }
        customPids = CustomPidStore.load(this)
        currentScreen = prefs.getString("screen", SCREEN_MAIN)?.takeIf { it in SCREENS } ?: SCREEN_MAIN
        refreshBrand()
        if (!screenAvailable(currentScreen)) currentScreen = SCREEN_MAIN
        showPinHint(currentScreen)
        placements = loadPlacements()
        pinned = loadPinned().map { blockKey(it) }.distinct()   // las ruedas sueltas pasan a ser el bloque
        rpmMax = RpmScale.max(this, null)
        unsupported = prefs.getStringSet(KEY_UNSUPPORTED, emptySet())?.toSet() ?: emptySet()
        stdHidden = prefs.getStringSet(KEY_STD_HIDDEN, emptySet())?.toSet() ?: emptySet()
        candidates = CandidateStore.load(this)
        buildGrid()
        Stats.canbus = "desactivado"
        askStatsConsent()
        askOverlayPermissionOnce()
        checkTireReminder()
        if (savedInstanceState == null) Stats.track("app_iniciada", if (startedAtBoot) mapOf("origen" to "encendido") else emptyMap())
        // Abierta desde la notificación de encendido: se conecta sola y, al salir, sigue vigilando
        ContextCompat.registerReceiver(
            this, obdPauseReceiver, android.content.IntentFilter(ObdPause.ACTION_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED
        )
        startObdWatch()
        registerWakeReceiver()
        AutoWatch.appOpen = true
        // En la pantalla del coche, «al conectar el móvil» nunca salta (el móvil va al módulo manos libres,
        // que Android no ve): si estaba elegido, se pasa a «al encender esta pantalla»
        if (looksLikeHeadUnit() && AutoWatch.enabled(this) && !prefs.getString(AutoWatch.KEY_CAR_BT, "").isNullOrEmpty()) {
            prefs.edit().putString(AutoWatch.KEY_CAR_BT, "").apply()
            AutoWatch.log(this, "Modo cambiado a «al encender esta pantalla» (pantalla de coche)")
        }
        startSunWatch()
        if (ObdPause.isPaused(this)) setStatus("OBD libre hasta las ${ObdPause.untilText(this)}")
        else ensureBluetooth { autoConnect() }
        startCanbusIfEnabled()
        checkForUpdates()
        startPeriodicUpdateCheck()
        invitePlayStoreLater()
        proposeAutoWatchLater()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        buildGrid()
    }

    override fun onDestroy() {
        // En la pantalla del coche con la vigilancia automática activada, al cerrar la app sigue vigilando el servicio
        val handOver = !isChangingConfigurations && AutoWatch.enabled(this) &&
            prefs.getString(AutoWatch.KEY_CAR_BT, "").isNullOrEmpty() && connection != null
        if (!isChangingConfigurations && !handOver) MonitorService.stop(this)
        try { unregisterReceiver(obdPauseReceiver) } catch (e: Exception) { }
        try { unregisterReceiver(wakeReceiver) } catch (e: Exception) { }
        if (!isChangingConfigurations) AutoWatch.appOpen = false
        stopCanbus(updateUi = false)
        pollJob?.cancel()
        connection?.close()
        if (handOver) MonitorService.startAuto(this, "app_cerrada")
        super.onDestroy()
    }

    // ---------------------------------------------------------------- Interfaz

    private fun buildGrid() {
        grid.removeAllViews()
        tiles.clear()
        grid.columnCount =
            if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) 3 else 2

        // Pestañas para cambiar de pantalla: principal, FAP, batería, otros (y candidatos si están abiertos)
        addScreenTabs()
        if (currentScreen != SCREEN_CAND) {
            addTilesFor(currentScreen)
        } else {
            addFullWidthButton("ℹ️ ¿Qué es esto?") { showDetectedInfo() }
            addFullWidthButton("📤 Enviar al desarrollador") { sendDetectedValues() }
            addFullWidthButton("Cerrar valores detectados ✕") {
                showCandidates = false
                selectScreen(SCREEN_MAIN)
            }
            for (c in candidates) {
                val detail = "${c.command} · ${c.formula}" + if (c.unit.isNotBlank()) " · ${c.unit}" else ""
                addTile(CandidateStore.key(c), detectedName(c), detail, c) { showCandidateMenu(c) }
            }
        }
    }

    /** Todas las casillas posibles, con su sección de origen (FAP, batería, frenos u otros). */
    private data class TileDef(val key: String, val label: String, val unit: String, val custom: CustomPid?, val home: String)

    private fun allTiles(): List<TileDef> {
        val list = mutableListOf<TileDef>()
        var wheelsAdded = false
        for (c in customPids) {
            if (hiddenByVehicle(c) || isUnsupported(c)) continue
            if (c.command in WHEEL_ORDER) {
                // Las 4 ruedas van juntas en un bloque con la forma del coche
                if (!wheelsAdded) {
                    wheelsAdded = true
                    list.add(TileDef(KEY_WHEELS, "Velocidad de las ruedas", "km/h", null, homeOf(KEY_WHEELS, SCREEN_ABS)))
                }
                continue
            }
            list.add(TileDef(c.key, c.name, gaugeSpec(c.key, c.command)?.unit ?: c.unit, c, homeOf(c.key, customHome(c))))
        }
        for (p in StandardPids.ALL) {
            if (duplicatedStd(p.key) || p.key in stdHidden) continue
            val unit = when (p.key) {
                "rpm" -> "rpm · 0–$rpmMax"
                "coolant" -> "°C"
                else -> gaugeSpec(p.key, null)?.unit ?: p.unit
            }
            list.add(TileDef(p.key, p.label, unit, null, homeOf(p.key, stdHome(p.key))))
        }
        list.add(TileDef(KEY_VOLT, "Batería", "V · 9–15", null, homeOf(KEY_VOLT, SCREEN_BAT)))
        list.add(TileDef(KEY_BOOST, "Turbo", "bar", null, homeOf(KEY_BOOST, SCREEN_OTHER)))
        list.add(TileDef(KEY_SUN, "Amanecer · Atardecer", "", null, homeOf(KEY_SUN, SCREEN_OTHER)))
        // Datos de la caja CANbus de la pantalla (solo si es una TopWay)
        // Solo las que tienen dato: si la caja no manda el consumo, esas casillas no salen
        if (car.connected) for (t in carTiles()) if (t.key in carKeysWithData(car))
            list.add(TileDef(t.key, t.label, t.unit, null, homeOf(t.key, SCREEN_OTHER)))
        return list
    }

    private fun addTilesFor(screen: String) {
        val tilesHere = if (screen == SCREEN_MAIN) {
            // Principal = vista personalizada con las casillas marcadas, en el orden en que se marcaron
            val all = allTiles().associateBy { it.key }
            pinned.mapNotNull { all[it] }
        } else {
            // Orden elegido por el usuario (las nuevas, al final)
            val saved = prefs.getString(KEY_ORDER_PREFIX + screen, null)?.split("\n").orEmpty()
            keepPairsTogether(allTiles().filter { it.home == screen }
                .sortedBy { t -> saved.indexOf(t.key).let { if (it < 0) Int.MAX_VALUE else it } })
        }
        currentOrder = tilesHere.map { it.key }
        if (reorderMode) addFullWidthButton("✓ Listo · mantén pulsada una casilla y arrástrala a su sitio") {
            reorderMode = false
            buildGrid()
        }
        // Aviso de la novedad al principio de la Principal, hasta que se pulse
        if (screen == SCREEN_MAIN && !prefs.getBoolean(KEY_TIRE_PROMO, false) && !tire.enabled) addTirePromo()
        for (t in tilesHere) {
            if (t.key == KEY_WHEELS) addWheelsBlock()
            else addTile(t.key, t.label, t.unit, t.custom, listRow = screen in LIST_SCREENS)
        }
        if (screen == SCREEN_ABS) addTirePanel() else tireStatusView = null
        if (tilesHere.isEmpty()) {
            addFullWidthText(
                if (screen == SCREEN_MAIN) "Aún no hay datos en la principal.\nMantén pulsada una casilla en su pestaña y elige «Mostrar en Principal»."
                else "No hay datos en esta pantalla."
            )
        }
    }

    /** Datos que se comparan entre sí van siempre seguidos (p. ej. presión del rail real y pedida). */
    private fun keepPairsTogether(list: List<TileDef>): List<TileDef> {
        val out = list.toMutableList()
        for ((first, second) in TILE_PAIRS) {
            val a = out.indexOfFirst { it.custom?.command == first }
            val b = out.indexOfFirst { it.custom?.command == second }
            if (a < 0 || b < 0 || b == a + 1) continue
            val moved = out.removeAt(b)
            out.add(out.indexOfFirst { it.custom?.command == first } + 1, moved)
        }
        return out
    }

    /** Fila de pestañas para cambiar de pantalla. */
    private fun addScreenTabs() {
        val base = SCREENS.filter { screenAvailable(it) }
        val screens = if (showCandidates) base + SCREEN_CAND else base
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (id in screens) {
            val selected = id == currentScreen
            val b = Button(this).apply {
                text = screenName(id)
                isAllCaps = false
                textSize = 13f
                setTextColor(if (selected) Color.BLACK else Color.WHITE)
                background = GradientDrawable().apply {
                    setColor(if (selected) 0xFFFF9800.toInt() else 0xFF2A2A2A.toInt())
                    cornerRadius = dp(10).toFloat()
                }
                setPadding(dp(4), 0, dp(4), 0)
                setOnClickListener { selectScreen(id) }
            }
            row.addView(b, LinearLayout.LayoutParams(0, dp(44), 1f).apply { setMargins(dp(3), 0, dp(3), 0) })
        }
        val lp = GridLayout.LayoutParams(
            GridLayout.spec(GridLayout.UNDEFINED),
            GridLayout.spec(GridLayout.UNDEFINED, grid.columnCount, 1f)
        ).apply {
            width = 0
            height = ViewGroup.LayoutParams.WRAP_CONTENT
            setMargins(dp(3), dp(6), dp(3), dp(6))
        }
        grid.addView(row, lp)
    }

    private fun selectScreen(id: String) {
        currentScreen = id
        if (id != SCREEN_CAND) prefs.edit().putString("screen", id).apply()
        buildGrid()
        showPinHint(id)
    }

    /** En las vistas que no son la Principal, 30 s de aviso: pulsación larga para llevar el dato a la Principal. */
    private fun showPinHint(screen: String) {
        pinHint.removeCallbacks(hidePinHint)
        if (!pinHintEnabled || screen == SCREEN_MAIN) {
            pinHint.visibility = View.GONE
            return
        }
        pinHint.visibility = View.VISIBLE
        pinHint.postDelayed(hidePinHint, 30_000)
    }

    private fun addFullWidthText(t: String) {
        val v = makeText(t, 15f, 0xFFAAAAAA.toInt()).apply { setPadding(dp(16), dp(24), dp(16), dp(24)) }
        val lp = GridLayout.LayoutParams(
            GridLayout.spec(GridLayout.UNDEFINED),
            GridLayout.spec(GridLayout.UNDEFINED, grid.columnCount, 1f)
        ).apply { width = 0 }
        grid.addView(v, lp)
    }

    // ---------------------------------------------------------------- Contraseña de funciones avanzadas

    /** Pide la contraseña (una vez por sesión) antes de abrir la consola o el escáner. */
    private fun withPassword(action: () -> Unit) {
        if (advancedUnlocked) {
            action()
            return
        }
        val input = EditText(this).apply {
            hint = "Contraseña"
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), 0)
            addView(input)
        }
        AlertDialog.Builder(this)
            .setTitle("Función avanzada")
            .setMessage("Introduce la contraseña para continuar.")
            .setView(box)
            .setPositiveButton("Entrar") { _, _ ->
                if (sha256("nando_OBD2:" + input.text.toString().trim()) == ADVANCED_PASSWORD_SHA256) {
                    advancedUnlocked = true
                    action()
                } else {
                    toast("Contraseña incorrecta")
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun sha256(text: String): String =
        java.security.MessageDigest.getInstance("SHA-256")
            .digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { String.format("%02x", it) }

    // ---------------------------------------------------------------- Caja CANbus de la pantalla (TopWay)

    private data class CarTile(val key: String, val label: String, val unit: String, val mainByDefault: Boolean)

    private fun carTiles() = listOf(
        CarTile("car_temp", "Temp. exterior", "°C", true),
        CarTile("car_fuel", "Combustible", car.fuelUnit, true),
        CarTile("car_speed", "Velocidad (pantalla)", "km/h", false),
        CarTile("car_km", "Km totales", "km", false),
        CarTile("car_cons", "Consumo instantáneo", car.instantConsumptionUnit, false),
        CarTile("car_avg", "Consumo medio", car.avgConsumptionUnit, false)
    )

    /**
     * Si la última vez la app se cerró justo después de activar el CANbus, se desactiva solo
     * para que la app vuelva a abrir.
     */
    /**
     * El CANbus de la pantalla se intenta siempre al arrancar la app (solo en pantallas de coche).
     * Si no llegan datos en 30 s, o si la app se cerró la última vez justo al conectarlo,
     * se queda desactivado hasta la siguiente vez que se abra la app.
     */
    private fun startCanbusIfEnabled() {
        if (!looksLikeHeadUnit()) return
        if (prefs.getBoolean(KEY_CANBUS_STARTING, false)) {
            prefs.edit().putBoolean(KEY_CANBUS_STARTING, false).apply()
            Stats.canbus = "sin conexión"
            return
        }
        Stats.canbus = "activado"
        startCanbusGuarded()
        lifecycleScope.launch {
            delay(30_000)
            if (canbusRunning && !car.connected) {
                stopCanbus(updateUi = true)
                Stats.canbus = "sin conexión"
            }
        }
    }

    private fun startCanbusGuarded() {
        prefs.edit().putBoolean(KEY_CANBUS_STARTING, true).commit()
        startCanbus()
        // Si en 20 s no se ha cerrado nada, se da por bueno
        lifecycleScope.launch {
            delay(20_000)
            prefs.edit().putBoolean(KEY_CANBUS_STARTING, false).apply()
        }
    }

    private fun startCanbus() {
        if (canbusRunning) return
        try {
            val filter = android.content.IntentFilter().apply {
                addAction(CanBusService.ACTION_CAR_DATA)
                addAction(CanBusService.ACTION_CAN_STATUS)
            }
            ContextCompat.registerReceiver(this, canbusReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            bindService(Intent(this, CanBusService::class.java), canbusConnection, BIND_AUTO_CREATE)
            canbusRunning = true
        } catch (e: Exception) {
            toast("No se pudo iniciar el módulo CANbus: ${e.message}")
        }
    }

    private fun stopCanbus(updateUi: Boolean) {
        if (!canbusRunning) return
        canbusRunning = false
        try { unbindService(canbusConnection) } catch (e: Exception) { }
        try { unregisterReceiver(canbusReceiver) } catch (e: Exception) { }
        if (updateUi) clearCarData()
    }

    private fun clearCarData() {
        car = TopWayCar.CarData()
        oilFromCar = false
        carBanner.visibility = View.GONE
        lampStates.remove(lampOilPressure)
        setLamp(lampOilPressure, "PRESIÓN ACEITE", Lamp.UNKNOWN)
        setLightsLamp(null)
        blinkLeftSeen = 0L
        blinkRightSeen = 0L
        setBlinker(blinkLeftView, null)
        setBlinker(blinkRightView, null)
        buildGrid()
    }

    /**
     * Intermitentes: la caja informa del estado de la lámpara (encendida/apagada al ritmo del parpadeo),
     * así que se mantienen activos 1,5 s desde la última vez que se vieron encendidos.
     */
    private fun updateBlinkers(d: TopWayCar.CarData) {
        val now = System.currentTimeMillis()
        if (d.blinkLeft == true) blinkLeftSeen = now
        if (d.blinkRight == true) blinkRightSeen = now
        val known = d.blinkLeft != null || d.blinkRight != null
        setBlinker(blinkLeftView, if (!known) null else now - blinkLeftSeen < 1500)
        setBlinker(blinkRightView, if (!known) null else now - blinkRightSeen < 1500)
    }

    /** null = la caja no informa (oculto); true = parpadea; false = hueco reservado sin flecha. */
    private fun setBlinker(view: TextView, on: Boolean?) = runOnUiThread {
        when (on) {
            null -> {
                blinkAnimators.remove(view)?.cancel()
                view.visibility = View.GONE
            }
            false -> {
                blinkAnimators.remove(view)?.cancel()
                view.visibility = View.INVISIBLE
            }
            true -> {
                view.visibility = View.VISIBLE
                if (blinkAnimators[view] == null) {
                    blinkAnimators[view] = ObjectAnimator.ofFloat(view, "alpha", 1f, 0.1f).apply {
                        duration = 380
                        repeatMode = ValueAnimator.REVERSE
                        repeatCount = ValueAnimator.INFINITE
                        start()
                    }
                }
            }
        }
    }

    /** Testigo de luces: azul encendidas, gris apagadas; oculto si la caja no lo informa. */
    private fun setLightsLamp(on: Boolean?) = runOnUiThread {
        if (on == lightsState && (on == null) == (lampLights.visibility == View.GONE)) return@runOnUiThread
        lightsState = on
        if (on == null) {
            lampLights.visibility = View.GONE
            return@runOnUiThread
        }
        lampLights.visibility = View.VISIBLE
        lampLights.text = if (on) "● LUCES" else "○ LUCES"
        lampLights.background = GradientDrawable().apply {
            setColor(if (on) 0xFF1E88E5.toInt() else 0xFF5A5A5A.toInt())
            cornerRadius = dp(10).toFloat()
        }
    }

    /** Casillas de la caja CANbus que tienen dato (las demás se ocultan). */
    private fun carKeysWithData(d: TopWayCar.CarData): Set<String> = buildSet {
        if (d.ambientTemp != null) add("car_temp")
        if (d.fuel != null) add("car_fuel")
        if (d.speed != null) add("car_speed")
        if (d.totalKm != null) add("car_km")
        if (d.instantConsumption != null) add("car_cons")
        if (d.avgConsumption != null) add("car_avg")
    }

    /** RPM de la caja CANbus: si llegan, el reloj de RPM usa estas y no las del OBD. */
    @Volatile private var carRpmAt = 0L
    @Volatile private var carVoltAt = 0L
    private fun carVoltFresh() = car.volt != null && System.currentTimeMillis() - carVoltAt < 30_000
    private fun carRpmFresh() = car.rpm != null && System.currentTimeMillis() - carRpmAt < 2000

    private fun applyCarData(d: TopWayCar.CarData) {
        val firstTime = d.connected && !car.connected
        val keysChanged = carKeysWithData(d) != carKeysWithData(car)
        if (firstTime) {
            Stats.canbus = "con datos"
            if (!canbusReported) {
                canbusReported = true
                Stats.track("canbus_conectado")
            }
        }
        val unitsChanged = d.fuelUnit != car.fuelUnit ||
            d.instantConsumptionUnit != car.instantConsumptionUnit || d.avgConsumptionUnit != car.avgConsumptionUnit
        car = d
        if (firstTime || unitsChanged || keysChanged) buildGrid()

        d.rpm?.let { rpm ->
            carRpmAt = System.currentTimeMillis()
            val v = rpm.toDouble()
            show("rpm", fmt(v, 0), colorFor("rpm", v))
            updateRpmGauge(v)
        }
        d.totalKm?.let { checkKmMilestone(it.toLong()) }

        // Batería: si la da la caja CANbus, se usa esa (con dos decimales) y no la del OBD
        d.volt?.let { volt ->
            carVoltAt = System.currentTimeMillis()
            val v = volt.toDouble()
            show(KEY_VOLT, fmt(v, 2), colorFor(KEY_VOLT, v))
            updateGauge(KEY_VOLT, null, v)
        }

        // Testigo de aceite con el aviso del propio coche. Solo nos fiamos de él cuando lo hemos
        // visto encenderse alguna vez (contacto puesto y motor parado): si la caja CANbus no
        // informa del aceite, devolvería siempre "sin aviso" y daría un falso verde.
        d.oilWarning?.let { warning ->
            if (warning && !prefs.getBoolean("car_oil_seen", false)) {
                prefs.edit().putBoolean("car_oil_seen", true).apply()
            }
            if (prefs.getBoolean("car_oil_seen", false)) {
                oilFromCar = true
                setLamp(lampOilPressure, "PRESIÓN ACEITE", if (warning) Lamp.ALERT else Lamp.OK)
            }
        }

        setLightsLamp(d.headlight)
        updateBlinkers(d)
        runOnUiThread {
            val rev = findViewById<TextView>(R.id.lampReverse)
            rev.visibility = if (d.reverse == true) View.VISIBLE else View.GONE
        }

        fun f(v: Float?, decimals: Int) = fmt(v?.toDouble(), decimals)
        show("car_temp", f(d.ambientTemp, 1), d.ambientTemp?.let { outsideColor(it.toDouble()) } ?: Color.WHITE)
        updateOutsideTemp(d.ambientTemp?.toDouble())
        show("car_fuel", f(d.fuel, 0))
        show("car_km", d.totalKm?.let { String.format(Locale.forLanguageTag("es-ES"), "%,.0f", it) } ?: "--")
        show("car_speed", d.speed?.toString() ?: "--")
        show("car_cons", f(d.instantConsumption, 1))
        show("car_avg", f(d.avgConsumption, 1))

        updateCarBanner(d)
    }

    /** Puertas abiertas y avisos del coche, en una franja encima de las casillas. */
    private fun updateCarBanner(d: TopWayCar.CarData) {
        val lines = mutableListOf<String>()
        var serious = false

        val doors = mutableListOf<String>()
        if (d.doorFrontLeft == true) doors.add("conductor")
        if (d.doorFrontRight == true) doors.add("acompañante")
        if (d.doorRearLeft == true) doors.add("trasera izquierda")
        if (d.doorRearRight == true) doors.add("trasera derecha")
        if (d.boot == true) doors.add("maletero")
        if (d.hood == true) doors.add("capó")
        val moving = (d.speed ?: 0) > 5
        if (doors.isNotEmpty()) {
            lines.add("🚪 Abierto: " + doors.joinToString(", "))
            if (moving) serious = true
        }
        if (moving && d.handbrake == true) {
            lines.add("⚠ Freno de mano puesto en marcha")
            serious = true
        }
        if ((d.speed ?: 0) > 15) {
            if (d.driverBelt == false) { lines.add("⚠ Cinturón del conductor sin abrochar"); serious = true }
            if (d.passengerBelt == false) lines.add("Cinturón del acompañante sin abrochar")
        }
        if (d.voltageWarning == true) { lines.add("⚠ Aviso de tensión de batería"); serious = true }
        if (d.washerWarning == true) lines.add("Líquido limpiaparabrisas bajo")

        if (lines.isEmpty()) {
            carBanner.visibility = View.GONE
        } else {
            carBanner.text = lines.joinToString("\n")
            carBanner.background = GradientDrawable().apply {
                setColor(if (serious) COLOR_RED else COLOR_ORANGE)
                cornerRadius = dp(10).toFloat()
            }
            carBanner.visibility = View.VISIBLE
        }
    }

    // ---------------------------------------------------------------- Registro de errores

    private fun showCrashReport(report: String) {
        AlertDialog.Builder(this)
            .setTitle("La app se cerró por un error")
            .setMessage("La última vez nando_OBD2 se cerró inesperadamente. Comparte el informe para poder arreglarlo.\n\n" + report.take(700))
            .setCancelable(false)
            .setPositiveButton("Compartir") { _, _ ->
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, "nando_OBD2 · informe de error")
                    putExtra(Intent.EXTRA_TEXT, report)
                }
                try {
                    startActivity(Intent.createChooser(send, "Compartir informe"))
                } catch (e: ActivityNotFoundException) {
                    toast("No hay ninguna app para compartir")
                }
            }
            .setNegativeButton("Continuar") { _, _ ->
                CrashReports.clear(this)
                recreate()
            }
            .show()
    }

    // ---------------------------------------------------------------- Estadísticas anónimas

    /** La primera vez pregunta si se pueden enviar estadísticas anónimas de uso. */
    /** ¿Es una pantalla de coche con el servicio o la librería de las cajas CANbus TopWay? */
    private fun looksLikeHeadUnit(): Boolean {
        val hasService = try {
            packageManager.getPackageInfo("com.tw.carinfoservice", 0)
            true
        } catch (e: Exception) {
            false
        }
        if (hasService) return true
        return try {
            Class.forName("android.tw.john.TWUtil", false, classLoader)
            true
        } catch (t: Throwable) {
            false
        }
    }

    private fun askStatsConsent() {
        if (!Stats.available || Stats.consent() != null) return
        AlertDialog.Builder(this)
            .setTitle("Estadísticas anónimas")
            .setMessage(
                "¿Nos ayudas a saber cuánta gente usa nando_OBD2?\n\n" +
                    "Solo se envía un número aleatorio de instalación, la versión de la app y la de Android, " +
                    "qué avisos salen, una vez al día los datos medios del filtro de partículas y " +
                    "la marca, el modelo y el año del coche (sin el número de bastidor). " +
                    "Nada de ubicación ni nada personal.\n\n" +
                    "Puedes cambiarlo cuando quieras en Más ⋮."
            )
            .setPositiveButton("Sí, enviar") { _, _ ->
                Stats.setConsent(true)
                Stats.track("app_iniciada")
            }
            .setNegativeButton("No") { _, _ -> Stats.setConsent(false) }
            .setCancelable(false)
            .show()
    }

    // ---------------------------------------------------------------- Registro CAN de la pantalla

    private fun showCanLog() {
        // Sin caja CANbus (p. ej. en un móvil) se abre en modo prueba: las marcas se guardan aquí
        // y «Enviar al desarrollador» manda un registro de prueba para comprobar el servidor.
        val testMode = !canbusRunning
        val testLog = StringBuilder()
        val time = java.text.SimpleDateFormat("HH:mm:ss", Locale.getDefault())
        if (!testMode) sendBroadcast(Intent(CanBusService.ACTION_START_LOG).setPackage(packageName))
        val text = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = 12f
            setTextIsSelectable(true)
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        // Marcas: escribe qué vas a activar en el coche y pulsa ON / OFF al encenderlo y apagarlo
        val function = EditText(this).apply {
            hint = "Otra función (escríbela)"
            setSingleLine()
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val marked = linkedSetOf<String>()   // para la nota del envío
        fun markWith(name: String, state: String) {
            marked.add(name)
            if (testMode) testLog.append(time.format(java.util.Date())).append("  ========== $name $state ==========\n")
            sendBroadcast(
                Intent(CanBusService.ACTION_MARK).setPackage(packageName)
                    .putExtra(CanBusService.EXTRA_MARK, "$name $state")
            )
            toast("Marcado: $name $state")
        }
        fun mark(state: String) {
            val name = function.text.toString().trim()
            if (name.isEmpty()) {
                toast("Escribe primero el nombre de la función")
                function.requestFocus()
                return
            }
            markWith(name, state)
        }
        val markRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(4), dp(16), 0)
            addView(function)
            addView(Button(this@MainActivity).apply {
                setText("ON")   // «text» aquí sería la variable del registro
                setOnClickListener { mark("ON") }
            })
            addView(Button(this@MainActivity).apply {
                setText("OFF")   // «text» aquí sería la variable del registro
                setOnClickListener { mark("OFF") }
            })
        }
        // Botones rápidos: un toque = ON (se queda verde), otro toque = OFF
        val quick = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), 0)
        }
        val active = mutableSetOf<String>()
        for ((group, names) in CAN_QUICK_MARKS) {
            quick.addView(makeText(group, 13f, 0xFFFF9800.toInt()).apply {
                gravity = Gravity.START
                setPadding(dp(4), dp(8), 0, dp(2))
            })
            names.chunked(3).forEach { rowNames ->
                quick.addView(LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    for (name in rowNames) addView(Button(this@MainActivity).apply {
                        setText(name)
                        textSize = 12f
                        isAllCaps = false
                        setOnClickListener {
                            val on = name !in active
                            if (on) active.add(name) else active.remove(name)
                            markWith(name, if (on) "ON" else "OFF")
                            background.setTint(if (on) 0xFF2E7D32.toInt() else 0xFF5A5A5A.toInt())
                            setText(if (on) "● $name" else name)
                        }
                    }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    // Huecos para que la última fila no estire los botones
                    repeat(3 - rowNames.size) { addView(View(this@MainActivity), LinearLayout.LayoutParams(0, 1, 1f)) }
                })
            }
        }

        // Instrucciones paso a paso para quien no sepa qué es esto
        val steps = makeText(
            "Así me ayudas a que la app lea más cosas de tu coche (luces, puertas, climatizador…):\n\n" +
                "1. Toca el botón de la función JUSTO cuando la ACTIVES en el coche: se pone verde.\n" +
                "2. Espera unos 10 segundos y vuelve a tocarlo JUSTO cuando la DESACTIVES.\n" +
                "3. Repite con las funciones que quieras. Si no está en la lista, escríbela abajo y usa ON / OFF.\n" +
                "4. Al terminar, pulsa «Enviar al desarrollador». Solo se envían datos técnicos de la pantalla, nada personal.",
            14f, 0xFFDDDDDD.toInt()
        ).apply {
            gravity = Gravity.START
            setPadding(dp(16), dp(4), dp(16), dp(4))
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(steps)
            addView(quick)
            addView(makeText("Otra función", 13f, 0xFFFF9800.toInt()).apply {
                gravity = Gravity.START
                setPadding(dp(16), dp(10), dp(16), 0)
            })
            addView(markRow)
            addView(makeText("Datos que van llegando:", 13f, 0xFFAAAAAA.toInt()).apply {
                gravity = Gravity.START
                setPadding(dp(16), dp(10), dp(16), 0)
            })
            addView(text)
        }
        // Ventana casi a pantalla completa: la lista ocupa el alto entero y los botones van fijos abajo
        // en una sola fila (con los botones del diálogo apilados quedaba una franja diminuta para desplazar)
        val scroll = ScrollView(this).apply { addView(content) }
        val shareBtn = Button(this).apply { setText("Compartir"); isAllCaps = false }
        val sendBtn = Button(this).apply { setText("Enviar al desarrollador"); isAllCaps = false }
        val closeBtn = Button(this).apply { setText("Cerrar"); isAllCaps = false }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(makeText("Registro CAN: ayúdame a mejorar la app", 18f, Color.WHITE).apply {
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.START
                setPadding(dp(16), dp(14), dp(16), dp(6))
            })
            addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(dp(8), dp(4), dp(8), dp(8))
                addView(shareBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(sendBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.6f))
                addView(closeBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            })
        }
        var refresh: Job? = null
        val dialog = AlertDialog.Builder(this)
            .setView(root)
            .setOnDismissListener { refresh?.cancel() }
            .create()
        dialog.setOnShowListener {
            val dm = resources.displayMetrics
            dialog.window?.setLayout((dm.widthPixels * 0.96f).toInt(), (dm.heightPixels * 0.9f).toInt())
            closeBtn.setOnClickListener { dialog.dismiss() }
            shareBtn.setOnClickListener {
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, "nando_OBD2 · registro CAN")
                    putExtra(Intent.EXTRA_TEXT, canStatus + "\n\nHistorial completo:\n" + canHistory)
                }
                try {
                    startActivity(Intent.createChooser(send, "Compartir registro"))
                } catch (e: ActivityNotFoundException) {
                    toast("No hay ninguna app para compartir")
                }
            }
            sendBtn.setOnClickListener { button ->
                if (testMode && BuildConfig.FLAVOR == "play") {
                    // Sin caja CANbus el registro solo lleva marcas, sin datos del coche: no sirve de nada.
                    // (Los robots de Google llegaron a enviar uno de estos tocando todos los botones.)
                    toast("Sin caja CANbus no hay datos del coche que enviar. Este modo solo sirve para ver cómo funciona.")
                    return@setOnClickListener
                }
                button.isEnabled = false
                val log = if (testMode)
                    "REGISTRO DE PRUEBA (sin caja CANbus)\nDispositivo: ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE}\n\n" +
                        testLog.ifEmpty { "(sin marcas)" }
                else canStatus + "\n\nHistorial completo:\n" + canHistory
                val note = marked.joinToString(", ").ifEmpty { function.text.toString().trim() }
                lifecycleScope.launch {
                    val result = withContext(Dispatchers.IO) { uploadCanLog(log, note) }
                    button.isEnabled = true
                    toast(result)
                }
            }
            refresh = lifecycleScope.launch {
                while (isActive) {
                    text.text = if (testMode)
                        "MODO PRUEBA: este dispositivo no tiene caja CANbus.\n\n" +
                            "Escribe una función, pulsa ON / OFF y luego «Enviar al desarrollador» " +
                            "para comprobar que el envío llega al servidor.\n\n" + testLog
                    else canStatus
                    delay(800)
                }
            }
        }
        dialog.show()
    }

    /** Sube el registro CAN al servidor del desarrollador (carballino.tv). Devuelve el texto para el usuario. */
    private fun uploadCanLog(log: String, note: String): String = if (TestDevice.isRobot(this)) {
        // Los robots de pruebas de Google tocan todos los botones: no se envía nada al servidor
        "Envío desactivado en dispositivos de prueba"
    } else try {
        // Se envía como un formulario web normal, identificándose como nando_OBD2.
        // El registro va comprimido (gzip + base64) para que ocupe menos.
        val gz = java.io.ByteArrayOutputStream().also { out ->
            java.util.zip.GZIPOutputStream(out).use { it.write(log.takeLast(900_000).toByteArray(Charsets.UTF_8)) }
        }.toByteArray()
        val packed = android.util.Base64.encodeToString(gz, android.util.Base64.NO_WRAP or android.util.Base64.URL_SAFE)
        fun enc(v: String) = java.net.URLEncoder.encode(v, "UTF-8")
        val form = "k=${enc(LOG_UPLOAD_KEY)}&i=${enc(Stats.installId())}&v=${enc(BuildConfig.VERSION_NAME)}" +
            "&m=${enc("${Build.MANUFACTURER} ${Build.MODEL}".take(60))}&n=${enc(note.take(300))}&r=${enc(packed)}"
        val bytes = form.toByteArray(Charsets.UTF_8)
        val conn = java.net.URL(LOG_UPLOAD_URL).openConnection() as java.net.HttpURLConnection
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.connectTimeout = 15_000
        conn.readTimeout = 30_000
        conn.instanceFollowRedirects = false
        conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=utf-8")
        conn.setRequestProperty("Accept", "text/plain,text/html;q=0.9,*/*;q=0.8")
        conn.setRequestProperty(
            "User-Agent",
            "nando_OBD2/${BuildConfig.VERSION_NAME} (Android ${Build.VERSION.RELEASE})"
        )
        conn.setFixedLengthStreamingMode(bytes.size)
        conn.outputStream.use { it.write(bytes) }
        val code = conn.responseCode
        val answer = try {
            (if (code >= 400) conn.errorStream else conn.inputStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
                .replace(Regex("<[^>]*>"), " ").replace(Regex("\\s+"), " ").trim().take(150)
        } catch (e: Exception) { "" }
        conn.disconnect()
        when (code) {
            200 -> if (answer.endsWith("OK")) "Registro enviado. ¡Gracias!" else "No se pudo enviar: $answer"
            429 -> "Has enviado muchos registros seguidos; prueba dentro de un rato"
            else -> "No se pudo enviar (error $code)" + if (answer.isNotEmpty()) ": $answer" else ": el servidor no da motivo"
        }
    } catch (e: Exception) {
        "No se pudo enviar: sin conexión a Internet"
    }

    // ---------------------------------------------------------------- Valores detectados (antes «Candidatos»)

    /** Los que aún no tienen nombre se guardan como «Candidato» (compatibilidad) y se muestran así. */
    private fun detectedName(c: CustomPid) = if (c.name != "Candidato") c.name
        else CustomPidStore.known(c.header, c.command)?.let { "${it.name} (ya en la app)" } ?: "Sin identificar"

    private fun showDetectedInfo() {
        AlertDialog.Builder(this)
            .setTitle("🔍 Valores detectados")
            .setMessage(
                "Son datos que el escáner encontró en la centralita de tu coche pero que todavía no sabemos qué miden.\n\n" +
                    "Cómo ayudar:\n" +
                    "1. Mira cómo cambia cada casilla mientras haces algo en el coche: arrancar, pisar el freno, " +
                    "encender las luces, poner el aire…\n" +
                    "2. Si ves que una cambia justo con algo, tócala y elige «Ponerle nombre» (por ejemplo «Pedal de freno»).\n" +
                    "3. Pulsa «📤 Enviar al desarrollador». Me llegan los nombres que pusiste, con la marca, el modelo y el año del coche, " +
                    "para añadirlos a la app y que funcionen en más coches.\n\n" +
                    "No se envía nada personal: ni el número de bastidor completo ni la ubicación."
            )
            .setPositiveButton("Entendido", null)
            .show()
    }

    /** Envía al servidor los valores detectados con el nombre que les puso el usuario, el coche y su año. */
    private fun sendDetectedValues() {
        if (candidates.isEmpty()) {
            toast("No hay valores detectados. Búscalos con el escáner de PIDs.")
            return
        }
        val address = prefs.getString("last_device", null)
        val vin = address?.let { prefs.getString(KEY_VIN_PREFIX + it, null) }?.takeIf { it.isNotEmpty() }
        val info = vin?.let { Vin.decode(it) }
        val car = EditText(this).apply {
            hint = "Marca, modelo y motor (ej. Opel Astra J 1.7 CDTI)"
            isSingleLine = true
            setText(prefs.getString(KEY_DETECTED_CAR, null) ?: info?.make?.takeIf { it != "Desconocido" }.orEmpty())
        }
        val year = EditText(this).apply {
            hint = "Año del coche (ej. 2010)"
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(prefs.getString(KEY_DETECTED_YEAR, null) ?: info?.modelYear?.toString().orEmpty())
        }
        val named = candidates.count { detectedName(it) != "Sin identificar" }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(makeText("Se enviarán ${candidates.size} valores ($named con nombre). Indica el coche para saber en cuáles funcionan:", 14f, 0xFFDDDDDD.toInt()).apply {
                gravity = Gravity.START
            })
            if (named == 0) addView(makeText(
                "⚠️ Ningún valor tiene nombre todavía. Si has visto qué mide alguno (freno, luces, aire…), " +
                    "tócalo y elige «Ponerle nombre» antes de enviar: sin nombre no puedo añadirlo a la app.",
                14f, 0xFFFFC107.toInt()
            ).apply {
                gravity = Gravity.START
                setPadding(0, dp(8), 0, dp(8))
            })
            addView(car)
            addView(year)
        }
        AlertDialog.Builder(this)
            .setTitle("📤 Enviar valores detectados")
            .setView(box)
            .setPositiveButton(if (named == 0) "Enviar igualmente" else "Enviar") { _, _ ->
                val carText = car.text.toString().trim().take(60)
                val yearText = year.text.toString().trim().take(4)
                prefs.edit().putString(KEY_DETECTED_CAR, carText).putString(KEY_DETECTED_YEAR, yearText).apply()
                val log = buildString {
                    append("VALORES DETECTADOS\n")
                    append("Coche: ").append(carText.ifEmpty { "?" }).append(" · Año: ").append(yearText.ifEmpty { "?" }).append('\n')
                    info?.let {
                        // Nunca el bastidor completo: solo fabricante, código de modelo (4-8) y año
                        append("VIN (sin número de serie): ").append(it.vin.take(8)).append(" · ").append(it.make)
                            .append(" · año ").append(it.modelYear ?: "?").append('\n')
                    }
                    append("Dispositivo: ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE}\n\n")
                    append("Nombre | cabecera | comando | fórmula | unidad | valor actual\n")
                    for (c in candidates) {
                        val now = synchronized(candidateValues) { candidateValues[CandidateStore.key(c)] }
                        append(detectedName(c)).append(" | ").append(c.header).append(" | ").append(c.command)
                            .append(" | ").append(c.formula).append(" | ").append(c.unit.ifEmpty { "-" })
                            .append(" | ").append(now?.let { fmtAuto(it) } ?: "-").append('\n')
                    }
                }
                val note = "Valores detectados · $carText $yearText".trim()
                lifecycleScope.launch {
                    val result = withContext(Dispatchers.IO) { uploadCanLog(log, note) }
                    toast(result)
                    Stats.track("valores_detectados_enviados", mapOf("con_nombre" to named))
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun saveCandidates(list: List<CustomPid>) {
        candidates = list
        CandidateStore.save(this, list)
        buildGrid()
    }

    private fun addToCandidates(found: CustomPid): Boolean {
        // Si la app ya conoce ese dato, se guarda con su nombre y su fórmula buenos (no como un bit suelto)
        val c = CustomPidStore.known(found.header, found.command)
            ?.let { k -> found.copy(name = k.name, formula = k.formula, unit = k.unit) } ?: found
        if (candidates.any { it.command == c.command && (it.formula == c.formula || it.name == c.name && c.name != "Candidato") }) return false
        saveCandidates(candidates + c)
        return true
    }

    private fun showCandidateMenu(c: CustomPid) {
        val options = mutableListOf("Ponerle nombre", "Pasar a mis PIDs")
        val bit = CandidateStore.bitOf(c)
        if (bit != null) options.add("Usar para el testigo de PRESIÓN DE ACEITE")
        options.add("Quitar de valores detectados")
        AlertDialog.Builder(this)
            .setTitle("${detectedName(c)} · ${c.command} ${c.formula}")
            .setItems(options.toTypedArray()) { _, which ->
                when (options[which]) {
                    "Ponerle nombre" -> editCandidate(c, moveToPids = false)
                    "Pasar a mis PIDs" -> editCandidate(c, moveToPids = true)
                    "Usar para el testigo de PRESIÓN DE ACEITE" -> if (bit != null) useCandidateForOil(c, bit)
                    "Quitar de valores detectados" -> saveCandidates(candidates - c)
                }
            }
            .show()
    }

    /** Nombre, fórmula y unidad; opcionalmente lo pasa a los PIDs personalizados. */
    private fun editCandidate(c: CustomPid, moveToPids: Boolean) {
        val name = EditText(this).apply {
            hint = "Nombre (ej. Manocontacto aceite)"
            setText(if (c.name == "Candidato") "" else c.name)
            isSingleLine = true
        }
        val formula = EditText(this).apply {
            hint = "Fórmula"
            setText(c.formula)
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
        }
        val unit = EditText(this).apply {
            hint = "Unidad (opcional)"
            setText(c.unit)
            isSingleLine = true
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(makeText("${c.header} · ${c.command}", 13f, 0xFFAAAAAA.toInt()).apply { gravity = Gravity.START })
            addView(name)
            addView(formula)
            addView(unit)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(if (moveToPids) "Pasar a mis PIDs" else "Ponerle nombre")
            .setView(box)
            .setPositiveButton("Guardar", null)
            .setNegativeButton("Cancelar", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val updated = c.copy(
                    name = name.text.toString().trim().ifEmpty { "Candidato" },
                    formula = formula.text.toString().trim().uppercase(),
                    unit = unit.text.toString().trim()
                )
                val error = updated.validate()
                if (error != null) {
                    toast(error)
                    return@setOnClickListener
                }
                if (moveToPids) {
                    if (customPids.none { it.header == updated.header && it.command == updated.command && it.formula == updated.formula }) {
                        customPids = customPids + updated
                        CustomPidStore.save(this, customPids)
                    }
                    saveCandidates(candidates - c)
                    toast("«${updated.name}» añadido a tus PIDs")
                } else {
                    saveCandidates(candidates.map { if (it == c) updated else it })
                }
                dialog.dismiss()
            }
        }
        dialog.show()
    }

    /** El usuario indica qué valor del bit significa "sin presión" (el del motor parado). */
    private fun useCandidateForOil(c: CustomPid, bit: Pair<Int, Int>) {
        val (byteIndex, bitNumber) = bit
        val mask = 1 shl bitNumber
        val current = synchronized(candidateValues) { candidateValues[CandidateStore.key(c)] }
        val hint = current?.let { "\n\nAhora mismo vale ${it.toInt()}." } ?: ""
        AlertDialog.Builder(this)
            .setTitle("Testigo de presión de aceite")
            .setMessage("¿Qué valor indica SIN presión? Es el que tiene con el contacto puesto y el motor parado.$hint")
            .setItems(arrayOf("Sin presión = 1", "Sin presión = 0")) { _, which ->
                val src = LampSource(c.command, byteIndex, mask, if (which == 0) mask else 0)
                src.save(prefs, "oil_pressure")
                oilPressureSource = src
                if (oilSensorType == OilSensorType.PRESSURE) {
                    oilSensorType = OilSensorType.SWITCH
                    prefs.edit().putString("oil_sensor_type", oilSensorType.name).apply()
                }
                lampStates.remove(lampOilPressure)
                buildGrid()
                toast("Testigo de presión configurado con ${c.command} bit $bitNumber")
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    // ---------------------------------------------------------------- Datos que el coche no da

    private fun pidId(c: CustomPid) = c.header + c.command

    private fun isUnsupported(c: CustomPid) = pidId(c) in unsupported

    /**
     * PID estándar que repiten un dato de marca ya presente: en el Insignia el 017C (entrada del FAP)
     * es la misma sonda que el 22303A (temperatura de escape), comprobado el 22/12/2026.
     * Solo se muestra el estándar si el de marca no responde (otros coches).
     */
    private fun duplicatedStd(key: String) = key == "dpf_temp" &&
        customPids.any { it.command == "22303A" && !isUnsupported(it) && !hiddenByVehicle(it) }

    /**
     * Cuenta los N/D de cada PID. Solo cuenta si en esa vuelta el coche sí respondió a otros datos
     * (así no se oculta la casilla entera al quitar el contacto). Tras [ND_TO_HIDE] seguidos se oculta.
     */
    private fun trackUnsupported(noData: List<CustomPid>, readings: Map<String, Double>) {
        if (readings.isEmpty()) return
        for (cmd in readings.keys) customPids.filter { it.command == cmd }.forEach { ndCounts.remove(pidId(it)) }
        val newlyHidden = mutableListOf<CustomPid>()
        for (c in noData) {
            val n = (ndCounts[pidId(c)] ?: 0) + 1
            ndCounts[pidId(c)] = n
            if (n >= ND_TO_HIDE) newlyHidden.add(c)
        }
        if (newlyHidden.isEmpty()) return
        unsupported = unsupported + newlyHidden.map { pidId(it) }
        prefs.edit().putStringSet(KEY_UNSUPPORTED, HashSet(unsupported)).apply()
        runOnUiThread {
            buildGrid()
            toast("Ocultados ${newlyHidden.size} datos que tu coche no da (Más ⋮ para verlos)")
        }
    }

    /**
     * Un PID estándar que da «sin dato» [STD_ND_HIDE] veces seguidas y durante al menos [STD_ND_MS]
     * no lo tiene este coche: se oculta su casilla (se recupera con «Mostrar datos ocultos»).
     * Solo cuenta con el motor en marcha: sin contacto la centralita sigue contestando un rato con
     * valores sin sentido (Insignia, 30/12/2026: −40 °C, 277 g/s de aire, acelerador al 100 %) y con
     * el contacto recién dado manda 0 (−40 °C) unos segundos antes de la lectura buena (luego 6 °C).
     */
    private fun countStdNoData(key: String, v: Double?, rpm: Double?) {
        if (v != null) {
            stdNd.remove(key)
            stdNdSince.remove(key)
            return
        }
        // El coche dice que no lo tiene (0100/0120/…): cuenta aunque el motor no esté en marcha
        // (los eléctricos, como el BYD, nunca dan RPM) y se oculta también si es de las fijas
        val notAnnounced = stdNotAnnounced(key)
        if (!notAnnounced && (rpm == null || rpm < 400)) {
            stdNdSince.remove(key)   // motor parado: no cuenta, y se empieza de cero al arrancar
            stdNd.remove(key)
            return
        }
        val now = System.currentTimeMillis()
        val since = stdNdSince.getOrPut(key) { now }
        val n = (stdNd[key] ?: 0) + 1
        stdNd[key] = n
        if (n < STD_ND_HIDE || now - since < STD_ND_MS || (key in ALWAYS_SHOWN_STD && !notAnnounced)) return
        stdNd.remove(key)
        stdNdSince.remove(key)
        stdHidden = stdHidden + key
        prefs.edit().putStringSet(KEY_STD_HIDDEN, HashSet(stdHidden)).apply()
        Stats.track("pid_estandar_oculto", mapOf("pid" to key))
        runOnUiThread { buildGrid() }
    }

    /** PID estándar (modo 01) que el coche dice tener, según 0100/0120/0140…; null = no se sabe. */
    @Volatile private var stdAnnounced: Set<Int>? = null

    /** Lee qué PID estándar dice tener el coche (cada bloque indica si hay otro detrás). */
    private fun readStdSupport(conn: ObdConnection) {
        val found = HashSet<Int>()
        var base = 0
        while (base <= 0xA0) {
            val b = try { conn.query(STD_HEADER, String.format("01%02X", base), 3000) } catch (e: Exception) { null }
            if (b == null || b.size < 4) break
            for (i in 0 until 32) if ((b[i / 8] shr (7 - i % 8)) and 1 == 1) found += base + 1 + i
            if (base + 0x20 !in found) break
            base += 0x20
        }
        stdAnnounced = if (base == 0 && found.isEmpty()) null else found
    }

    private fun stdNotAnnounced(key: String): Boolean {
        val known = stdAnnounced ?: return false
        val cmd = StandardPids.ALL.firstOrNull { it.key == key }?.command ?: return false
        if (!cmd.startsWith("01") || cmd.length != 4) return false
        val pid = cmd.substring(2).toIntOrNull(16) ?: return false
        return pid !in known
    }

    private fun resetUnsupported() {
        unsupported = emptySet()
        ndCounts.clear()
        stdHidden = emptySet()
        stdNd.clear()
        stdNdSince.clear()
        prefs.edit().remove(KEY_UNSUPPORTED).remove(KEY_STD_HIDDEN).apply()
        buildGrid()
        toast("Se vuelven a mostrar todos los datos")
    }

    // ---------------------------------------------------------------- Posición de las casillas

    private fun defaultHome(key: String, custom: CustomPid?): String = when {
        custom != null -> customHome(custom)
        key == KEY_VOLT -> SCREEN_BAT
        else -> SCREEN_OTHER
    }

    /** Sección de fábrica de cada PID personalizado. */
    /** Sección de origen de los PID estándar: los del par y similares van a «Motor» (lista). */
    private fun stdHome(key: String) = when (key) {
        in ENGINE_STD_KEYS -> SCREEN_ENGINE
        in FAP_STD_KEYS -> SCREEN_FAP
        else -> SCREEN_OTHER
    }

    private fun customHome(c: CustomPid): String = when {
        c.source == ObdbProfile.SOURCE -> SCREEN_MAKE
        CustomPidStore.isEv(c) -> SCREEN_EV
        c.command in FAP_COMMANDS -> SCREEN_FAP
        c.command in ENGINE_COMMANDS && c.header == "7E0" -> SCREEN_ENGINE
        c.header == "241" -> SCREEN_BAT
        c.header == "243" -> SCREEN_ABS
        else -> SCREEN_OTHER
    }

    private fun loadPlacements(): Map<String, String> =
        prefs.all.filterKeys { it.startsWith(PLACE_PREFIX) }
            .mapNotNull { (k, v) -> (v as? String)?.let { k.removePrefix(PLACE_PREFIX) to it } }
            .toMap()

    /** Sección de cada casilla: la que eligió el usuario o la de fábrica (lo antiguo de «principal» o «Ver más» se ignora). */
    private fun homeOf(key: String, default: String): String =
        placements[blockKey(key)]?.takeIf { it in SECTIONS } ?: default

    /** Las casillas de las ruedas se colocan, fijan y quitan como un único bloque. */
    private fun blockKey(key: String): String =
        if (customPids.any { it.key == key && it.command in WHEEL_ORDER }) KEY_WHEELS else key

    /** Casillas marcadas para la principal (orden guardado). Si nunca se tocó, las de fábrica. */
    private fun loadPinned(): List<String> {
        val saved = prefs.getString(KEY_PINNED, null)
        if (saved != null) return saved.split('\n').filter { it.isNotBlank() }
        val byCommand = DEFAULT_PIN_COMMANDS.mapNotNull { cmd -> customPids.firstOrNull { it.command == cmd }?.key }
        // Saturación FAP, km desde regeneración, batería, refrigerante, aire de admisión, combustible,
        // temperatura exterior (caja CANbus) y temperatura de escape
        // En los eléctricos (estas no salen en los demás): carga, corriente, temperatura y capacidad de la batería
        val ev = EV_PIN_COMMANDS.mapNotNull { cmd -> customPids.firstOrNull { it.command == cmd && CustomPidStore.isEv(it) }?.key }
        return ev + listOf(byCommand.getOrNull(0), byCommand.getOrNull(1), KEY_VOLT, "coolant", "intake", "fuel",
            "car_temp", byCommand.getOrNull(2)).filterNotNull()
    }

    // ---------------------------------------------------------------- Ordenar arrastrando

    /** Modo ordenar: mantener pulsada una casilla la levanta para arrastrarla. */
    private var reorderMode = false
    /** Orden de las casillas de la pestaña que se está viendo */
    private var currentOrder: List<String> = emptyList()

    private fun startTileDrag(key: String, view: View) {
        view.startDragAndDrop(null, View.DragShadowBuilder(view), key, 0)
        view.alpha = 0.3f
    }

    private fun enableTileDrop(key: String, view: View) {
        view.setOnDragListener { v, e ->
            when (e.action) {
                android.view.DragEvent.ACTION_DRAG_ENTERED -> { if (e.localState != key) v.scaleX = 0.92f; v.scaleY = v.scaleX }
                android.view.DragEvent.ACTION_DRAG_EXITED -> { v.scaleX = 1f; v.scaleY = 1f }
                android.view.DragEvent.ACTION_DROP -> {
                    v.scaleX = 1f; v.scaleY = 1f
                    val dragged = e.localState as? String
                    if (dragged != null && dragged != key) moveInOrder(dragged, key)
                }
                android.view.DragEvent.ACTION_DRAG_ENDED -> { v.alpha = 1f; v.scaleX = 1f; v.scaleY = 1f }
            }
            true
        }
    }

    /** Coloca [dragged] en el sitio de [target] y guarda el orden de la pestaña. */
    private fun moveInOrder(dragged: String, target: String) {
        val order = currentOrder.toMutableList()
        val to = order.indexOf(target)
        if (!order.remove(dragged) || to < 0) return
        order.add(to.coerceAtMost(order.size), dragged)
        if (currentScreen == SCREEN_MAIN) savePinned(order + (pinned - order.toSet()))
        else prefs.edit().putString(KEY_ORDER_PREFIX + currentScreen, order.joinToString("\n")).apply()
        grid.post { buildGrid() }
    }

    private fun savePinned(list: List<String>) {
        pinned = list
        prefs.edit().putString(KEY_PINNED, list.joinToString("\n")).apply()
    }

    /** Se pide al coche si está a la vista (en su sección o marcada en la principal). */
    private fun isVisible(key: String, home: String) =
        !inBackground && (currentScreen == homeOf(key, home) || (currentScreen == SCREEN_MAIN && blockKey(key) in pinned))

    /** Vigilancia en segundo plano: activada por defecto en las pantallas de coche */
    private fun backgroundWatchEnabled() = prefs.getBoolean(KEY_BG_WATCH, looksLikeHeadUnit())

    private fun moveTile(key: String, section: String) {
        prefs.edit().putString(PLACE_PREFIX + key, section).apply()
        placements = placements + (key to section)
        buildGrid()
        toast("Movido a «${screenName(section)}»")
    }

    /** Pulsación larga: mostrar/quitar de la principal, cambiar de sección o borrar. */
    private fun showTileMenu(key: String, label: String, default: String, custom: CustomPid?) {
        val home = homeOf(key, default)
        val isPinned = key in pinned
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        actions.add(
            if (isPinned) "Quitar de Principal" to {
                savePinned(pinned - key)
                buildGrid()
            } else "Mostrar en Principal" to {
                savePinned(pinned + key)
                buildGrid()
                toast("Añadido a la Principal")
            }
        )
        actions.add("Ordenar casillas (arrastrar)" to {
            reorderMode = true
            buildGrid()
            toast("Mantén pulsada una casilla y arrástrala a su nuevo sitio")
        })
        for (sec in SECTIONS.filter { it != home }) actions.add("Mover a «${screenName(sec)}»" to { moveTile(key, sec) })
        if (custom != null) actions.add("Borrar" to { confirmDelete(custom) })
        AlertDialog.Builder(this)
            .setTitle(label)
            .setItems(actions.map { it.first }.toTypedArray()) { _, which -> actions[which].second() }
            .show()
    }

    private fun addFullWidthButton(label: String, onClick: () -> Unit) {
        val button = Button(this).apply {
            text = label
            setOnClickListener { onClick() }
        }
        val lp = GridLayout.LayoutParams(
            GridLayout.spec(GridLayout.UNDEFINED),
            GridLayout.spec(GridLayout.UNDEFINED, grid.columnCount, 1f)
        ).apply {
            width = 0
            height = ViewGroup.LayoutParams.WRAP_CONTENT
            val m = dp(6)
            setMargins(m, m, m, m)
        }
        grid.addView(button, lp)
    }

    private fun addTile(
        key: String,
        label: String,
        unit: String,
        custom: CustomPid?,
        listRow: Boolean = false,
        onLongPress: (() -> Unit)? = null   // último: así se puede pasar como lambda final
    ) {
        val tile = Tile(label, unit, values[key] ?: "--", custom != null)
        if (listRow) tile.asListRow()
        tile.valueView.setTextColor(colors[key] ?: Color.WHITE)
        if (key == "car_temp") tile.largeWithUnitBeside()
        if (key == "coolant") tile.unitBeside()   // refrigerante: unidad a la derecha y consejos más grandes
        if (key == KEY_SUN) tile.valueView.textSize = 30f   // dos horas en la misma línea
        tile.root.setOnLongClickListener {
            when {
                reorderMode && onLongPress == null -> startTileDrag(key, tile.root)
                onLongPress != null -> onLongPress()
                else -> showTileMenu(key, label, defaultHome(key, custom), custom)
            }
            true
        }
        if (reorderMode && onLongPress == null) enableTileDrop(key, tile.root)
        val lp = GridLayout.LayoutParams(
            // FILL: las casillas de una misma fila crecen hasta la altura de la más alta
            GridLayout.spec(GridLayout.UNDEFINED, GridLayout.FILL),
            GridLayout.spec(GridLayout.UNDEFINED, 1f)
        ).apply {
            width = 0
            height = ViewGroup.LayoutParams.WRAP_CONTENT
            val m = dp(6)
            setMargins(m, m, m, m)
        }
        if (listRow) {
            // Fila de lista: ocupa el ancho entero y sin relojes
            grid.addView(tile.root, GridLayout.LayoutParams(
                GridLayout.spec(GridLayout.UNDEFINED),
                GridLayout.spec(GridLayout.UNDEFINED, grid.columnCount, 1f)
            ).apply {
                width = 0
                height = ViewGroup.LayoutParams.WRAP_CONTENT
                setMargins(dp(6), 0, dp(6), 0)
            })
            tiles[key] = tile
            return
        }
        if (key == "rpm") {
            tile.root.foreground = rpmGauge
            rpmTileRed = false
        }
        if (key == "coolant") tile.root.foreground = coolantGauge
        gaugeSpec(key, custom?.command)?.let {
            tile.root.foreground = gauges.getOrPut(key) { RpmGaugeDrawable(resources.displayMetrics.density) }
        }
        grid.addView(tile.root, lp)
        tiles[key] = tile
        applyTileBackground(key, tile)
        hints[key]?.let { setHintView(tile, it) }
    }

    /**
     * Bloque de las 4 ruedas con la forma del coche visto desde arriba:
     * delanteras arriba (izquierda / derecha) y traseras abajo. Ocupa la fila entera.
     */
    private fun addWheelsBlock() {
        val block = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
            background = GradientDrawable().apply {
                setColor(0xFF1B2A3A.toInt())
                cornerRadius = dp(14).toFloat()
            }
            addView(makeText("Velocidad de las ruedas · km/h", TITLE_SIZE, 0xFFFF9800.toInt()))
        }
        fun row(left: String, right: String, label: String) = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(wheelCell(left), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(makeText(label, 22f, 0xFF777777.toInt()), LinearLayout.LayoutParams(dp(70), ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(wheelCell(right), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        block.addView(row("224051", "224052", "▲"))
        block.addView(row("224053", "224054", "🚗"))
        block.setOnLongClickListener {
            showTileMenu(KEY_WHEELS, "Velocidad de las ruedas", SCREEN_ABS, null)
            true
        }
        val lp = GridLayout.LayoutParams(
            GridLayout.spec(GridLayout.UNDEFINED),
            GridLayout.spec(GridLayout.UNDEFINED, grid.columnCount, 1f)
        ).apply {
            width = 0
            height = ViewGroup.LayoutParams.WRAP_CONTENT
            val m = dp(6)
            setMargins(m, m, m, m)
        }
        grid.addView(block, lp)
    }

    /** Una rueda dentro del bloque: se registra como casilla normal para que le lleguen los valores. */
    private fun wheelCell(command: String): View {
        val c = customPids.firstOrNull { it.command == command } ?: return View(this)
        val tile = Tile(c.name, "", values[c.key] ?: "--", true)
        tile.valueView.textSize = 34f
        tile.valueView.setTextColor(colors[c.key] ?: Color.WHITE)
        tile.root.background = null
        tile.root.setPadding(dp(4), dp(6), dp(4), dp(6))
        tiles[c.key] = tile
        return tile.root
    }

    private inner class Tile(label: String, unit: String, initial: String, isCustom: Boolean) {
        /** Texto pequeño bajo la unidad (consejos según el valor) */
        val hintView: TextView = TextView(this@MainActivity).apply {
            textSize = 12f
            setTextColor(0xFFFFD54F.toInt())
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        val valueView: TextView = TextView(this@MainActivity).apply {
            text = initial
            textSize = 44f
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }
        val root: LinearLayout = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(12), dp(8), dp(12))
            background = GradientDrawable().apply {
                setColor(if (isCustom) 0xFF1B2A3A.toInt() else 0xFF1E1E1E.toInt())
                cornerRadius = dp(14).toFloat()
            }
            addView(makeText(label, TITLE_SIZE, 0xFFFF9800.toInt()))
            addView(valueView)
            addView(makeText(unit, 14f, 0xFFAAAAAA.toInt()))
            addView(hintView)
        }
        private val unitView get() = root.getChildAt(2) as TextView

        /** Formato lista: nombre a la izquierda, valor y unidad a la derecha, con una raya debajo. */
        fun asListRow() {
            // Como una tabla: sin recuadro, fila baja y una raya fina azul debajo
            root.orientation = LinearLayout.HORIZONTAL
            root.gravity = Gravity.CENTER_VERTICAL
            root.minimumHeight = 0
            root.background = android.graphics.drawable.InsetDrawable(
                GradientDrawable().apply {
                    setColor(Color.TRANSPARENT)
                    setStroke(dp(1), 0xFF1E88E5.toInt())
                }, -dp(2), -dp(2), -dp(2), 0
            )
            // El margen interior va DESPUÉS del fondo: el fondo lo cambiaba y cortaba la primera letra
            root.setPadding(dp(14), dp(4), dp(10), dp(4))
            (root.getChildAt(0) as TextView).apply {
                textSize = 16f
                setTextColor(0xFF64B5F6.toInt())
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            // Valor y unidad solo con el ancho que necesitan (heredaban el ancho entero y tapaban el título)
            valueView.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            unitView.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            valueView.textSize = 20f
            valueView.gravity = Gravity.END or Gravity.CENTER_VERTICAL
            unitView.apply {
                textSize = 13f
                setPadding(dp(4), 0, 0, 0)
                minWidth = dp(40)
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
            }
            hintView.visibility = View.GONE
        }

        var bigText = false
            private set

        /** Consejos de texto más grandes y valor reducido mientras se muestran (refrigerante). */
        var bigAdvice = false
            private set
        var normalValueSize = 0f

        /** Unidad a la derecha del valor, sin agrandar nada. */
        fun unitBeside() {
            bigAdvice = true
            normalValueSize = valueView.textSize / (resources.displayMetrics.density * resources.configuration.fontScale)
            moveUnitBeside(unitView)
        }

        /** Letra más grande y la unidad a la derecha del valor (temperatura exterior). */
        fun largeWithUnitBeside() {
            bigText = true
            val unit = unitView
            unit.textSize = 22f
            unit.setTextColor(0xFFDDDDDD.toInt())
            hintView.textSize = 36f
            moveUnitBeside(unit)
        }

        private fun moveUnitBeside(unit: TextView) {
            root.removeView(valueView)
            root.removeView(unit)
            val row = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                // El valor ocupaba el ancho completo y empujaba la unidad fuera de la casilla
                addView(valueView, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ))
                addView(unit, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { leftMargin = dp(6) })
            }
            root.addView(row, 1)
        }
    }

    private fun makeText(t: String, size: Float, color: Int) = TextView(this).apply {
        text = t
        textSize = size
        setTextColor(color)
        gravity = Gravity.CENTER
    }

    /** Pone (o quita, con null) el texto pequeño de una casilla. */
    private fun showHint(key: String, hint: String?) = runOnUiThread {
        if (hint == null) hints.remove(key) else hints[key] = hint
        tiles[key]?.let { setHintView(it, hint) }
    }

    private fun setHintView(tile: Tile, hint: String?) {
        tile.hintView.text = hint ?: ""
        // Un emoji solo se ve grande; los consejos de texto, en pequeño
        val textHint = hint != null && hint.length > 4
        tile.hintView.textSize = if (!textHint) (if (tile.bigText) 36f else 30f) else if (tile.bigAdvice) 18f else 12f
        tile.hintView.visibility = if (hint == null) View.GONE else View.VISIBLE
        // Refrigerante: mientras sale el consejo, los grados se ven al 60 % para dejarle sitio
        if (tile.bigAdvice && tile.normalValueSize > 0f) {
            tile.valueView.textSize = if (textHint) tile.normalValueSize * 0.6f else tile.normalValueSize
        }
    }

    /** Fondo especial de una casilla (null = el normal). Se conserva al cambiar de pestaña. */
    private fun setTileBackground(key: String, color: Int?) = runOnUiThread {
        if (tileBackgrounds[key] == color) return@runOnUiThread
        if (color == null) tileBackgrounds.remove(key) else tileBackgrounds[key] = color
        tiles[key]?.let { applyTileBackground(key, it) }
    }

    private fun applyTileBackground(key: String, tile: Tile) {
        val c = tileBackgrounds[key] ?: return
        tile.root.background = GradientDrawable().apply {
            setColor(c)
            cornerRadius = dp(14).toFloat()
        }
    }

    // ---------------------------------------------------------------- Temperatura exterior

    /** Color del número: azul ≤ 14 °C, naranja suave ≤ 26, naranja fuerte ≤ 32, rojo por encima. */
    private fun outsideColor(t: Double): Int = when {
        t <= 14 -> COLOR_BLUE
        t <= 26 -> 0xFFFFB74D.toInt()
        t <= 32 -> 0xFFFF6D00.toInt()
        else -> COLOR_RED
    }

    /** Dibujo según la temperatura exterior. */
    private fun outsideIcon(t: Double): String = when {
        t <= 3 -> "☃️"
        t < 8.5 -> "🥶"
        t < 17.5 -> "🧥"
        t < 24.5 -> "👕"
        t <= 35 -> "🩳"
        else -> "🥵"
    }

    /** Dibujo, fondo rojo con helada y avisos (con pitido) por frío o calor extremo. */
    private fun updateOutsideTemp(t: Double?) {
        if (t == null) {
            showHint("car_temp", null)
            setTileBackground("car_temp", null)
            return
        }
        showHint("car_temp", outsideIcon(t))
        setTileBackground("car_temp", if (t <= 3) 0xFFB71C1C.toInt() else null)

        // Pitido al entrar en zona de helada (< 3 °C) o de calor (> 36 °C); se rearma al salir con margen
        if (t < 3 && !outsideColdBeeped) {
            outsideColdBeeped = true
            beep()
            popup("☃️", "${"%.1f".format(t)} °C fuera", "Posible hielo en la carretera · conduce con cuidado", 0xFFB71C1C.toInt())
        } else if (t >= 4) outsideColdBeeped = false
        if (t > 36 && !outsideHotBeeped) {
            outsideHotBeeped = true
            beep()
            popup("🥵", "${t.toInt()} °C fuera", "Mucho calor · vigila la temperatura del motor", COLOR_ORANGE)
        } else if (t <= 35) outsideHotBeeped = false

        // Más de 40 °C: aviso de conducción suave
        val heat = if (t > 40) "🥵 ${t.toInt()} °C fuera · conduce suave, el motor y el turbo sufren con tanto calor" else null
        if (heat != heatAlert) {
            if (heat != null && heatAlert == null) {
                beep()
                notifyUser("Temperatura exterior muy alta", "Hace ${t.toInt()} °C. Conduce suave y vigila la temperatura del motor.")
                popup("🥵", "Hace ${t.toInt()} °C fuera", "Conduce suave: el motor y el turbo sufren con tanto calor", COLOR_ORANGE)
            }
            heatAlert = if (heat == null && t > 39) heatAlert else heat   // margen para que no parpadee
            updateBanner(lastBannerActive, lastBannerSoot)
        }
    }

    /**
     * Frenos: si una rueda marca 0 (o casi) mientras las otras tres van a más de 15 km/h durante
     * 5 lecturas seguidas, avisa (con pitido) de posible fallo de ese sensor ABS o de su cableado.
     */
    private fun checkWheelSensors(readings: Map<String, Double>) {
        val cmds = listOf("224051", "224052", "224053", "224054")
        val names = listOf("delantera izquierda", "delantera derecha", "trasera izquierda", "trasera derecha")
        val v = cmds.map { readings[it] }
        if (v.any { it == null }) return   // solo cuando se están leyendo las 4 ruedas (pestaña Frenos)
        val speeds = v.map { it!! }
        for (i in 0 until 4) {
            val others = speeds.filterIndexed { j, _ -> j != i }
            val suspicious = others.all { it > 15 } && speeds[i] < others.average() * 0.2
            wheelSuspect[i] = if (suspicious) wheelSuspect[i] + 1 else 0
            if (wheelSuspect[i] == 5 && i !in wheelWarned) {
                wheelWarned.add(i)
                beep()
                val msg = "Posible fallo del sensor ABS de la rueda ${names[i]} o de su cableado: marca ${speeds[i].toInt()} km/h y las otras ${others.average().toInt()} km/h"
                notifyUser("Fallo en sensor de rueda", msg)
                popup("🛞", "Fallo en sensor de rueda", "Rueda ${names[i]}: revisa el sensor ABS o su cableado", COLOR_RED)
                Stats.track("aviso_sensor_rueda", mapOf("rueda" to names[i]))
                runOnUiThread {
                    AlertDialog.Builder(this)
                        .setTitle("⚠ Sensor de rueda")
                        .setMessage(msg)
                        .setPositiveButton("OK", null)
                        .show()
                }
            }
        }
    }

    /** Antes de desactivar la vigilancia en segundo plano, explica qué se deja de vigilar. */
    private fun confirmDisableBackgroundWatch() {
        AlertDialog.Builder(this)
            .setTitle("¿Desactivar la vigilancia en segundo plano?")
            .setMessage(
                "Si la desactivas, cuando uses otra app (navegador, música…) nando_OBD2 dejará de leer el coche " +
                    "y Android podrá cerrarla en cualquier momento. Mientras no esté a la vista NO recibirás:\n\n" +
                    "🛢️ Avisos de presión y nivel de aceite\n" +
                    "🌡️ Aviso de posible avería del termostato\n" +
                    "🛞 Avisos de posible pinchazo o baja presión de una rueda\n" +
                    "🔥 Avisos de regeneración del FAP (inicio, fin o interrupción)\n" +
                    "☃️ Aviso de temperatura exterior baja (posible hielo, menos de 3 °C)\n" +
                    "🥵 Avisos de calor exterior (más de 36 °C y conducción suave por encima de 40 °C)\n" +
                    "🥶 Mensajes de calentamiento del motor (frío, templando, temperatura óptima)\n" +
                    "🔔 Pitidos y ventanas flotantes de todos esos avisos\n" +
                    "🚗 Aviso para empezar a vigilar al encender la pantalla del coche\n\n" +
                    "Con la app abierta en pantalla todo sigue funcionando igual. Puedes volver a activarla en Más ⋮."
            )
            .setPositiveButton("Desactivar") { _, _ ->
                prefs.edit().putBoolean(KEY_BG_WATCH, false).apply()
                MonitorService.stop(this)
                toast("Vigilancia en segundo plano desactivada")
            }
            .setNegativeButton("Mantener activada", null)
            .show()
    }

    /** Ventana flotante si la app está minimizada (y se tiene el permiso). */
    private fun popup(icon: String, title: String, text: String, color: Int) {
        if (inBackground) Popup.show(this, icon, title, text, color)
    }

    /**
     * Pide una vez el permiso «Mostrar sobre otras apps» para los avisos flotantes
     * (solo si la vigilancia en segundo plano está activada).
     */
    private fun askOverlayPermissionOnce() {
        if (!backgroundWatchEnabled() || Popup.canShow(this) || prefs.getBoolean("overlay_asked", false)) return
        prefs.edit().putBoolean("overlay_asked", true).apply()
        AlertDialog.Builder(this)
            .setTitle("Avisos flotantes")
            .setMessage(
                "Para que los avisos (aceite, termostato, temperatura exterior…) aparezcan encima del navegador " +
                    "o de la música cuando nando_OBD2 está minimizada, activa «Mostrar sobre otras apps» en la siguiente pantalla."
            )
            .setPositiveButton("Activar") { _, _ ->
                try {
                    startActivity(
                        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                    )
                } catch (e: Exception) {
                    toast("Actívalo en Ajustes → Aplicaciones → nando_OBD2 → Mostrar sobre otras apps")
                }
            }
            .setNegativeButton("Ahora no", null)
            .show()
    }

    /**
     * Mensajes divertidos mientras el motor se calienta (solo con la app minimizada):
     * frío → templando → temperatura óptima. Cada uno una vez por viaje.
     */
    private fun coolantStageMessage(t: Double) {
        val stage = when {
            t < 50 -> 0
            t < 70 -> 1
            else -> 2
        }
        // Solo se anuncia con la app minimizada; cada etapa una vez por viaje.
        // Al minimizar se anuncia la etapa actual aunque ya se hubiera visto en pantalla.
        if (!inBackground || stage <= coolantStage) return
        val first = coolantStage < 0
        coolantStage = stage
        val (title, text) = TempMessages.popup(stage, t.toInt())
        when (stage) {
            0 -> popup("🥶", title, text, COLOR_BLUE_DARK)
            1 -> popup("😌", title, text, 0xFFE65100.toInt())
            2 -> if (!first || t < 85) popup("😎", title, text, 0xFF2E7D32.toInt())
        }
    }

    // ---------------------------------------------------------------- Control de pinchazos

    private val TIRE_FORMULAS = mapOf(
        "224051" to "A/1.5", "224052" to "A/1.5", "224053" to "A/1.5", "224054" to "A/1.5",
        "224031" to "(A*256+B-{A:7}*65536)*0.022", "224075" to "{A:7}"
    )

    /** Lee un dato del módulo de frenos con la fórmula del PID (o la de fábrica). */
    private fun readBrakeModule(conn: ObdConnection, command: String): Double? {
        val pid = customPids.firstOrNull { it.command == command }
        val formula = pid?.formula ?: TIRE_FORMULAS[command] ?: return null
        return try {
            conn.query(pid?.header ?: "243", command)?.let { Formula(formula).eval(it) }
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Si la pestaña Frenos está a la vista se usan sus lecturas; si no, cada 5 minutos se abre
     * una ventana de 60 s en la que se leen las ruedas, el volante y el freno para comprobarlo.
     * Durante la calibración se lee siempre.
     */
    /**
     * Estadísticas del FAP: una vez al día por instalación se envían los km medios entre regeneraciones,
     * la duración media y los km desde el cambio del filtro. Si esos datos no están en pantalla, se leen aparte.
     */
    private fun fapStatsTick(conn: ObdConnection, readings: Map<String, Double>) {
        if (Stats.consent() != true) return
        val today = (System.currentTimeMillis() / 86_400_000L).toInt()
        if (prefs.getInt(KEY_FAP_STATS_DAY, -1) == today) return
        fun read(cmd: String, formula: String): Double? = readings[cmd] ?: try {
            conn.query("7E0", cmd)?.let { Formula(formula).eval(it) }
        } catch (e: Exception) {
            null
        }
        val km = read("223278", "A*65536+B*256+C") ?: return
        if (km <= 0 || km > 5000) return   // dato raro o la ECU aún no tiene media
        val props = mutableMapOf<String, Any>("km_medios" to Math.round(km).toInt())
        read("22327A", "A*256+B")?.takeIf { it in 1.0..7200.0 }?.let { props["duracion_media_s"] = it.toInt() }
        read("223276", "A*65536+B*256+C")?.takeIf { it in 0.0..1_000_000.0 }?.let { props["km_fap"] = (Math.round(it / 1000.0) * 1000).toInt() }
        Stats.track("fap_media_regeneracion", props)
        prefs.edit().putInt(KEY_FAP_STATS_DAY, today).apply()
    }

    private fun tireTick(conn: ObdConnection, readings: Map<String, Double>) {
        if (!gmCar) return   // usa las ruedas del ABS de Opel (módulo 243)
        if (!tire.enabled && !tire.calibrating) return
        val needed = TIRE_FORMULAS.keys
        val values = HashMap<String, Double>()
        for (k in needed) readings[k]?.let { values[k] = it }
        if (values.size < needed.size) {
            val now = System.currentTimeMillis()
            val inWindow = now - lastTireWindow < 60_000
            if (!tire.calibrating && !inWindow) {
                if (now - lastTireWindow < 5 * 60_000) return
                lastTireWindow = now
            }
            for (k in needed) if (k !in values) readBrakeModule(conn, k)?.let { values[k] = it }
        }
        val wheels = WHEEL_ORDER.map { values[it] ?: return }
        val wasCalibrating = tire.calibrating
        val suspect = tire.addSample(wheels, values["224031"], values["224075"]?.let { it >= 1 })
        runOnUiThread { tireStatusView?.text = tireStatusText() }
        if (wasCalibrating && !tire.calibrating && !inBackground) {
            // Sin pitidos ni ventanas: solo un mensaje breve si la app está a la vista
            runOnUiThread { toast("Control de pinchazos calibrado") }
        }
        if (suspect != null) {
            val name = TireMonitor.NAMES[suspect]
            val msg = "La rueda $name gira más rápido que las demás: puede tener poca presión o un pinchazo. Para en un lugar seguro y revísala."
            beep()
            notifyUser("Posible pinchazo", msg)
            popup("🛞", "Posible pinchazo: rueda $name", "Para en un lugar seguro y revisa la presión", COLOR_RED)
            // En el cuadro, líneas cortas y sin tildes
            val short = listOf("delantera izq", "delantera der", "trasera izq", "trasera der")[suspect]
            dicAlert("pinchazo", "ATENCION\r\nPosible pinchazo\r\n$short")
            Stats.track("aviso_pinchazo", mapOf("rueda" to name))
            runOnUiThread {
                AlertDialog.Builder(this)
                    .setTitle("⚠ Posible pinchazo")
                    .setMessage(msg)
                    .setPositiveButton("OK", null)
                    .show()
            }
        }
    }

    private fun tireStatusText(): String = when {
        tire.calibrating -> tire.status.ifBlank { "Calibrando… conduce en recta entre 40 y 140 km/h" }
        !tire.enabled -> "Control de pinchazos desactivado"
        tire.baseline == null -> "Sin calibrar: revisa la presión de las 4 ruedas y pulsa «Calibrar ruedas»"
        else -> tire.status.ifBlank {
            "Vigilando. Se comprueba cada 5 minutos (o siempre con esta pestaña abierta)."
        }
    }

    /** Panel del control de pinchazos en la pestaña Frenos. */
    private fun addTirePanel() {
        val status = makeText(tireStatusText(), 14f, 0xFFDDDDDD.toInt()).apply {
            setPadding(dp(12), dp(8), dp(12), dp(4))
        }
        tireStatusView = status
        val lp = GridLayout.LayoutParams(
            GridLayout.spec(GridLayout.UNDEFINED),
            GridLayout.spec(GridLayout.UNDEFINED, grid.columnCount, 1f)
        ).apply { width = 0 }
        grid.addView(makeText("Control de pinchazos", TITLE_SIZE, 0xFFFF9800.toInt()).apply {
            setPadding(dp(12), dp(14), dp(12), 0)
        }, GridLayout.LayoutParams(lp))
        grid.addView(status, lp)
        addFullWidthButton(if (tire.enabled) "Control de pinchazos: ACTIVADO" else "Control de pinchazos: desactivado") {
            if (tire.enabled) {
                tire.enabled = false
                buildGrid()
            } else {
                AlertDialog.Builder(this)
                    .setTitle("Control de pinchazos")
                    .setMessage(TireMonitor.EXPLANATION)
                    .setPositiveButton("Activar") { _, _ ->
                        tire.enabled = true
                        if (tire.baseline == null) askCalibration() else buildGrid()
                    }
                    .setNegativeButton("Cancelar", null)
                    .show()
            }
        }
        if (tire.enabled) addFullWidthButton(if (tire.calibrating) "Calibrando… (pulsa para reiniciar)" else "Calibrar ruedas") {
            askCalibration()
        }
        addFullWidthButton("¿Cómo funciona y qué limitaciones tiene?") {
            AlertDialog.Builder(this)
                .setTitle("Control de pinchazos")
                .setMessage(TireMonitor.EXPLANATION)
                .setPositiveButton("OK", null)
                .show()
        }
    }

    /** Botón de la principal para dar a conocer el control de pinchazos; desaparece al pulsarlo. */
    private fun addTirePromo() {
        addFullWidthButton("🛞 NUEVO: control de pinchazos · Toca para configurarlo") {
            prefs.edit().putBoolean(KEY_TIRE_PROMO, true).apply()
            buildGrid()
            AlertDialog.Builder(this)
                .setTitle("🛞 Control de pinchazos")
                .setMessage(TireMonitor.EXPLANATION + "\n\nPuedes activarlo o calibrarlo cuando quieras en la pestaña Frenos.")
                .setPositiveButton("Activar y calibrar") { _, _ ->
                    tire.enabled = true
                    askCalibration()
                }
                .setNegativeButton("Ahora no", null)
                .show()
        }
    }

    private fun askCalibration() {
        AlertDialog.Builder(this)
            .setTitle("Calibrar ruedas")
            .setMessage(
                "1. Comprueba y ajusta la presión de las 4 ruedas a la recomendada (en frío).\n" +
                    "2. Pulsa «Empezar» y conduce con normalidad: la app aprende sola, sin molestarte, cuando circulas " +
                    "en recta entre 40 y 140 km/h. Necesita unos 5–8 minutos de conducción válida; si tus trayectos " +
                    "son cortos o con muchas curvas, se completa en los siguientes viajes.\n\n" +
                    "Hazlo también cada vez que cambies, rotes o infles los neumáticos."
            )
            .setPositiveButton("Empezar") { _, _ ->
                tire.startCalibration()
                buildGrid()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    /** Cada 2 meses desde la última calibración, una vez al día: recordar revisar la presión. */
    private fun checkTireReminder() {
        if (!tire.reminderDue()) return
        val text = "Han pasado más de 2 meses desde la última revisión. Comprueba la presión de los neumáticos " +
            "y vuelve a calibrar el control de pinchazos (pestaña Frenos)."
        if (inBackground) {
            popup("🛞", "Revisa la presión de los neumáticos", "Y vuelve a calibrar en la pestaña Frenos", COLOR_ORANGE)
            notifyUser("Revisa la presión de los neumáticos", text)
        } else {
            AlertDialog.Builder(this)
                .setTitle("🛞 Revisa la presión de los neumáticos")
                .setMessage(text)
                .setPositiveButton("Calibrar ahora") { _, _ -> askCalibration() }
                .setNegativeButton("Más tarde", null)
                .show()
        }
    }

    /** Aviso sonoro corto (tres pitidos). */
    private fun beep() {
        try {
            val tg = ToneGenerator(AudioManager.STREAM_MUSIC, 90)
            tg.startTone(ToneGenerator.TONE_PROP_BEEP2, 900)
            Handler(Looper.getMainLooper()).postDelayed({ tg.release() }, 1500)
        } catch (e: Exception) {
        }
    }

    /**
     * Cada 50.000 km: mensaje de celebración con música de «fase superada».
     * La primera lectura solo guarda dónde está el coche, para no celebrar al instalar la app.
     */
    private fun checkKmMilestone(km: Long) {
        if (km <= 0) return
        val milestone = km / KM_MILESTONE
        val saved = prefs.getLong(KEY_KM_MILESTONE, -1L)
        if (saved < 0 || milestone < saved) {
            prefs.edit().putLong(KEY_KM_MILESTONE, milestone).apply()
            return
        }
        if (milestone == saved) return
        prefs.edit().putLong(KEY_KM_MILESTONE, milestone).apply()
        val reached = milestone * KM_MILESTONE
        val text = String.format(Locale.forLanguageTag("es-ES"), "%,d", reached)
        val msg = KmCelebration.message(reached)
        Stats.track("km_hito", mapOf("km" to reached))
        KmCelebration.playLevelUp()
        dicAlert("km_hito", "Felicidades!\r\n$text km")
        runOnUiThread {
            if (inBackground) popup("🏆", "¡$text km!", msg, 0xFFFFC107.toInt())
            else AlertDialog.Builder(this)
                .setTitle("🏆 ¡$text km!")
                .setMessage(msg)
                .setPositiveButton("¡Vamos!", null)
                .show()
        }
    }

    /** Consejo según la temperatura del refrigerante. */
    private fun coolantHint(t: Double?): String? = TempMessages.hint(t)

    /**
     * Vigilancia del termostato: si el motor pasó de 80 °C y después se queda por debajo de 75 °C
     * (al menos [THERMO_DROP_MS]) con el motor en marcha, el termostato probablemente se queda abierto.
     * Se comprueba en cada lectura de la temperatura (antes solo cada 2 minutos y se escapaban bajadas
     * cortas: probado el 27/12/2026 bajando a 69 °C sin aviso). Si la casilla no está a la vista,
     * la temperatura se lee igualmente cada 2 minutos (30 s con la app minimizada).
     */
    private fun checkThermostat(temp: Double?, rpm: Double?) {
        if (temp == null) return
        if (temp > THERMO_HOT_C) thermoReached75 = true
        val running = rpm == null || rpm > 500
        val now = System.currentTimeMillis()
        if (!(thermoReached75 && temp < THERMO_DROP_C && running)) {
            thermoBelowSince = 0L
            return
        }
        if (thermoBelowSince == 0L) thermoBelowSince = now
        if (now - thermoBelowSince >= THERMO_DROP_MS && thermostatAlert == null) {
            val hot = THERMO_HOT_C.toInt()
            thermostatAlert = "⚠ Posible avería del termostato · el motor estaba a más de $hot °C y ha bajado a ${temp.toInt()} °C"
            beep()
            popup("🌡️", "Posible avería del termostato", "El motor estaba a más de $hot °C y ha bajado a ${temp.toInt()} °C", COLOR_RED)
            notifyUser("Posible avería del termostato", "El refrigerante pasó de $hot °C y ha bajado a ${temp.toInt()} °C con el motor en marcha. Revisa el termostato.")
            dicAlert("termostato", "Posible fallo\r\ndel termostato\r\nMotor a ${temp.toInt()} C")
            Stats.track("aviso_termostato", mapOf("temp" to temp.toInt()))
            updateBanner(lastBannerActive, lastBannerSoot)
        }
    }

    private fun show(key: String, text: String, color: Int = Color.WHITE) = runOnUiThread {
        values[key] = text
        colors[key] = color
        tiles[key]?.valueView?.let {
            it.text = text
            it.setTextColor(color)
        }
    }

    /** Colores de aviso de los datos estándar. */
    private fun colorFor(key: String, v: Double?): Int {
        if (v == null) return Color.WHITE
        return when (key) {
            // Refrigerante: frío < 70 °C, normal 70–99 °C, caliente ≥ 100 °C
            "coolant" -> when {
                v < 70 -> COLOR_BLUE
                v > 100 -> COLOR_RED
                v >= 96 -> COLOR_ORANGE
                else -> Color.WHITE
            }
            // Batería: < 12 V muy baja, < 13 V baja, > 14,5 V sobrecarga
            // Combustible: amarillo al 20 %, rojo (reserva) al 10 %
            "fuel" -> when {
                v <= 10 -> COLOR_RED
                v <= 20 -> RpmZones.YELLOW
                else -> Color.WHITE
            }
            KEY_VOLT -> when {
                v < 12.0 -> COLOR_RED
                v < 13.0 -> COLOR_ORANGE
                v > 14.5 -> COLOR_RED
                else -> Color.WHITE
            }
            else -> Color.WHITE
        }
    }

    /** Reloj (marco) de una casilla: escala y color según el valor. */
    private class GaugeSpec(val min: Double, val max: Double, val unit: String, val color: (Double) -> Int)

    private fun gaugeSpec(key: String, command: String?): GaugeSpec? = when {
        key == KEY_VOLT -> GaugeSpec(9.0, 15.0, "V · 9–15") { v ->
            if (v < 11.9 || v > 14.2) RpmZones.RED else RpmZones.GREEN
        }
        key == "fuel" -> GaugeSpec(0.0, 100.0, "% · 0–100") { v ->             // nivel de combustible
            when {
                v <= 10 -> RpmZones.RED
                v <= 20 -> RpmZones.YELLOW
                else -> RpmZones.GREEN
            }
        }
        command == "22303A" -> GaugeSpec(0.0, 700.0, "°C · 0–700") { v ->   // temperatura de escape
            when {
                v > 500 -> RpmZones.RED
                v > 450 -> RpmZones.YELLOW
                else -> RpmZones.GREEN
            }
        }
        command == "223275" -> GaugeSpec(0.0, 100.0, "% · 0–100") { v ->    // saturación FAP
            when {
                v >= 80 -> RpmZones.RED
                v >= 70 -> RpmZones.YELLOW
                else -> RpmZones.GREEN
            }
        }
        command == "224031" -> GaugeSpec(-500.0, 500.0, "° · ±500") { v ->   // ángulo del volante
            if (kotlin.math.abs(v) <= 90) RpmZones.GREEN else RpmZones.YELLOW
        }
        command == "223273" -> GaugeSpec(0.0, 20.0, "kPa · 0–20") { v ->    // presión diferencial FAP
            when {
                v >= 14 -> RpmZones.RED
                v >= 10 -> RpmZones.YELLOW
                else -> RpmZones.GREEN
            }
        }
        else -> null
    }

    private val gauges = mutableMapOf<String, RpmGaugeDrawable>()
    private var lastSaturation: Double? = null

    private fun updateGauge(key: String, command: String?, v: Double?) {
        val spec = gaugeSpec(key, command) ?: return
        runOnUiThread {
            val g = gauges[key] ?: return@runOnUiThread
            if (command == "224031") {
                // Volante: barra desde el centro de arriba hacia el lado del giro
                g.steeringMode = true
                g.steer = v?.toFloat() ?: 0f
                g.barColor = spec.color(v ?: 0.0)
                return@runOnUiThread
            }
            if (v == null) {
                g.fraction = 0f
                return@runOnUiThread
            }
            g.fraction = ((v - spec.min) / (spec.max - spec.min)).toFloat()
            g.barColor = spec.color(v)
            if (command == "223275") {
                // Saturación del FAP: luces hacia arriba 5 s cuando sube; hacia abajo mientras regenera
                val prev = lastSaturation
                if (prev != null && v >= prev + 1) g.chase(5000)
                lastSaturation = v
                g.reverseChase = lastBannerActive
            }
        }
    }

    /** Mueve el marco del refrigerante: azul hasta 75 °C, verde hasta 95, naranja 96-100, rojo por encima. */
    private fun updateCoolantGauge(t: Double?) = runOnUiThread {
        if (t == null) {
            coolantGauge.fraction = 0f
            coolantGauge.blink = false
            coolantGauge.ballPeriodMs = 0L
            return@runOnUiThread
        }
        coolantGauge.fraction = CoolantGauge.fraction(t)
        coolantGauge.barColor = CoolantGauge.color(t)
        // Calentamiento: parpadeo en muy frío y un punto rojo cada vez más rápido hasta 70 °C
        coolantGauge.blink = t <= 30
        coolantGauge.ballPeriodMs = when {
            t <= 30 -> 0L
            t <= 50 -> 3000L
            t <= 60 -> 2000L
            t <= 70 -> 1000L
            else -> 0L
        }
    }

    /** Mueve la aguja del marco de RPM y cambia de escala (5000 → 7000) si hace falta. */
    private fun updateRpmGauge(rpm: Double?) {
        val max = RpmScale.max(this, rpm)
        runOnUiThread {
            if (max != rpmMax) {
                rpmMax = max
                buildGrid()
            }
            val v = rpm ?: 0.0
            rpmGauge.fraction = (v / max).toFloat()
            val c = RpmZones.color(v, lastCoolantTemp, max)
            rpmGauge.barColor = c
            // En rojo también se pone roja la casilla entera
            val red = c == RpmZones.RED
            if (red != rpmTileRed) {
                rpmTileRed = red
                tiles["rpm"]?.root?.background = GradientDrawable().apply {
                    setColor(if (red) 0xFFB71C1C.toInt() else 0xFF1E1E1E.toInt())
                    cornerRadius = dp(14).toFloat()
                }
            }
        }
    }

    /** Colores de aviso de los PIDs personalizados. */
    private fun colorForCustom(pid: CustomPid, v: Double?): Int {
        if (v == null) return Color.WHITE
        // Interruptores (SÍ / no): verde si está activo, gris si no
        if (Regex("""\{[A-H]:\d\}""").matches(pid.formula)) return if (v >= 1) COLOR_GREEN else COLOR_GREY
        return when (pid.command) {
            "22303A" -> if (v > 500) COLOR_RED else Color.WHITE                       // Temperatura de escape
            "223273" -> if (v > 10) COLOR_RED else Color.WHITE                        // Presión diferencial FAP
            "223275", "2218E4", "22508D" -> if (v >= 80) COLOR_RED else Color.WHITE   // Saturación / hollín FAP
            OIL_PRESSURE_CMD -> if (v < OIL_LOW_BAR) COLOR_RED else Color.WHITE        // Presión de aceite
            "22005C", "221154" -> when {                                                          // Temperatura de aceite
                v >= 130 -> COLOR_RED
                v < 60 -> COLOR_BLUE
                else -> Color.WHITE
            }
            "224DC0", "22119F" -> when {                                                // Vida del aceite
                v <= 5 -> COLOR_RED
                v <= 15 -> COLOR_ORANGE
                else -> Color.WHITE
            }
            "2218DE" -> if (v >= RegenMonitor.REGEN_TEMP_C) COLOR_ORANGE else Color.WHITE  // FAP regenerando
            else -> Color.WHITE
        }
    }

    private fun setStatus(text: String) = runOnUiThread { statusView.text = text }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun fmt(v: Double?, decimals: Int): String =
        if (v == null || v.isNaN() || v.isInfinite()) "--"
        else String.format(Locale.getDefault(), "%.${decimals}f", v)

    private fun fmtAuto(v: Double) = fmt(v, if (abs(v) >= 100) 0 else 2)

    // ---------------------------------------------------------------- Bluetooth

    private fun neededPermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) arrayOf(Manifest.permission.BLUETOOTH_CONNECT)
        else emptyArray()

    private fun hasPermissions() = neededPermissions().all {
        ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
    }

    private fun bluetoothAdapter(): BluetoothAdapter? =
        (getSystemService(BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    private fun requestConnect() = ensureBluetooth { showDevicePicker() }

    /** Pide el permiso y, si el Bluetooth está apagado, pide activarlo. Después ejecuta [then]. */
    @SuppressLint("MissingPermission")
    private fun ensureBluetooth(then: () -> Unit) {
        if (!hasPermissions()) {
            afterBluetoothReady = then
            permissionLauncher.launch(neededPermissions())
            return
        }
        val adapter = bluetoothAdapter()
        if (adapter == null) {
            toast("Este dispositivo no tiene Bluetooth")
            return
        }
        if (!adapter.isEnabled) {
            // Hasta Android 12 la app puede encenderlo sin preguntar, como hacen otras apps de OBD
            if (AutoWatch.enableBluetooth(this, adapter)) {
                lifecycleScope.launch {
                    repeat(20) { if (!adapter.isEnabled) delay(500) }
                    if (adapter.isEnabled) { delay(1500); then() } else toast("Activa el Bluetooth desde los ajustes")
                }
                return
            }
            afterBluetoothReady = then
            try {
                enableBluetoothLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
            } catch (e: Exception) {
                afterBluetoothReady = null
                toast("Activa el Bluetooth desde los ajustes")
            }
            return
        }
        then()
    }

    /** Se conecta al último adaptador usado; si no hay ninguno guardado, muestra la lista. */
    @SuppressLint("MissingPermission")
    private fun autoConnect() {
        val address = prefs.getString("last_device", null)
        if (address == null) {
            showDevicePicker()
            return
        }
        val adapter = bluetoothAdapter() ?: return
        try {
            connectTo(adapter.getRemoteDevice(address))
        } catch (e: IllegalArgumentException) {
            showDevicePicker()
        }
    }

    @SuppressLint("MissingPermission")
    private fun showDevicePicker() {
        val adapter = bluetoothAdapter()
        if (adapter == null) { toast("Este dispositivo no tiene Bluetooth"); return }
        if (!adapter.isEnabled) { toast("Activa el Bluetooth"); return }

        val devices = (adapter.bondedDevices?.toList() ?: emptyList()).sortedByDescending {
            val n = (it.name ?: "").uppercase()
            n.contains("VLINK") || n.contains("OBD") || n.contains("ELM")
        }
        if (devices.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("No hay dispositivos emparejados")
                .setMessage("Empareja primero el vLinker en Ajustes → Bluetooth (el PIN suele ser 1234) y vuelve aquí.")
                .setPositiveButton("OK", null)
                .show()
            return
        }
        val names = devices.map { "${it.name ?: "Sin nombre"}\n${it.address}" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Elige el adaptador OBD2")
            .setItems(names) { _, i ->
                prefs.edit().putString("last_device", devices[i].address).apply()
                connectTo(devices[i])
            }
            .show()
    }

    private fun connectTo(device: BluetoothDevice) {
        pollJob?.cancel()
        connection?.close()
        setStatus("Conectando…")
        connectButton.text = "Desconectar"

        pollJob = lifecycleScope.launch(Dispatchers.IO) {
            // Si la vigilancia automática tiene el adaptador, se le quita (Bluetooth solo admite una conexión)
            if (AutoWatch.isRunning) {
                setStatus("Tomando el relevo de la vigilancia automática…")
                AutoWatch.stopAndWait()
                delay(500)
            }
            val conn = ObdConnection(device)
            userDisconnected = false
            try {
                conn.connect()
                connection = conn
                retryObd = false
                setStatus("Inicializando adaptador…")
                val protocol = conn.initialize(prefs.getString(KEY_ADAPTER_PROTO + device.address, null)) { setStatus(it) }
                currentAdapter = device.address
                adapterName = adapterNameOf(device)
                if (conn.protocolNum.isNotEmpty()) prefs.edit().putString(KEY_ADAPTER_PROTO + device.address, conn.protocolNum).apply()
                val baroKpa = readNumber(conn, "0133") { it.getOrNull(0)?.toDouble() } ?: 101.3
                setStatus("Conectado · $protocol")
                Stats.track("obd_conectado", mapOf("protocolo" to protocol.take(40)))
                trackAdapter(conn, "conectado")
                thermoReached75 = false
                thermoBelowSince = 0L
                tire.resetTrip()
                coolantStage = -1
                thermostatAlert = null
                lastCoolantRead = 0L
                runOnUiThread { askNotificationPermissionOnce() }
                checkSameCar(conn, device.address)
                readStdSupport(conn)
                readVehicleOnce(conn, device.address)
                probeBrandOnce(conn, device.address)
                probeEvOnce(conn, device.address)
                refreshBrand(rebuild = true)
                checkEvReport(device.address)
                setupObdb(device.address)
                resetFastStats()
                pollLoop(conn, baroKpa)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isActive) setStatus("Error: ${e.message ?: e.javaClass.simpleName}")
            } finally {
                connection = null
                conn.close()
                // Conexión perdida sin que el usuario la cortara (la pantalla se durmió, se apagó el coche,
                // se fue el Bluetooth…): se vuelve a intentar sola hasta que el adaptador responda
                if (!userDisconnected && !ObdPause.isPaused(this@MainActivity)) retryObd = true
                runOnUiThread { connectButton.text = "Conectar" }
                resetOilLamps()
                oilSensorOk = false
                regen.onDisconnect()?.let { onRegenEvent(it) }
                updateBanner(false, null)
            }
        }
    }

    // ---------------------------------------------------------------- Amanecer y atardecer

    /** Última posición conocida (solo se guarda en el dispositivo, redondeada: no hace falta más precisión). */
    private var sunLat: Double? = null
    private var sunLon: Double? = null
    private var sunJob: Job? = null

    private fun startSunWatch() {
        sunLat = prefs.getFloat(KEY_SUN_LAT, Float.NaN).toDouble().takeIf { !it.isNaN() }
        sunLon = prefs.getFloat(KEY_SUN_LON, Float.NaN).toDouble().takeIf { !it.isNaN() }
        askLocationOnce()
        if (sunJob?.isActive == true) return
        sunJob = lifecycleScope.launch {
            var n = 0
            while (isActive) {
                refreshSun(n % 30 == 0)   // posición cada 30 min; el cálculo cada minuto
                n++
                delay(60_000)
            }
        }
    }

    private fun hasLocationPermission() = hasFineLocation() ||
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** El GPS de la pantalla solo se puede usar con el permiso de ubicación precisa (la aproximada usa la red). */
    private fun hasFineLocation() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun askLocationOnce() {
        if (hasFineLocation() || prefs.getBoolean(KEY_SUN_ASKED, false)) return
        prefs.edit().putBoolean(KEY_SUN_ASKED, true).apply()
        AlertDialog.Builder(this)
            .setTitle("☀️ Amanecer y atardecer")
            .setMessage(
                "Para mostrar a qué hora amanece y anochece donde estás, la app necesita la ubicación (GPS).\n\n" +
                    "Se redondea a ~1 km y se usa solo en este dispositivo para hacer el cálculo: no se envía a ningún sitio."
            )
            .setPositiveButton("Permitir") { _, _ ->
                locationPermissionLauncher.launch(
                    arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
                )
            }
            .setNegativeButton("Ahora no", null)
            .show()
    }

    @SuppressLint("MissingPermission")
    private fun refreshSun(updateLocation: Boolean) {
        if (updateLocation && hasLocationPermission()) {
            val lm = getSystemService(LOCATION_SERVICE) as android.location.LocationManager
            val providers = listOf(
                android.location.LocationManager.NETWORK_PROVIDER,
                android.location.LocationManager.GPS_PROVIDER,
                android.location.LocationManager.PASSIVE_PROVIDER
            ).filter { try { lm.isProviderEnabled(it) } catch (e: Exception) { false } }
                .filter { hasFineLocation() || it == android.location.LocationManager.NETWORK_PROVIDER }
            val best = providers.mapNotNull { try { lm.getLastKnownLocation(it) } catch (e: Exception) { null } }
                .maxByOrNull { it.time }
            if (best != null) setSunPosition(best.latitude, best.longitude)
            else providers.firstOrNull { it != android.location.LocationManager.PASSIVE_PROVIDER }?.let { provider ->
                // Sin posición guardada: se pide una y se deja de escuchar al recibirla
                try {
                    lm.requestLocationUpdates(provider, 0L, 0f, object : android.location.LocationListener {
                        override fun onLocationChanged(loc: android.location.Location) {
                            lm.removeUpdates(this)
                            setSunPosition(loc.latitude, loc.longitude)
                            refreshSun(false)
                        }
                        override fun onProviderEnabled(p: String) {}
                        override fun onProviderDisabled(p: String) {}
                        @Deprecated("Deprecated in Java")
                        override fun onStatusChanged(p: String?, s: Int, b: android.os.Bundle?) {}
                    }, mainLooper)
                } catch (e: Exception) {
                }
            }
        }
        val lat = sunLat
        val lon = sunLon
        if (lat == null || lon == null) {
            show(KEY_SUN, "--")
            showHint(KEY_SUN, if (hasLocationPermission()) "Buscando ubicación…" else "Sin permiso de ubicación")
            return
        }
        val now = System.currentTimeMillis()
        val today = Calendar.getInstance()
        val tomorrow = (today.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, 1) }
        val t = SunTimes.forDay(lat, lon, today)
        val fmt = java.text.SimpleDateFormat("HH:mm", Locale.getDefault())
        if (t == null) {
            show(KEY_SUN, "--")
            showHint(KEY_SUN, "Hoy no sale o no se pone el sol aquí")
            return
        }
        val (rise, set) = t
        fun left(ms: Long): String {
            val min = (ms / 60_000).coerceAtLeast(0)
            return if (min >= 60) "${min / 60} h ${min % 60} min" else "$min min"
        }
        // «9 horas y 5 minutos de día, mañana 1 minuto más»
        val dayMin = ((set - rise) / 60_000).toInt()
        val tomorrowTimes = SunTimes.forDay(lat, lon, tomorrow)
        fun plural(n: Int, one: String, many: String) = "$n ${if (n == 1) one else many}"
        val daylight = buildString {
            append(plural(dayMin / 60, "hora", "horas")).append(" y ").append(plural(dayMin % 60, "minuto", "minutos"))
            append(" de día")
            tomorrowTimes?.let { (r2, s2) ->
                val diff = ((s2 - r2) / 60_000).toInt() - dayMin
                append(
                    when {
                        diff > 0 -> ", mañana ${plural(diff, "minuto", "minutos")} más"
                        diff < 0 -> ", mañana ${plural(-diff, "minuto", "minutos")} menos"
                        else -> ", mañana lo mismo"
                    }
                )
            }
        }
        // En grande: amanecer y atardecer. En pequeño: cuánto falta y las horas de luz
        fun both(r: Long, s: Long) = "🌅 ${fmt.format(Date(r))}   🌇 ${fmt.format(Date(s))}"
        when {
            now < rise -> {
                show(KEY_SUN, both(rise, set), 0xFFFFC107.toInt())
                showHint(KEY_SUN, "Amanece en ${left(rise - now)}\n$daylight")
            }
            now < set -> {
                show(KEY_SUN, both(rise, set), 0xFFFF9800.toInt())
                showHint(KEY_SUN, "Atardece en ${left(set - now)}\n$daylight")
            }
            else -> {
                // Ya ha anochecido: las horas de mañana
                val (r2, s2) = tomorrowTimes ?: (rise to set)
                show(KEY_SUN, both(r2, s2), 0xFF90CAF9.toInt())
                showHint(KEY_SUN, "Mañana · amanece en ${left(r2 - now)}\n$daylight")
            }
        }
    }

    private fun setSunPosition(lat: Double, lon: Double) {
        // Redondeado a ~1 km: suficiente para el cálculo
        sunLat = Math.round(lat * 100) / 100.0
        sunLon = Math.round(lon * 100) / 100.0
        prefs.edit().putFloat(KEY_SUN_LAT, sunLat!!.toFloat()).putFloat(KEY_SUN_LON, sunLon!!.toFloat()).apply()
    }

    // ---------------------------------------------------------------- Liberar el OBD para otra app

    /** Tras una pausa se intenta reconectar cada minuto hasta que el vLinker quede libre. */
    @Volatile private var retryObd = false
    /** El usuario pulsó Desconectar: entonces no se reconecta sola */
    @Volatile private var userDisconnected = false
    private var obdWatchJob: Job? = null

    /**
     * Las pantallas del coche no se apagan: duermen al quitar el contacto y despiertan al darlo, sin
     * reiniciarse. Al despertar (pantalla encendida o Bluetooth de nuevo activo) se reconecta al adaptador.
     */
    private val wakeReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: android.content.Context, i: Intent) {
            if (i.action == android.bluetooth.BluetoothAdapter.ACTION_STATE_CHANGED &&
                i.getIntExtra(android.bluetooth.BluetoothAdapter.EXTRA_STATE, -1) != android.bluetooth.BluetoothAdapter.STATE_ON
            ) return
            if (userDisconnected || connection != null) return
            retryObd = true
            lifecycleScope.launch {
                delay(4000)   // el Bluetooth tarda unos segundos en estar listo tras despertar
                reconnectIfNeeded()
            }
        }
    }

    private fun registerWakeReceiver() {
        val filter = android.content.IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(android.bluetooth.BluetoothAdapter.ACTION_STATE_CHANGED)
        }
        try {
            ContextCompat.registerReceiver(this, wakeReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        } catch (e: Exception) {
        }
    }

    private val obdPauseReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: android.content.Context, i: Intent) = applyObdPause()
    }

    private fun applyObdPause() = runOnUiThread {
        if (ObdPause.isPaused(this)) {
            retryObd = false
            if (pollJob?.isActive == true) disconnect()
            setStatus("OBD libre hasta las ${ObdPause.untilText(this)}")
        } else {
            retryObd = true
            reconnectIfNeeded()
        }
    }

    private fun startObdWatch() {
        if (obdWatchJob?.isActive == true) return
        obdWatchJob = lifecycleScope.launch {
            while (isActive) {
                delay(15_000)
                val until = ObdPause.until(this@MainActivity)
                if (until > 0 && System.currentTimeMillis() >= until) {
                    ObdPause.resume(this@MainActivity)   // fin de la pausa: avisa y reconecta
                } else if (retryObd) {
                    reconnectIfNeeded()
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun reconnectIfNeeded() {
        if (ObdPause.isPaused(this)) return
        if (connection != null) { retryObd = false; return }
        if (pollJob?.isActive == true) return
        val address = prefs.getString("last_device", null) ?: return
        val adapter = bluetoothAdapter() ?: return
        if (!adapter.isEnabled) return
        try {
            connectTo(adapter.getRemoteDevice(address))
        } catch (e: Exception) {
        }
    }

    // ---------------------------------------------------------------- Vehículo (VIN)

    /**
     * Lee el VIN una vez por adaptador y lo guarda en el teléfono. A las estadísticas solo van
     * fabricante, código de modelo (caracteres 4-8) y año: nunca el número de serie.
     */
    /**
     * Un adaptador puede pasar de un coche a otro. En cada conexión se saca una «huella» del coche
     * (el bastidor o, si no lo da, el protocolo y los PID que admite) y, si no coincide con la guardada,
     * se olvida lo aprendido del coche anterior: bastidor, marca, tipo de cambio, datos no compatibles
     * y calibración de los pinchazos.
     */
    private fun checkSameCar(conn: ObdConnection, address: String) {
        val vin = try { Vin.read(conn) } catch (e: Exception) { null }
        vinThisConnection = vin
        val bitmap = try { conn.query(STD_HEADER, "0100", 3000) } catch (e: Exception) { null }
            ?.take(4)?.joinToString("") { String.format("%02X", it) } ?: "?"
        val fp = vin ?: "${conn.protocolNum}:$bitmap"
        val key = KEY_CAR_FP + address
        val old = prefs.getString(key, null)
        prefs.edit().putString(key, fp).apply()
        if (old == null || old == fp) return
        // Otro coche con el mismo adaptador
        val editor = prefs.edit()
            .remove(KEY_VIN_PREFIX + address)
            .remove(KEY_BRAND_PROBE + address)
            .remove(KEY_EV_PROBE + address)
            .remove(KEY_GEARBOX_PREFIX + address)
            .remove(KEY_UNSUPPORTED)
            .remove(KEY_STD_HIDDEN)
        editor.apply()
        unsupported = emptySet()
        stdHidden = emptySet()
        stdNd.clear()
        ndCounts.clear()
        val hadTires = tire.baseline != null || tire.calibrating
        tire.forget()
        Stats.track("coche_cambiado", mapOf("con_bastidor" to (vin != null)))
        runOnUiThread {
            popup("🚗", "Coche distinto", "Este adaptador está en otro coche: se vuelven a detectar sus datos" +
                if (hadTires) ". Calibra de nuevo el control de pinchazos." else ".", COLOR_ORANGE)
            buildGrid()
        }
    }

    private fun readVehicleOnce(conn: ObdConnection, address: String) {
        val key = KEY_VIN_PREFIX + address
        if (prefs.getString(key, null) != null) return
        val vin = (vinThisConnection ?: Vin.read(conn)) ?: run {
            prefs.edit().putString(key, "").apply()   // el coche no lo da: no se vuelve a pedir
            Stats.track("vehiculo", mapOf("vin" to "no disponible"))
            return
        }
        prefs.edit().putString(key, vin).apply()
        val info = Vin.decode(vin)
        Stats.track(
            "vehiculo",
            buildMap {
                put("marca", info.make)
                put("fabricante", vin.take(3))
                put("modelo_codigo", vin.take(3) + info.modelCode)
                info.modelYear?.let { put("anio", it.toString()) }
            }
        )
    }

    private fun showVehicleInfo() {
        val address = prefs.getString("last_device", null)
        val vin = address?.let { prefs.getString(KEY_VIN_PREFIX + it, null) }
        val text = when {
            vin == null -> "Aún no se ha leído. Se lee solo la primera vez que la app se conecta al coche."
            vin.isEmpty() -> "Este coche no da el número de bastidor (VIN) por OBD."
            else -> {
                val i = Vin.decode(vin)
                "VIN: $vin\n\n" +
                    "Fabricante: ${i.make} (${i.country})\n" +
                    "Código de modelo: ${i.modelCode}\n" +
                    "Año del modelo: ${i.modelYear ?: "no indicado"}\n" +
                    "Planta: ${i.plant}\n\n" +
                    "El VIN se queda en este dispositivo. A las estadísticas anónimas solo van fabricante, " +
                    "código de modelo y año, para preparar plantillas de datos por modelo."
            }
        }
        AlertDialog.Builder(this)
            .setTitle("🚗 Datos del vehículo")
            .setMessage(text)
            .setPositiveButton("OK", null)
            .apply {
                // Si hay VIN guardado es que hay dirección del adaptador
                if (vin != null) setNeutralButton("Volver a leer") { _, _ ->
                    prefs.edit().remove(KEY_VIN_PREFIX + address.orEmpty()).apply()
                    toast("Se leerá en la próxima conexión")
                }
            }
            .show()
    }

    private fun disconnect() {
        userDisconnected = true
        retryObd = false
        pollJob?.cancel()
        connection?.close()
        setStatus("Desconectado")
    }

    // ---------------------------------------------------------------- Textos en el cuadro (vLinker)

    private fun dicEnabled() = prefs.getBoolean(KEY_DIC, true)

    /** Solo Opel / Vauxhall / GM (GMLAN): por el bastidor, la prueba de la primera conexión o el ajuste manual. */
    private fun isOpelCar(): Boolean = brandOf(currentAdapter) == BRAND_GM

    // ---------------------------------------------------------------- Marca del coche

    /**
     * Marca para adaptar la app: BRAND_GM (Opel, Vauxhall, Chevrolet/Saab de la época…), BRAND_OTHER o
     * BRAND_UNKNOWN (aún sin conectar). Orden: ajuste manual → bastidor → prueba de datos GM.
     */
    private fun brandOf(address: String?): String {
        when (prefs.getString(KEY_BRAND_OVERRIDE, BRAND_AUTO)) {
            BRAND_GM -> return BRAND_GM
            BRAND_OTHER -> return BRAND_OTHER
        }
        if (address.isNullOrEmpty()) return BRAND_UNKNOWN
        val vin = prefs.getString(KEY_VIN_PREFIX + address, null)
        if (!vin.isNullOrEmpty()) return if (vin.take(3) in GM_WMI) BRAND_GM else BRAND_OTHER
        return prefs.getString(KEY_BRAND_PROBE + address, null) ?: BRAND_UNKNOWN
    }

    /**
     * Sin bastidor (muchos coches no contestan a 09 02): se prueban una vez 3 datos típicos de Opel.
     * Si ninguno contesta, se trata como otra marca. Se guarda por adaptador.
     */
    private fun probeBrandOnce(conn: ObdConnection, address: String) {
        if (!prefs.getString(KEY_VIN_PREFIX + address, null).isNullOrEmpty()) return
        if (prefs.getString(KEY_BRAND_PROBE + address, null) != null) return
        val gm = conn.isCan && listOf("223275", "221125", "22303A").any { cmd ->
            try { conn.query("7E0", cmd, 1500) != null } catch (e: Exception) { false }
        }
        val brand = if (gm) BRAND_GM else BRAND_OTHER
        prefs.edit().putString(KEY_BRAND_PROBE + address, brand).apply()
        Stats.track("marca_detectada", mapOf("marca" to brand, "por" to "prueba"))
    }

    /** Recalcula si es GM y si es eléctrico; con rebuild vuelve a montar las pestañas y casillas si ha cambiado. */
    private fun refreshBrand(rebuild: Boolean = false) {
        val address = currentAdapter.ifEmpty { prefs.getString("last_device", null) }
        val gm = brandOf(address) != BRAND_OTHER
        val ev = isEvCar(address)
        val changed = gm != gmCar || ev != evCar
        gmCar = gm
        evCar = ev
        if (rebuild && changed) runOnUiThread {
            if (!screenAvailable(currentScreen)) currentScreen = SCREEN_MAIN
            buildGrid()
        }
    }

    /** Pestañas según el coche: Frenos solo en Opel; Batería EV solo en eléctricos; FAP no en eléctricos. */
    private fun screenAvailable(screen: String): Boolean = when (screen) {
        in GM_SCREENS -> gmCar
        SCREEN_EV -> evCar
        SCREEN_MAKE -> obdbDiscovery?.answered?.isNotEmpty() == true
        SCREEN_FAP -> !evCar
        else -> true
    }

    /**
     * Eléctrico (o híbrido enchufable) con batería que se puede leer: por el bastidor de BYD o porque
     * su gestor de batería (BMS 7E7) contesta. Se guarda por adaptador y se olvida al cambiar de coche.
     */
    private fun isEvCar(address: String?): Boolean {
        if (address.isNullOrEmpty()) return false
        val vin = prefs.getString(KEY_VIN_PREFIX + address, null)
        if (!vin.isNullOrEmpty() && vin.take(3) in BYD_WMI) return true
        return prefs.getString(KEY_EV_PROBE + address, null) == "si"
    }

    // ---------------------------------------------------------------- Perfiles de marca (OBDb)

    @Volatile private var obdbProfile: ObdbProfile.Profile? = null
    @Volatile private var obdbDiscovery: ObdbDiscovery? = null
    private var obdbAnnounced = false
    /** «Buscar ahora»: todas las pruebas seguidas, con el porcentaje en la barra de estado */
    @Volatile private var obdbBoost = false
    private var obdbStopped = false
    private var obdbTicks = 0

    private fun screenName(id: String): String =
        if (id == SCREEN_MAKE) obdbProfile?.title ?: "Marca" else SCREEN_NAMES[id] ?: id

    /**
     * Si la marca del bastidor tiene perfil de OBDb, añade sus datos (ocultos hasta que el coche los
     * contesta) y prepara la búsqueda. No en Opel/GM, que ya tienen los suyos.
     */
    private fun setupObdb(address: String) {
        val vin = prefs.getString(KEY_VIN_PREFIX + address, null)
        val group = if (brandOf(address) == BRAND_GM) null else ObdbProfile.groupFor(this, vin)
        val profile = group?.let { ObdbProfile.load(this, it, vin) }
        val own = customPids.filter { it.source.isEmpty() }
        if (profile == null) {
            obdbProfile = null
            obdbDiscovery = null
            if (own.size != customPids.size) {
                customPids = own
                runOnUiThread { buildGrid() }
            }
            return
        }
        // Lo que ya tiene la app (p. ej. la batería de BYD) no se repite
        val ownCmds = own.map { it.header + it.command }.toSet()
        customPids = own + profile.pids.filter { it.header + it.command !in ownCmds }
        val car = (prefs.getString(KEY_CAR_FP + address, null) ?: address).hashCode().toUInt().toString(16)
        obdbProfile = profile
        obdbDiscovery = ObdbDiscovery(this, car, profile)
        obdbAnnounced = false
        runOnUiThread { buildGrid() }
    }

    /** Unas pocas pruebas del perfil por vuelta de lectura, hasta terminar (solo la primera vez por coche). */
    private fun obdbTick(conn: ObdConnection) {
        val d = obdbDiscovery ?: return
        if (d.done) return
        val profile = obdbProfile ?: return
        if (!obdbAnnounced) {
            obdbAnnounced = true
            runOnUiThread { toast("🔎 Buscando los datos propios de tu ${profile.title}. Irán saliendo en su pestaña.") }
            Stats.track("perfil_marca", mapOf("evento" to "busqueda", "grupo" to profile.group))
        }
        // Con el coche parado se busca más deprisa; con «Buscar ahora» (menú), a tope
        // La velocidad se mira cada 5 vueltas
        if (obdbTicks++ % 5 == 0) {
            obdbStopped = try { readNumber(conn, "010D") { it.getOrNull(0)?.toDouble() } == 0.0 } catch (e: Exception) { false }
        }
        val batch = when {
            obdbBoost -> 30
            obdbStopped -> 16
            else -> 4
        }
        val found = try { d.step(conn, batch) } catch (e: Exception) { false }
        if (found) runOnUiThread { buildGrid() }
        if (obdbBoost && !d.done) setStatus("Buscando datos de tu ${profile.title}: ${d.progress} %")
        if (d.done) {
            val n = d.answered.size
            runOnUiThread {
                toast(
                    if (n > 0) "✅ Tu ${profile.title} contesta $n datos propios: los tienes en la pestaña «${profile.title}»"
                    else "Tu ${profile.title} no contesta a los datos propios conocidos"
                )
            }
            if (obdbBoost) setStatus("Conectado")
            obdbBoost = false
            Stats.track("perfil_marca", mapOf("evento" to "terminada", "grupo" to profile.group, "comandos_ok" to n,
                "comandos" to profile.commands.size, "modelo" to (profile.modelCode ?: "?"), "del_modelo" to profile.modelCount))
        }
    }

    // ---------------------------------------------------------------- Registros de coches eléctricos

    /** El usuario ha aceptado enviar la lectura del eléctrico: se hace en la siguiente vuelta de lectura */
    @Volatile private var evReportWanted = false

    /**
     * Eléctrico (o coche sin RPM por OBD, que casi siempre es eléctrico): una vez por coche se envía al
     * desarrollador una lectura de sus centralitas para añadir más modelos a la pestaña «Batería EV».
     * Con las estadísticas aceptadas se hace sola (avisando); si no, se pregunta antes.
     */
    private fun checkEvReport(address: String) {
        if (TestDevice.isRobot(this) || brandOf(address) == BRAND_GM) return
        val noRpm = stdAnnounced?.let { 0x0C !in it } ?: false
        if (!evCar && !noRpm) return
        val fp = prefs.getString(KEY_CAR_FP + address, null) ?: return
        val done = prefs.getStringSet(KEY_EV_REPORTS, emptySet()).orEmpty()
        if (fp in done) return
        prefs.edit().putStringSet(KEY_EV_REPORTS, HashSet(done + fp)).apply()   // solo una vez, se acepte o no
        if (Stats.consent() == true) {
            evReportWanted = true
            return
        }
        runOnUiThread {
            AlertDialog.Builder(this)
                .setTitle("🔋 ¿Ayudas a mejorar la app para tu coche?")
                .setMessage(
                    "Parece un coche eléctrico. Si quieres, la app lee durante un minuto los datos de su batería y " +
                        "centralitas y los envía al desarrollador para añadir tu modelo a la pestaña «Batería EV».\n\n" +
                        "Solo se envían los valores leídos, la marca y el año (nunca el bastidor completo ni la ubicación)."
                )
                .setPositiveButton("Sí, enviar") { _, _ -> evReportWanted = true }
                .setNegativeButton("No", null)
                .show()
        }
    }

    private fun runEvReport(conn: ObdConnection) {
        val address = currentAdapter
        val vin = prefs.getString(KEY_VIN_PREFIX + address, null)?.takeIf { it.isNotEmpty() }
        val info = vin?.let { Vin.decode(it) }
        val body = try { EvReport.run(conn) { setStatus(it) } } catch (e: Exception) { "Error: ${e.message}" }
        setStatus("Conectado · enviando los datos del coche…")
        val log = buildString {
            append("COCHE ELÉCTRICO · ${if (evCar) "batería reconocida" else "sin RPM por OBD"}\n")
            // Nunca el bastidor completo: solo fabricante y código de modelo
            info?.let { append("VIN (sin número de serie): ${vin?.take(8)} · ${it.make} · ${it.modelYear ?: "?"}\n") }
            append("Adaptador: $adapterName · ${conn.elmVersion} ${conn.stnId} ${conn.vtId}\n")
            append("Dispositivo: ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE}\n\n")
            append(body)
        }
        val note = "Eléctrico · ${info?.make ?: "?"} ${info?.modelYear ?: ""} · ${vin?.take(3) ?: "sin bastidor"}".trim()
        val result = uploadCanLog(log, note)
        val ok = result.startsWith("Registro enviado")
        setStatus("Conectado")
        runOnUiThread { toast(if (ok) "🔋 Datos del coche enviados al desarrollador. ¡Gracias!" else result) }
        Stats.track("ev_registro", mapOf("enviado" to if (ok) "si" else "no", "byd" to if (evCar) "si" else "no",
            "wmi" to (vin?.take(3) ?: "?")))
    }

    /** Solo en coches que no son Opel: se pregunta una vez al BMS de BYD por la carga de la batería. */
    private fun probeEvOnce(conn: ObdConnection, address: String) {
        if (prefs.getString(KEY_EV_PROBE + address, null) != null) return
        if (!conn.isCan || brandOf(address) == BRAND_GM) return
        // Carga entre 0 y 100 % y tensión de alta (más de 100 V): así no cuela otra centralita que conteste en 7E7
        val soc = try { conn.query("7E7", "220005", 1500) } catch (e: Exception) { null }
        val volts = if (soc != null && soc.isNotEmpty() && soc[0] in 0..100)
            try { conn.query("7E7", "220008", 1500) } catch (e: Exception) { null } else null
        val ev = volts != null && volts.size >= 2 && volts[1] * 256 + volts[0] in 100..1000
        prefs.edit().putString(KEY_EV_PROBE + address, if (ev) "si" else "no").apply()
        Stats.track("coche_electrico", mapOf("detectado" to if (ev) "si" else "no", "por" to "prueba_bms"))
    }

    private fun showBrandSettings() {
        val labels = arrayOf("Automática (por el bastidor)", "Opel / Vauxhall / GM", "Otra marca")
        val values = arrayOf(BRAND_AUTO, BRAND_GM, BRAND_OTHER)
        val current = values.indexOf(prefs.getString(KEY_BRAND_OVERRIDE, BRAND_AUTO)).coerceAtLeast(0)
        val address = currentAdapter.ifEmpty { prefs.getString("last_device", null).orEmpty() }
        val vin = prefs.getString(KEY_VIN_PREFIX + address, null)
        val auto = when {
            !vin.isNullOrEmpty() -> (if (vin.take(3) in GM_WMI) "Opel / GM" else Vin.decode(vin).make) + " (bastidor ${vin.take(3)}…)"
            prefs.getString(KEY_BRAND_PROBE + address, null) == BRAND_GM -> "Opel / GM (contesta a datos de Opel)"
            prefs.getString(KEY_BRAND_PROBE + address, null) == BRAND_OTHER -> "otra marca (no contesta a datos de Opel)"
            else -> "aún no se sabe: conecta con el coche"
        }
        AlertDialog.Builder(this)
            .setTitle("Marca del coche")
            .setMessage("Detectada: $auto\n\nSi no es Opel / GM se ocultan las funciones exclusivas de la marca: " +
                "datos de motor y FAP de Opel, pestaña Frenos, control de pinchazos y avisos en el cuadro. " +
                "Los datos estándar OBD2 siguen en cualquier coche.")
            .setSingleChoiceItems(labels, current) { d, which ->
                prefs.edit().putString(KEY_BRAND_OVERRIDE, values[which]).apply()
                refreshBrand()
                if (!screenAvailable(currentScreen)) currentScreen = SCREEN_MAIN
                buildGrid()
                d.dismiss()
            }
            .setNegativeButton("Cerrar", null)
            .show()
    }

    /**
     * En cada vuelta: durante una regeneración del FAP muestra el progreso en la pantalla del cuadro,
     * como OPL Monitor. El cuadro borra el texto al rato, por eso se repite cada [DIC_REFRESH_MS].
     */
    private fun dicTick(conn: ObdConnection, readings: Map<String, Double>) {
        if (!conn.canWriteDic) return
        val now = System.currentTimeMillis()
        dicTestLongText?.let { long ->
            dicTestLongText = null
            val ok = conn.dicText(long, chime = true, maxBytes = DIC_TEST_LONG_BYTES)
            Stats.track("cuadro_dic", mapOf("evento" to "prueba_larga", "bytes" to long.length, "ok" to ok,
                "adaptador" to adapterName.ifEmpty { "?" }))
            runOnUiThread {
                toast(if (ok) "Mensaje de tamaño máximo (${long.length} bytes) enviado: ¿se lee en el cuadro? En 5 s llega la prueba normal"
                    else "El adaptador no aceptó el mensaje largo")
            }
            dicTestAt = System.currentTimeMillis() + DIC_TEST_GAP_MS
            return
        }
        if (dicTestText != null && System.currentTimeMillis() < dicTestAt) return
        dicTestText?.let {
            dicTestText = null
            val ok = conn.dicText(it, chime = true)
            Stats.track("cuadro_dic", mapOf("evento" to "prueba", "ok" to ok, "modo" to conn.dicMode.name.lowercase(), "adaptador" to adapterName.ifEmpty { "?" }))
            val stn = conn.dicMode == ObdConnection.DicMode.STN || (!ok && conn.dicUnsupported)
            runOnUiThread {
                if (ok && stn) askDicSeen() else
                    toast(if (ok) "Mensaje enviado al cuadro. ¿Lo ves en la pantalla central?" else "El adaptador no aceptó el mensaje")
            }
            return
        }
        if (!dicEnabled() || !isOpelCar()) return
        // Con chips STN genéricos solo se usa cuando el usuario ha confirmado que ve el texto
        if (conn.dicMode == ObdConnection.DicMode.STN && !prefs.getBoolean(KEY_ADAPTER_DIC + currentAdapter, false)) return
        dicAlertText?.let { alert ->
            if (now < dicAlertUntil) {
                if (now - dicAlertLast >= DIC_REFRESH_MS) {
                    dicAlertLast = now
                    val chime = !dicAlertChimed
                    dicAlertChimed = true
                    val ok = conn.dicText(withDicFooter(alert), chime = chime)
                    if (chime) Stats.track("cuadro_dic", mapOf("evento" to dicAlertKind, "ok" to ok))
                }
                return
            }
            dicAlertText = null
            dicShowing = false   // si hay una regeneración, se vuelve a mostrar enseguida
            dicLastSent = 0L
        }
        val p = readings[RegenMonitor.STATUS]?.let { Math.round(it).toInt().coerceIn(0, 100) }
        val text = when {
            regen.active -> "FAP\r\nRegenerando\r\n" + (p?.let { "$it%" } ?: "en curso")
            now < dicFinalUntil -> dicFinalText ?: return
            else -> {
                dicShowing = false
                return
            }
        }.let(::withDicFooter)
        if (now - dicLastSent < DIC_REFRESH_MS) return
        dicLastSent = now
        val first = !dicShowing
        if (first) dicChimed25 = false
        // Pitidos del cuadro como OPL Monitor: al empezar, al pasar del 25 % y al terminar
        val at25 = regen.active && !dicChimed25 && p != null && p >= 25
        if (at25) dicChimed25 = true
        val tone = first || at25 || (!regen.active && !dicFinalToneDone)
        if (!regen.active) dicFinalToneDone = true
        val ok = conn.dicText(text, chime = tone)
        if (first) Stats.track("cuadro_dic", mapOf("evento" to "regeneracion", "ok" to ok))
        dicShowing = true
    }

    /**
     * Aviso en la pantalla del cuadro con pitido (solo vLinker + Opel). Se mantiene [DIC_ALERT_MS]
     * repitiéndolo, porque el cuadro borra el texto al rato. Solo ASCII: el cuadro no tiene tildes seguras.
     */
    private fun dicAlert(kind: String, text: String) {
        if (connection?.canWriteDic != true || !dicEnabled()) return
        dicAlertKind = kind
        dicAlertText = text
        dicAlertUntil = System.currentTimeMillis() + DIC_ALERT_MS
        dicAlertChimed = false
        dicAlertLast = 0L
    }

    /** Añade «(nando_OBD2)» al final solo si cabe: con textos largos el cuadro lo deja en blanco. */
    private fun withDicFooter(text: String): String {
        val withFooter = "$text\r\n\r\n(nando_OBD2)"
        return if (withFooter.length <= ObdConnection.DIC_MAX_BYTES) withFooter else text
    }

    /** Mismas condiciones que usa dicTick para escribir en el cuadro. */
    private fun dicActive(conn: ObdConnection) = conn.canWriteDic && dicEnabled() && isOpelCar() &&
        (conn.dicMode != ObdConnection.DicMode.STN || prefs.getBoolean(KEY_ADAPTER_DIC + currentAdapter, false))

    /**
     * Cambio manual o automático, una vez por coche: los automáticos tienen centralita del cambio
     * (TCM) en 7E2 y contesta al modo 01; en los manuales no hay nadie en esa dirección.
     */
    private fun isManualGearbox(conn: ObdConnection): Boolean {
        val key = KEY_GEARBOX_PREFIX + currentAdapter
        prefs.getString(key, null)?.let { return it == "manual" }
        if (gearboxChecked) return false
        gearboxChecked = true
        val tcm = try { conn.query("7E2", "0100") } catch (e: ObdTimeoutException) { null }
        val type = if (tcm != null) "automatico" else "manual"
        prefs.edit().putString(key, type).apply()
        Stats.track("tipo_cambio", mapOf("tipo" to type))
        return type == "manual"
    }

    /**
     * Cada 5 s (aunque no se muestre): si el embrague (221125 bit 2) está pisado con el coche parado
     * y el motor en marcha más de 30 s, aviso en el cuadro para poner punto muerto y soltarlo.
     * Mantenerlo pisado desgasta el cojinete de empuje del embrague.
     */
    private fun clutchTick(conn: ObdConnection, readings: Map<String, Double>) {
        val now = System.currentTimeMillis()
        if (now - clutchLastCheck < CLUTCH_CHECK_MS) return
        clutchLastCheck = now
        if (!dicActive(conn) || !isManualGearbox(conn)) return
        val clutch = readings[CLUTCH_CMD] ?: try {
            conn.query("7E0", CLUTCH_CMD)?.let { Formula("{A:2}").eval(it) }
        } catch (e: Exception) {
            null
        }
        val speed = car.speed?.takeIf { car.connected }?.toDouble() ?: readNumber(conn, "010D") { it.getOrNull(0)?.toDouble() }
        val rpm = if (carRpmFresh()) car.rpm?.toDouble()
            else readNumber(conn, "010C") { b -> if (b.size >= 2) (b[0] * 256 + b[1]) / 4.0 else null }
        val stoppedOnClutch = clutch != null && clutch >= 1 && speed != null && speed < 1 && rpm != null && rpm > 400
        if (!stoppedOnClutch) {
            clutchStopSince = 0L
            clutchAlerted = false
            return
        }
        if (clutchStopSince == 0L) clutchStopSince = now
        if (!clutchAlerted && now - clutchStopSince > CLUTCH_STOP_MS) {
            clutchAlerted = true   // una vez por parada
            dicAlert("embrague", "Parada larga\r\nponga NEUTRAL y\r\nsuelte embrague")
        }
    }

    /**
     * Felicitación en el cuadro (con pitido) unos 10 s después de conectar, una sola vez al día:
     * el 25 de diciembre «Feliz Navidad» y el 1 de enero «Feliz <año>» (sin «año»: el cuadro
     * no tiene la ñ segura y «ano» no queda bien).
     */
    private fun greetingTick(conn: ObdConnection) {
        if (System.currentTimeMillis() - obdConnectedAt < GREETING_DELAY_MS) return
        val cal = java.util.Calendar.getInstance()
        val month = cal.get(java.util.Calendar.MONTH)
        val day = cal.get(java.util.Calendar.DAY_OF_MONTH)
        val text = when {
            month == java.util.Calendar.DECEMBER && day == 25 -> "Feliz\r\nNavidad!"
            month == java.util.Calendar.JANUARY && day == 1 -> "Feliz\r\n${cal.get(java.util.Calendar.YEAR)}!"
            else -> return
        }
        val key = KEY_GREETING_DAY
        val today = "${cal.get(java.util.Calendar.YEAR)}-$month-$day"
        if (prefs.getString(key, null) == today || !dicActive(conn)) return
        prefs.edit().putString(key, today).apply()
        dicAlert(if (month == java.util.Calendar.DECEMBER) "navidad" else "ano_nuevo", text)
    }

    /** Refrigerante por encima de 110 °C: aviso una vez; se rearma al bajar de 105 °C. */
    private fun checkCoolantDic(temp: Double) {
        if (temp >= DIC_COOLANT_ALERT_C && coolantDicArmed) {
            coolantDicArmed = false
            dicAlert("refrigerante", "ATENCION\r\nRefrigerante\r\n${Math.round(temp)} C\r\nMuy caliente")
        } else if (temp < DIC_COOLANT_ALERT_C - 5) {
            coolantDicArmed = true
        }
    }

    /** Adaptadores STN sin probar: el usuario dice si ha visto el texto (va a la base de datos de adaptadores). */
    private fun askDicSeen() {
        val answer = { seen: Boolean ->
            prefs.edit().putBoolean(KEY_ADAPTER_DIC + currentAdapter, seen).apply()
            Stats.track("cuadro_dic", mapOf("evento" to if (seen) "stn_funciona" else "stn_no_se_ve",
                "adaptador" to adapterName.ifEmpty { "?" }, "chip_stn" to (connection?.stnId ?: "?")))
            toast(if (seen) "¡Genial! Los avisos en el cuadro quedan activados con este adaptador"
                else "Gracias. Los avisos en el cuadro quedan desactivados con este adaptador")
        }
        AlertDialog.Builder(this)
            .setTitle("¿Ves el texto en el cuadro?")
            .setMessage("Se ha enviado «nando_OBD2 · Prueba de mensaje» a la pantalla central del cuadro.\n\n" +
                "Tu adaptador aún no estaba probado: tu respuesta ayuda a saber con qué adaptadores funciona.")
            .setPositiveButton("Sí, lo veo") { _, _ -> answer(true) }
            .setNegativeButton("No sale nada") { _, _ -> answer(false) }
            .show()
    }

    private fun showDicSettings() {
        val conn = connection
        val vlinker = conn?.canWriteDic == true
        val mode = conn?.dicMode
        val msg = "Con un adaptador compatible (vLinker, o en prueba chips STN con MS-CAN) en un Opel / Vauxhall, la app escribe en la pantalla central del cuadro " +
            "el progreso de la regeneración del FAP («FAP · Regenerando 43%»), igual que OPL Monitor, " +
            "y avisa con pitido si el refrigerante pasa de 110 °C, si falla el termostato, si salta el aviso de nivel o presión de aceite, " +
            "si hay un posible pinchazo, si en una parada larga mantienes pisado el embrague (cambio manual) " +
            "y cada vez que el coche cumple 50.000 km.\n\n" +
            "Solo se manda un texto a la pantalla: no se cambia ninguna configuración del coche.\n\n" +
            when {
                conn == null -> "Conecta el adaptador para comprobar si es compatible."
                mode == ObdConnection.DicMode.VLINKER -> "✅ Tu adaptador es compatible (${conn.vtId})."
                mode == ObdConnection.DicMode.STN -> "🟡 Tu adaptador tiene chip STN (${conn.stnId}) y puede ser compatible " +
                    "(OBDLink MX+, EX…), pero aún no se ha probado en un coche. Pulsa «Probar ahora»: si ves el texto en el cuadro, funciona."
                conn.dicUnsupported -> "❌ Tu adaptador ha rechazado los comandos del cuadro: no es compatible."
                else -> "❌ Tu adaptador no puede cambiar al bus del cuadro (MS-CAN) por sí solo. " +
                    "Funciona con vLinker y, en prueba, con adaptadores de chip STN con MS-CAN (OBDLink MX+, EX…)."
            }
        AlertDialog.Builder(this)
            .setTitle("Avisos en el cuadro del coche")
            .setMessage(msg)
            .setPositiveButton(if (dicEnabled()) "Desactivar" else "Activar") { _, _ ->
                prefs.edit().putBoolean(KEY_DIC, !dicEnabled()).apply()
                toast(if (dicEnabled()) "Avisos en el cuadro activados" else "Avisos en el cuadro desactivados")
            }
            .apply {
                if (vlinker) setNeutralButton("Probar ahora") { _, _ ->
                    // Texto largo con su propia longitud: si se lee, el cuadro admite más de 48 bytes
                    // Mensaje del tamaño máximo (59 bytes de texto + 5 de cabecera = 64), comprobado en el
                    // Insignia el 27/12/2026: sirve para ver si otros coches admiten lo mismo
                    dicTestLongText = "Prueba de 59\r\nbytes: si lo ves\r\ncabe mas texto\r\nen cuadro!!"
                    dicTestText = "nando_OBD2\r\nPrueba de\r\nmensaje"
                    dicTestAt = 0L
                    toast("Enviando mensaje de prueba al cuadro…")
                }
            }
            .setNegativeButton("Cerrar", null)
            .show()
    }

    // ---------------------------------------------------------------- Lectura rápida (prueba)

    private fun fastReadEnabled() = prefs.getBoolean(KEY_FAST_READ, false)

    private fun resetFastStats() {
        obdConnectedAt = System.currentTimeMillis()
        gearboxChecked = false
        clutchStopSince = 0L
        clutchAlerted = false
        fastGood = 0
        fastFaults = 0
        // Si con este adaptador ya se vio que falla, ni se intenta (se puede volver a probar desde el menú)
        fastBrokenSession = prefs.getString(KEY_ADAPTER_FAST + currentAdapter, null) == "fallo"
        fastVerdictShown = fastBrokenSession
    }

    /** Resultado de la lectura rápida con el adaptador conectado: «ok», «fallo» o «sin probar». */
    private fun fastVerdict() = prefs.getString(KEY_ADAPTER_FAST + currentAdapter, null) ?: "sin probar"

    @SuppressLint("MissingPermission")
    private fun adapterNameOf(device: BluetoothDevice): String = try {
        device.name.orEmpty()
    } catch (e: SecurityException) {
        ""
    }.take(30)

    /**
     * Base de datos de adaptadores: modelo, chip y qué admite, para que en el futuro la app
     * pueda arrancar directamente con la configuración adecuada para cada uno.
     * No se envía la dirección Bluetooth, solo el nombre del modelo.
     */
    private fun trackAdapter(conn: ObdConnection, event: String) {
        Stats.track("adaptador", mapOf(
            "evento" to event,
            "nombre_bt" to adapterName.ifEmpty { "?" },
            "elm" to conn.elmVersion.ifEmpty { "?" },
            "descripcion" to conn.deviceDesc.ifEmpty { "?" },
            "chip_stn" to conn.stnId.ifEmpty { "no" },
            "vlinker" to conn.vtId.ifEmpty { "no" },
            "cuadro" to conn.dicMode.name.lowercase(),
            "protocolo" to conn.protocolNum.ifEmpty { "?" },
            "intento" to conn.initAttempt,
            "lectura_rapida" to fastVerdict(),
            "modelo" to "${adapterName.ifEmpty { "?" }} · ${conn.elmVersion.ifEmpty { "?" }}".take(60)
        ))
    }

    private fun toggleFastRead() {
        if (fastReadEnabled()) {
            prefs.edit().putBoolean(KEY_FAST_READ, false).apply()
            toast("Lectura rápida desactivada: un dato por petición (máxima compatibilidad)")
            return
        }
        AlertDialog.Builder(this)
            .setTitle("⚡ Lectura rápida (prueba)")
            .setMessage("Pide hasta 6 datos estándar del motor en una sola petición, así las pantallas se refrescan más rápido.\n\n" +
                "No funciona en todos los coches ni con todos los adaptadores (algunos ELM327 baratos no lo admiten). " +
                "La app lo comprueba sola: si ve fallos vuelve al modo normal y te propone desactivarla. " +
                "Ningún dato se pierde: lo que no llegue se vuelve a pedir uno a uno.")
            .setPositiveButton("Activar") { _, _ ->
                // Al activarla a mano se vuelve a probar con todos los adaptadores
                val editor = prefs.edit().putBoolean(KEY_FAST_READ, true)
                prefs.all.keys.filter { it.startsWith(KEY_ADAPTER_FAST) }.forEach { editor.remove(it) }
                editor.apply()
                resetFastStats()
                Stats.track("lectura_rapida", mapOf("estado" to "activada"))
                toast("Lectura rápida activada")
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    /**
     * Pide en bloques de 6 los PID estándar que lo admiten.
     * Devuelve los bytes recibidos por comando y el conjunto de comandos que iban en algún bloque.
     */
    private fun fastPrefetch(conn: ObdConnection, pids: List<StandardPid>): Pair<Map<String, IntArray>, Set<String>> {
        if (!fastReadEnabled() || fastBrokenSession || !conn.isCan) return emptyMap<String, IntArray>() to emptySet()
        val batchable = pids.filter { it.command.length == 4 && (it.command.substring(2).toIntOrNull(16) ?: -1) in ObdParser.MULTI_PID_LEN }
        if (batchable.size < 2) return emptyMap<String, IntArray>() to emptySet()
        val got = HashMap<String, IntArray>()
        val tried = HashSet<String>()
        for (chunk in batchable.chunked(6)) {
            val ids = chunk.map { it.command.substring(2).toInt(16) }
            tried += chunk.map { it.command }
            // Al motor directamente (7E0): con 7DF podrían contestar a la vez el cambio automático u otros módulos
            val res = try { conn.queryMulti("7E0", ids) } catch (e: ObdTimeoutException) { null }
            if (res == null) { fastFaults++; continue }
            fastGood++
            for ((pid, bytes) in res) got[String.format("01%02X", pid)] = bytes
        }
        return got to tried
    }

    /** Valora cómo va la lectura rápida y, si falla, vuelve al modo normal y propone desactivarla. */
    private fun checkFastRead() {
        if (!fastReadEnabled() || fastVerdictShown) return
        val total = fastGood + fastFaults
        if (fastFaults >= 3 && fastFaults * 4 >= total) {
            fastBrokenSession = true
            fastVerdictShown = true
            prefs.edit().putString(KEY_ADAPTER_FAST + currentAdapter, "fallo").apply()
            connection?.let { trackAdapter(it, "lectura_rapida") }
            Stats.track("lectura_rapida", mapOf("estado" to "fallos", "ok" to fastGood, "fallos" to fastFaults))
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                AlertDialog.Builder(this)
                    .setTitle("⚡ Lectura rápida: no funciona bien aquí")
                    .setMessage("Tu coche o tu adaptador no responden bien cuando se piden varios datos a la vez " +
                        "($fastFaults fallos de $total peticiones). Ya he vuelto al modo normal en esta conexión.\n\n" +
                        "¿La desactivo para siempre? Es lo más compatible.")
                    .setPositiveButton("Desactivar") { _, _ ->
                        prefs.edit().putBoolean(KEY_FAST_READ, false).apply()
                        toast("Lectura rápida desactivada")
                    }
                    .setNegativeButton("Probar en la próxima conexión") { _, _ ->
                        prefs.edit().remove(KEY_ADAPTER_FAST + currentAdapter).apply()
                    }
                    .show()
            }
        } else if (fastFaults == 0 && fastGood >= 30) {
            fastVerdictShown = true
            prefs.edit().putString(KEY_ADAPTER_FAST + currentAdapter, "ok").apply()
            connection?.let { trackAdapter(it, "lectura_rapida") }
            Stats.track("lectura_rapida", mapOf("estado" to "funciona", "ok" to fastGood))
            runOnUiThread { toast("⚡ Lectura rápida comprobada: funciona bien con tu coche y adaptador") }
        }
    }

    private fun readNumber(conn: ObdConnection, command: String, calc: (IntArray) -> Double?): Double? =
        try {
            conn.query(STD_HEADER, command)?.let(calc)
        } catch (e: ObdTimeoutException) {
            null
        }

    private suspend fun pollLoop(conn: ObdConnection, baroKpa: Double) {
        var lastOilCheck = 0L
        while (currentCoroutineContext().isActive) {
            if (consoleOpen || dtcOpen || scannerOpen || modulesOpen) {
                delay(200)
                continue
            }
            if (evReportWanted) {
                evReportWanted = false
                runEvReport(conn)
            }
            obdbTick(conn)

            // Testigos de aceite: se revisan los códigos de avería cada 10 s
            if (System.currentTimeMillis() - lastOilCheck > OIL_CHECK_MS) {
                checkOil(conn)
                lastOilCheck = System.currentTimeMillis()
            }
            // Presión de aceite en tiempo real, si se ha configurado con el escáner
            oilPressureSource?.takeIf { !oilFromCar && oilSensorType != OilSensorType.PRESSURE }?.let { src ->
                val bytes = try { conn.query("7E0", src.command) } catch (e: ObdTimeoutException) { null }
                val alert = bytes?.let { src.isAlert(it) }
                if (alert != null) setLamp(lampOilPressure, "PRESIÓN ACEITE", if (alert) Lamp.ALERT else Lamp.OK)
            }

            // Datos estándar: solo los que están a la vista, así el resto se refresca antes
            var coolantNow: Double? = null
            var rpmNow: Double? = null
            val wanted = StandardPids.ALL.filter {
                isVisible(it.key, stdHome(it.key)) && !(it.key == "rpm" && carRpmFresh()) && !duplicatedStd(it.key) &&
                    it.key !in stdHidden
            }
            val (fastBytes, fastTried) = fastPrefetch(conn, wanted)
            for (p in StandardPids.ALL) {
                if (!isVisible(p.key, stdHome(p.key)) || duplicatedStd(p.key) || p.key in stdHidden) continue
                if (p.key == "rpm" && carRpmFresh()) {
                    // Las RPM ya llegan de la caja CANbus de la pantalla: no hace falta pedirlas al OBD
                    rpmNow = car.rpm?.toDouble()
                    continue
                }
                val v = fastBytes[p.command]?.let(p.calc) ?: run {
                    val single = readNumber(conn, p.command, p.calc)
                    // Iba en el bloque, no llegó y uno a uno sí: el modo rápido pierde datos
                    if (single != null && p.command in fastTried) fastFaults++
                    single
                }
                show(p.key, fmt(v, p.decimals), colorFor(p.key, v))
                countStdNoData(p.key, v, rpmNow)
                if (p.key == "fuel") updateGauge(p.key, null, v)
                if (p.key == "rpm") {
                    updateRpmGauge(v)
                    rpmNow = v
                }
                if (p.key == "coolant") {
                    coolantNow = v
                    if (v != null) lastCoolantTemp = v
                    updateCoolantGauge(v)
                    showHint("coolant", coolantHint(v))
                }
            }
            if (fastTried.isNotEmpty()) checkFastRead()
            // Termostato: la temperatura se vigila al menos cada 2 minutos aunque la casilla no esté a la vista
            val nowMs = System.currentTimeMillis()
            // (con la app minimizada se lee cada 30 s para los avisos de calentamiento)
            if (coolantNow == null && (nowMs - lastCoolantRead >= 120_000 || (inBackground && nowMs - lastBgCoolantRead >= 30_000))) {
                lastBgCoolantRead = nowMs
                val coolant = StandardPids.ALL.first { it.key == "coolant" }
                coolantNow = readNumber(conn, coolant.command, coolant.calc)
                coolantNow?.let { lastCoolantTemp = it }
                if (rpmNow == null && carRpmFresh()) rpmNow = car.rpm?.toDouble()
                if (rpmNow == null) {
                    val rpmPid = StandardPids.ALL.first { it.key == "rpm" }
                    rpmNow = readNumber(conn, rpmPid.command, rpmPid.calc)
                }
                showHint("coolant", coolantHint(coolantNow))
            }
            if (coolantNow != null) {
                checkCoolantDic(coolantNow)
                coolantStageMessage(coolantNow)
                checkThermostat(coolantNow, rpmNow)
                if (nowMs - lastCoolantRead >= 120_000) lastCoolantRead = nowMs
            }
            if (isVisible(KEY_VOLT, SCREEN_BAT) && !carVoltFresh()) {
                val volts = conn.readVoltage()
                show(KEY_VOLT, fmt(volts, 1), colorFor(KEY_VOLT, volts))
                updateGauge(KEY_VOLT, null, volts)
            }
            if (isVisible(KEY_BOOST, SCREEN_OTHER)) {
                // Presión del turbo = presión absoluta del colector (MAP) - presión atmosférica
                val mapKpa = readNumber(conn, "010B") { it.getOrNull(0)?.toDouble() }
                val boostBar = mapKpa?.let { (it - baroKpa) / 100.0 }
                show(KEY_BOOST, fmt(boostBar, 2), if (boostBar != null && boostBar > 1.5) COLOR_RED else Color.WHITE)
            }

            val readings = HashMap<String, Double>()
            val noData = mutableListOf<CustomPid>()
            // Varios datos salen de la misma respuesta (perfiles de OBDb): se pide una sola vez por vuelta
            val answers = HashMap<String, IntArray?>()
            for (c in customPids) {
                // Solo se piden los de la pantalla a la vista, salvo los que vigilan el FAP
                if (!isVisible(c.key, customHome(c)) && c.command !in RegenMonitor.WATCHED) continue
                if (hiddenByVehicle(c) || isUnsupported(c)) continue
                var value: Double? = null
                val text = try {
                    val cacheKey = c.header + ":" + c.command
                    val bytes = if (answers.containsKey(cacheKey)) answers[cacheKey]
                        else conn.query(c.header, c.command).also { answers[cacheKey] = it }
                    if (bytes == null) {
                        noData.add(c)
                        "N/D"
                    } else {
                        value = Formula(c.formula).eval(bytes)
                        // Interruptores (un solo bit): pedal de freno, embrague…
                        if (Regex("""\{[A-H]:\d\}""").matches(c.formula)) (if (value >= 1) "SÍ" else "no") else fmtAuto(value)
                    }
                } catch (e: ObdTimeoutException) {
                    "T/O"
                } catch (e: IllegalArgumentException) {
                    "ERR"
                }
                show(c.key, text, colorForCustom(c, value))
                updateGauge(c.key, c.command, value)
                value?.let { readings[c.command] = it }
            }

            trackUnsupported(noData, readings)
            checkWheelSensors(readings)
            tireTick(conn, readings)
            clutchTick(conn, readings)
            greetingTick(conn)
            fapStatsTick(conn, readings)

            // Candidatos: solo mientras su sección está abierta
            if (currentScreen == SCREEN_CAND) {
                for (c in candidates) {
                    val key = CandidateStore.key(c)
                    val text = try {
                        val bytes = conn.query(c.header, c.command)
                        if (bytes == null) {
                            "N/D"
                        } else {
                            val v = Formula(c.formula).eval(bytes)
                            synchronized(candidateValues) { candidateValues[key] = v }
                            fmtAuto(v)
                        }
                    } catch (e: ObdTimeoutException) {
                        "T/O"
                    } catch (e: IllegalArgumentException) {
                        "ERR"
                    }
                    show(key, text)
                }
            }

            // Testigo de presión con el sensor GM, si responde (y no se eligió otro en el escáner)
            val oilBar = readings[OIL_PRESSURE_CMD]
            val useBarSensor = when (oilSensorType) {
                OilSensorType.PRESSURE -> true
                OilSensorType.SWITCH -> false
                OilSensorType.AUTO -> oilPressureSource == null
            }
            if (!oilFromCar && useBarSensor && oilBar != null) {
                oilSensorOk = true
                setLamp(lampOilPressure, "PRESIÓN ACEITE", if (oilBar < OIL_LOW_BAR) Lamp.ALERT else Lamp.OK)
            }

            // Regeneraciones del FAP
            regen.update(readings)?.let { onRegenEvent(it, RegenMonitor.soot(readings)) }
            if (regen.active) {
                regen.onRpm(readNumber(conn, "010C") { b -> if (b.size >= 2) (b[0] * 256 + b[1]) / 4.0 else null })
                    ?.let { onRegenEvent(it) }
            }
            updateBanner(regen.active, RegenMonitor.soot(readings))
            dicTick(conn, readings)

            delay(100)
        }
    }

    // ---------------------------------------------------------------- PIDs personalizados

    private fun showAddPidDialog() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }

        fun field(hintText: String, initial: String = "", caps: Boolean = false): EditText =
            EditText(this).apply {
                hint = hintText
                setText(initial)
                isSingleLine = true
                inputType = if (caps) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
                else InputType.TYPE_CLASS_TEXT
                box.addView(this)
            }

        val name = field("Nombre (ej. Hollín FAP)")
        val header = field("Cabecera ECU (ej. 7E0)", "7E0", caps = true)
        val command = field("Comando (ej. 22XXXX)", "22", caps = true)
        val formula = field("Fórmula con A, B, C… (ej. (A*256+B)/100)", caps = true)
        val unit = field("Unidad (ej. g, %, km)")

        val dialog = AlertDialog.Builder(this)
            .setTitle("Nuevo PID personalizado")
            .setView(box)
            .setPositiveButton("Guardar", null)
            .setNegativeButton("Cancelar", null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val pid = CustomPid(
                    name = name.text.toString().trim(),
                    header = header.text.toString().trim().uppercase(),
                    command = command.text.toString().replace(" ", "").uppercase(),
                    formula = formula.text.toString().trim().uppercase(),
                    unit = unit.text.toString().trim()
                )
                val error = pid.validate()
                if (error != null) {
                    toast(error)
                } else {
                    customPids = customPids + pid
                    CustomPidStore.save(this, customPids)
                    buildGrid()
                    dialog.dismiss()
                }
            }
        }
        dialog.show()
    }

    private fun confirmDelete(pid: CustomPid) {
        AlertDialog.Builder(this)
            .setTitle("¿Borrar «${pid.name}»?")
            .setPositiveButton("Borrar") { _, _ ->
                customPids = customPids - pid
                CustomPidStore.save(this, customPids)
                buildGrid()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    // ---------------------------------------------------------------- Regeneraciones del FAP

    /** [soot]: saturación del filtro en ese momento (para decir cómo ha quedado al terminar). */
    private fun onRegenEvent(event: RegenMonitor.Event, soot: Double? = null) {
        lastRegenEvent = event to System.currentTimeMillis()
        val left = soot?.let { Math.round(it).toInt().coerceIn(0, 100) }
        val (title, text) = when (event) {
            RegenMonitor.Event.STARTED ->
                "Regeneración del FAP iniciada" to "Sigue conduciendo a ritmo constante y no apagues el motor hasta que termine."
            RegenMonitor.Event.FINISHED ->
                "Regeneración del FAP terminada" to (left?.let { "El filtro se ha limpiado: ha quedado al $it %." }
                    ?: "El filtro se ha limpiado correctamente.")
            RegenMonitor.Event.INTERRUPTED ->
                "Regeneración del FAP interrumpida" to "Se cortó antes de terminar. En el próximo viaje intenta conducir 15–20 minutos seguidos."
        }
        if (event != RegenMonitor.Event.STARTED && dicShowing) {
            dicFinalText = "FAP\r\nRegeneracion\r\n" + (if (event == RegenMonitor.Event.FINISHED) "completada" else "interrumpida") +
                (left?.let { "\r\nFiltro al $it%" } ?: "")
            dicFinalUntil = System.currentTimeMillis() + DIC_FINAL_MS
            dicFinalToneDone = false
        }
        if (event != RegenMonitor.Event.STARTED) {
            val key = if (event == RegenMonitor.Event.FINISHED) "regen_finished" else "regen_interrupted"
            prefs.edit()
                .putInt(key, prefs.getInt(key, 0) + 1)
                .putLong("regen_last_time", System.currentTimeMillis())
                .putString("regen_last_result", event.name)
                .apply()
        }
        runOnUiThread { toast(title) }
        notifyUser(title, text)
        when (event) {
            RegenMonitor.Event.STARTED -> popup("🔥", title, "Sigue conduciendo y no apagues el motor", COLOR_ORANGE)
            RegenMonitor.Event.FINISHED -> popup("✅", title,
                left?.let { "Filtro al $it %" } ?: "El filtro se ha limpiado correctamente", 0xFF2E7D32.toInt())
            RegenMonitor.Event.INTERRUPTED -> popup("⚠️", title, "En el próximo viaje conduce 15–20 min seguidos", COLOR_RED)
        }
    }

    /** Franja de aviso encima de las casillas. */
    private fun updateBanner(active: Boolean, soot: Double?) = runOnUiThread {
        lastBannerActive = active
        lastBannerSoot = soot
        val recent = lastRegenEvent?.takeIf { System.currentTimeMillis() - it.second < 60_000 }
        val message: String?
        val bannerColor: Int
        val thermo = thermostatAlert
        when {
            thermo != null && !active -> {
                message = thermo
                bannerColor = COLOR_RED
            }
            heatAlert != null && !active -> {
                message = heatAlert
                bannerColor = COLOR_ORANGE
            }
            active -> {
                message = "🔥 Regenerando el FAP · sigue conduciendo y no apagues el motor"
                bannerColor = COLOR_ORANGE
            }
            recent?.first == RegenMonitor.Event.FINISHED -> {
                message = "✔ Regeneración del FAP terminada"
                bannerColor = 0xFF2E7D32.toInt()
            }
            recent?.first == RegenMonitor.Event.INTERRUPTED -> {
                message = "⚠ Regeneración interrumpida · la próxima vez conduce 15–20 min seguidos"
                bannerColor = COLOR_RED
            }
            soot != null && soot >= 80 -> {
                message = "FAP al ${soot.toInt()} % · haz 15–20 min por autovía a más de 2.000 rpm para que se limpie"
                bannerColor = COLOR_RED
            }
            else -> {
                message = null
                bannerColor = 0
            }
        }
        if (message == null) {
            regenBanner.visibility = View.GONE
        } else {
            regenBanner.text = message
            regenBanner.background = GradientDrawable().apply {
                setColor(bannerColor)
                cornerRadius = dp(10).toFloat()
            }
            regenBanner.visibility = View.VISIBLE
        }
    }

    private fun askNotificationPermissionOnce() {
        if (Build.VERSION.SDK_INT < 33) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        if (prefs.getBoolean("notif_asked", false)) return
        prefs.edit().putBoolean("notif_asked", true).apply()
        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    @SuppressLint("MissingPermission")
    private fun notifyUser(title: String, text: String) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ALERTS, "Avisos del coche", NotificationManager.IMPORTANCE_HIGH)
            )
        }
        val notification = NotificationCompat.Builder(this, CHANNEL_ALERTS)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .build()
        manager.notify(notificationId++, notification)
    }

    // ---------------------------------------------------------------- Importar / exportar PIDs

    private fun showImportExport() {
        AlertDialog.Builder(this)
            .setTitle("PIDs personalizados")
            .setItems(arrayOf("Importar archivo CSV (formato Torque)", "Pegar texto CSV", "Exportar mis PIDs")) { _, which ->
                when (which) {
                    0 -> try {
                        openCsvLauncher.launch(arrayOf("text/*", "application/csv", "application/octet-stream"))
                    } catch (e: ActivityNotFoundException) {
                        toast("No hay gestor de archivos: usa «Pegar texto CSV»")
                    }
                    1 -> showPasteCsv()
                    2 -> exportPids()
                }
            }
            .setNegativeButton("Cerrar", null)
            .show()
    }

    private fun showPasteCsv() {
        val input = EditText(this).apply {
            hint = "Nombre,Corto,22XXXX,(A*256+B)/10,0,100,°C,7E0"
            minLines = 6
            gravity = Gravity.TOP or Gravity.START
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(makeText(
                "Una línea por PID: Nombre, Nombre corto, Comando, Fórmula, Mín, Máx, Unidad, Cabecera.",
                13f, 0xFFDDDDDD.toInt()
            ).apply { gravity = Gravity.START })
            addView(input)
        }
        AlertDialog.Builder(this)
            .setTitle("Pegar PIDs")
            .setView(box)
            .setPositiveButton("Importar") { _, _ -> importPidsText(input.text.toString()) }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun importPidsText(text: String) {
        val result = PidImport.parse(text)
        val existing = customPids.map { it.header + it.command }.toSet()
        val fresh = result.pids.filter { (it.header + it.command) !in existing }.distinctBy { it.header + it.command }
        val repeated = result.pids.size - fresh.size

        val msg = StringBuilder()
        msg.append("Se añadirán ${fresh.size} PIDs.")
        if (repeated > 0) msg.append("\n$repeated ya estaban y se omiten.")
        if (result.skipped.isNotEmpty()) {
            msg.append("\n\n${result.skipped.size} líneas no válidas:\n")
            msg.append(result.skipped.take(8).joinToString("\n") { "• $it" })
            if (result.skipped.size > 8) msg.append("\n…")
        }
        if (fresh.isEmpty()) {
            AlertDialog.Builder(this).setTitle("Nada que importar").setMessage(msg.toString())
                .setPositiveButton("OK", null).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Importar PIDs")
            .setMessage(msg.toString())
            .setPositiveButton("Añadir") { _, _ ->
                customPids = customPids + fresh
                CustomPidStore.save(this, customPids)
                buildGrid()
                toast("Importados ${fresh.size} PIDs")
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun exportPids() {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "nando_OBD2 · PIDs personalizados")
            putExtra(Intent.EXTRA_TEXT, PidImport.toCsv(customPids.filter { it.source.isEmpty() }))
        }
        try {
            startActivity(Intent.createChooser(send, "Exportar PIDs"))
        } catch (e: ActivityNotFoundException) {
            toast("No hay ninguna app para compartir")
        }
    }

    // ---------------------------------------------------------------- Módulos GMLAN

    /**
     * Sección «Resto de módulos» de Códigos de avería: busca los módulos GMLAN (ABS, airbag, carrocería,
     * cuadro, climatizador…) en el bus principal y, con adaptadores STN, también en el de confort.
     * Devuelve la vista y una función para cancelar la búsqueda al cerrar.
     */
    private fun modulesSection(conn: ObdConnection): Pair<LinearLayout, () -> Unit> {
        val info = makeText(
            "ABS, airbag, carrocería, cuadro, climatizador, aparcamiento… Tarda unos segundos. Con el contacto puesto.",
            14f, 0xFFDDDDDD.toInt()
        ).apply { gravity = Gravity.START }
        val progress = makeText("", 15f, Color.WHITE).apply { gravity = Gravity.START }
        val results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val btnScan = Button(this).apply { text = "Buscar en todos los módulos" }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(makeText("Resto de módulos", 18f, 0xFFFF9800.toInt()).apply {
                gravity = Gravity.START
                setPadding(0, dp(20), 0, dp(4))
            })
            addView(info)
            addView(btnScan)
            addView(progress)
            addView(results)
        }
        var job: Job? = null

        fun scan() {
            btnScan.isEnabled = false
            results.removeAllViews()
            job = lifecycleScope.launch(Dispatchers.IO) {
                val found = mutableListOf<FoundModule>()
                var msCan = false
                try {
                    // 2) Bus principal: se pregunta a todos a la vez; si nadie contesta, uno a uno
                    runOnUiThread { progress.text = "Buscando módulos…" }
                    var main = conn.gmlanDiscover()
                    if (main.isEmpty()) main = GMLAN_REQUEST_IDS.filter { isActive && conn.gmlanProbe(it) }.map { it to -1 }
                    for ((id, addr) in main) {
                        if (!isActive) break
                        runOnUiThread { progress.text = "Leyendo ${moduleName(id, addr)}… · ${found.size} encontrados" }
                        found.add(FoundModule(id, addr, false, conn.gmlanReadDtcs(id)))
                    }

                    // 3) Bus de confort (climatizador, cuadro, airbag…): solo adaptadores STN como el vLinker MC
                    if (isActive && conn.isStn() && conn.useMsCan(true)) {
                        msCan = true
                        runOnUiThread { progress.text = "Buscando en el bus de confort…" }
                        for ((id, addr) in conn.gmlanDiscover()) {
                            if (!isActive) break
                            runOnUiThread { progress.text = "Leyendo ${moduleName(id, addr)}… · ${found.size} encontrados" }
                            found.add(FoundModule(id, addr, true, conn.gmlanReadDtcs(id)))
                        }
                    }
                } catch (e: IOException) {
                    runOnUiThread { progress.text = "Error: ${e.message}" }
                } finally {
                    try {
                        if (msCan) conn.useMsCan(false)
                        conn.restoreDefaults()
                    } catch (e: IOException) { }
                }
                withContext(Dispatchers.Main) {
                    btnScan.isEnabled = true
                    progress.text = if (found.isEmpty()) "No ha respondido ningún módulo GMLAN." else "${found.size} módulos encontrados."
                    for (m in found) addModuleView(results, conn, m) { scan() }
                    if (found.any { !it.codes.isNullOrEmpty() }) results.addView(Button(this@MainActivity).apply {
                        text = "Borrar los códigos de todos los módulos"
                        setOnClickListener { confirmClearAllModules(conn, found) { scan() } }
                    })
                }
            }
        }

        btnScan.setOnClickListener { scan() }
        return box to { job?.cancel() }
    }

    /** Módulo encontrado: id de petición, dirección GM (-1 si no se sabe), bus de confort y sus códigos. */
    private data class FoundModule(val id: Int, val address: Int, val msCan: Boolean, val codes: List<Pair<Int, Int>>?)

    /**
     * Nombre del módulo: por la dirección de diagnóstico GM (la misma en todos los Opel/GM de esa época)
     * o, si no se sabe, por el id de petición (comprobado con OPL Monitor en el Insignia, 30/12/2026).
     */
    private fun moduleName(id: Int, address: Int): String = GM_MODULE_BY_ADDRESS[address] ?: GM_MODULE_BY_ID[id]
        ?: (String.format("Módulo 0x%03X", id) + if (address >= 0) String.format(" (dir. %02X)", address) else "")

    private fun isKnownModule(id: Int, address: Int) = address in GM_MODULE_BY_ADDRESS || id in GM_MODULE_BY_ID

    private fun addModuleView(
        box: LinearLayout,
        conn: ObdConnection,
        module: FoundModule,
        onCleared: () -> Unit
    ) {
        val moduleId = module.id
        val codes = module.codes
        val title = moduleName(module.id, module.address) +
            (if (isKnownModule(module.id, module.address)) String.format("  · 0x%03X", module.id) else "") +
            if (module.msCan) "  · bus de confort" else ""
        box.addView(makeText(title, 18f, 0xFFFF9800.toInt()).apply {
            gravity = Gravity.START
            setPadding(0, dp(14), 0, dp(2))
        })
        when {
            codes == null -> box.addView(makeText("No permite leer códigos con GMLAN", 14f, 0xFFAAAAAA.toInt()).apply { gravity = Gravity.START })
            codes.isEmpty() -> box.addView(makeText("Sin códigos ✓", 15f, 0xFF66BB6A.toInt()).apply { gravity = Gravity.START })
            else -> {
                for ((dtc, ftb) in codes) {
                    val code = Dtc.decode(dtc shr 8, dtc and 0xFF)
                    box.addView(LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(0, dp(4), 0, dp(6))
                        setOnClickListener { searchCode(code) }
                        addView(makeText(String.format("%s  (tipo %02X)", code, ftb), 20f, Color.WHITE).apply {
                            gravity = Gravity.START
                            typeface = Typeface.MONOSPACE
                        })
                        addView(makeText(DtcDatabase.describe(this@MainActivity, code), 14f, 0xFFDDDDDD.toInt()).apply {
                            gravity = Gravity.START
                        })
                    })
                }
                box.addView(Button(this).apply {
                    text = "Borrar códigos de este módulo"
                    setOnClickListener { confirmClearModule(conn, module, onCleared) }
                })
            }
        }
    }

    /** Borra un módulo; si está en el bus de confort, cambia a ese bus y vuelve después. */
    private fun clearModule(conn: ObdConnection, m: FoundModule): Boolean {
        if (!m.msCan) return conn.gmlanClearDtcs(m.id)
        if (!conn.useMsCan(true)) return false
        return try { conn.gmlanClearDtcs(m.id) } finally { conn.useMsCan(false) }
    }

    private fun confirmClearAllModules(conn: ObdConnection, modules: List<FoundModule>, onDone: () -> Unit) {
        val withCodes = modules.filter { !it.codes.isNullOrEmpty() }
        AlertDialog.Builder(this)
            .setTitle("¿Borrar los códigos de todos los módulos?")
            .setMessage(
                "Se borrarán los códigos de: " + withCodes.joinToString(", ") { moduleName(it.id, it.address) } + ".\n\n" +
                    "Hazlo con el contacto puesto y el motor parado.\n\n" +
                    "Borrar no repara nada: si la avería sigue, el código volverá. " +
                    "Si hay códigos del airbag o de los frenos, revisa la causa en un taller antes de borrar."
            )
            .setPositiveButton("Borrar todos") { _, _ ->
                lifecycleScope.launch(Dispatchers.IO) {
                    val failed = mutableListOf<String>()
                    for (m in withCodes) {
                        val ok = try { clearModule(conn, m) } catch (e: IOException) { false }
                        if (!ok) failed.add(moduleName(m.id, m.address))
                    }
                    try { conn.restoreDefaults() } catch (e: IOException) { }
                    Stats.track("codigos_borrados", mapOf("modulos" to withCodes.size, "fallidos" to failed.size))
                    withContext(Dispatchers.Main) {
                        toast(if (failed.isEmpty()) "Códigos borrados en ${withCodes.size} módulos"
                              else "No confirmaron el borrado: " + failed.joinToString(", "))
                        onDone()
                    }
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun confirmClearModule(conn: ObdConnection, module: FoundModule, onDone: () -> Unit) {
        AlertDialog.Builder(this)
            .setTitle("¿Borrar los códigos de ${moduleName(module.id, module.address)}?")
            .setMessage(
                "Hazlo con el contacto puesto y el motor parado.\n\n" +
                    "Borrar no repara nada: si la avería sigue, el código volverá. " +
                    "Con el airbag o los frenos, revisa la causa en un taller antes de borrar."
            )
            .setPositiveButton("Borrar") { _, _ ->
                lifecycleScope.launch(Dispatchers.IO) {
                    val ok = try { clearModule(conn, module) } catch (e: IOException) { false }
                    withContext(Dispatchers.Main) {
                        toast(if (ok) "Códigos borrados" else "El módulo no confirmó el borrado")
                        onDone()
                    }
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    // ---------------------------------------------------------------- Ajustes del vehículo

    /** La casilla de presión en bar no tiene sentido en motores con manocontacto. */
    private fun hiddenByVehicle(c: CustomPid) =
        (c.command == OIL_PRESSURE_CMD && oilSensorType == OilSensorType.SWITCH) ||
            (!gmCar && isGmOnly(c)) ||
            (!evCar && CustomPidStore.isEv(c)) ||
            (c.source == ObdbProfile.SOURCE && obdbDiscovery?.isAnswered(c) != true)

    /** Datos incluidos de serie que solo existen en Opel / GM (DIDs 22xxxx y módulos GMLAN 24x). Los PID que añade el usuario se respetan. */
    private fun isGmOnly(c: CustomPid) = c.source.isEmpty() &&
        (c.header.startsWith("24") || CustomPidStore.known(c.header, c.command) != null)

    private fun hasRealtimeOilSource() =
        oilSensorType != OilSensorType.PRESSURE && oilPressureSource != null

    private fun showVehicleSettings() {
        val labels = arrayOf(
            "Automático",
            "Sensor de presión (marca bar)",
            "Manocontacto ON/OFF (solo testigo)"
        )
        val switchInfo = oilPressureSource?.let { "Manocontacto configurado: ${it.describe()}" }
            ?: "Manocontacto sin configurar: búscalo en Más ⋮ → Escáner de PIDs"
        val info = makeText(
            "Tipo de sensor de presión de aceite de tu motor.\n\n" +
                "• Automático: usa el sensor en bar si responde; si no, el manocontacto o los códigos de avería.\n" +
                "• Sensor de presión: el motor mide la presión (casilla en bar).\n" +
                "• Manocontacto: el motor solo sabe si hay presión o no; se oculta la casilla en bar.\n\n" +
                switchInfo,
            14f, 0xFFDDDDDD.toInt()
        ).apply {
            gravity = Gravity.START
            setPadding(dp(24), dp(8), dp(24), 0)
        }
        AlertDialog.Builder(this)
            .setTitle("Ajustes del vehículo")
            .setView(info)
            .setNeutralButton("Marca del coche…") { _, _ -> showBrandSettings() }
            .setSingleChoiceItems(labels, oilSensorType.ordinal) { dialog, which ->
                oilSensorType = OilSensorType.values()[which]
                prefs.edit().putString("oil_sensor_type", oilSensorType.name).apply()
                oilSensorOk = false
                lampStates.remove(lampOilPressure)
                setLamp(lampOilPressure, "PRESIÓN ACEITE", Lamp.UNKNOWN)
                buildGrid()
                dialog.dismiss()
                if (oilSensorType == OilSensorType.SWITCH && oilPressureSource == null) {
                    toast("Ahora busca el manocontacto en Más ⋮ → Escáner de PIDs")
                }
            }
            .setNegativeButton("Cerrar", null)
            .show()
    }

    // ---------------------------------------------------------------- Testigos de aceite

    private fun resetOilLamps() {
        if (!oilFromCar) setLamp(lampOilPressure, "PRESIÓN ACEITE", Lamp.UNKNOWN)
        setLamp(lampOilLevel, "NIVEL ACEITE", Lamp.UNKNOWN)
    }

    /** Verde = sin avisos, rojo parpadeando = la centralita registra el código, gris = sin datos. */
    private fun setLamp(view: TextView, label: String, state: Lamp) = runOnUiThread {
        if (lampStates[view] == state) return@runOnUiThread   // sin cambios: no reiniciar el parpadeo
        val wasAlert = lampStates[view] == Lamp.ALERT
        lampStates[view] = state
        // Aviso de aceite: pitido (y notificación si la app está en segundo plano)
        if (state == Lamp.ALERT && !wasAlert && (view === lampOilPressure || view === lampOilLevel)) {
            beep()
            if (view === lampOilPressure) dicAlert("presion_aceite", "ATENCION\r\nPresion de\r\naceite baja\r\nPara el motor")
            else dicAlert("nivel_aceite", "ATENCION\r\nNivel de\r\naceite bajo\r\nRevisalo")
            if (inBackground) {
                notifyUser("⚠ $label", "Revisa el aceite del motor lo antes posible.")
                popup("🛢️", "⚠ $label", "Revisa el aceite del motor lo antes posible", COLOR_RED)
            }
        }
        val lampColor = when (state) {
            Lamp.UNKNOWN -> 0xFF5A5A5A.toInt()
            Lamp.OK -> 0xFF2E7D32.toInt()
            Lamp.ALERT -> COLOR_RED
        }
        view.text = (if (state == Lamp.ALERT) "⚠ " else "● ") + label
        view.background = GradientDrawable().apply {
            setColor(lampColor)
            cornerRadius = dp(10).toFloat()
        }
        lampAnimators.remove(view)?.cancel()
        view.alpha = 1f
        if (state == Lamp.ALERT) {
            lampAnimators[view] = ObjectAnimator.ofFloat(view, "alpha", 1f, 0.2f).apply {
                duration = 450
                repeatMode = ValueAnimator.REVERSE
                repeatCount = ValueAnimator.INFINITE
                start()
            }
        }
    }

    private fun checkOil(conn: ObdConnection) {
        val stored = try { Dtc.parse(conn.query(STD_HEADER, "03", 5000)) } catch (e: ObdTimeoutException) { null }
        val pending = try { Dtc.parse(conn.query(STD_HEADER, "07", 5000)) } catch (e: ObdTimeoutException) { null }
        if (stored == null && pending == null) return   // sin respuesta: se dejan como estaban
        val codes = (stored ?: emptyList()) + (pending ?: emptyList())
        if (!oilFromCar && !hasRealtimeOilSource() && !oilSensorOk) {
            setLamp(lampOilPressure, "PRESIÓN ACEITE",
                if (codes.any { it in OIL_PRESSURE_CODES }) Lamp.ALERT else Lamp.OK)
        }
        setLamp(lampOilLevel, "NIVEL ACEITE",
            if (codes.any { it in OIL_LEVEL_CODES }) Lamp.ALERT else Lamp.OK)
    }

    // ---------------------------------------------------------------- Escáner de PIDs

    private fun showScanner() {
        val conn = connection
        if (conn == null) {
            toast("Conecta primero el adaptador")
            return
        }

        val info = makeText(
            "Busca el manocontacto de presión de aceite comparando la centralita del motor en dos momentos.\n\n" +
                "1) Contacto puesto y motor PARADO → pulsa el paso 1 (tarda unos minutos).\n" +
                "2) Arranca el motor → pulsa el paso 2 (es rápido).\n\n" +
                "Las lecturas normales se pausan mientras esta ventana está abierta.",
            14f, 0xFFDDDDDD.toInt()
        ).apply { gravity = Gravity.START }

        val ranges = EditText(this).apply {
            setText(prefs.getString("scan_ranges", PidScanner.DEFAULT_RANGES))
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
            hint = "Rangos (hex), ej. 1000-14FF, 3000-33FF"
        }
        val btnOff = Button(this).apply { text = "1 · Escanear con motor parado" }
        val btnOn = Button(this).apply { text = "2 · Leer con motor en marcha" }
        val btnShare = Button(this).apply { text = "Compartir resultados" }
        val progress = makeText("", 15f, Color.WHITE).apply { gravity = Gravity.START }
        val results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        val current = oilPressureSource
        val sourceText = makeText(
            if (current != null) "Presión de aceite en tiempo real: ${current.describe()}" else "",
            13f, 0xFF66BB6A.toInt()
        ).apply { gravity = Gravity.START }

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(8))
            addView(info)
            addView(ranges)
            addView(btnOff)
            addView(btnOn)
            addView(progress)
            addView(results)
            addView(btnShare)
            addView(sourceText)
            if (current != null) {
                addView(Button(this@MainActivity).apply {
                    text = "Volver a usar los códigos de avería"
                    setOnClickListener {
                        LampSource.clear(prefs, "oil_pressure")
                        oilPressureSource = null
                        sourceText.text = "Testigo de presión: según códigos de avería"
                        visibility = android.view.View.GONE
                    }
                })
            }
        }

        fun refreshButtons(running: Boolean) {
            btnOff.isEnabled = !running
            btnOn.isEnabled = !running && scanOff.isNotEmpty()
            btnShare.isEnabled = !running && scanOff.isNotEmpty()
        }

        fun showCandidates() {
            results.removeAllViews()
            val list = PidScanner.candidates(scanOff, scanOn)
            if (list.isEmpty()) {
                results.addView(makeText("Ningún dato cambió en un solo bit. Prueba con otros rangos o comparte los resultados.", 14f, 0xFFAAAAAA.toInt()).apply { gravity = Gravity.START })
                return
            }
            results.addView(makeText("Valores encontrados (toca para usar):", 15f, 0xFFFF9800.toInt()).apply {
                gravity = Gravity.START
                setPadding(0, dp(8), 0, dp(4))
            })
            results.addView(Button(this).apply {
                text = "Añadir todos a Valores detectados"
                setOnClickListener {
                    var added = 0
                    for (cand in list.take(30)) {
                        val pid = CustomPid(
                            "Candidato", "7E0", PidScanner.command(cand.did),
                            "{${'A' + cand.byteIndex}:${Integer.numberOfTrailingZeros(cand.mask)}}", ""
                        )
                        if (addToCandidates(pid)) added++
                    }
                    toast("Añadidos $added a Valores detectados")
                }
            })
            for (c in list.take(30)) {
                val label = String.format(
                    "%s · byte %c · bit %d:  %02X → %02X",
                    PidScanner.command(c.did), 'A' + c.byteIndex,
                    Integer.numberOfTrailingZeros(c.mask), c.offByte, c.onByte
                )
                results.addView(makeText(label, 15f, Color.WHITE).apply {
                    gravity = Gravity.START
                    typeface = Typeface.MONOSPACE
                    setPadding(0, dp(6), 0, dp(6))
                    setOnClickListener { chooseCandidate(c, sourceText) }
                })
            }
        }

        btnOff.setOnClickListener {
            val parsed = PidScanner.parseRanges(ranges.text.toString())
            if (parsed == null) {
                toast("Rangos no válidos. Ejemplo: 1000-14FF, 3000-33FF")
                return@setOnClickListener
            }
            prefs.edit().putString("scan_ranges", ranges.text.toString()).apply()
            results.removeAllViews()
            refreshButtons(true)
            val total = parsed.sumOf { it.last - it.first + 1 }
            scanJob = lifecycleScope.launch(Dispatchers.IO) {
                val found = LinkedHashMap<Int, IntArray>()
                var done = 0
                try {
                    for (range in parsed) for (did in range) {
                        if (!isActive) break
                        val bytes = try {
                            conn.query("7E0", PidScanner.command(did), 1000)
                        } catch (e: ObdTimeoutException) {
                            null
                        }
                        if (bytes != null && bytes.isNotEmpty()) found[did] = bytes
                        done++
                        if (done % 8 == 0 || done == total) {
                            val msg = String.format("Escaneando %04X · %d / %d · %d responden", did, done, total, found.size)
                            runOnUiThread { progress.text = msg }
                        }
                    }
                } catch (e: IOException) {
                    runOnUiThread { progress.text = "Error: ${e.message}" }
                }
                scanOff = found
                scanOn = emptyMap()
                withContext(Dispatchers.Main) {
                    progress.text = "Paso 1 terminado: ${found.size} datos responden. Arranca el motor y pulsa el paso 2."
                    refreshButtons(false)
                }
            }
        }

        btnOn.setOnClickListener {
            refreshButtons(true)
            scanJob = lifecycleScope.launch(Dispatchers.IO) {
                val read = LinkedHashMap<Int, IntArray>()
                try {
                    for (did in scanOff.keys) {
                        if (!isActive) break
                        val bytes = try {
                            conn.query("7E0", PidScanner.command(did), 1000)
                        } catch (e: ObdTimeoutException) {
                            null
                        }
                        if (bytes != null) read[did] = bytes
                        runOnUiThread { progress.text = "Leyendo ${read.size} / ${scanOff.size}…" }
                    }
                } catch (e: IOException) {
                    runOnUiThread { progress.text = "Error: ${e.message}" }
                }
                scanOn = read
                withContext(Dispatchers.Main) {
                    progress.text = "Paso 2 terminado."
                    showCandidates()
                    refreshButtons(false)
                    offerScanUpload(scanOff, scanOn)
                }
            }
        }

        btnShare.setOnClickListener {
            val text = PidScanner.report(scanOff, scanOn)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "nando_OBD2 · escaneo de PIDs")
                putExtra(Intent.EXTRA_TEXT, text)
            }
            try {
                startActivity(Intent.createChooser(send, "Compartir resultados"))
            } catch (e: ActivityNotFoundException) {
                toast("No hay ninguna app para compartir")
            }
        }

        refreshButtons(false)
        if (scanOff.isNotEmpty()) {
            progress.text = "Hay un escaneo anterior con ${scanOff.size} datos."
            if (scanOn.isNotEmpty()) showCandidates()
        }

        scannerOpen = true
        AlertDialog.Builder(this)
            .setTitle("Escáner de PIDs")
            .setView(ScrollView(this).apply { addView(box) })
            .setNegativeButton("Cerrar", null)
            .setOnDismissListener {
                scanJob?.cancel()
                scannerOpen = false
            }
            .show()
    }

    /**
     * Si el escáner encontró datos que la app no conoce, se envían al desarrollador para estudiarlos.
     * Con las estadísticas aceptadas se envía solo (avisando); si no, se pregunta antes.
     */
    private fun offerScanUpload(off: Map<Int, IntArray>, on: Map<Int, IntArray>) {
        val unknown = off.keys.filter { did ->
            val cmd = PidScanner.command(did)
            CustomPidStore.known("7E0", cmd) == null && customPids.none { it.command.equals(cmd, true) }
        }
        // Solo cuentan como «nuevos» los que cambian entre motor parado y en marcha: los fijos
        // (ceros, FF, configuración) no ayudan a identificar nada. Siguen yendo en la tabla completa.
        val newDids = unknown.filter { did -> on[did]?.let { !it.contentEquals(off[did]) } ?: false }
        if (newDids.isEmpty()) return
        val address = prefs.getString("last_device", null)
        val info = address?.let { prefs.getString(KEY_VIN_PREFIX + it, null) }?.takeIf { it.isNotEmpty() }?.let { Vin.decode(it) }
        val car = prefs.getString(KEY_DETECTED_CAR, null)?.takeIf { it.isNotBlank() } ?: info?.make ?: "?"
        val year = prefs.getString(KEY_DETECTED_YEAR, null)?.takeIf { it.isNotBlank() } ?: info?.modelYear?.toString() ?: "?"
        val log = buildString {
            append("ESCÁNER DE PIDs · ${newDids.size} datos nuevos que cambian con el motor en marcha · ")
            append("${unknown.size - newDids.size} desconocidos fijos · ${off.size} responden\n")
            append("Coche: $car · Año: $year\n")
            // Nunca el bastidor completo: solo fabricante y código de modelo
            info?.let { append("VIN (sin número de serie): ${it.vin.take(8)} · ${it.make}\n") }
            append("Dispositivo: ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE}\n")
            append("Nuevos (cambian): ").append(newDids.joinToString(", ") { PidScanner.command(it) }).append("\n\n")
            append(PidScanner.report(off, on))
        }
        val note = "Escáner · ${newDids.size} nuevos · $car $year".trim()
        fun upload() = lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { uploadCanLog(log, note) }
            toast(if (result.startsWith("Registro enviado")) "📤 ${newDids.size} datos nuevos enviados al desarrollador. ¡Gracias!" else result)
            Stats.track("escaner_enviado", mapOf("nuevos" to newDids.size))
        }
        if (Stats.consent() == true) {
            upload()
        } else {
            AlertDialog.Builder(this)
                .setTitle("🔍 ${newDids.size} datos nuevos")
                .setMessage(
                    "El escáner ha encontrado datos que la app todavía no conoce. ¿Los envías al desarrollador " +
                        "para estudiarlos y añadirlos? Solo se envían los valores leídos, la marca, el modelo y el año " +
                        "(nunca el bastidor completo ni la ubicación)."
                )
                .setPositiveButton("Enviar") { _, _ -> upload() }
                .setNegativeButton("No", null)
                .show()
        }
    }

    private fun chooseCandidate(c: PidScanner.Candidate, sourceText: TextView) {
        val cmd = PidScanner.command(c.did)
        AlertDialog.Builder(this)
            .setTitle(cmd)
            .setItems(arrayOf("Usar para el testigo de PRESIÓN DE ACEITE", "Añadir como PID personalizado", "Añadir a Valores detectados")) { _, which ->
                when (which) {
                    0 -> {
                        val src = c.toLampSource()
                        src.save(prefs, "oil_pressure")
                        oilPressureSource = src
                        sourceText.text = "Presión de aceite en tiempo real: ${src.describe()}"
                        toast("Testigo de presión configurado. Compruébalo parando y arrancando el motor.")
                    }
                    1 -> {
                        val pid = CustomPid(
                            name = "DID $cmd",
                            header = "7E0",
                            command = cmd,
                            formula = ('A' + c.byteIndex).toString(),
                            unit = ""
                        )
                        if (customPids.none { it.command == pid.command }) {
                            customPids = customPids + pid
                            CustomPidStore.save(this, customPids)
                            buildGrid()
                        }
                        toast("Añadido a la pantalla")
                    }
                    2 -> {
                        val cand = CustomPid(
                            "Candidato", "7E0", cmd,
                            "{${'A' + c.byteIndex}:${Integer.numberOfTrailingZeros(c.mask)}}", ""
                        )
                        toast(if (addToCandidates(cand)) "Añadido a Valores detectados" else "Ya estaba en Valores detectados")
                    }
                }
            }
            .show()
    }

    // ---------------------------------------------------------------- Códigos de avería

    private fun showDtcDialog() {
        val conn = connection
        if (conn == null) {
            toast("Conecta primero el adaptador")
            return
        }
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(8))
            addView(makeText("Leyendo…", 16f, Color.WHITE))
        }
        val (modules, cancelModules) = modulesSection(conn)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(makeText("Motor", 20f, Color.WHITE).apply {
                gravity = Gravity.START
                setPadding(dp(20), dp(4), dp(20), 0)
            })
            addView(list)
            addView(modules.apply { setPadding(dp(20), 0, dp(20), dp(12)) })
        }
        val scroll = ScrollView(this).apply { addView(root) }

        dtcOpen = true
        val dialog = AlertDialog.Builder(this)
            .setTitle("Códigos de avería")
            .setView(scroll)
            .setPositiveButton("Leer de nuevo", null)
            .setNeutralButton("Borrar códigos del motor", null)
            .setNegativeButton("Cerrar", null)
            .setOnDismissListener {
                cancelModules()
                dtcOpen = false
            }
            .create()

        fun refresh() {
            list.removeAllViews()
            list.addView(makeText("Leyendo…", 16f, Color.WHITE))
            lifecycleScope.launch(Dispatchers.IO) {
                val result = readDtcs(conn)
                withContext(Dispatchers.Main) { renderDtcs(list, result) }
            }
        }

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { refresh() }
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { confirmClearDtcs(conn) { refresh() } }
            refresh()
        }
        dialog.show()
    }

    private fun readDtcs(conn: ObdConnection): DtcResult = try {
        fun twoBytes(cmd: String): Int? = try {
            conn.query(STD_HEADER, cmd)?.let { b -> if (b.size >= 2) b[0] * 256 + b[1] else null }
        } catch (e: ObdTimeoutException) {
            null
        }
        val readiness = try {
            Readiness.parse(conn.query(STD_HEADER, "0101"))
        } catch (e: ObdTimeoutException) {
            null
        }
        val warmUps = try {
            conn.query(STD_HEADER, "0130")?.getOrNull(0)
        } catch (e: ObdTimeoutException) {
            null
        }
        DtcResult(
            stored = Dtc.parse(conn.query(STD_HEADER, "03", 5000)),
            pending = Dtc.parse(conn.query(STD_HEADER, "07", 5000)),
            error = null,
            permanent = try { Dtc.parse(conn.query(STD_HEADER, "0A", 5000)) } catch (e: ObdTimeoutException) { null },
            gm = try {
                conn.gmlanReadDtcs(0x7E0)?.map { (dtc, _) -> Dtc.decode(dtc shr 8, dtc and 0xFF) }
            } catch (e: Exception) {
                null
            },
            readiness = readiness,
            clearStats = ClearStats(
                kmWithMil = twoBytes("0121"),
                warmUps = warmUps,
                kmSinceClear = twoBytes("0131"),
                minutesSinceClear = twoBytes("014E")
            )
        )
    } catch (e: IOException) {
        DtcResult(null, null, e.message ?: "Error de comunicación")
    }

    private fun renderDtcs(box: LinearLayout, r: DtcResult) {
        box.removeAllViews()
        if (r.error != null) {
            box.addView(makeText("Error: ${r.error}", 16f, 0xFFFF5252.toInt()))
            return
        }
        addReadinessSection(box, r)
        addDtcSection(box, "Confirmados", r.stored)
        addDtcSection(box, "Pendientes", r.pending)
        // Permanentes: solo si la centralita los soporta (modo 0A)
        if (r.permanent != null) addDtcSection(box, "Permanentes (no se borran con la app)", r.permanent)
        // Códigos GM del motor ($A9): a veces hay alguno guardado que no sale como confirmado ni pendiente
        if (r.gm != null) addDtcSection(box, "Guardados en la centralita (GM)", r.gm)
        if (!r.stored.isNullOrEmpty() || !r.pending.isNullOrEmpty() || !r.permanent.isNullOrEmpty() || !r.gm.isNullOrEmpty()) {
            box.addView(makeText("Toca un código para buscarlo en internet.", 13f, 0xFFAAAAAA.toInt()).apply {
                setPadding(0, dp(16), 0, 0)
            })
        }
    }

    private fun addDtcSection(box: LinearLayout, title: String, codes: List<String>?) {
        box.addView(makeText(title, 18f, 0xFFFF9800.toInt()).apply {
            gravity = Gravity.START
            setPadding(0, dp(12), 0, dp(4))
        })
        when {
            codes == null -> box.addView(makeText("La centralita no responde", 15f, 0xFFAAAAAA.toInt()).apply { gravity = Gravity.START })
            codes.isEmpty() -> box.addView(makeText("Ninguno ✓", 16f, 0xFF66BB6A.toInt()).apply { gravity = Gravity.START })
            else -> for (code in codes) {
                val severity = DtcDatabase.severity(this, code)
                val (sevText, sevColor) = when (severity) {
                    3 -> "Grave: revísalo cuanto antes" to COLOR_RED
                    2 -> "Moderada: revísalo pronto" to COLOR_ORANGE
                    1 -> "Leve" to 0xFF66BB6A.toInt()
                    else -> null to 0
                }
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(0, dp(6), 0, dp(8))
                    setOnClickListener { searchCode(code) }
                    addView(makeText(code, 22f, sevColor.takeIf { it != 0 } ?: Color.WHITE).apply {
                        gravity = Gravity.START
                        typeface = Typeface.MONOSPACE
                    })
                    addView(makeText(DtcDatabase.describe(this@MainActivity, code), 15f, Color.WHITE).apply {
                        gravity = Gravity.START
                    })
                    if (sevText != null) {
                        addView(makeText(sevText, 13f, sevColor).apply { gravity = Gravity.START })
                    }
                }
                box.addView(row)
            }
        }
    }

    /** Testigo, monitores de emisiones (ITV) y datos desde el último borrado. */
    private fun addReadinessSection(box: LinearLayout, r: DtcResult) {
        fun title(t: String) = box.addView(makeText(t, 18f, 0xFFFF9800.toInt()).apply {
            gravity = Gravity.START
            setPadding(0, dp(8), 0, dp(4))
        })
        fun line(t: String, color: Int = Color.WHITE) =
            box.addView(makeText(t, 15f, color).apply { gravity = Gravity.START })

        val rd = r.readiness
        title("Estado para la ITV")
        if (rd == null) {
            line("La centralita no informa de los monitores", 0xFFAAAAAA.toInt())
        } else {
            if (rd.milOn) line("● Testigo de avería ENCENDIDO", COLOR_RED)
            else line("● Testigo de avería apagado", 0xFF66BB6A.toInt())

            val pending = rd.incomplete
            if (pending.isEmpty()) {
                line("✔ Todos los monitores listos (${rd.supported.size})", 0xFF66BB6A.toInt())
            } else {
                line("⚠ ${pending.size} de ${rd.supported.size} monitores sin completar", COLOR_ORANGE)
            }
            for (m in rd.supported) {
                line(
                    (if (m.complete) "   ✔ " else "   ✖ ") + m.name,
                    if (m.complete) 0xFFCCCCCC.toInt() else COLOR_ORANGE
                )
            }
            if (pending.isNotEmpty()) {
                line(
                    "Los monitores se completan conduciendo: varios trayectos mixtos (ciudad y carretera, " +
                        "con el motor caliente) durante unos días. Hazlo antes de pasar la ITV si has borrado códigos.",
                    0xFFAAAAAA.toInt()
                )
            }
        }

        val cs = r.clearStats
        if (cs != null && (cs.kmSinceClear != null || cs.warmUps != null || cs.kmWithMil != null)) {
            title("Desde el último borrado de códigos")
            cs.kmSinceClear?.let { line("Recorrido: $it km") }
            cs.warmUps?.let { line("Arranques con el motor calentado: $it") }
            cs.minutesSinceClear?.let { line("Tiempo con el motor en marcha: ${it / 60} h ${it % 60} min") }
            cs.kmWithMil?.let { if (it > 0) line("Con el testigo encendido: $it km", COLOR_RED) }
        }
    }

    private fun searchCode(code: String) {
        val url = "https://www.google.com/search?q=" + Uri.encode("Opel Insignia 2.0 CDTI $code")
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: ActivityNotFoundException) {
            toast("No hay navegador instalado")
        }
    }

    private fun confirmClearDtcs(conn: ObdConnection, onDone: () -> Unit) {
        AlertDialog.Builder(this)
            .setTitle("¿Borrar los códigos de avería?")
            .setMessage(
                "Hazlo con el contacto puesto y el motor parado.\n\n" +
                    "Se borran también los datos congelados y los monitores de preparación " +
                    "(tardan unos días de conducción en volver a estar listos, tenlo en cuenta antes de la ITV).\n\n" +
                    "Si la avería sigue, el código volverá a aparecer."
            )
            .setPositiveButton("Borrar") { _, _ ->
                lifecycleScope.launch(Dispatchers.IO) {
                    val ok = try {
                        val obd = conn.query(STD_HEADER, "04", 5000) != null
                        // También los códigos propios de GM guardados en la centralita
                        val gm = try { conn.gmlanClearDtcs(0x7E0) } catch (e: ObdTimeoutException) { false }
                        obd || gm
                    } catch (e: IOException) {
                        false
                    }
                    withContext(Dispatchers.Main) {
                        toast(if (ok) "Códigos borrados" else "La centralita no confirmó el borrado")
                        onDone()
                    }
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    // ---------------------------------------------------------------- Actualizaciones

    /** Última comprobación de actualizaciones (para no preguntar a GitHub demasiado a menudo) */
    private var lastUpdateCheck = 0L
    private var updateDialogShown = false

    /**
     * En las pantallas del coche la app casi nunca se cierra, así que además de al arrancar
     * se comprueba al volver a la app (como mucho cada 30 min) y cada 6 h si sigue abierta.
     */
    /** Momento en que la app pasó a primer plano (para medir el tiempo de uso) */
    private var visibleSince = 0L

    override fun onStart() {
        super.onStart()
        visibleSince = System.currentTimeMillis()
        inBackground = false
        MonitorService.stop(this)
    }

    /** Al salir de la app (o dejarla en segundo plano) se envía cuánto tiempo se ha usado. */
    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) {
            inBackground = true
            // Vigilancia en segundo plano: mantiene viva la lectura mientras se usa otra app
            // (si se abrió sola al encender la pantalla, también aunque aún esté conectando)
            if (backgroundWatchEnabled() && (connection != null || startedAtBoot)) MonitorService.start(this)
        }
        if (isChangingConfigurations || visibleSince == 0L) return   // un giro de pantalla no cuenta
        val seconds = ((System.currentTimeMillis() - visibleSince) / 1000).toInt()
        visibleSince = 0L
        if (seconds < 5) return
        Stats.track(
            "app_cerrada",
            mapOf(
                "minutos" to (seconds + 30) / 60,
                "segundos" to seconds,
                "obd" to if (connection != null) "conectado" else "sin conectar"
            )
        )
    }

    override fun onResume() {
        super.onResume()
        if (lastUpdateCheck != 0L && System.currentTimeMillis() - lastUpdateCheck > UPDATE_RECHECK_MS) checkForUpdates()
    }

    private fun startPeriodicUpdateCheck() {
        lifecycleScope.launch {
            while (isActive) {
                delay(UPDATE_PERIODIC_MS)
                checkForUpdates()
            }
        }
    }

    // ---------------------------------------------------------------- Vigilancia automática

    /**
     * Elegir cuándo arranca sola la vigilancia: al encender la pantalla del coche (pantallas Android
     * del coche) o al conectarse el móvil al Bluetooth del coche (manos libres).
     */
    @SuppressLint("MissingPermission")
    private fun showAutoWatchSettings() {
        val obd = prefs.getString("last_device", null)
        if (obd == null) {
            toast("Conecta primero el adaptador OBD una vez desde la app")
            return
        }
        // Lista para elegir el Bluetooth del COCHE (manos libres / radio). El adaptador OBD no sale:
        // la vigilancia lo usa siempre, y los que tienen nombre de adaptador (OBD, ELM, vLinker) tampoco.
        val all = try { bluetoothAdapter()?.bondedDevices?.toList() ?: emptyList() } catch (e: SecurityException) { emptyList() }
        val obdName = try { all.firstOrNull { it.address == obd }?.name } catch (e: SecurityException) { null } ?: "el adaptador OBD"
        val bonded = all.filter { d ->
            val n = try { d.name.orEmpty().uppercase() } catch (e: SecurityException) { "" }
            d.address != obd && !n.contains("OBD") && !n.contains("ELM") && !n.contains("VLINK") && !n.contains("V-LINK")
        }.sortedBy { try { it.name ?: "" } catch (e: SecurityException) { "" } }.toMutableList()
        val labels = mutableListOf("Desactivada")
        val headUnit = looksLikeHeadUnit()
        labels += (if (headUnit) "✅ " else "") + "Al encender esta pantalla (pantalla Android del coche)"
        // En la pantalla del coche el móvil se conecta a su módulo manos libres, que Android no ve: esa
        // opción solo tiene sentido con la app en el móvil
        if (headUnit) bonded.clear()
        labels += bonded.map { "Al conectar el móvil al Bluetooth del coche «${it.name ?: it.address}»" }
        val enabled = AutoWatch.enabled(this)
        val car = prefs.getString(AutoWatch.KEY_CAR_BT, "").orEmpty()
        val current = when {
            !enabled -> 0
            car.isEmpty() -> 1
            else -> (bonded.indexOfFirst { it.address == car }.takeIf { it >= 0 }?.plus(2)) ?: 0
        }
        AlertDialog.Builder(this)
            .setTitle("Vigilancia automática · usará «$obdName»")
            .setSingleChoiceItems(labels.toTypedArray(), current) { d, which ->
                val edit = prefs.edit()
                when (which) {
                    0 -> edit.putBoolean(AutoWatch.KEY_ENABLED, false)
                    1 -> edit.putBoolean(AutoWatch.KEY_ENABLED, true).putString(AutoWatch.KEY_CAR_BT, "")
                    else -> edit.putBoolean(AutoWatch.KEY_ENABLED, true).putString(AutoWatch.KEY_CAR_BT, bonded[which - 2].address)
                }
                edit.apply()
                d.dismiss()
                Stats.track("vigilancia_auto", mapOf("evento" to if (which == 0) "desactivada" else "activada",
                    "desde" to "menu", "modo" to when (which) { 0 -> "ninguno"; 1 -> "al_encender"; else -> "bluetooth_coche" }))
                if (which == 0) {
                    toast("Vigilancia automática desactivada")
                } else {
                    askNotificationPermissionOnce()
                    if (!Popup.canShow(this)) {
                        prefs.edit().remove("overlay_asked").apply()
                        askOverlayPermissionForAutoWatch()
                    }
                    toast(if (which == 1) "Vigilará sola cada vez que se encienda la pantalla"
                        else "Vigilará sola cuando el móvil se conecte al coche")
                }
            }
            .setNegativeButton("Cerrar", null)
            .setNeutralButton("Ver registro") { _, _ -> showAutoWatchLog() }
            .show()
        if (!prefs.getBoolean("auto_watch_info", false)) {
            prefs.edit().putBoolean("auto_watch_info", true).apply()
            AlertDialog.Builder(this)
                .setTitle("¿Qué es la vigilancia automática?")
                .setMessage("Sin abrir la app, nando_OBD2 se conecta sola al adaptador y vigila en segundo plano:\n\n" +
                    "• Regeneración del FAP (con el progreso en el cuadro si tienes vLinker)\n" +
                    "• Temperatura del motor y termostato\n" +
                    "• Embrague pisado en paradas largas\n\n" +
                    "Verás una notificación fija «Vigilancia automática». Al abrir la app, ella toma el relevo con todos los datos. " +
                    "Para dejar el adaptador a otra app usa «Liberar OBD» en la notificación.\n\n" +
                    "En el móvil gasta algo de batería mientras está conectado al coche y se para al desconectarse.")
                .setPositiveButton("Entendido", null)
                .show()
        }
    }

    /** Registro de la vigilancia con los ajustes que influyen en que arranque sola (para enviarlo al desarrollador). */
    @SuppressLint("MissingPermission")
    private fun autoWatchReport(log: String): String {
        val pm = getSystemService(POWER_SERVICE) as android.os.PowerManager
        val car = prefs.getString(AutoWatch.KEY_CAR_BT, "").orEmpty()
        val bt = bluetoothAdapter()
        return buildString {
            appendLine("== Vigilancia automática ==")
            appendLine("Activada: ${AutoWatch.enabled(this@MainActivity)} · modo: ${if (car.isEmpty()) "al encender la pantalla" else "al conectar al Bluetooth del coche"}")
            appendLine("Pantalla de coche: ${looksLikeHeadUnit()} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("Adaptador: ${adapterName.ifEmpty { "?" }} · Bluetooth encendido: ${try { bt?.isEnabled } catch (e: Exception) { null }}")
            appendLine("Sin optimización de batería: ${pm.isIgnoringBatteryOptimizations(packageName)} · ventanas flotantes: ${Popup.canShow(this@MainActivity)}")
            appendLine("Ahora en marcha: ${AutoWatch.isRunning} · ${AutoWatch.status}")
            appendLine()
            append(log)
        }
    }

    /** Lo que ha hecho la vigilancia automática (para ver si arrancó al encender la pantalla y cuándo conectó). */
    private fun showAutoWatchLog() {
        val text = AutoWatch.logText(this).ifBlank { "Aún no ha arrancado nunca.\n\nSi la pantalla no la arranca al encenderse, " +
            "revisa en los ajustes de la pantalla que nando_OBD2 tenga permitido el inicio automático." }
        AlertDialog.Builder(this)
            .setTitle("Registro de la vigilancia automática")
            .setMessage(text.split('\n').reversed().joinToString("\n"))   // lo último, arriba
            .setPositiveButton("Cerrar", null)
            .setNeutralButton("Copiar") { _, _ ->
                val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("Registro vigilancia", text))
                toast("Registro copiado")
            }
            .setNegativeButton("Enviar al desarrollador") { _, _ ->
                lifecycleScope.launch {
                    val result = withContext(Dispatchers.IO) { uploadCanLog(autoWatchReport(text), "Registro de la vigilancia automática") }
                    toast(result)
                }
            }
            .show()
    }

    /**
     * En el segundo arranque de la app en una pantalla de coche, propone la vigilancia automática
     * (sin abrir la app). Solo una vez; si aún no se ha elegido adaptador, espera a otro arranque.
     */
    private fun proposeAutoWatchLater() {
        val launches = prefs.getInt(KEY_LAUNCHES, 0) + 1
        prefs.edit().putInt(KEY_LAUNCHES, launches).apply()
        if (launches < 2 || !looksLikeHeadUnit() || AutoWatch.enabled(this)) return
        if (prefs.getBoolean(KEY_AUTO_WATCH_PROPOSED, false) || prefs.getString("last_device", null) == null) return
        if (TestDevice.isRobot(this)) return
        window.decorView.postDelayed({
            if (isFinishing || isDestroyed || AutoWatch.enabled(this)) return@postDelayed
            prefs.edit().putBoolean(KEY_AUTO_WATCH_PROPOSED, true).apply()
            Stats.track("vigilancia_auto", mapOf("evento" to "propuesta_mostrada"))
            AlertDialog.Builder(this)
                .setTitle("🚗 ¿Vigilar sin abrir la app?")
                .setMessage("Cada vez que se encienda esta pantalla, nando_OBD2 puede conectarse sola al adaptador y vigilar " +
                    "en segundo plano, sin que tengas que abrirla:\n\n" +
                    "• Regeneración del FAP (y su progreso en el cuadro con vLinker)\n" +
                    "• Temperatura del motor y termostato\n" +
                    "• Embrague pisado en paradas largas\n\n" +
                    "Verás una notificación fija. Se puede desactivar en Más ⋮ → Vehículo y herramientas → Vigilancia automática.")
                .setPositiveButton("Activar") { _, _ ->
                    prefs.edit().putBoolean(AutoWatch.KEY_ENABLED, true).putString(AutoWatch.KEY_CAR_BT, "").apply()
                    Stats.track("vigilancia_auto", mapOf("evento" to "activada", "desde" to "propuesta"))
                    askNotificationPermissionOnce()
                    if (!Popup.canShow(this)) askOverlayPermissionForAutoWatch()
                    toast("Vigilancia automática activada: vigilará sola cada vez que se encienda la pantalla")
                }
                .setNegativeButton("Ahora no") { _, _ ->
                    Stats.track("vigilancia_auto", mapOf("evento" to "propuesta_rechazada"))
                }
                .show()
        }, 6000)
    }

    /** Las ventanas flotantes necesitan el permiso de mostrarse encima de otras apps. */
    private fun askOverlayPermissionForAutoWatch() {
        AlertDialog.Builder(this)
            .setTitle("Avisos flotantes")
            .setMessage("Para que la vigilancia automática pueda mostrarte avisos encima de otras apps (navegador, música…), " +
                "permite a nando_OBD2 «Mostrar sobre otras aplicaciones».")
            .setPositiveButton("Dar permiso") { _, _ ->
                try {
                    startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                } catch (e: ActivityNotFoundException) { }
            }
            .setNegativeButton("Ahora no", null)
            .show()
    }

    // ---------------------------------------------------------------- Invitación a la versión de Google Play

    /** Solo en la versión de GitHub: unos segundos después de abrir, como mucho una vez por semana. */
    private fun invitePlayStoreLater() {
        if (!BuildConfig.SELF_UPDATE || TestDevice.isRobot(this)) return
        if (prefs.getBoolean(KEY_PLAY_INVITE_NEVER, false)) return
        if (System.currentTimeMillis() - prefs.getLong(KEY_PLAY_INVITE_AT, 0L) < PLAY_INVITE_EVERY_MS) return
        window.decorView.postDelayed({ if (!isFinishing && !isDestroyed) showPlayStoreInvite(fromMenu = false) }, 8000)
    }

    private fun showPlayStoreInvite(fromMenu: Boolean) {
        prefs.edit().putLong(KEY_PLAY_INVITE_AT, System.currentTimeMillis()).apply()
        Stats.track("invitacion_play", mapOf("accion" to "mostrada", "desde" to if (fromMenu) "menu" else "inicio"))
        AlertDialog.Builder(this)
            .setTitle("📲 nando_OBD2 ya está en Google Play")
            .setMessage("Te recomendamos pasarte a la versión de Google Play: se actualiza sola desde la tienda, " +
                "Google la revisa antes de publicarla y no necesita permiso para instalar apps de fuera.\n\n" +
                "Ojo: Android no deja actualizar de una a otra porque van firmadas distinto. Al pulsar " +
                "«Ir a Google Play» se abre la ficha de la app y Android te pedirá desinstalar esta versión; " +
                "después pulsa «Instalar» en Play.\n\n" +
                "Se pierden los ajustes de esta versión (casillas, calibraciones, viajes). " +
                "Si añadiste PIDs propios, guárdalos antes en Más ⋮ → Vehículo y herramientas → Importar / exportar PIDs.")
            .setPositiveButton("Ir a Google Play") { _, _ -> goToPlayStore() }
            .setNegativeButton("Ahora no") { _, _ ->
                Stats.track("invitacion_play", mapOf("accion" to "ahora_no"))
            }
            .apply {
                if (!fromMenu) setNeutralButton("No volver a mostrar") { _, _ ->
                    prefs.edit().putBoolean(KEY_PLAY_INVITE_NEVER, true).apply()
                    Stats.track("invitacion_play", mapOf("accion" to "nunca"))
                    toast("Vale. Siempre puedes pasarte desde Más ⋮ → «Pasarme a la versión de Google Play»")
                }
            }
            .show()
    }

    /**
     * Abre la ficha de Play y, encima, el aviso de Android para desinstalar esta versión: así, al
     * desinstalar, queda a la vista la ficha lista para pulsar «Instalar». Se lanzan juntas porque
     * con la app ya en segundo plano Android no dejaría abrir el segundo aviso.
     */
    private fun goToPlayStore() {
        Stats.track("invitacion_play", mapOf("accion" to "ir_a_play"))
        val market = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$packageName"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val web = Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$packageName"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val uninstall = Intent(Intent.ACTION_DELETE, Uri.parse("package:$packageName"))
        val store = if (market.resolveActivity(packageManager) != null) market else web
        try {
            startActivities(arrayOf(store, uninstall))
        } catch (e: ActivityNotFoundException) {
            try { startActivity(web) } catch (e2: ActivityNotFoundException) {
                toast("No se puede abrir Google Play en este dispositivo")
            }
        }
    }

    private fun checkForUpdates() {
        if (!BuildConfig.SELF_UPDATE) return   // versión Google Play: se actualiza desde la tienda
        if (updateDialogShown) return
        lastUpdateCheck = System.currentTimeMillis()
        lifecycleScope.launch(Dispatchers.IO) {
            val info = try {
                Updater.check()
            } catch (e: Exception) {
                null // sin internet o GitHub no responde: se ignora
            }
            if (info != null) withContext(Dispatchers.Main) {
                if (!updateDialogShown) {
                    updateDialogShown = true
                    askToUpdate(info)
                }
            }
        }
    }

    private fun askToUpdate(info: UpdateInfo) {
        if (isFinishing || isDestroyed) return
        val notes = if (info.notes.isBlank()) "" else "\n\nNovedades:\n${info.notes.trim()}"
        AlertDialog.Builder(this)
            .setTitle("Nueva versión disponible")
            .setMessage("Tienes la v${BuildConfig.VERSION_NAME} y hay una nueva: ${info.tag}.$notes\n\n¿Quieres descargarla e instalarla ahora?")
            .setPositiveButton("Actualizar") { _, _ -> downloadUpdate(info) }
            .setNegativeButton("Ahora no", null)
            .setOnDismissListener { updateDialogShown = false }
            .show()
    }

    private fun downloadUpdate(info: UpdateInfo) {
        val progress = makeText("Descargando… 0 %", 16f, Color.WHITE).apply {
            setPadding(dp(24), dp(16), dp(24), dp(8))
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Actualizando nando_OBD2")
            .setView(progress)
            .setCancelable(false)
            .show()

        lifecycleScope.launch(Dispatchers.IO) {
            val file = File(cacheDir, "updates/nando_OBD2.apk")
            file.parentFile?.mkdirs()
            val ok = try {
                Updater.download(info.apkUrl, file) { p -> runOnUiThread { progress.text = "Descargando… $p %" } }
                true
            } catch (e: Exception) {
                false
            }
            withContext(Dispatchers.Main) {
                dialog.dismiss()
                if (ok) installApk(file) else toast("No se pudo descargar la actualización")
            }
        }
    }

    private fun installApk(file: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !packageManager.canRequestPackageInstalls()) {
            pendingApk = file
            AlertDialog.Builder(this)
                .setTitle("Permiso necesario")
                .setMessage("Para instalar la actualización, activa «Permitir de esta fuente» para nando_OBD2 en la siguiente pantalla y vuelve atrás.")
                .setPositiveButton("Abrir ajustes") { _, _ ->
                    unknownSourcesLauncher.launch(
                        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))
                    )
                }
                .setNegativeButton("Cancelar") { _, _ -> pendingApk = null }
                .show()
            return
        }
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            toast("No se pudo abrir el instalador")
        }
    }

    // ---------------------------------------------------------------- Consola

    private fun showConsole() {
        val log = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            text = "Las lecturas se pausan mientras la consola está abierta.\n\n"
        }
        val scroll = ScrollView(this).apply { addView(log) }
        val input = EditText(this).apply {
            hint = "ej. ATSH7E0, luego 22XXXX"
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
        }
        val sendButton = Button(this).apply { text = "Enviar" }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(input, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(sendButton)
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), 0)
            addView(row)
            addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(300)))
        }

        sendButton.setOnClickListener {
            val cmd = input.text.toString().trim().uppercase()
            if (cmd.isEmpty()) return@setOnClickListener
            val conn = connection
            if (conn == null) {
                toast("Conecta primero el adaptador")
                return@setOnClickListener
            }
            log.append("> $cmd\n")
            input.setText("")
            lifecycleScope.launch(Dispatchers.IO) {
                val response = try {
                    conn.sendRaw(cmd)
                } catch (e: IOException) {
                    "Error: ${e.message}"
                }
                withContext(Dispatchers.Main) {
                    log.append(response + "\n\n")
                    scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
                }
            }
        }

        consoleOpen = true
        AlertDialog.Builder(this)
            .setTitle("Consola OBD")
            .setView(box)
            .setNegativeButton("Cerrar", null)
            .setOnDismissListener { consoleOpen = false }
            .show()
    }

    companion object {
        private const val KEY_BOOST = "boost"
        private const val KEY_VOLT = "volt"
        private const val STD_HEADER = "7DF"

        private const val COLOR_RED = 0xFFFF3B30.toInt()
        private const val COLOR_ORANGE = 0xFFFF9800.toInt()
        private const val COLOR_BLUE = 0xFF4FC3F7.toInt()
        private const val COLOR_GREEN = 0xFF4CAF50.toInt()
        private const val COLOR_BLUE_DARK = 0xFF1565C0.toInt()
        private const val COLOR_GREY = 0xFF888888.toInt()

        private const val OIL_CHECK_MS = 10_000L
        private const val OIL_PRESSURE_CMD = "222345"
        /** Por debajo de esta presión (bar) el testigo se pone rojo */
        private const val OIL_LOW_BAR = 0.3
        private const val CHANNEL_ALERTS = "avisos"
        /** P0524 = presión de aceite demasiado baja; P0521 = presión fuera de rango */
        private val OIL_PRESSURE_CODES = setOf("P0524", "P0521")
        /** P250F = nivel de aceite demasiado bajo */
        private val OIL_LEVEL_CODES = setOf("P250F")

        private const val MENU_CONSOLE = 1
        private const val MENU_ADD_PID = 2
        private const val MENU_SCANNER = 3
        private const val MENU_VEHICLE = 4
        private const val MENU_MODULES = 5
        private const val MENU_IMPORT = 6
        private const val PLACE_PREFIX = "place_"
        private const val MENU_SHOW_HIDDEN = 7
        private const val MENU_CAN_LOG = 8
        private const val MENU_CANDIDATES = 12
        private const val MENU_BG_WATCH = 14
        private const val MENU_OBD_PAUSE = 15
        private const val MENU_VIN = 16
        private const val KEY_VIN_PREFIX = "vin_"
        private const val KEY_DETECTED_INFO = "detected_info_shown"
        private const val KEY_DETECTED_CAR = "detected_car"
        private const val KEY_DETECTED_YEAR = "detected_year"
        private const val KEY_BG_WATCH = "background_watch"
        private const val KEY_FAST_READ = "fast_read"
        private const val KEY_DIC = "dic_messages"
        private const val KEY_ADAPTER_DIC = "adapter_dic_"
        private const val MENU_DIC = 31
        private const val MENU_GROUP_VEHICLE = 40
        private const val MENU_BRAND = 42
        private const val MENU_PLAY_STORE = 43
        private const val MENU_AUTO_WATCH = 44
        private const val MENU_OBDB_NOW = 45
        private const val KEY_LAUNCHES = "app_launches"
        private const val KEY_AUTO_WATCH_PROPOSED = "auto_watch_proposed"
        private const val KEY_PLAY_INVITE_AT = "play_invite_at"
        private const val KEY_PLAY_INVITE_NEVER = "play_invite_never"
        private const val PLAY_INVITE_EVERY_MS = 7L * 24 * 3600 * 1000
        private const val MENU_GROUP_IMPROVE = 41
        private const val DIC_REFRESH_MS = 2500L
        private const val DIC_FINAL_MS = 12_000L
        private const val DIC_ALERT_MS = 15_000L
        private const val DIC_TEST_GAP_MS = 5_000L
        private const val DIC_TEST_LONG_BYTES = 80
        private const val DIC_COOLANT_ALERT_C = 110.0
        private const val KEY_GEARBOX_PREFIX = "gearbox_"
        private const val KEY_BRAND_OVERRIDE = "brand_override"
        private const val KEY_BRAND_PROBE = "brand_probe_"
        private const val KEY_EV_PROBE = "ev_probe_"
        private const val KEY_EV_REPORTS = "ev_reports"
        /** Fabricantes de bastidor de BYD (todos sus coches en Europa son eléctricos o híbridos enchufables) */
        private val BYD_WMI = setOf("LGX", "LC0")
        private const val KEY_CAR_FP = "car_fp_"
        private const val KEY_STD_HIDDEN = "std_hidden"
        private const val STD_ND_HIDE = 8
        private const val STD_ND_MS = 90_000L
        /** Nunca se ocultan: son la base de la app y en cualquier coche contestan */
        private val ALWAYS_SHOWN_STD = setOf("rpm", "speed", "coolant")
        private const val BRAND_AUTO = "auto"
        private const val BRAND_GM = "gm"
        private const val BRAND_OTHER = "otra"
        private const val BRAND_UNKNOWN = "?"
        /** Fabricantes GM con GMLAN: Opel, Vauxhall, Opel España, Saab, Chevrolet Europa / Corea, Cadillac, Buick… */
        private val GM_WMI = setOf("W0L", "W0V", "W0S", "VSX", "SED", "YS3", "KL1", "KL7", "KLA", "1G1", "1G6", "1GC", "2G1", "LSG")
        private const val KEY_GREETING_DAY = "dic_greeting_day"
        private const val GREETING_DELAY_MS = 10_000L
        private const val THERMO_HOT_C = 80.0
        private const val THERMO_DROP_C = 75.0
        private const val THERMO_DROP_MS = 20_000L
        private const val CLUTCH_CMD = "221125"
        private const val CLUTCH_CHECK_MS = 5_000L
        private const val CLUTCH_STOP_MS = 30_000L
        private const val KEY_ADAPTER_PROTO = "adapter_proto_"
        private const val KEY_ADAPTER_FAST = "adapter_fast_"
        private const val MENU_FAST_READ = 30
        private const val MENU_STATS = 13

        private const val KEY_FAP_STATS_DAY = "fap_stats_day"
        private const val KEY_PIN_HINT_RUNS = "pin_hint_runs"
        private const val PIN_HINT_RUNS = 4
        /** Tamaño de los títulos de todas las casillas */
        private const val TITLE_SIZE = 20f
        /** Receptor de registros CAN (servidor/obd en el repositorio) */
        private const val LOG_UPLOAD_URL = "https://www.carballino.tv/obd/subir.php"
        private const val LOG_UPLOAD_KEY = "ca4daf463de133562d583556e4a0d795"
        const val EXTRA_BOOT = "abierta_al_encender"
        private const val KEY_ORDER_PREFIX = "order_"

        /** Funciones típicas para marcar en el registro CAN con un toque. */
        private val CAN_QUICK_MARKS = listOf(
            "Luces" to listOf("Posición", "Cortas", "Largas", "Ráfaga", "Antiniebla del.", "Antiniebla tras.",
                "Interm. izq.", "Interm. der.", "4 intermitentes", "Aparcam. izq.", "Aparcam. der.", "Luz interior"),
            "Puertas y ventanillas" to listOf("Puerta conductor", "Puerta copiloto", "Puerta tras. izq.", "Puerta tras. der.",
                "Maletero", "Capó", "Vent. conductor", "Vent. copiloto", "Vent. traseras", "Cierre centralizado"),
            "Conducción" to listOf("Contacto", "Arranque motor", "Marcha atrás", "Freno de mano", "Pedal de freno",
                "Embrague", "Modo 1 (Normal)", "Modo 2 (Sport)", "Modo 3 (Tour)", "ESP off", "Cinturón conductor",
                "Limpiaparabrisas"),
            "Climatizador" to listOf("Clima AUTO", "A/C", "Clima OFF", "Recirculación", "Ventilador +", "Ventilador −",
                "Temp. izq. +", "Temp. izq. −", "Temp. der. +", "Temp. der. −", "Bizona (dual)", "Reparto aire",
                "Desempañado", "Luneta térmica", "Asiento calef. izq.", "Asiento calef. der.")
        )
        private const val KM_MILESTONE = 50_000L
        private const val KEY_SUN = "sun"
        private const val KEY_SUN_LAT = "sun_lat"
        private const val KEY_SUN_LON = "sun_lon"
        private const val KEY_SUN_ASKED = "sun_location_asked_gps"   // nueva clave: se vuelve a pedir, ahora con GPS
        private const val KEY_KM_MILESTONE = "km_milestone"
        private const val SCREEN_MAIN = "main"
        private const val SCREEN_FAP = "fap"
        private const val SCREEN_BAT = "bat"
        private const val SCREEN_ABS = "abs"
        private const val SCREEN_OTHER = "other"
        private const val SCREEN_ENGINE = "engine"
        private const val SCREEN_CAND = "cand"
        private const val SCREEN_EV = "ev"
        /** Datos del perfil de OBDb de la marca (VW, Renault, Toyota…) */
        private const val SCREEN_MAKE = "marca"
        private val SCREENS = listOf(SCREEN_MAIN, SCREEN_EV, SCREEN_MAKE, SCREEN_FAP, SCREEN_BAT, SCREEN_ABS, SCREEN_ENGINE, SCREEN_OTHER)
        private val SCREEN_NAMES = mapOf(
            SCREEN_MAIN to "Principal", SCREEN_FAP to "FAP", SCREEN_BAT to "Batería", SCREEN_ABS to "Frenos",
            SCREEN_ENGINE to "Motor", SCREEN_OTHER to "Otros", SCREEN_CAND to "Detectados", SCREEN_EV to "Batería EV"
        )

        /** Secciones de origen de las casillas (la principal es solo una vista de las marcadas) */
        private val SECTIONS = listOf(SCREEN_EV, SCREEN_FAP, SCREEN_BAT, SCREEN_ABS, SCREEN_ENGINE, SCREEN_OTHER)

        /** PID estándar que van en la pantalla «Motor» */
        private val ENGINE_STD_KEYS = setOf("torque", "torque_dem", "torque_ref", "cact", "run_time", "dist_dtc", "ecu_volt")

        /** PID estándar que van en la pantalla «FAP» */
        private val FAP_STD_KEYS = setOf("dpf_temp", "dpf_dp_std")

        /** Parejas que se muestran siempre juntas (la segunda justo después de la primera) */
        private val TILE_PAIRS = listOf("220023" to "22308A")   // presión del rail: real y pedida

        /** Pantallas que se ven como lista (nombre a la izquierda, valor a la derecha): caben muchos datos */
        private val LIST_SCREENS = setOf(SCREEN_ENGINE)
        /** Pestañas que solo tienen sentido en Opel / GM (ruedas del ABS GMLAN y control de pinchazos) */
        private val GM_SCREENS = setOf(SCREEN_ABS)

        /** Inyección, aire acondicionado y sensores del motor: pantalla «Motor» (en lista) */
        private val ENGINE_COMMANDS = setOf(
            "220023", "22308A", "223218", "2232B2", "2232B3", "2232B4", "2232B5", "222006", "223209",
            "221123", "221122", "221564", "221144", "221152"
        )

        private const val KEY_PINNED = "pinned_main"
        private const val KEY_WHEELS = "block_wheels"
        private const val KEY_TIRE_PROMO = "tire_promo_done"
        /** Ruedas: delantera izq., delantera der., trasera izq., trasera der. */
        private val WHEEL_ORDER = listOf("224051", "224052", "224053", "224054")

        /** De fábrica en la principal: saturación FAP, km desde regeneración y vida del aceite (más batería, refrigerante, admisión y turbo) */
        private val DEFAULT_PIN_COMMANDS = listOf("223275", "223277", "22303A")
        private val EV_PIN_COMMANDS = listOf("220005", "220009", "220032", "221FFC")

        /** Datos del FAP: van a su pantalla */
        private val FAP_COMMANDS = setOf(
            "223275", "223277", "223274", "22303A", "223273", "223279", "223278", "22327A", "223276", "223047",
            "2218E4", "2218DE", "223807", "2218E7", "22508D", "223035"
        )

        private const val KEY_CANBUS_STARTING = "canbus_starting"
        private const val CRASH_FILE = "last_crash.txt"
        private const val UPDATE_RECHECK_MS = 30 * 60 * 1000L
        private const val UPDATE_PERIODIC_MS = 6 * 60 * 60 * 1000L
        private const val KEY_UNSUPPORTED = "unsupported_pids"
        /** N/D seguidos (con el coche respondiendo a otros datos) para ocultar un PID */
        private const val ND_TO_HIDE = 3

        /** Huella SHA-256 de la contraseña (no se guarda la contraseña en claro en el código) */
        private const val ADVANCED_PASSWORD_SHA256 =
            "031cac2955ef0a068685f3d6ec5ca8629b36cfe42953d531c9a869272faa495e"

        /** Direcciones GMLAN de petición que se prueban (respuestas en +0x400) */
        private val GMLAN_REQUEST_IDS = 0x240..0x25F

        /** Módulos GM por dirección de diagnóstico (respuesta a $1A B0) */
        private val GM_MODULE_BY_ADDRESS = mapOf(
            0x11 to "Motor (ECM)",
            0x18 to "Cambio automático (TCM)",
            0x28 to "Frenos ABS/ESP (EBCM)",
            0x32 to "Dirección asistida",
            0x40 to "Carrocería (BCM)",
            0x58 to "Airbag (SDM)",
            0x60 to "Cuadro de instrumentos",
            0x99 to "Climatizador",
            0xBB to "Ayuda al aparcamiento"
        )

        /**
         * Módulos GM por id de petición en el Insignia A (OPL Monitor + vLinker, 30/12/2026).
         * Bus principal (HS-CAN): 7E0, 241, 242, 243, 249, 254. Bus de confort (MS-CAN): 247, 24C, 251, 259, 25F.
         */
        private val GM_MODULE_BY_ID = mapOf(
            0x7E0 to "Motor (ECM)",
            0x7E2 to "Cambio automático (TCM)",
            0x241 to "Carrocería (BCM)",
            0x242 to "Dirección asistida",
            0x243 to "Frenos ABS/ESP (EBCM)",
            0x244 to "Radio / infoentretenimiento",
            0x247 to "Airbag (SDM)",
            0x249 to "Faros (luces adaptativas)",
            0x24C to "Cuadro de instrumentos",
            0x251 to "Climatizador",
            0x254 to "Freno de estacionamiento eléctrico",
            0x259 to "Ayuda al aparcamiento",
            0x25F to "Módulo 25F (OPL: «Module 73»)"
        )
    }
}
