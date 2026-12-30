package com.nuvio.tv.launcher

import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch

import com.nuvio.tv.ui.screens.settings.iconResource
import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.graphics.*
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.*
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import com.nuvio.tv.MainActivity
import com.nuvio.tv.LaunchTarget
import com.nuvio.tv.launchTarget
import com.nuvio.tv.R
import com.nuvio.tv.live.LiveTvActivity

private fun Context.dp(value: Int) = (resources.displayMetrics.density * value).toInt()
private fun Context.label(text: String, size: Float, bold: Boolean = false) = TextView(this).apply {
    this.text = text
    textSize = size
    setTextColor(if (bold) Color.WHITE else SectionColors.read(context).muted)
    typeface = Typeface.create(if (bold) "sans-serif-medium" else "sans-serif", Typeface.NORMAL)
    gravity = Gravity.CENTER
}
private fun Context.logo() = LinearLayout(this).apply {
    gravity = Gravity.CENTER
    addView(ImageView(context).apply {
        setImageResource(context.selectedTvIcon().iconResource)
        scaleType = ImageView.ScaleType.FIT_CENTER
    }, context.dp(38), context.dp(38))
    addView(ImageView(context).apply {
        setImageResource(SectionColors.read(context).logo)
        contentDescription = "MamiTV"
        scaleType = ImageView.ScaleType.FIT_CENTER
    }, LinearLayout.LayoutParams(0, context.dp(38), 1f))
}

enum class Section(val title: String) {
    LIVE("Canlı TV"),
    MOVIES("Film & Dizi");

    val screen: Class<out Activity>
        get() = when (this) {
            LIVE -> LiveTvActivity::class.java
            MOVIES -> MainActivity::class.java
        }

    fun open(from: Activity) {
        from.startActivity(Intent(from, screen).putExtra(EXTRA_SECTION, true))
        // Keep only the small picker underneath the active section.
        if (from !is SectionPicker) from.finish()
    }

    companion object {
        const val EXTRA_SECTION = "com.nuvio.tv.section"
    }
}

// Static vector artwork. No network images, timers or players on the picker.
private class Emblem(context: Context, val live: Boolean) : View(context) {
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        strokeWidth = 3f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        style = Paint.Style.STROKE
    }
    private val triangle = Path().apply {
        moveTo(28f, 23f); lineTo(42f, 32f); lineTo(28f, 41f); close()
    }

    override fun onDraw(canvas: Canvas) {
        canvas.scale(width / 64f, height / 64f)
        if (live) {
            canvas.drawRoundRect(6f, 11f, 58f, 47f, 7f, 7f, pen)
            canvas.drawLine(23f, 54f, 41f, 54f, pen)
            canvas.drawLine(32f, 48f, 32f, 54f, pen)
            for (i in -2..2) {
                val h = 10f - kotlin.math.abs(i) * 3.6f
                canvas.drawLine(32f + i * 6f, 29f - h, 32f + i * 6f, 29f + h, pen)
            }
        } else {
            canvas.drawRoundRect(6f, 10f, 58f, 54f, 7f, 7f, pen)
            for (x in listOf(15f, 49f)) {
                canvas.drawLine(x, 11f, x, 53f, pen)
                for (y in 21..43 step 11) canvas.drawLine(x - 4f, y.toFloat(), x + 4f, y.toFloat(), pen)
            }
            canvas.drawPath(triangle, pen)
        }
    }
}

open class SectionPicker : ComponentActivity() {
    private var openingSection = false
    private lateinit var palette: SectionColors

