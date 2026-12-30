package com.nuvio.tv.quick

import android.app.Activity
import android.content.Intent
import android.content.ComponentName
import android.content.ServiceConnection
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.RemoteException
import android.provider.Settings
import android.view.Gravity
import android.view.KeyEvent
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.nuvio.tv.launcher.SectionColors
import kotlinx.coroutines.*

class QuickSwitchSettings : Activity() {
    private var state = Bundle()
    private var link: Messenger? = null
    private var bound = false
    private val reply = Messenger(Handler(Looper.getMainLooper()) { message ->
        if (bound && !isFinishing && !isDestroyed) {
            state = message.data
            render()
        }
        true
    })
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            link = Messenger(binder)
            send(QuickSettingsLink.WATCH)
        }
        override fun onServiceDisconnected(name: ComponentName) {
            link = null
            state = Bundle()
            if (bound) render()
        }
    }
    private fun send(action: Int, value: Int = 0, ids: List<String>? = null) {
        val target = link ?: return
        try {
            target.send(Message.obtain(null, action, value, 0).apply {
                replyTo = reply
                if (ids != null) data.putStringArrayList("apps", ArrayList(ids))
            })
        } catch (_: RemoteException) {
            Toast.makeText(this, "QuickSwitch bağlantısı kesildi", Toast.LENGTH_SHORT).show()
        }
    }
    private val themeColors by lazy { intent?.let(QuickBridge::colors) ?: SectionColors.read(this) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var apps = emptyList<TvApp>()
    private var manage = false
    private var index = 0
    private var loading: Job? = null
    private fun dp(x: Int) = (x * resources.displayMetrics.density).toInt()

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (state != null) {
            manage = state.getBoolean("manage")
            index = state.getInt("index")
        }
    }

    override fun onResume() {
        super.onResume()
        bound = bindService(Intent(this, QuickSettingsLink::class.java), connection, BIND_AUTO_CREATE)
        if (!bound) render()
        if (manage) loadApps()
    }

    override fun onPause() {
        if (bound) unbindService(connection)
        bound = false
        link = null
        loading?.cancel()
        super.onPause()
    }

    private fun loadApps() {
        render()
        loading?.cancel()
        loading = scope.launch {
            apps = withContext(Dispatchers.IO) { runCatching { tvApps() }.getOrDefault(emptyList()) }
            if (manage) render()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("manage", manage)
        outState.putInt("index", index)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    @Deprecated("TV remote navigation")
    override fun onBackPressed() {
        if (manage) {
            loading?.cancel()
            apps = emptyList()
            manage = false
            index = 1
            render()
        } else finish()
    }

    private fun render() {
        val c = themeColors
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(72), dp(30), dp(72), dp(32))
        }
        fun text(value: String, size: Float) = TextView(this).apply {
            text = value
            textSize = size
            setTextColor(c.muted)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(6), dp(18), dp(6))
        }
        column.addView(text(if (manage) "QuickSwitch   /   Uygulamalar" else "QuickSwitch", 26f).apply {
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(c.ring)
        })
        column.addView(text(if (manage) "OK  Ekle veya çıkar      ← →  Seçili uygulamayı sırala      Geri  Kaydet ve dön"
            else if (com.nuvio.tv.BuildConfig.BUILD_TYPE == "debug") "Mavi / Q / F8  •  Yan menü      Uzun basış  •  Önceki uygulama"
            else "Mavi  •  Yan menü      Uzun mavi  •  Son iki uygulama arasında geçiş", 15f))
        val rows = mutableListOf<LinearLayout>()
        fun row(title: String, hint: String, move: ((Int) -> Unit)? = null, click: () -> Unit) {
            val pos = rows.size
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                isFocusable = true
                setPadding(0, dp(4), 0, dp(5))
                addView(text(title, 17f).apply { setTypeface(Typeface.DEFAULT, Typeface.BOLD) })
                addView(text("($hint)", 13f))
                fun paint(active: Boolean) {
                    background = GradientDrawable().apply {
                        cornerRadius = dp(12).toFloat()
                        setColor(if (active) c.focus else c.card)
                        if (active) setStroke(dp(2), c.ring)
                    }
                    (getChildAt(0) as TextView).setTextColor(if (active) c.ring else c.muted)
                }
                paint(false)
                setOnFocusChangeListener { _, active ->
                    if (active) index = pos
                    paint(active)
                }
                setOnClickListener { click() }
                if (move != null) setOnKeyListener { _, code, event ->
                    val delta = when (code) {
                        KeyEvent.KEYCODE_DPAD_LEFT -> -1
                        KeyEvent.KEYCODE_DPAD_RIGHT -> 1
                        else -> return@setOnKeyListener false
                    }
                    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) move(delta)
                    true
                }
            }
            rows.add(cell)
            column.addView(cell, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(9) })
        }

        if (manage) {
            val selected = state.getStringArrayList("apps").orEmpty().filter { id -> apps.any { it.id == id } }
            val ordered = selected.mapNotNull { id -> apps.find { it.id == id } } + apps.filterNot { it.id in selected }
            for (app in ordered) {
                val at = selected.indexOf(app.id)
                row(if (at < 0) "+   " + app.label else "${at + 1}    ${app.label}",
                    if (at < 0) "Menüye ekle" else "Menüde gösteriliyor. Sol ve sağ ile sırasını değiştir.",
                    move = { delta ->
                        val to = at + delta
                        if (at >= 0 && to in selected.indices) {
                            index = to
                            send(QuickSettingsLink.APPS, ids = selected.toMutableList().apply { add(to, removeAt(at)) })
                        }
                    }) {
                    index = if (at < 0) selected.size else at
                    send(QuickSettingsLink.APPS, ids = if (at < 0) selected + app.id else selected - app.id)
                }
            }
            if (ordered.isEmpty()) column.addView(text("Listelenecek Android TV uygulaması bulunamadı.", 16f))
        } else {
            val connected = state.getBoolean("bound")
            val enabled = state.getBoolean("enabled")
            val hold = state.getInt("hold", 650)
            val timeout = state.getInt("timeout", 8)
            if (!connected) {
                row("Servis bağlı değil   ·   Erişilebilirliği aç",
                    "MamiTV QuickSwitch’i etkinleştir. Vestel menüsünde görünmüyorsa ilk kurulum için ADB gerekir.") {
                    runCatching { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                        .onFailure { Toast.makeText(this, "Erişilebilirlik menüsü açılamadı. ADB gerekli.", Toast.LENGTH_LONG).show() }
                }
            } else {
                row(if (enabled) "QuickSwitch   ·   Açık" else "QuickSwitch   ·   Kapalı",
                    if (enabled) "OK ile durdur. Sistem izni korunur ve istediğin zaman tekrar açabilirsin."
                    else "Tuş dinleme ve uygulama takibi durdu. OK ile ADB kullanmadan aç.") {
                    send(QuickSettingsLink.TOGGLE)
                }
            }
            row("Uygulamaları yönet", "Canlı TV ve Film & Dizi sabittir. Diğer uygulamaları ekle, çıkar veya sırala.") {
                manage = true
                index = 0
                loadApps()
            }
            row("Uzun basış   ·   $hold ms", "Mavi tuşu bu süre kadar basılı tutunca önceki uygulamaya geçer.") {
                val options = listOf(450, 550, 650, 800, 1000)
                send(QuickSettingsLink.HOLD, options[(options.indexOf(hold) + 1) % options.size])
            }
            row("Menü süresi   ·   $timeout saniye", "İşlem yapılmadığında yan menü otomatik kapanır.") {
                val options = listOf(5, 8, 12, 15, 20)
                send(QuickSettingsLink.TIMEOUT, options[(options.indexOf(timeout) + 1) % options.size])
            }
            if (connected) {
                row("Gelişmiş   ·   Sistem iznini kaldır",
                    "Normal kapatma için üstteki seçeneği kullan. İzni kaldırırsan Vestel’de tekrar ADB gerekebilir.") {
                    android.app.AlertDialog.Builder(this)
                        .setTitle("Erişilebilirlik izni kaldırılsın mı?")
                        .setMessage("Bu işlem sistem bağlantısını kapatır. Yeniden kurulum için ADB gerekebilir.")
                        .setNegativeButton("Vazgeç", null)
                        .setPositiveButton("İzni kaldır") { _, _ -> send(QuickSettingsLink.REVOKE); finish() }.show()
                }
            }
            column.addView(text("QuickSwitch yalnızca son iki uygulamanın kimliğini bellekte tutar. İlk geçişte geçmiş yoksa menü açılır. Tuşlar kaydedilmez. Başka bir tuş eşleme servisi mavi tuşu engelleyebilir.", 14f))
        }
        val focus = index.coerceIn(0, rows.lastIndex.coerceAtLeast(0))
        setContentView(ScrollView(this).apply {
            setBackgroundColor(c.background)
            addView(column)
        })
        rows.getOrNull(focus)?.requestFocus()
    }
}
