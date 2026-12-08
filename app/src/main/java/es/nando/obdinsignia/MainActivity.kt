package es.nando.obdinsignia

import android.Manifest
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
import android.os.Build
import android.os.Bundle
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
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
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
    private val lampAnimators = HashMap<TextView, ObjectAnimator>()

    @Volatile private var customPids: List<CustomPid> = emptyList()
    @Volatile private var connection: ObdConnection? = null
    @Volatile private var consoleOpen = false
    @Volatile private var dtcOpen = false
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

    @Volatile private var showMore = false

    override fun onCreate(savedInstanceState: Bundle?) {
        // Pantalla de inicio con el logo durante ~300 ms
        val splashStart = System.currentTimeMillis()
        installSplashScreen().setKeepOnScreenCondition {
            System.currentTimeMillis() - splashStart < 300
        }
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
        lampOilLevel = findViewById(R.id.lampOilLevel)
        resetOilLamps()
        connectButton = findViewById(R.id.btnConnect)

        connectButton.setOnClickListener {
            if (pollJob?.isActive == true) disconnect() else requestConnect()
        }
        val moreButton = findViewById<Button>(R.id.btnMore)
        moreButton.setOnClickListener {
            PopupMenu(this, moreButton).apply {
                menu.add(0, MENU_CONSOLE, 0, "Consola")
                menu.add(0, MENU_ADD_PID, 1, "Añadir PID")
                setOnMenuItemClickListener { item ->
                    when (item.itemId) {
                        MENU_CONSOLE -> showConsole()
                        MENU_ADD_PID -> showAddPidDialog()
                    }
                    true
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
        customPids = CustomPidStore.load(this)
        showMore = prefs.getBoolean("show_more", false)
        buildGrid()
        ensureBluetooth { autoConnect() }
        checkForUpdates()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        buildGrid()
    }

    override fun onDestroy() {
        pollJob?.cancel()
        connection?.close()
        super.onDestroy()
    }

    // ---------------------------------------------------------------- Interfaz

    private fun buildGrid() {
        grid.removeAllViews()
        tiles.clear()
        grid.columnCount =
            if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) 3 else 2

        // Principal: datos del FAP (y demás PIDs personalizados), refrigerante y batería
        for (c in customPids.filter { it.primary }) addTile(c.key, c.name, c.unit, c)
        for (p in StandardPids.ALL.filter { it.primary }) addTile(p.key, p.label, p.unit, null)
        addTile(KEY_VOLT, "Batería", "V", null)

        addShowMoreButton()

        // "Ver más": km medios entre regeneraciones, regeneraciones interrumpidas,
        // RPM, carga, aire de admisión y turbo
        if (showMore) {
            for (c in customPids.filter { !it.primary }) addTile(c.key, c.name, c.unit, c)
            for (p in StandardPids.ALL.filter { !it.primary }) addTile(p.key, p.label, p.unit, null)
            addTile(KEY_BOOST, "Turbo", "bar", null)
        }
    }

    private fun addShowMoreButton() {
        val button = Button(this).apply {
            text = if (showMore) "Ver menos ▲" else "Ver más ▼"
            setOnClickListener {
                showMore = !showMore
                prefs.edit().putBoolean("show_more", showMore).apply()
                buildGrid()
            }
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

    private fun addTile(key: String, label: String, unit: String, custom: CustomPid?) {
        val tile = Tile(label, unit, values[key] ?: "--", custom != null)
        tile.valueView.setTextColor(colors[key] ?: Color.WHITE)
        if (custom != null) {
            tile.root.setOnLongClickListener { confirmDelete(custom); true }
        }
        val lp = GridLayout.LayoutParams(
            GridLayout.spec(GridLayout.UNDEFINED),
            GridLayout.spec(GridLayout.UNDEFINED, 1f)
        ).apply {
            width = 0
            height = ViewGroup.LayoutParams.WRAP_CONTENT
            val m = dp(6)
            setMargins(m, m, m, m)
        }
        grid.addView(tile.root, lp)
        tiles[key] = tile
    }

    private inner class Tile(label: String, unit: String, initial: String, isCustom: Boolean) {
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
            addView(makeText(label, 16f, 0xFFFF9800.toInt()))
            addView(valueView)
            addView(makeText(unit, 14f, 0xFFAAAAAA.toInt()))
        }
    }

    private fun makeText(t: String, size: Float, color: Int) = TextView(this).apply {
        text = t
        textSize = size
        setTextColor(color)
        gravity = Gravity.CENTER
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
                v >= 100 -> COLOR_RED
                else -> Color.WHITE
            }
            // Batería: < 12 V muy baja, < 13 V baja, > 14,5 V sobrecarga
            KEY_VOLT -> when {
                v < 12.0 -> COLOR_RED
                v < 13.0 -> COLOR_ORANGE
                v > 14.5 -> COLOR_RED
                else -> Color.WHITE
            }
            else -> Color.WHITE
        }
    }

    /** Colores de aviso de los PIDs personalizados. */
    private fun colorForCustom(pid: CustomPid, v: Double?): Int {
        if (v == null) return Color.WHITE
        return when (pid.command) {
            "223275" -> if (v >= 80) COLOR_RED else Color.WHITE   // Saturación FAP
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
            val conn = ObdConnection(device)
            try {
                conn.connect()
                connection = conn
                setStatus("Inicializando adaptador…")
                val protocol = conn.initialize()
                val baroKpa = readNumber(conn, "0133") { it.getOrNull(0)?.toDouble() } ?: 101.3
                setStatus("Conectado · $protocol")
                pollLoop(conn, baroKpa)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isActive) setStatus("Error: ${e.message ?: e.javaClass.simpleName}")
            } finally {
                connection = null
                conn.close()
                runOnUiThread { connectButton.text = "Conectar" }
                resetOilLamps()
            }
        }
    }

    private fun disconnect() {
        pollJob?.cancel()
        connection?.close()
        setStatus("Desconectado")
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
            if (consoleOpen || dtcOpen) {
                delay(200)
                continue
            }

            // Testigos de aceite: se revisan los códigos de avería cada 10 s
            if (System.currentTimeMillis() - lastOilCheck > OIL_CHECK_MS) {
                checkOil(conn)
                lastOilCheck = System.currentTimeMillis()
            }

            // Datos principales
            for (p in StandardPids.ALL.filter { it.primary }) {
                val v = readNumber(conn, p.command, p.calc)
                show(p.key, fmt(v, p.decimals), colorFor(p.key, v))
            }
            val volts = conn.readVoltage()
            show(KEY_VOLT, fmt(volts, 1), colorFor(KEY_VOLT, volts))

            // "Ver más": solo se piden si están a la vista, así el resto se refresca antes
            if (showMore) {
                for (p in StandardPids.ALL.filter { !it.primary }) {
                    show(p.key, fmt(readNumber(conn, p.command, p.calc), p.decimals))
                }
                // Presión del turbo = presión absoluta del colector (MAP) - presión atmosférica
                val mapKpa = readNumber(conn, "010B") { it.getOrNull(0)?.toDouble() }
                show(KEY_BOOST, fmt(mapKpa?.let { (it - baroKpa) / 100.0 }, 2))
            }

            for (c in customPids) {
                if (!c.primary && !showMore) continue
                var value: Double? = null
                val text = try {
                    val bytes = conn.query(c.header, c.command)
                    if (bytes == null) {
                        "N/D"
                    } else {
                        value = Formula(c.formula).eval(bytes)
                        fmtAuto(value)
                    }
                } catch (e: ObdTimeoutException) {
                    "T/O"
                } catch (e: IllegalArgumentException) {
                    "ERR"
                }
                show(c.key, text, colorForCustom(c, value))
            }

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

    // ---------------------------------------------------------------- Testigos de aceite

    private fun resetOilLamps() {
        setLamp(lampOilPressure, "PRESIÓN ACEITE", Lamp.UNKNOWN)
        setLamp(lampOilLevel, "NIVEL ACEITE", Lamp.UNKNOWN)
    }

    /** Verde = sin avisos, rojo parpadeando = la centralita registra el código, gris = sin datos. */
    private fun setLamp(view: TextView, label: String, state: Lamp) = runOnUiThread {
        val color = when (state) {
            Lamp.UNKNOWN -> 0xFF5A5A5A.toInt()
            Lamp.OK -> 0xFF2E7D32.toInt()
            Lamp.ALERT -> COLOR_RED
        }
        view.text = (if (state == Lamp.ALERT) "⚠ " else "● ") + label
        view.background = GradientDrawable().apply {
            setColor(color)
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
        setLamp(lampOilPressure, "PRESIÓN ACEITE",
            if (codes.any { it in OIL_PRESSURE_CODES }) Lamp.ALERT else Lamp.OK)
        setLamp(lampOilLevel, "NIVEL ACEITE",
            if (codes.any { it in OIL_LEVEL_CODES }) Lamp.ALERT else Lamp.OK)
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
        val scroll = ScrollView(this).apply { addView(list) }

        dtcOpen = true
        val dialog = AlertDialog.Builder(this)
            .setTitle("Códigos de avería (motor)")
            .setView(scroll)
            .setPositiveButton("Leer de nuevo", null)
            .setNeutralButton("Borrar códigos", null)
            .setNegativeButton("Cerrar", null)
            .setOnDismissListener { dtcOpen = false }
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
        DtcResult(
            stored = Dtc.parse(conn.query(STD_HEADER, "03", 5000)),
            pending = Dtc.parse(conn.query(STD_HEADER, "07", 5000)),
            error = null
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
        addDtcSection(box, "Confirmados", r.stored)
        addDtcSection(box, "Pendientes", r.pending)
        if (!r.stored.isNullOrEmpty() || !r.pending.isNullOrEmpty()) {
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
                box.addView(makeText(code, 24f, Color.WHITE).apply {
                    gravity = Gravity.START
                    typeface = Typeface.MONOSPACE
                    setPadding(0, dp(6), 0, dp(6))
                    setOnClickListener { searchCode(code) }
                })
            }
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
                        conn.query(STD_HEADER, "04", 5000) != null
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

    private fun checkForUpdates() {
        lifecycleScope.launch(Dispatchers.IO) {
            val info = try {
                Updater.check()
            } catch (e: Exception) {
                null // sin internet o GitHub no responde: se ignora
            }
            if (info != null) withContext(Dispatchers.Main) { askToUpdate(info) }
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

        private const val OIL_CHECK_MS = 10_000L
        /** P0524 = presión de aceite demasiado baja; P0521 = presión fuera de rango */
        private val OIL_PRESSURE_CODES = setOf("P0524", "P0521")
        /** P250F = nivel de aceite demasiado bajo */
        private val OIL_LEVEL_CODES = setOf("P250F")

        private const val MENU_CONSOLE = 1
        private const val MENU_ADD_PID = 2
    }
}