    override fun onResume() {
        super.onResume()
        openingSection = false
        if (palette != SectionColors.read(this)) renderPicker()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        lifecycleScope.launch {
            lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
                (application as? com.nuvio.tv.NuvioApplication)?.maintainArtwork()
            }
        }
        renderPicker()
        applyStartup(intent ?: Intent(), savedInstanceState != null)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        applyStartup(intent, false)
    }

    private fun applyStartup(request: Intent, restoring: Boolean) {
        when (request.launchTarget(restoring)) {
            LaunchTarget.RESTORE -> return
            LaunchTarget.LINK, LaunchTarget.CONTENT -> {
                startActivity(Intent(this, MainActivity::class.java).apply {
                    action = Intent.ACTION_VIEW
                    data = request.data
                    putExtras(request)
                })
                return
            }
            else -> Unit
        }
        val requested = request.getStringExtra(com.nuvio.tv.quick.QuickBridge.TARGET)
        val section = Section.entries.firstOrNull { it.name == requested }
            ?: when (getSharedPreferences("live_tv", MODE_PRIVATE).getInt("startup", 0)) {
                1 -> Section.LIVE
                2 -> Section.MOVIES
                else -> return
            }
        section.open(this)
    }

    private fun renderPicker() {
        palette = SectionColors.read(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                intArrayOf(palette.panel, palette.background, palette.background))
        }
        root.addView(logo(), dp(127), dp(44))
        root.addView(label("Ne izlemek istersin?", 23f, true), -1, dp(76))
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER }
        root.addView(row, -1, dp(200))
        Section.entries.forEach { section ->
            val live = section == Section.LIVE
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                isFocusable = true
                isFocusableInTouchMode = true
                setOnClickListener {
                    if (openingSection) return@setOnClickListener
                    openingSection = true
                    section.open(this@SectionPicker)
                }
                addView(Emblem(context, live), dp(57), dp(57))
                addView(label(section.title, 24f, true), -1, dp(53))
                val subtitle = if (live) "Kanallar  ·  Canlı yayın" else "Filmler  ·  Diziler  ·  Ara"
                addView(label(subtitle, 15f), -1, dp(24))
                fun style(active: Boolean) {
                    val colors = if (active) intArrayOf(palette.focus, palette.card)
                        else intArrayOf(palette.card, palette.panel)
                    background = GradientDrawable(GradientDrawable.Orientation.TL_BR, colors).apply {
                        cornerRadius = dp(18).toFloat()
                        setStroke(dp(if (active) 3 else 1), if (active) palette.ring else palette.card)
                    }
                }
                style(false)
                setOnFocusChangeListener { _, active -> style(active) }
            }
            row.addView(card, LinearLayout.LayoutParams(dp(293), dp(184)).apply {
                setMargins(dp(10), 0, dp(10), 0)
            })
        }
        root.addView(label("←   →    Bölüm seç             OK    Aç", 14f), -1, dp(66))
        setContentView(root)
        row.getChildAt(0).requestFocus()
    }
}

fun Activity.showSectionMenu(active: Section) {
    if (isFinishing || isDestroyed || !hasWindowFocus()) return
    com.nuvio.tv.quick.QuickBridge.show(this, active) { showLocalSections(active) }
}

private fun Activity.showLocalSections(active: Section) {
    val palette = SectionColors.read(this)
    val dialog = Dialog(this, android.R.style.Theme_Material_NoActionBar)
    val panel = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setPadding(dp(22), 0, dp(22), 0)
        setBackgroundColor(palette.panel)
        addView(logo(), dp(164), dp(80))
    }
    val items = Section.entries.map { section ->
        label(section.title + if (section == active) "    •" else "", 18f, true).apply {
            isFocusable = true
            isFocusableInTouchMode = true
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), 0, 0, 0)
            setOnFocusChangeListener { _, focused ->
                background = if (focused) GradientDrawable().apply {
                    cornerRadius = dp(11).toFloat()
                    setColor(palette.focus)
                    setStroke(dp(2), palette.ring)
                } else null
            }
            setOnClickListener {
                if (!dialog.isShowing) return@setOnClickListener
                dialog.dismiss()
                if (section != active) {
                    val host = this@showLocalSections
                    if (host is LiveTvActivity) host.releasePlayback()
                    // Let the dialog hand input focus back before loading the next section.
                    host.window.decorView.postOnAnimation {
                        if (!host.isFinishing && !host.isDestroyed) section.open(host)
                    }
                }
            }
            panel.addView(this, -1, dp(56))
        }
    }
    panel.addView(label("↑ ↓   Seç      →   Kapat", 14f), -1, dp(64))
    dialog.setContentView(panel)
    dialog.window?.apply {
        setGravity(Gravity.START)
        setLayout(dp(260), -1)
        setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        setDimAmount(0.35f)
    }
    dialog.setOnKeyListener { _, code, event ->
        if (code == KeyEvent.KEYCODE_DPAD_RIGHT && event.action == KeyEvent.ACTION_DOWN) {
            dialog.dismiss()
            true
        } else false
    }
    dialog.show()
    items[active.ordinal].requestFocus()
}
