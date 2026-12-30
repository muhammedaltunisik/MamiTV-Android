package com.nuvio.tv.quick

import android.app.Service
import android.content.Intent
import android.os.*


/** The settings activity binds only while visible. Preferences have one process owner. */
class QuickSettingsLink : Service() {
    internal companion object {
        const val WATCH = 1
        const val TOGGLE = 2
        const val APPS = 3
        const val HOLD = 4
        const val TIMEOUT = 5
        const val REVOKE = 6
    }

    private var clientRef: Messenger? = null
    private val observer: () -> Unit = { clientRef?.let { publish(it) } }
    private fun detach() {
        if (QuickSwitchService.observer === observer) QuickSwitchService.observer = null
        clientRef = null
    }
    private val endpoint by lazy { Messenger(Handler(Looper.getMainLooper()) { message ->
        val client = message.replyTo ?: return@Handler true
        val service = QuickSwitchService.connected
        val prefs = service?.prefs ?: QuickPrefs(this)
        when (message.what) {
            WATCH -> {
                clientRef = client
                QuickSwitchService.observer = observer
                publish(client)
                return@Handler true
            }
            TOGGLE -> service?.toggle()
            APPS -> {
                prefs.saveApps(message.data.getStringArrayList("apps") ?: return@Handler true)
                service?.reload()
            }
            HOLD -> prefs.saveHold(message.arg1)
            TIMEOUT -> prefs.saveTimeout(message.arg1)
            REVOKE -> service?.disableSelf()
        }
        publish(client)
        true
    }) }

    private fun publish(client: Messenger) {
        val service = QuickSwitchService.connected
        val prefs = service?.prefs ?: QuickPrefs(this)
        val state = Bundle().apply {
            putBoolean("bound", service != null)
            putBoolean("enabled", prefs.enabled)
            putInt("hold", prefs.hold)
            putInt("timeout", prefs.timeout)
            putStringArrayList("apps", ArrayList(prefs.selected))
        }
        try {
            client.send(Message.obtain().apply { data = state })
        } catch (_: RemoteException) {
            detach()
        }
    }

    override fun onBind(intent: Intent): IBinder = endpoint.binder
    override fun onUnbind(intent: Intent): Boolean {
        detach()
        return false
    }
    override fun onDestroy() {
        detach()
        super.onDestroy()
    }
}
