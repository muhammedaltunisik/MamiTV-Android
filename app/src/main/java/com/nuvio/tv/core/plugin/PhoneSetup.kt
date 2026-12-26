package com.nuvio.tv.core.plugin

import android.app.AlertDialog
import android.content.Context
import android.net.ConnectivityManager
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.view.Gravity
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.nuvio.tv.core.qr.QrCodeGenerator
import fi.iki.elonen.NanoHTTPD
import java.io.DataInputStream
import java.net.Inet4Address
import java.net.Socket
import java.net.URLDecoder
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.Principal
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.UUID
import javax.net.ssl.SSLContext
import javax.net.ssl.X509KeyManager
import javax.security.auth.x500.X500Principal
import kotlinx.coroutines.*

internal object PhoneSetup {
    fun validRepo(repo: String) = repo.matches(Regex("[a-zA-Z0-9-]+/[a-zA-Z0-9_.-]+")) &&
        repo.substringAfter('/') !in setOf(".", "..")

    fun show(host: ComponentActivity, initial: String, receive: (String, String) -> Unit) {
        val dm = host.resources.displayMetrics
        val side = minOf((dm.density * 226).toInt(), dm.heightPixels / 2, dm.widthPixels / 3)
        val image = ImageView(host).apply { setBackgroundColor(android.graphics.Color.WHITE) }
        val note = TextView(host).apply {
            text = "Güvenli bağlantı hazırlanıyor…"
            textSize = 14f
            setPadding(side / 12, 0, 0, 0)
        }
        val body = LinearLayout(host).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(side / 12, 0, side / 12, 0)
            addView(image, side, side)
            addView(note, LinearLayout.LayoutParams(0, -2, 1f))
        }
        val dialog = AlertDialog.Builder(host).setTitle("Telefonla kurulum")
            .setView(body).setNegativeButton("Manuel giriş", null).create()
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.show()
        dialog.window?.setLayout(minOf(dm.widthPixels * 9 / 10, side * 3), -2)
        val observer = object : DefaultLifecycleObserver {
            override fun onStop(owner: LifecycleOwner) { dialog.dismiss() }
        }
        host.lifecycle.addObserver(observer)
        val job = host.lifecycleScope.launch {
            val alias = "mamitv-pair-" + UUID.randomUUID()
            var server: Receiver? = null
            val bridge = java.io.File(host.cacheDir, "phone-setup-adb")
            val endpoint = java.io.File(host.cacheDir, "phone-setup-endpoint")
            var localOnly = false
            try {
                val result = CompletableDeferred<Pair<String, String>>()
                val (bitmap, fingerprint) = withContext(Dispatchers.IO) {
                    val cm = host.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
                    // One-shot opt-in from run-as. Never expose a debuggable pairing URL to the LAN.
                    localOnly = com.nuvio.tv.BuildConfig.DEBUG && bridge.delete()
                    val ip = if (localOnly) "127.0.0.1" else cm.getLinkProperties(cm.activeNetwork)?.linkAddresses
                        ?.map { it.address }?.firstOrNull { it is Inet4Address && it.isSiteLocalAddress }
                        ?.hostAddress ?: error("LAN")
                    val tls = certificate(alias)
                    ensureActive()
                    val repo = initial.removePrefix("https://github.com/").trimEnd('/').takeIf(::validRepo).orEmpty()
                    val local = Receiver(ip, repo, host.assets.open("phone-setup.html").bufferedReader().use { it.readText() }, result)
                    server = local
                    local.makeSecure(tls.first.serverSocketFactory, arrayOf("TLSv1.2"))
                    local.start(6000, true)
                    if (localOnly) endpoint.writeText(local.address + "\n" + tls.second)
                    QrCodeGenerator.generate(local.address, maxOf(512, side)) to tls.second
                }
                image.setImageBitmap(bitmap)
                note.text = "Aynı ağdaki telefonla QR kodunu okut. Süre 3 dakika.\n\n" +
                    "Tarayıcıda yerel sertifikanın SHA-256 özetini kontrol et. Doğrulayamıyorsan manuel giriş kullan.\n\n" +
                    fingerprint.chunked(16).joinToString("\n")
                val values = try {
                    withTimeoutOrNull(180000L) { result.await() }
                } finally {
                    result.cancel()
                }
                image.setImageDrawable(null)
                if (values == null) {
                    note.text = "Süre doldu. Geri dönüp yeni bir kod oluştur."
                } else {
                    // Allow the local HTTP response to reach the phone before closing sockets.
                    delay(450)
                    if (dialog.isShowing) {
                        receive(values.first, values.second)
                        dialog.dismiss()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                note.text = "Bağlantı açılamadı. Wi-Fi veya Ethernet bağlantısını kontrol et ya da manuel giriş kullan."
            } finally {
                withContext(NonCancellable + Dispatchers.IO) {
                    if (localOnly) endpoint.delete()
                    runCatching { server?.stop() }
                    runCatching { KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(alias) }
                }
            }
        }
        dialog.setOnDismissListener {
            host.lifecycle.removeObserver(observer)
            job.cancel()
        }
    }

    private fun certificate(alias: String): Pair<SSLContext, String> {
        val generator = KeyPairGenerator.getInstance("EC", "AndroidKeyStore")
        generator.initialize(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            // Conscrypt passes an already hashed TLS handshake to AndroidKeyStore.
            .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_NONE)
            .setCertificateSubject(X500Principal("CN=MamiTV"))
            .build())
        val pair = generator.generateKeyPair()
        val cert = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.getCertificate(alias) as X509Certificate
        val manager = object : X509KeyManager {
            override fun getPrivateKey(name: String?) = pair.private.takeIf { name == alias }
            override fun getCertificateChain(name: String?) = arrayOf(cert).takeIf { name == alias }
            override fun chooseServerAlias(type: String?, issuers: Array<out Principal>?, socket: Socket?) =
                alias.takeIf { type == "EC" || type == "EC_EC" }
            override fun getServerAliases(type: String?, issuers: Array<out Principal>?) =
                chooseServerAlias(type, issuers, null)?.let { arrayOf(it) }
            override fun getClientAliases(type: String?, issuers: Array<out Principal>?): Array<String>? = null
            override fun chooseClientAlias(types: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?): String? = null
        }
        val tls = SSLContext.getInstance("TLS").apply { init(arrayOf(manager), null, null) }
        val hash = MessageDigest.getInstance("SHA-256").digest(cert.encoded).joinToString("") { "%02X".format(it) }
        return tls to hash
    }

