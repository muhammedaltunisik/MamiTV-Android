package com.nuvio.tv.quick

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.nuvio.tv.launcher.Section
import com.nuvio.tv.launcher.SectionColors
import com.nuvio.tv.launcher.startupIntent
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

class QuickSwitchService : AccessibilityService() {
    internal companion object {
        // All access runs on the service process main looper.
        var observer: (() -> Unit)? = null
        var connected: QuickSwitchService? = null
            private set(value) {
                field = value
                observer?.invoke()
            }
        private val debugKeys = com.nuvio.tv.BuildConfig.BUILD_TYPE == "debug"
    }

    private val handler = Handler(Looper.getMainLooper())
    private val worker = ThreadPoolExecutor(0, 1, 2, TimeUnit.SECONDS, LinkedBlockingQueue())
    private var generation = 0
    private var editing = false
    private var keyboardPackage: String? = null
    private val recent = RecentApps()
    private val blue = BluePress()
    private var activeKey = KeyEvent.KEYCODE_UNKNOWN
    internal val prefs by lazy { QuickPrefs(this) }
    private var section: Section? = null
    private var palette: SectionColors? = null
    private var apps = emptyMap<String, TvApp>()
    private var panel: QuickPanel? = null
    private var registered = false
    private val consumed = mutableSetOf<Int>()
    private val hide = Runnable { closePanel() }
    private val longPress = Runnable { if (blue.hold()) switchBack() }
    private val lostRelease = Runnable {
        blue.reset()
        activeKey = KeyEvent.KEYCODE_UNKNOWN
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!registered) return
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> reset()
                QuickBridge.COLORS -> palette = QuickBridge.colors(intent)
                QuickBridge.MENU, QuickBridge.SYNC -> {
                    palette = QuickBridge.colors(intent)
                    section = Section.entries.firstOrNull { it.name == intent.getStringExtra("section") }
                    recent.observe(packageName)
                    if (intent.action == QuickBridge.MENU && showPanel()) resultCode = Activity.RESULT_OK
                }
                else -> reload()
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        applyMode(prefs.enabled)
        connected = this
    }

    internal fun toggle() {
        if (connected !== this) return
        val enabled = !prefs.enabled
        applyMode(enabled)
        prefs.enabled = enabled
        if (enabled) recent.observe(packageName)
    }

    private fun applyMode(enabled: Boolean) {
        // Start with no subscriptions in XML, including after a reboot while paused.
        // canRequestFilterKeyEvents remains a capability, not a permanent request.
        val info = serviceInfo ?: AccessibilityServiceInfo()
        info.feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC
        info.eventTypes = when {
            !enabled -> 0
            debugKeys -> AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or AccessibilityEvent.TYPE_VIEW_FOCUSED
            else -> AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        }
        val filter = AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS
        info.flags = if (enabled) info.flags or filter else info.flags and filter.inv()
        setServiceInfo(info)
        if (!enabled) {
            stopListening()
            return
        }
        if (registered) return
        ContextCompat.registerReceiver(this, receiver, IntentFilter().apply {
            addAction(QuickBridge.MENU)
            addAction(QuickBridge.SYNC)
            addAction(QuickBridge.COLORS)
            addAction(Intent.ACTION_SCREEN_OFF)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
        ContextCompat.registerReceiver(this, receiver, IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addDataScheme("package")
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
        registered = true
        reload()
    }

    internal fun reload() {
        if (!registered) return
        val version = ++generation
        val selected = prefs.selected.toSet()
        worker.queue.clear()
        worker.execute {
            val found = runCatching { tvApps(selected).associateBy { it.id } }.getOrDefault(emptyMap())
            val ime = if (debugKeys) android.provider.Settings.Secure.getString(
                contentResolver, android.provider.Settings.Secure.DEFAULT_INPUT_METHOD
            )?.substringBefore('/') else null
            handler.post {
                if (version == generation && registered) {
                    apps = found
                    keyboardPackage = ime
                }
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (!registered || event == null) return
        val name = event.packageName?.toString() ?: return
        if (debugKeys) {
            // Don't request window contents or inspect text.
            val type = event.className?.toString().orEmpty()
            editing = name == keyboardPackage || type.endsWith("EditText") ||
                type.endsWith("TextField") || type.endsWith("AutoCompleteTextView") || event.isPassword
        }
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        // Ignore overlays, keyboards, system UI and transient non-launcher windows.
        if (name == packageName) {
            when (event.className?.toString()) {
                "com.nuvio.tv.quick.QuickSwitchSettings", "com.nuvio.tv.launcher.SectionPicker" -> section = null
                "com.nuvio.tv.MainActivity" -> section = Section.MOVIES
                "com.nuvio.tv.live.LiveTvActivity" -> section = Section.LIVE
                else -> return
            }
            recent.observe(name)
            return
        }
        if (name !in apps || name == recent.current) return
        recent.observe(name)
        closePanel()
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (!registered) return false
        val code = event.keyCode
        val passToEditor = code == KeyEvent.KEYCODE_Q && activeKey != code &&
            (event.action != KeyEvent.ACTION_DOWN || event.repeatCount != 0 || !event.hasNoModifiers() ||
                (panel == null && editing))
        if (isQuickSwitchKey(code, debugKeys, passToEditor)) {
            // A simultaneous second shortcut cannot complete the first key's gesture.
            if (activeKey != KeyEvent.KEYCODE_UNKNOWN && activeKey != code) return true
            when (event.action) {
                KeyEvent.ACTION_DOWN -> if (event.repeatCount == 0 && blue.begin(event.downTime)) {
                    activeKey = code
                    handler.removeCallbacks(hide)
                    handler.postAtTime(longPress, event.downTime + prefs.hold)
                    handler.postDelayed(lostRelease, 5000)
                }
                KeyEvent.ACTION_UP -> {
                    activeKey = KeyEvent.KEYCODE_UNKNOWN
                    handler.removeCallbacks(longPress)
                    handler.removeCallbacks(lostRelease)
                    when (blue.release(event.eventTime, prefs.hold.toLong(), event.isCanceled)) {
                        BluePress.Result.MENU -> if (panel != null) closePanel() else showPanel()
                        BluePress.Result.SWITCH -> switchBack()
                        BluePress.Result.NONE -> if (panel != null) armTimeout()
                    }
                }
            }
            return true
        }
        // Swallow the matching release even if OK already closed the overlay.
        if (event.action == KeyEvent.ACTION_UP) return consumed.remove(code)
        if (event.action != KeyEvent.ACTION_DOWN) return false
        if (event.repeatCount == 0) consumed.remove(code)
        val menu = panel ?: return code in consumed
        if (event.repeatCount > 0 && code !in consumed) return false
        when (code) {
            KeyEvent.KEYCODE_DPAD_UP -> menu.move(-1)
            KeyEvent.KEYCODE_DPAD_DOWN -> menu.move(1)
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER ->
                if (event.repeatCount == 0) menu.accept()
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_BACK,
            KeyEvent.KEYCODE_ESCAPE -> closePanel()
            else -> {
                if (code == KeyEvent.KEYCODE_HOME || code == KeyEvent.KEYCODE_APP_SWITCH) closePanel()
                return false
            }
        }
        consumed.add(code)
        if (panel != null) armTimeout()
        return true
    }

    private fun armTimeout() {
        handler.removeCallbacks(hide)
        handler.postDelayed(hide, prefs.timeout * 1000L)
    }

    private fun closePanel() {
        handler.removeCallbacks(hide)
        val old = panel
        panel = null
        runCatching { old?.dismiss() }
    }

    private fun showPanel(): Boolean {
        if (panel != null) return true
        if (getSystemService(PowerManager::class.java)?.isInteractive != true) return false
        val view = QuickPanel(this, palette ?: SectionColors.read(this, QuickPanel.defaults),
            prefs.selected.mapNotNull { apps[it] }, recent.current, section, ::select)
        return try {
            view.show()
            panel = view
            armTimeout()
            true
        } catch (_: RuntimeException) {
            runCatching { view.dismiss() }
            false
        }
    }

    private fun switchBack() {
        closePanel()
        val previous = recent.previous
        if (previous == null) {
            showPanel()
            return
        }
        if (!openApp(previous)) {
            recent.forgetPrevious()
            showPanel()
        }
    }

    private fun select(id: String) {
        closePanel()
        val target = Section.entries.firstOrNull { it.name == id }
        if (target != null) {
            if (recent.current == packageName && target == section) return
            launch { startActivity(startupIntent().putExtra(QuickBridge.TARGET, target.name)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        } else openApp(id)
    }

    private fun openApp(id: String): Boolean = launch {
        if (id == packageName) {
            val task = getSystemService(ActivityManager::class.java)?.appTasks?.firstOrNull {
                it.taskInfo.baseIntent.component?.packageName == packageName
            }
            if (task != null) task.moveToFront()
            else startActivity(startupIntent().addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } else {
            val intent = packageManager.getLeanbackLaunchIntentForPackage(id)
                ?: throw android.content.ActivityNotFoundException()
            startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    private inline fun launch(action: () -> Unit): Boolean = try {
        action()
        true
    } catch (_: RuntimeException) {
        Toast.makeText(this, "Uygulama açılamadı", Toast.LENGTH_SHORT).show()
        false
    }

    private fun reset() {
        activeKey = KeyEvent.KEYCODE_UNKNOWN
        handler.removeCallbacks(lostRelease)
        handler.removeCallbacks(longPress)
        blue.reset()
        consumed.clear()
        closePanel()
    }

    override fun onInterrupt() = reset()

    private fun stopListening() {
        val wasRegistered = registered
        registered = false
        reset()
        if (wasRegistered) unregisterReceiver(receiver)
        ++generation
        worker.queue.clear()
        editing = false
        apps = emptyMap()
        recent.clear()
        section = null
        palette = null
    }

    private fun disconnect() {
        stopListening()
        if (connected === this) connected = null
    }

    override fun onUnbind(intent: Intent?): Boolean {
        disconnect()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        disconnect()
        worker.shutdownNow()
        super.onDestroy()
    }
}
