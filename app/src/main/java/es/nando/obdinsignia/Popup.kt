package es.nando.obdinsignia

import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Ventana flotante momentánea por encima de cualquier app (necesita el permiso
 * «Mostrar sobre otras apps»). Se usa cuando nando_OBD2 está minimizada.
 */
object Popup {
    private val main = Handler(Looper.getMainLooper())
    private var current: View? = null
    private var hideTask: Runnable? = null

    fun canShow(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(ctx)

    /** Muestra el aviso [seconds] segundos. Tocarlo abre la app. Devuelve false si no hay permiso. */
    fun show(ctx: Context, icon: String, title: String, text: String, color: Int, seconds: Int = 7): Boolean {
        if (!canShow(ctx)) return false
        val app = ctx.applicationContext
        main.post {
            try {
                hideNow(app)
                val d = app.resources.displayMetrics.density
                fun dp(v: Int) = (v * d).toInt()
                val wm = app.getSystemService(Context.WINDOW_SERVICE) as WindowManager
                val box = LinearLayout(app).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(18), dp(14), dp(22), dp(14))
                    background = GradientDrawable().apply {
                        setColor(color)
                        cornerRadius = dp(18).toFloat()
                        setStroke(dp(2), 0xFFFFFFFF.toInt())
                    }
                    elevation = dp(8).toFloat()
                    addView(TextView(app).apply {
                        this.text = icon
                        textSize = 40f
                        setPadding(0, 0, dp(14), 0)
                    })
                    addView(LinearLayout(app).apply {
                        orientation = LinearLayout.VERTICAL
                        addView(TextView(app).apply {
                            this.text = title
                            textSize = 20f
                            typeface = Typeface.DEFAULT_BOLD
                            setTextColor(0xFFFFFFFF.toInt())
                        })
                        if (text.isNotBlank()) addView(TextView(app).apply {
                            this.text = text
                            textSize = 15f
                            setTextColor(0xFFFFFFFF.toInt())
                        })
                    })
                    setOnClickListener {
                        hideNow(app)
                        app.startActivity(
                            Intent(app, MainActivity::class.java)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                        )
                    }
                }
                @Suppress("DEPRECATION")
                val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                else WindowManager.LayoutParams.TYPE_PHONE
                val lp = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    type,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                    PixelFormat.TRANSLUCENT
                ).apply {
                    gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                    y = dp(40)
                }
                wm.addView(box, lp)
                current = box
                val task = Runnable { hideNow(app) }
                hideTask = task
                main.postDelayed(task, seconds * 1000L)
            } catch (e: Exception) {
                current = null
            }
        }
        return true
    }

    private fun hideNow(ctx: Context) {
        hideTask?.let { main.removeCallbacks(it) }
        hideTask = null
        val v = current ?: return
        current = null
        try {
            (ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager).removeView(v)
        } catch (e: Exception) {
        }
    }
}
