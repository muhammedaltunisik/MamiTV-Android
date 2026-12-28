package com.nuvio.tv.core.plugin

import android.app.Activity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import android.app.AlertDialog
import android.content.Context
import android.widget.EditText
import com.nuvio.tv.domain.model.ScraperInfo
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import java.net.URL
import javax.net.ssl.HttpsURLConnection

internal object ProviderFeed {
    const val ID = "github-bigbull"
    val entries = MutableStateFlow<List<ScraperInfo>?>(null)
    @Volatile var searchCatalogs: List<String> = emptyList()
        private set
    private const val DEFAULT = ""

    private fun key(): javax.crypto.SecretKey {
        val ks = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ID, null) as? javax.crypto.SecretKey)?.let { return it }
        val gen = javax.crypto.KeyGenerator.getInstance("AES", "AndroidKeyStore")
        gen.init(android.security.keystore.KeyGenParameterSpec.Builder(ID, 3)
            .setBlockModes("GCM").setEncryptionPaddings("NoPadding").build())
        return gen.generateKey()
    }

    private fun protect(token: String): String {
        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, key())
        return android.util.Base64.encodeToString(cipher.iv + cipher.doFinal(token.toByteArray()), 2)
    }

    private fun reveal(value: String): String {
        val bytes = android.util.Base64.decode(value, 2)
        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(javax.crypto.Cipher.DECRYPT_MODE, key(), javax.crypto.spec.GCMParameterSpec(128, bytes, 0, 12))
        return String(cipher.doFinal(bytes, 12, bytes.size - 12), Charsets.UTF_8)
    }

    private fun prefs(context: Context) = context.getSharedPreferences(ID, Context.MODE_PRIVATE)

    fun showList(activity: Activity) {
        val list = entries.value
        val store = prefs(activity)
        val limit = ScanSettings.current.limit
        val extraCatalogs = searchCatalogs.size
        val count = channels(activity)?.size ?: 0
        val source = when {
            store.contains("checked-providers.json") -> "GitHub üzerinden güncellendi"
            store.contains("good") -> "Kayıtlı liste"
            else -> "GitHub listesi henüz alınmadı"
        }
        val lines = list?.mapIndexed { i, item ->
            val types = item.supportedTypes.map { if (it == "movie") "Film" else "Dizi" }.distinct()
            "${i + 1}.  ${item.name}    ·    " + types.joinToString(" / ")
        } ?: listOf("Yerleşik liste veya kurulu eklentiler kullanılıyor.")
        AlertDialog.Builder(activity)
            .setTitle("GitHub yayın kaynakları")
            .setMessage("$source  ·  $count kanal\n$extraCatalogs GitHub arama kataloğu\n" +
                "(Aynı anda en fazla $limit sağlayıcı taranır. Kalanlar için “Diğer kaynaklarda ara” seçeneğini kullan.)\n\n" +
                lines.joinToString("\n"))
            .setPositiveButton("Kapat", null)
            .setNegativeButton("Yenile") { _, _ ->
                val owner = activity as? androidx.activity.ComponentActivity ?: return@setNegativeButton
                store.edit().remove("checked-providers.json").remove("checked-channels.json").apply()
                owner.lifecycleScope.launch {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        refresh(owner.applicationContext)
                        refresh(owner.applicationContext, live = true)
                    }
                    if (!owner.isFinishing && !owner.isDestroyed) showList(owner)
                }
            }
            .setNeutralButton("GitHub ayarları") { _, _ -> settings(activity) }
            .show()
    }

    fun settings(activity: Activity, onSaved: () -> Unit = {}) {
        val store = prefs(activity)
        val input = EditText(activity).apply {
            hint = "kullanıcı/depo"
            setSingleLine()
            setText(store.getString("repo", DEFAULT))
        }
        val secret = EditText(activity).apply {
            hint = "Salt okunur GitHub anahtarı"
            inputType = 129
            isSaveEnabled = false
            if (android.os.Build.VERSION.SDK_INT >= 26) importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_NO
        }
        val pair = android.widget.Button(activity).apply { text = "Telefonla kur (QR)" }
        val form = android.widget.LinearLayout(activity).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            fun explain(hint: String) {
                addView(android.widget.TextView(activity).apply {
                    text = "($hint)"
                    textSize = 13f
                })
            }
            addView(pair)
            explain("Aynı ağdaki telefondan bilgileri gönder, TV’de onayla.")
            addView(input)
            explain("Tam bağlantı yerine kullanıcı/depo yaz.")
            addView(secret)
            explain("Yalnız bu depoyu okuyabilen erişim anahtarını gir.")
        }
        val dialog = AlertDialog.Builder(activity)
            .setTitle("GitHub yayın kaynakları")
            .setMessage("Telefonla aktar veya depo ve anahtarı elle gir. Yalnızca okuma yetkisi ver.")
            .setView(android.widget.ScrollView(activity).apply { addView(form) })
            .setNegativeButton("Vazgeç", null)
            .setNeutralButton("Anahtarı sil") { _, _ -> store.edit().remove("token").apply() }
            .setPositiveButton("Kaydet", null).show()
        dialog.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        dialog.setOnDismissListener { secret.text.clear() }
        pair.setOnClickListener {
            val owner = activity as? androidx.activity.ComponentActivity ?: return@setOnClickListener
            PhoneSetup.show(owner, input.text.toString().trim()) { repo, token ->
                if (dialog.isShowing) {
                    input.setText(repo)
                    secret.setText(token)
                    dialog.setMessage("Telefondan alındı. Depoyu kontrol et ve Kaydet'e bas.")
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).requestFocus()
                }
            }
        }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val repo = input.text.toString().trim().removePrefix("https://github.com/").trimEnd('/')
            if (repo.isNotEmpty() && !PhoneSetup.validRepo(repo)) {
                input.error = "GitHub depo adresini kontrol et"
            } else {
                val token = secret.text.toString().trim()
                val encrypted = if (token.isEmpty()) null else runCatching { protect(token) }.getOrNull()
                if (token.isNotEmpty() && encrypted == null) {
                    secret.error = "Anahtar kaydedilemedi"
                    return@setOnClickListener
                }
                val edit = store.edit()
                if (repo != store.getString("repo", DEFAULT)) {
                    edit.clear().putString("repo", repo)
                    entries.value = null
                    searchCatalogs = emptyList()
                }
                if (encrypted != null) edit.putString("token", encrypted)
                edit.remove("checked-channels.json").remove("checked-providers.json").apply()
                dialog.dismiss()
                onSaved()
            }
        }
    }

    private fun parse(raw: String): List<ScraperInfo> {
        val json = JSONObject(raw)
        val sources = json.optJSONArray("searchCatalogs")
        val catalogs = (0 until (sources?.length() ?: 0)).map { i ->
            val base = URL(requireNotNull(sources).getString(i))
            require(base.protocol == "https" && base.host.isNotBlank() &&
                base.userInfo == null && base.query == null && base.ref == null)
            base.toString().trimEnd('/').removeSuffix("/manifest.json")
        }.distinct()
        val rev = json.getString("revision")
        require(rev.matches(Regex("[0-9a-f]{40}")))
        val list = json.getJSONArray("providers")
        return (0 until list.length()).map { index ->
            val row = list.getJSONObject(index)
            val id = row.getString("id")
            val hash = row.getString("sha256")
            require(id.matches(Regex("[a-zA-Z0-9_-]+")) && hash.matches(Regex("[0-9a-f]{64}")))
            val types = row.getJSONArray("types")
            require(types.length() in 1..3 && (0 until types.length()).all {
                types.getString(it) in setOf("movie", "tv", "series")
            })
            ScraperInfo(id = "$ID:$id", repositoryId = ID, name = row.getString("name"),
                version = rev, description = "BigBull", enabled = true, manifestEnabled = true,
                filename = "https://raw.githubusercontent.com/F0Rextasy/bigbullapp-cs/$rev/nuvio/providers/$id.js#$hash",
                supportedTypes = (0 until types.length()).map { types.getString(it) },
                contentLanguage = listOf("tr"), logo = null, formats = null)
        }.also { items ->
            require(items.map { it.id }.toSet().size == items.size)
            searchCatalogs = catalogs
        }
    }

    data class Channel(
        val name: String,
        val urls: List<String>,
        val headers: List<Map<String, String>> = emptyList(),
        val id: String = name
    )

    @Volatile private var channelCache: Pair<String, List<Channel>>? = null

    private fun parseChannels(raw: String): List<Channel> {
        channelCache?.let { if (it.first == raw) return it.second }
        val rows = JSONObject(raw).getJSONArray("channels")
        require(rows.length() in 1..999)
        val channels = (0 until rows.length()).map { i ->
            val row = rows.getJSONObject(i)
            val urls = row.getJSONArray("urls")
            require(urls.length() in 1..8)
            val name = row.getString("name").trim()
            require(name.isNotBlank())
            val links = (0 until urls.length()).map { index ->
                urls.getString(index).also { rawUrl ->
                    val parsed = URL(rawUrl)
                    require(parsed.protocol in setOf("https", "http") && parsed.host.isNotBlank() &&
                        parsed.userInfo == null && rawUrl.none { it.isISOControl() })
                }
            }
            require(links.toSet().size == links.size)
            val options = row.optJSONArray("headers")
            val headers = if (options == null) emptyList() else {
                require(options.length() == links.size)
                links.indices.map { index ->
                    val obj = options.getJSONObject(index)
                    obj.keys().asSequence().associateWith { key ->
                        require(key == "User-Agent" || key == "Referer")
                        obj.getString(key).also { value ->
                            require(value.length <= 1024 && value.none { it.isISOControl() })
                        }
                    }
                }
            }
            Channel(name, links, headers, row.optString("id").trim().ifEmpty { name })
        }
        require(channels.distinctBy { it.name }.size == channels.size)
        require(channels.distinctBy { it.id }.size == channels.size)
        channelCache = raw to channels
        return channels
    }

    fun channels(context: Context): List<Channel>? =
        prefs(context).getString("channels", null)?.let { runCatching { parseChannels(it) }.getOrNull() }

    fun guideFile(context: Context): java.io.File? {
        val repo = prefs(context).getString("repo", DEFAULT).orEmpty()
        if (repo.isBlank()) {
            return if (com.nuvio.tv.BuildConfig.DEBUG) java.io.File(context.cacheDir, "local-guide.zip") else null
        }
        val id = java.util.UUID.nameUUIDFromBytes(repo.toByteArray())
        return java.io.File(context.cacheDir, "guide-$id.zip")
    }

    @Synchronized
    fun refreshGuide(context: Context): Boolean {
        val store = prefs(context)
        val repo = store.getString("repo", DEFAULT).orEmpty()
        if (repo.isBlank()) return false
        val file = guideFile(context) ?: return false
        val tagKey = "etag-${file.name}"
        val checkedKey = "checked-${file.name}"
        val present = file.isFile && file.length() > 0
        val checked = maxOf(file.lastModified(), store.getLong(checkedKey, 0L))
        if (present && System.currentTimeMillis() - checked in 0L..21600000L) return false
        val tag = if (present) store.getString(tagKey, null) else null
        var newTag: String?
        val tmp = java.io.File.createTempFile("epg", ".part", context.cacheDir)
        try {
            val conn = URL("https://api.github.com/repos/$repo/contents/guide.zip?ref=main")
                .openConnection() as HttpsURLConnection
            try {
                conn.setRequestProperty("Accept", "application/vnd.github.raw+json")
                store.getString("token", null)?.let { conn.setRequestProperty("Authorization", "Bearer ${reveal(it)}") }
                conn.connectTimeout = 5000
                conn.readTimeout = 10000
                conn.instanceFollowRedirects = false
                if (tag != null) conn.setRequestProperty("If-None-Match", tag)
                if (conn.responseCode == 304 && tag != null && file.isFile) {
                    store.edit().putLong(checkedKey, System.currentTimeMillis()).apply()
                    return false
                }
                newTag = conn.getHeaderField("ETag")
                require(conn.responseCode == 200)
                conn.inputStream.use { input ->
                    tmp.outputStream().use { out ->
                        val buffer = ByteArray(16384)
                        var size = 0
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            size += n
                            require(size <= 2000000)
                            out.write(buffer, 0, n)
                        }
                    }
                }
            } finally { conn.disconnect() }
            java.util.zip.ZipFile(tmp).use { zip ->
                require(zip.size() in 2..2000)
                val marker = requireNotNull(zip.getEntry("version"))
                require(marker.size == 1L && zip.getInputStream(marker).use { it.read() } == 49)
                var total = 0L
                val buffer = ByteArray(8192)
                var schedules = 0
                for (entry in zip.entries()) {
                    require(entry.size in 0L..131072L)
                    total += entry.size
                    require(total <= 12000000L)
                    if (entry.name.endsWith(".json")) schedules++
                    val crc = java.util.zip.CRC32()
                    zip.getInputStream(entry).use { stream ->
                        var decoded = 0L
                        while (true) {
                            val n = stream.read(buffer)
                            if (n < 0) break
                            decoded += n
                            require(decoded <= entry.size)
                            crc.update(buffer, 0, n)
                        }
                        require(decoded == entry.size && crc.value == entry.crc)
                    }
                }
                require(schedules > 0)
            }
            if (file != guideFile(context) || !tmp.renameTo(file)) return false
            store.edit().putString(tagKey, newTag).putLong(checkedKey, System.currentTimeMillis()).apply()
            return true
        } finally { tmp.delete() }
    }

    fun refresh(context: Context, live: Boolean = false) {
        val file = if (live) "channels.json" else "providers.json"
        val cache = if (live) "channels" else "good"
        val checked = "checked-$file"
        fun accept(raw: String) {
            if (live) parseChannels(raw) else entries.value = parse(raw)
        }
        val store = prefs(context)
        val repo = store.getString("repo", DEFAULT).orEmpty()
        if (repo.isEmpty()) {
            val seed = java.io.File(context.filesDir, file)
            if (seed.isFile && seed.length() in 1L..524288L) {
                runCatching {
                    val raw = seed.readText()
                    accept(raw)
                    store.edit().putString(cache, raw).remove(checked).apply()
                    seed.delete()
                }
            }
        }
        if (!live) store.getString("good", null)?.let { entries.value = runCatching { parse(it) }.getOrNull() }
        if (repo.isEmpty()) return
        if (System.currentTimeMillis() - store.getLong(checked, 0) in 0L..900000L) return
        try {
            val token = store.getString("token", null)?.let { reveal(it) }
            val url = URL("https://api.github.com/repos/$repo/contents/$file?ref=main")
            val conn = url.openConnection() as HttpsURLConnection
            try {
                conn.setRequestProperty("Accept", "application/vnd.github.raw+json")
                if (token != null) conn.setRequestProperty("Authorization", "Bearer $token")
                conn.connectTimeout = 4000
                conn.readTimeout = 5000
                conn.instanceFollowRedirects = false
                require(conn.responseCode == 200)
                val raw = conn.inputStream.bufferedReader().use { reader ->
                    val buf = CharArray(4096)
                    buildString {
                        while (true) {
                            val count = reader.read(buf)
                            if (count < 0) break
                            require(length + count <= 524288)
                            append(buf, 0, count)
                        }
                    }
                }
                if (store.getString("repo", DEFAULT) != repo) return
                accept(raw)
                store.edit().putString(cache, raw).putLong(checked, System.currentTimeMillis()).apply()
            } finally {
                conn.disconnect()
            }
        } catch (e: Exception) {
            android.util.Log.w(ID, "GitHub unavailable, retaining previous list")
        }
    }
}
