package com.nuvio.tv.quick

import android.content.Context
import android.graphics.*
import android.os.Bundle
import android.text.TextPaint
import android.text.TextUtils
import android.view.*
import android.view.accessibility.AccessibilityNodeInfo
import com.nuvio.tv.launcher.Section
import com.nuvio.tv.launcher.SectionColors
import com.nuvio.tv.launcher.selectedTvIcon
import com.nuvio.tv.ui.screens.settings.iconResource

internal class QuickPanel(
    private val host: Context,
    private val theme: SectionColors,
    apps: List<TvApp>,
    current: String?,
    active: Section?,
    private val choose: (String) -> Unit
) {
    companion object {
        // Native fallback before the first palette broadcast. No Compose theme initialization.
        val defaults = SectionColors(0xff0d0d0d.toInt(), 0xff1a1a1a.toInt(), 0xff262626.toInt(),
            0xfff5f5f5.toInt(), 0xff303030.toInt(), -1, 0xffb3b3b3.toInt(),
            com.nuvio.tv.R.drawable.app_logo_wordmark)
    }
    private val wm = host.getSystemService(WindowManager::class.java)!!
    private val entries = Section.entries.map { TvApp(it.name, it.title) } + apps
    private val selected = if (current == host.packageName) active?.name else current
    private var cursor = entries.indexOfFirst { it.id == selected }.coerceAtLeast(0)
    private fun dp(n: Int) = (host.resources.displayMetrics.density * n).toInt()

    private fun artwork(id: Int, width: Int, height: Int): android.graphics.drawable.Drawable {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true; inScaled = false }
        BitmapFactory.decodeResource(host.resources, id, opts)
        val ratio = maxOf(opts.outWidth / dp(width), opts.outHeight / dp(height))
        opts.inSampleSize = Integer.highestOneBit(ratio.coerceAtLeast(1))
        opts.inJustDecodeBounds = false
        val bitmap = if (opts.outWidth > 0) BitmapFactory.decodeResource(host.resources, id, opts) else null
        return if (bitmap == null) requireNotNull(host.getDrawable(id))
            else android.graphics.drawable.BitmapDrawable(host.resources, bitmap)
    }

    // One overlay window and one View. Only visible rows are painted.
    private inner class PanelView : View(host) {
        private val ink = TextPaint(Paint.ANTI_ALIAS_FLAG)
        private val icon = artwork(host.selectedTvIcon().iconResource, 46, 46)
        private val logo = artwork(theme.logo, 150, 40)
        private val pad = dp(16)
        private val topY = dp(120)
        private val rowH = dp(52)
        private val bodyH get() = (height - topY - dp(75)).coerceAtLeast(rowH)
        private var offset = 0
        private var startY = 0f
        private var startOffset = 0
        private var dragged = false
        private val slop = ViewConfiguration.get(host).scaledTouchSlop
        private val labels = entries.map { it.label + if (it.id == selected) "    •" else "" }
        private val shortcut = if (com.nuvio.tv.BuildConfig.BUILD_TYPE == "debug") "Mavi / Q / F8" else "Mavi"
        private val hint = "$shortcut uzun   ·   Son uygulama"

        init {
            isClickable = true
            contentDescription = labels[cursor]
            setBackgroundColor(theme.panel)
        }

        fun reveal() {
            offset = offset.coerceIn(((cursor + 1) * rowH - bodyH).coerceAtLeast(0), cursor * rowH)
                .coerceAtMost((entries.size * rowH - bodyH).coerceAtLeast(0))
            contentDescription = labels[cursor]
            invalidate()
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = reveal()

        private fun drawArt(canvas: Canvas, art: android.graphics.drawable.Drawable, left: Int, w: Int, h: Int) {
            val iw = art.intrinsicWidth.coerceAtLeast(1)
            val ih = art.intrinsicHeight.coerceAtLeast(1)
            val scale = minOf(dp(w).toFloat() / iw, dp(h).toFloat() / ih)
            val x = left + (dp(w) - iw * scale).toInt() / 2
            val y = dp(51) - (ih * scale).toInt() / 2
            art.setBounds(x, y, x + (iw * scale).toInt(), y + (ih * scale).toInt())
            art.draw(canvas)
        }

        private fun line(c: Canvas, text: String, x: Int, center: Int, size: Int, focused: Boolean = false) {
            ink.style = Paint.Style.FILL
            ink.color = if (focused) theme.ring else theme.muted
            ink.typeface = if (focused) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            ink.textSize = dp(size) * resources.configuration.fontScale
            val title = TextUtils.ellipsize(text, ink, (width - x - pad - dp(6)).coerceAtLeast(1).toFloat(), TextUtils.TruncateAt.END)
            c.drawText(title, 0, title.length, x.toFloat(), center - (ink.ascent() + ink.descent()) / 2, ink)
        }

        override fun onDraw(canvas: Canvas) {
            drawArt(canvas, icon, pad, 46, 46)
            drawArt(canvas, logo, pad + dp(46), 150, 40)
            line(canvas, "  UYGULAMALAR", pad, dp(101), 12)
            canvas.save()
            canvas.clipRect(0, topY, width, topY + bodyH)
            val radius = dp(10).toFloat()
            for (i in offset / rowH until minOf(labels.size, (offset + bodyH + rowH - 1) / rowH)) {
                val y = topY + i * rowH - offset
                if (i == cursor) {
                    val box = RectF(pad.toFloat(), y + dp(1).toFloat(), (width - pad).toFloat(), (y + rowH - dp(1)).toFloat())
                    ink.style = Paint.Style.FILL
                    ink.color = theme.focus
                    canvas.drawRoundRect(box, radius, radius, ink)
                    ink.style = Paint.Style.STROKE
                    ink.strokeWidth = dp(2).toFloat()
                    ink.color = theme.ring
                    canvas.drawRoundRect(box, radius, radius, ink)
                }
                line(canvas, labels[i], pad * 2, y + rowH / 2, 17, i == cursor)
            }
            canvas.restore()
            line(canvas, "↑ ↓  Seç     OK  Aç     Geri  Kapat", pad, height - dp(58), 13)
            line(canvas, hint, pad, height - dp(29), 13)
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (event.y < topY || event.y >= topY + bodyH) return false
                    startY = event.y
                    startOffset = offset
                    dragged = false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (kotlin.math.abs(event.y - startY) > slop) dragged = true
                    if (dragged) {
                        offset = (startOffset + (startY - event.y).toInt())
                            .coerceIn(0, (entries.size * rowH - bodyH).coerceAtLeast(0))
                        invalidate()
                    }
                }
                MotionEvent.ACTION_UP -> if (!dragged && event.y >= topY && event.y < topY + bodyH) {
                    val index = (event.y.toInt() - topY + offset) / rowH
                    if (index in entries.indices) {
                        cursor = index
                        performClick()
                    }
                }
            }
            return true
        }

        override fun performClick(): Boolean {
            super.performClick()
            accept()
            return true
        }

        override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(info)
            info.isScrollable = true
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
        }

        override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
            when (action) {
                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> move(1)
                AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> move(-1)
                else -> return super.performAccessibilityAction(action, arguments)
            }
            return true
        }
    }

    private val root = PanelView()

    fun show() {
        val params = WindowManager.LayoutParams(dp(298), -1,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT).apply { gravity = Gravity.LEFT or Gravity.TOP }
        wm.addView(root, params)
    }

    fun move(delta: Int) {
        cursor = (cursor + delta + entries.size) % entries.size
        root.reveal()
    }

    fun accept() = choose(entries[cursor].id)
    fun dismiss() {
        if (root.parent != null) wm.removeViewImmediate(root)
    }
}
