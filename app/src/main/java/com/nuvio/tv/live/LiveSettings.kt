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
    private val colors = SectionColors.read(host)
    private fun dp(n: Int) = (host.resources.displayMetrics.density * n).toInt()

    fun menu(title: String, itemCount: Int, start: Int = 0, horizontal: Boolean = false,
             label: (Int) -> String, select: (Int) -> Unit) {
        if (itemCount == 0 || host.isFinishing) return
        val dialog = Dialog(host, android.R.style.Theme_Material_Dialog_NoActionBar)
        val box = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = GradientDrawable().apply { setColor(colors.panel); cornerRadius = dp(16).toFloat() }
        }
        box.addView(TextView(host).apply {
            text = title
            textSize = 18f
            setTextColor(colors.ring)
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
                        setColor(colors.focus)
                        setStroke(dp(2), colors.ring)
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
                            text = label(position)
                            minHeight = dp(46)
                        }
                }
                setSelection(start.coerceIn(0, itemCount - 1))
                setOnItemClickListener { _, _, position, _ -> choose(position) }
            }, -1, dp(46 * minOf(itemCount, 7)))
        }
        dialog.setContentView(box)
        dialog.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            setDimAmount(if (horizontal) 0.12f else 0.42f)
            if (horizontal) setGravity(Gravity.BOTTOM)
            setLayout(minOf(dp(if (horizontal) 820 else 530), host.resources.displayMetrics.widthPixels - dp(28)), -2)
        }
        dialog.show()
    }

    fun show(start: Int = 0) {
        val rows = mutableListOf<Pair<String, () -> Unit>>()
        fun add(title: String, action: () -> Unit) { rows.add(title to action) }
        fun option(key: String, title: String, values: List<Int>, default: Int, names: List<String>) {
            val pos = rows.size
            val index = values.indexOf(prefs.getInt(key, default)).coerceAtLeast(0)
            add("$title    ·    ${names[index]}") {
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
            add("$title    ·    " + if (enabled) "Açık" else "Kapalı") {
                prefs.edit().putBoolean(key, !enabled).apply()
                changed(key)
                show(pos)
            }
        }
        fun seconds(key: String, title: String, default: Int, values: List<Int> = listOf(5,10,15,20)) =
            option(key, title, values, default, values.map { "$it sn" })
        add("Kanalları sırala ve gizle") { editChannels(LiveStore(host)) }
        add("Kumanda tuşları") { remote() }
        option("startup", "Açılış", listOf(0,1,2), 0, listOf("Bölüm seçimi","Canlı TV","Film ve Dizi"))
        toggle("epg", "Yayın rehberi")
        toggle("logos", "Kanal logoları")
        toggle("favoritesOnly", "Sadece favoriler arasında zap", false)
        toggle("auto", "Otomatik yedek geçişi")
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
            add(title) {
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
        menu("Canlı TV", rows.size, start, label = { rows[it].first }) { rows[it].second() }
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
            menu(c.name, 3, label = { choices[it] }) { action ->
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

    private fun remote(start: Int = 0) {
        val keys = shortcuts.keys.toList()
        val labels = listOf("Sağ","INFO","Kırmızı","Yeşil","Sarı","Mavi","Önceki kanal","Sol")
        menu("Kumanda    ·    Yayın sırasında", keys.size, start, label = {
            val key = keys[it]
            labels[it] + "    ·    " + actions[prefs.getInt("key$key", shortcuts.getValue(key))]
        }) { i ->
            val key = keys[i]
            menu(labels[i], actions.size, prefs.getInt("key$key", shortcuts.getValue(key)), label = { actions[it] }) {
                prefs.edit().putInt("key$key", it).apply()
                remote(i)
            }
        }
    }

    companion object {
        val actions = listOf("Son izlenenler","Teknik bilgiler","Favoriler","Kanallar","Kaynak değiştir",
            "Uyku zamanlayıcısı","Önceki kanal","Bölüm seçimi","Canlı TV ayarları","Kapalı")
        val shortcuts = linkedMapOf(KeyEvent.KEYCODE_DPAD_RIGHT to 0, KeyEvent.KEYCODE_INFO to 1,
            KeyEvent.KEYCODE_PROG_RED to 2, KeyEvent.KEYCODE_PROG_GREEN to 3,
            KeyEvent.KEYCODE_PROG_YELLOW to 4, KeyEvent.KEYCODE_PROG_BLUE to 5,
            KeyEvent.KEYCODE_LAST_CHANNEL to 6, KeyEvent.KEYCODE_DPAD_LEFT to 7)
    }
}