    private class Receiver(
        private val ip: String, private val repo: String, private val html: String,
        private val result: CompletableDeferred<Pair<String, String>>
    ) : NanoHTTPD(ip, 0) {
        private val path = "/" + UUID.randomUUID()
        val address get() = "https://$ip:$listeningPort$path"

        private fun reply(body: String, status: Response.Status = Response.Status.OK) =
            newFixedLengthResponse(status, "text/html; charset=utf-8", body).apply {
                addHeader("Cache-Control", "no-store")
                addHeader("Referrer-Policy", "same-origin")
                addHeader("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'; form-action 'self'; frame-ancestors 'none'; base-uri 'none'")
                addHeader("Connection", "close")
            }

        override fun serve(session: IHTTPSession): Response {
            val headers = session.headers
            if (result.isCompleted || session.uri != path || headers["host"] != "$ip:$listeningPort")
                return reply("Oturum geçersiz.", Response.Status.NOT_FOUND)
            if (session.method == Method.GET) return reply(html.replace("@REPO@", repo))
            val size = headers["content-length"]?.toIntOrNull() ?: 0
            if (session.method != Method.POST || size !in 1..2048 ||
                headers["origin"] != "https://$ip:$listeningPort" ||
                headers["content-type"]?.substringBefore(';') != "application/x-www-form-urlencoded")
                return reply("Geçersiz istek.", Response.Status.BAD_REQUEST)
            return try {
                val bytes = ByteArray(size)
                DataInputStream(session.inputStream).readFully(bytes)
                val fields = String(bytes, Charsets.UTF_8).split('&').associate {
                    it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8").trim()
                }
                val name = fields.getValue("repo").removePrefix("https://github.com/").trimEnd('/')
                val token = fields.getValue("token")
                require(validRepo(name) && token.matches(Regex("[A-Za-z0-9_]{20,512}")))
                require(result.complete(name to token))
                reply("<html lang=tr><meta name=viewport content='width=device-width,initial-scale=1'><h2>TV’ye aktarıldı</h2>TV’de depoyu kontrol edip Kaydet’e bas. Bu sekmeyi kapatabilirsin.</html>")
            } catch (_: Exception) {
                reply("Depo veya anahtar geçersiz. Geri dönüp tekrar dene.", Response.Status.BAD_REQUEST)
            }
        }
    }
}
