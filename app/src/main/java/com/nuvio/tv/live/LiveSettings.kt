package com.nuvio.tv.live

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.view.*
import android.widget.*
import com.nuvio.tv.launcher.SectionColors

internal class LiveSettings(private val host: Activity, private val changed: (String) -> Unit = {}) {
    private val prefs = host.getSharedPreferences("live_tv", Activity.MODE_PRIVATE)
    private val tvPalette = SectionColors.read(host)
    private fun dp(n: Int) = (host.resources.displayMetrics.density * n).toInt()

    fun menu(title: String, itemCount: Int, start: Int = 0, horizontal: Boolean = false,
             openedAt: Long = -1000L, onBack: (() -> Unit)? = null,
             descriptions: List<String>? = null,
             label: (Int) -> String, select: (Int) -> Unit): Dialog? {
        if (itemCount == 0 || host.isFinishing || host.isDestroyed) return null
        val dialog = Dialog(host, android.R.style.Theme_Material_Dialog_NoActionBar)
        if (openedAt >= 0L) {
            // A new dialog owns the window, so Activity key filtering no longer applies.
            var lastRelease = openedAt
            var freshPress = false
            dialog.setOnKeyListener { _, code, event ->
                when (code) {
                    KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_DPAD_CENTER -> {
                        when (event.action) {
                            KeyEvent.ACTION_DOWN -> {
                                if (event.repeatCount == 0) freshPress = event.downTime - lastRelease > 400L
                                !freshPress || event.repeatCount > 0
                            }
                            KeyEvent.ACTION_UP -> {
                                val consume = !freshPress
                                freshPress = false
                                lastRelease = event.eventTime
                                consume
                            }
                            else -> true
                        }
                    }
                    else -> {
                        if (event.action == KeyEvent.ACTION_DOWN) lastRelease = -1000L
                        false
                    }
                }
            }
        }
        val box = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = GradientDrawable().apply { setColor(tvPalette.panel); cornerRadius = dp(16).toFloat() }
        }
        box.addView(TextView(host).apply {
            text = title
            textSize = 18f
            setTextColor(tvPalette.ring)
            gravity = Gravity.CENTER_VERTICAL
        }, -1, dp(40))
        fun cell() = TextView(host).apply {
            textSize = 16f
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), 0, dp(12), 0)
            setTextColor(Color.WHITE)
            background = StateListDrawable().apply {
                for (state in listOf(android.R.attr.state_selected, android.R.attr.state_focused)) {
                    addState(intArrayOf(state), GradientDrawable().apply {
                        setColor(tvPalette.focus)
                        setStroke(dp(2), tvPalette.ring)
                        cornerRadius = dp(9).toFloat()
                    })
                }
            }
        }
        fun choose(i: Int) { dialog.dismiss(); select(i) }
        if (horizontal) {
            val strip = LinearLayout(host)
            repeat(itemCount) { i ->
                strip.addView(cell().apply {
                    text = label(i)
                    gravity = Gravity.CENTER
                    isFocusable = true
                    setOnClickListener { choose(i) }
                }, dp(166), dp(66))
            }
            box.addView(HorizontalScrollView(host).apply { addView(strip) })
        } else {
            box.addView(ListView(host).apply {
                divider = null
                adapter = object : BaseAdapter() {
                    override fun getCount() = itemCount
                    override fun getItem(position: Int) = label(position)
                    override fun getItemId(position: Int) = position.toLong()
                    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
                        ((convertView as? TextView) ?: cell()).apply {
                            val hint = descriptions?.getOrNull(position)
                            text = if (hint == null) label(position) else described(label(position), hint)
                            minHeight = dp(if (hint == null) 46 else 65)
                        }
                }
                setSelection(start.coerceIn(0, itemCount - 1))
                setOnItemClickListener { _, _, position, _ -> choose(position) }
            }, -1, if (descriptions == null) dp(46 * minOf(itemCount, 7))
                else minOf(dp(390), host.resources.displayMetrics.heightPixels - dp(124)))
        }
        dialog.setContentView(box)
        if (onBack != null) dialog.setOnCancelListener { if (!host.isFinishing && !host.isDestroyed) onBack() }
        dialog.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            setDimAmount(if (horizontal) 0.12f else 0.42f)
            if (horizontal) setGravity(Gravity.BOTTOM)
            setLayout(minOf(dp(if (horizontal) 820 else 530), host.resources.displayMetrics.widthPixels - dp(28)), -2)
        }
        dialog.show()
        return dialog
    }

    private fun described(title: String, hint: String) =
        android.text.SpannableString("$title\n($hint)").apply {
            val start = title.length + 1
            setSpan(android.text.style.RelativeSizeSpan(0.82f), start, length, 0)
            setSpan(android.text.style.ForegroundColorSpan(tvPalette.muted), start, length, 0)
        }

    fun show(start: Int = 0) {
        val rows = mutableListOf<Pair<String, () -> Unit>>()
        val hints = mutableListOf<String>()
        fun add(title: String, hint: String, action: () -> Unit) {
            rows.add(title to action)
            hints.add(hint)
        }
        fun option(key: String, title: String, values: List<Int>, default: Int, names: List<String>) {
            val pos = rows.size
            val index = values.indexOf(prefs.getInt(key, default)).coerceAtLeast(0)
            add("$title    ·    ${names[index]}", explanations.getValue(key)) {
                menu(title, values.size, index, label = { names[it] }) {
                    prefs.edit().putInt(key, values[it]).apply()
                    if (key == "limit") prefs.saveIds("recent", prefs.ids("recent").take(values[it]))
                    changed(key)
                    show(pos)
                }
            }
        }
        fun toggle(key: String, title: String, default: Boolean = true) {
            val pos = rows.size
            val enabled = prefs.getBoolean(key, default)
            add("$title    ·    " + if (enabled) "Açık" else "Kapalı", explanations.getValue(key)) {
                prefs.edit().putBoolean(key, !enabled).apply()
                changed(key)
                show(pos)
            }
        }
        fun seconds(key: String, title: String, default: Int, values: List<Int> = listOf(5,10,15,20)) =
            option(key, title, values, default, values.map { "$it sn" })
        add("Kanalları sırala ve gizle", "Kanal numaralarını değiştir veya kanalları gizle.") { editChannels(LiveStore(host)) }
        add("Kumanda tuşları", "Yayın ekranındaki tuşlara farklı görevler ata.") { remote() }
        add("QuickSwitch", "Mavi tuşla uygulama menüsünü aç. Uzun basarak son iki uygulama arasında geç.") {
            com.nuvio.tv.quick.QuickBridge.settings(host)
        }
        toggle("rightPreview", "Listede sağ: önizle, uzun sağ: kaynak değiştir", false)
        option("startup", "Açılış", listOf(0,1,2), 0, listOf("Bölüm seçimi","Canlı TV","Film ve Dizi"))
        toggle("epg", "Yayın rehberi")
        toggle("logos", "Kanal logoları")
        toggle("favoritesOnly", "Sadece favoriler arasında zap", false)
        toggle("auto", "Otomatik yedek geçişi")
        seconds("lockWait", "Kilitli kaynak bekleme süresi", 25, listOf(15,20,25,30,45,60))
        toggle("audioCheck", "Ses başlangıcını kontrol et")
        seconds("audioWait", "Ses bekleme süresi", 10)
        seconds("videoWait", "Görüntü bekleme süresi", 10)
        toggle("remember", "Çalışan kaynağı hatırla")
        toggle("cool", "Bozuk kaynakları dinlendir")
        option("coolMinutes", "Dinlendirme", listOf(5,15,30,60), 15, listOf("5 dk","15 dk","30 dk","60 dk"))
        option("decoder", "FFmpeg ses desteği", listOf(0,1,2), 0, listOf("Otomatik","Kapalı","Öncelikli"))
        toggle("history", "Son izlenen kanallar")
        option("limit", "Geçmiş uzunluğu", listOf(5,10,15,20), 10, listOf("5","10","15","20"))
        seconds("historyTime", "Geçmişe ekleme eşiği", 15, listOf(5,15,30,60))
        seconds("infoTime", "Kanal bilgisi gösterimi", 3, listOf(2,3,5,8))
        option("digits", "Numara bekleme süresi", listOf(800,1200,1500,2000), 1200,
            listOf("0,8 sn","1,2 sn","1,5 sn","2 sn"))
        fun reset(title: String, key: String) {
            add(title, explanations.getValue(key)) {
                menu("$title?", 2, label = { if (it == 0) "Vazgeç" else "Onayla" }) {
                    if (it == 1) {
                        val editor = prefs.edit()
                        when (key) {
                            "source" -> prefs.all.keys.filter { it.startsWith("source:") }.forEach { editor.remove(it) }
                            "order" -> editor.remove("order").remove("hidden")
                            else -> editor.remove(key)
                        }
                        editor.apply()
                        changed(key)
                    }
                    show()
                }
            }
        }
        reset("Geçmişi temizle", "recent")
        reset("Kaynak tercihlerini sıfırla", "source")
        reset("Kanal sırasını ve gizlemeyi sıfırla", "order")
        menu("Canlı TV", rows.size, start, descriptions = hints, label = { rows[it].first }) { rows[it].second() }
    }

    private fun editChannels(store: LiveStore, start: Int = 0) {
        val list = store.ordered
        menu("Kanallar    ·    OK ile düzenle", list.size, start, label = {
            val c = list[it]
            "${it+1}    ${c.name}" + if (c.id in store.hidden) "   ·   Gizli" else ""
        }) { i ->
            val c = list[i]
            val hidden = c.id in store.hidden
            val choices = listOf("Taşı", if (hidden) "Göster" else "Gizle", "Geri")
            menu(c.name, 3, descriptions = listOf(
                "Kanalı seçtiğin numaraya taşı.",
                if (hidden) "Kanalı tekrar listeye ekle." else "Kanalı silmeden listeden ve zaptan çıkar.",
                "Değişiklik yapmadan kanal listesine dön."
            ), label = { choices[it] }) { action ->
                when (action) {
                    0 -> menu("Yeni konumu seç", list.size, i, label = { "${it+1}    ${list[it].name}" }) { dest ->
                        list.add(dest, list.removeAt(i))
                        prefs.saveIds("order", list.map { it.id })
                        changed("order")
                        editChannels(store, dest)
                    }
                    1 -> {
                        if (hidden) store.hidden.remove(c.id)
                        else if (store.hidden.size < list.size - 1) store.hidden.add(c.id)
                        else Toast.makeText(host, "Son kanal gizlenemez", Toast.LENGTH_SHORT).show()
                        prefs.edit().putStringSet("hidden", store.hidden.toSet()).apply()
                        changed("order")
                        editChannels(store, i)
                    }
                    else -> editChannels(store, i)
                }
            }
        }
    }

    private val keyLabels = listOf("Sağ","INFO","Kırmızı","Yeşil","Sarı","Önceki kanal","Sol")

    fun help(start: Int = 0) {
        val topics = listOf("Yayın sırasında", "Kanal listesi açıkken", "Kumandamın kısayolları",
            "Kanallar ve ekran", "Kaynaklar ve ses", "Geçmiş ve sıfırlama", "Kaynak kilidi ve geçici yayın")
        menu("Canlı TV   /   Yardım", topics.size, start, label = { topics[it] }) { page ->
            val lines = helpLines(page)
            menu("${topics[page]}   ·   ↑ ↓ Oku   ·   Geri", lines.size,
                onBack = { help(page) }, label = { lines[it] }) { help(page) }
        }
    }

    private fun helpLines(page: Int): List<String> = buildList {
        fun enabled(key: String, default: Boolean = true) = prefs.getBoolean(key, default)
        fun state(key: String, default: Boolean = true) = if (enabled(key, default)) "Açık" else "Kapalı"
        fun value(key: String, default: Int) = prefs.getInt(key, default)
        fun choice(key: String, vararg names: String) = names.getOrElse(value(key, 0)) { names.first() }
        val preview = enabled("rightPreview", false)
        val wait = (value("digits", 1200) / 1000.0).toString().replace('.', ',')
        when (page) {
            0 -> {
                add("OK / Enter   ·   Kanal listesini açar.")
                add("Uzun OK veya Menü   ·   Favori, kaynak kilidi, ayarlar ve yardım menüsünü açar.")
                add("Favorilere ekle / çıkar   ·   Yayında uzun OK ile açılan menüden seç.")
                add("↑ ↓ veya CH+ / CH−   ·   Kanal değiştirir.")
                add("Tek basış bir kanal değiştirir. Hızlı zap için tuşu yarım saniye basılı tut.")
                add("Favoriler arasında zap   ·   ${state("favoritesOnly", false)}. Favori yoksa tüm kanallar kullanılır.")
                add("0–9   ·   Kanal numarasını gir. Son rakamdan $wait sn sonra kanal açılır. OK ile hemen geçebilirsin.")
                add("Geri   ·   Girilen numarayı iptal eder. Numara yoksa canlı TV'den çıkar.")
                add("Yayın açılamazsa sağ tuşla tekrar deneyebilirsin.")
            }
            1 -> {
                add("↑ ↓   ·   Yayını değiştirmeden listede gezin.")
                add("OK   ·   Seçili kanalı izle ve listeyi kapat.")
                add("Uzun OK   ·   Kilit yoksa gösterilen kaynağı kilitler. Kilit varsa kaldırır ve normal çalışma düzenine döner.")
                add("Uzun OK kaynağı değiştirmez. Kilidi değiştirmek için tuşu basılı tutup bırak.")
                add("Kilitliyken sağ   ·   Kilidi kalıcı kaldırır ve varsa sonraki kaynağı açar.")
                add("Favoriler   ·   Yayın ekranında uzun OK menüsünden ekle veya çıkar.")
                if (preview) {
                    add("Kilitsiz kanalda kısa sağ   ·   Liste kapanmadan seçili kanalı önizler.")
                    add("Kilitsiz kanalda uzun sağ   ·   Tuşu bırakınca sonraki kaynağa geçer.")
                    add("Önizleme gerçek yayındır. Listeyi kapatınca izlediğin kanal devam eder.")
                } else {
                    add("Sağ   ·   Seçili kanalın bir sonraki kaynağını açar. Basılı tutmak ayrı bir işlem yapmaz.")
                }
                add("Tek kaynaklı kanalda yeni kilit koyulmaz. Yedek olmadığı için kaynak değiştirilemez.")
                add("Sol veya Geri   ·   Listeyi kapatır.")
                add("CH+ / CH−   ·   Listeyi kapatır ve kanal değiştirir.")
                add("Canlı TV ayarları → Listede sağ   ·   Önizleme ${state("rightPreview", false)}")
            }
            2 -> {
                shortcuts.entries.forEachIndexed { i, (key, default) ->
                    add("${keyLabels[i]}   ·   ${actions[value("key$key", default)]}")
                }
                add("Mavi   ·   QuickSwitch açıkken kısa basış geçiş menüsünü açar, uzun basış önceki uygulamaya döner.")
                add("Bunlar yayın ekranındaki atamaların. Listede sağ ve sol tuşlarının işlevi değişir.")
                add("Favoriye ekle / çıkar   ·   Listede işaretli kanalı, yayın ekranında izlediğin kanalı etkiler.")
                add("Canlı TV ayarları → Kumanda tuşları ile değiştirebilirsin. Kapalı seçersen tuş işlem yapmaz.")
            }
            3 -> {
                add("Açılış   ·   Uygulama açıldığında ${choice("startup", "Bölüm seçimi", "Canlı TV", "Film ve Dizi")} görünür.")
                add("Kanalları sırala ve gizle   ·   OK ile kanalı taşı, gizle veya tekrar göster.")
                add("Yayın rehberi   ·   ${state("epg")}. Verisi olan kanallarda program bilgilerini gösterir.")
                add("Kanal logoları   ·   ${state("logos")}. Varsa kanal simgesini gösterir.")
                add("Kanal bilgisi   ·   Geçişten sonra bilgi kutusu ${value("infoTime", 3)} sn görünür.")
                add("Numara bekleme   ·   Her rakamdan sonra $wait sn süre tanır.")
                add("Uyku zamanlayıcısı   ·   Son dakika uyarısından sonra uygulamayı kapatır. TV açık kalır.")
            }
            4 -> {
                add("Otomatik yedek   ·   ${state("auto")}. Kilitsiz yayın açılamazsa diğer adresleri dener.")
                add("Kilitli kaynak   ·   ${value("lockWait", 25)} sn boyunca aynı adresi dener. Ardından tekrar deneyebilir, geçici yedek arayabilir veya kilidi kaldırabilirsin.")
                add("Görüntü bekleme   ·   İlk görüntü için ${value("videoWait", 10)} sn bekler.")
                add("Ses kontrolü   ·   ${state("audioCheck")}. Ses akışının başlamasını kontrol eder. Sessiz sahneleri ölçmez.")
                add("Ses bekleme   ·   Kontrol açıksa görüntü başladıktan sonra sese ${value("audioWait", 10)} sn tanır.")
                add("Çalışan kaynağı hatırla   ·   ${state("remember")}. Ses ve görüntü başlayan adresi sonraki açılışta tercih eder.")
                add("Bozuk kaynakları dinlendir   ·   ${state("cool")}. Otomatik geçişte sorunlu adresi ${value("coolMinutes", 15)} dk geri plana alır.")
                add("FFmpeg   ·   ${choice("decoder", "Otomatik", "Kapalı", "Öncelikli")}. Otomatik mod önce TV'nin ses çözücüsünü, Öncelikli mod önce FFmpeg'i dener.")
                add("Teknik bilgiler   ·   Görüntü, ses, kaynak ve ilk görüntü süresini gösterir.")
            }
            6 -> {
                (host as? LiveTvActivity)?.let { add(it.lockHelp()) }
                add("🔒   ·   Kilit o kanala özeldir. Kanal değiştirsen, uygulamayı veya TV’yi kapatsan da saklanır.")
                add("Listede uzun OK   ·   Kilitle veya kilidi kaldır. Kısa OK kanalı seçer.")
                add("Listede sağ   ·   Kilidi onaysız kaldırır ve varsa sonraki adrese geçer.")
                add("Kesinti   ·   5. ve 12. saniyelerde aynı adres denenir. ${value("lockWait", 25)} saniye sonunda alternatif sorulur.")
                add("Tekrar dene   ·   Kilitli yayını yeniden açar.")
                add("Geçici olarak alternatif ara   ·   Kilidi korur. Kanala döndüğünde kilitli kaynak açılır.")
                add("Kilidi kaldır ve alternatif ara   ·   Kilidi kalıcı kaldırır. Hatırlama açıksa ses ve görüntü veren yedeği sonraki açılışta tercih eder.")
                add("Kaynak sırası değişse de adres korunur. Adres listeden silinirse kilit kalkar.")
            }
            else -> {
                add("Son izlenenler   ·   ${state("history")}. Açıkken en fazla ${value("limit", 10)} kanal saklar.")
                add("Geçmişe ekleme eşiği   ·   Hızlı zapları kaydetmemek için ${value("historyTime", 15)} sn bekler.")
                add("Geçmişi temizle   ·   Son izlenen kanalları siler.")
                add("Kaynak tercihlerini sıfırla   ·   Hatırlanan adresleri siler. Kilitler korunur.")
                add("Kanal sırasını ve gizlemeyi sıfırla   ·   Varsayılan sıraya döner ve gizlenen kanalları gösterir.")
            }
        }
    }

    private fun remote(start: Int = 0) {
        val keys = shortcuts.keys.toList()
        val labels = keyLabels
        val hints = keys.map { key -> actionHints[prefs.getInt("key$key", shortcuts.getValue(key))] }
        menu("Kumanda    ·    Yayın sırasında", keys.size, start, descriptions = hints, label = {
            val key = keys[it]
            labels[it] + "    ·    " + actions[prefs.getInt("key$key", shortcuts.getValue(key))]
        }) { i ->
            val key = keys[i]
            menu(labels[i], actions.size, prefs.getInt("key$key", shortcuts.getValue(key)),
                descriptions = actionHints, label = { actions[it] }) {
                prefs.edit().putInt("key$key", it).apply()
                remote(i)
            }
        }
    }

    companion object {
        private val explanations = mapOf(
            "rightPreview" to "Kapalıysa sağ kaynak değiştirir. Kilit varsa sağ her zaman kilidi kaldırır.",
            "startup" to "Uygulama açıldığında gösterilecek ekranı seç.",
            "epg" to "Varsa şu anki ve sonraki programı göster.",
            "logos" to "Kanal adlarının yanında logoları göster.",
            "favoritesOnly" to "Kanal değiştirirken yalnız favorilerde gezin.",
            "auto" to "Kilitsiz yayın bozulursa diğer adresleri dene.",
            "lockWait" to "Bu süre dolunca tekrar deneme, geçici yedek arama veya kilidi kaldırma seçeneklerini göster.",
            "audioCheck" to "Ses akışının başlamasını denetler. Sessiz sahneleri ölçmez.",
            "audioWait" to "Kilitsiz yayında ilk görüntüden sonra sesi bekleme süresi.",
            "videoWait" to "Kilitsiz yayında ilk görüntüyü bekleme süresi.",
            "remember" to "Kilitsiz kanalda ses ve görüntü veren son adresi hatırla.",
            "cool" to "Hata veren kilitsiz adresleri bir süre geri plana al.",
            "coolMinutes" to "Hatalı adreslerin ne kadar süre atlanacağını seç.",
            "decoder" to "Otomatik önce TV’yi, öncelikli önce FFmpeg’i dener.",
            "history" to "İzlediğin kanalları son izlenenlere ekle.",
            "limit" to "Son izlenenlerde tutulacak kanal sayısı.",
            "historyTime" to "Bir kanalın geçmişe eklenmesi için gereken izleme süresi.",
            "infoTime" to "Kanal değişince bilgi kutusunun görünme süresi.",
            "digits" to "Son rakamdan sonra kanalın açılması için beklenecek süre.",
            "recent" to "Son izlenen kanalları sil. Favoriler korunur.",
            "source" to "Hatırlanan adresleri sil. Kaynak kilitleri korunur.",
            "order" to "Varsayılan kanal sırasına dön ve gizlenen kanalları göster."
        )
        private val actionHints = listOf(
            "Daha önce izlediğin kanallara dön.",
            "Çözünürlük, ses biçimi ve açılış süresini gör.",
            "Favori kanalların listesini aç.",
            "Tüm görünür kanalları listele.",
            "Varsa kilidi kaldırıp sıradaki yayın adresine geç.",
            "Seçilen süre sonunda uygulamayı kapat. TV açık kalır.",
            "Bir önceki kanala geri dön.",
            "Canlı TV ile film ve dizi bölümleri arasında geçiş yap.",
            "Kumanda, kaynak, rehber ve geçmiş tercihlerini değiştir.",
            "Yayın ekranında bu tuşa görev atama.",
            "Uzun OK ile açılan canlı TV menüsünü göster.",
            "Listede seçili kanalı, yayında izlediğin kanalı favorilere ekle veya çıkar.",
            "Geçerli tuş atamalarını ve kaynak kilidinin işleyişini gör."
        )
        val actions = listOf("Son izlenenler","Teknik bilgiler","Favoriler","Kanallar","Kaynak değiştir",
            "Uyku zamanlayıcısı","Önceki kanal","Bölüm seçimi","Canlı TV ayarları","Kapalı",
            "Menü","Favoriye ekle / çıkar","Yardım")
        val shortcuts = linkedMapOf(KeyEvent.KEYCODE_DPAD_RIGHT to 0, KeyEvent.KEYCODE_INFO to 1,
            KeyEvent.KEYCODE_PROG_RED to 2, KeyEvent.KEYCODE_PROG_GREEN to 10,
            KeyEvent.KEYCODE_PROG_YELLOW to 11,
            KeyEvent.KEYCODE_LAST_CHANNEL to 6, KeyEvent.KEYCODE_DPAD_LEFT to 7)
    }
}
