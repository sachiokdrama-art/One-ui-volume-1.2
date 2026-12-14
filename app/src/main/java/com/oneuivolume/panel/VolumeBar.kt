package com.oneuivolume.panel

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.core.content.ContextCompat
import androidx.dynamicanimation.animation.FloatValueHolder
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import kotlin.math.abs
import kotlin.math.roundToInt

/** Satu bar volume vertikal ala One UI: isi terang naik dari bawah, ikon di dalam bar. */
class VolumeBar(context: Context, val def: StreamDef) : View(context) {

    var onUserChange: ((Int) -> Unit)? = null
    var onIconTap: (() -> Unit)? = null
    var onTouching: ((Boolean) -> Unit)? = null
    var haptic = true

    var level = 0
        private set
    private var maxLevel = 15
    private var shown = 0f              // 0..1 yang ditampilkan

    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF3A3A3F.toInt() }
    private val fillAtop = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFF1F1F6.toInt()
        xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_ATOP)
    }
    private val rect = RectF()
    private var corner = 0f
    private val iconSize = context.dp(22)
    private val iconBottomPad = context.dp(12)
    private val iconTapZone = context.dp(56)

    private fun tinted(res: Int, color: Int): Drawable =
        ContextCompat.getDrawable(context, res)!!.mutate().also { it.setTint(color) }

    private val iconLight = tinted(def.icon, 0xFFD6D6DB.toInt())
    private val iconDark = tinted(def.icon, 0xFF1B1B1D.toInt())
    private val muteLight = tinted(R.drawable.ic_mute, 0xFFD6D6DB.toInt())
    private val muteDark = tinted(R.drawable.ic_mute, 0xFF1B1B1D.toInt())

    private val holder = FloatValueHolder(0f)
    private val spring = SpringAnimation(holder)
        .setSpring(SpringForce().setStiffness(500f).setDampingRatio(0.85f))
        .also { it.addUpdateListener { _, v, _ -> shown = v / 1000f; invalidate() } }

    private var dragging = false
    private var downY = 0f
    private val slop = ViewConfiguration.get(context).scaledTouchSlop

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        rect.set(0f, 0f, w.toFloat(), h.toFloat())
        corner = w / 2f
        val l = (w - iconSize) / 2
        val t = h - iconSize - iconBottomPad
        listOf(iconLight, iconDark, muteLight, muteDark).forEach { it.setBounds(l, t, l + iconSize, t + iconSize) }
    }

    fun setLevel(l: Int, max: Int, animate: Boolean = true) {
        maxLevel = max.coerceAtLeast(1)
        level = l
        if (dragging) { invalidate(); return }
        val t = 1000f * l / maxLevel
        if (animate) spring.animateToFinalPosition(t)
        else { spring.cancel(); holder.value = t; shown = t / 1000f }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val top = h * (1f - shown.coerceIn(0f, 1f))
        val muted = level == 0

        // layer + SRC_ATOP: isi terang otomatis terpotong bentuk pill, tepinya halus (anti-alias)
        val sc = canvas.saveLayer(0f, 0f, w, h, null)
        canvas.drawRoundRect(rect, corner, corner, track)
        canvas.drawRect(0f, top, w, h, fillAtop)

        (if (muted) muteLight else iconLight).draw(canvas)

        val c2 = canvas.save()
        canvas.clipRect(0f, top, w, h)
        (if (muted) muteDark else iconDark).draw(canvas)
        canvas.restoreToCount(c2)
        canvas.restoreToCount(sc)
    }

    private fun press(p: Boolean) {
        animate().scaleX(if (p) 1.08f else 1f).setDuration(180).start()
    }

    private fun fromTouch(y: Float, animate: Boolean) {
        val frac = (1f - y / height).coerceIn(0f, 1f)
        val nl = (frac * maxLevel).roundToInt()
        if (animate) {
            spring.animateToFinalPosition(1000f * nl / maxLevel)
        } else {
            spring.cancel(); holder.value = frac * 1000f; shown = frac
        }
        if (nl != level) {
            level = nl
            if (haptic) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            onUserChange?.invoke(nl)
        }
        invalidate()
    }

    private fun finish() {
        if (dragging) spring.animateToFinalPosition(1000f * level / maxLevel)
        dragging = false
        press(false)
        onTouching?.invoke(false)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                requestUnbufferedDispatch(e)      // sampel sentuh langsung, tidak digabung per-frame
                downY = e.y; dragging = false
                press(true); onTouching?.invoke(true)
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && abs(e.y - downY) > slop) { dragging = true; spring.cancel() }
                if (dragging) fromTouch(e.y, false)
            }
            MotionEvent.ACTION_UP -> {
                if (!dragging) {
                    if (downY > height - iconTapZone) onIconTap?.invoke()
                    else fromTouch(e.y, true)
                }
                finish()
            }
            MotionEvent.ACTION_CANCEL -> finish()
        }
        return true
    }

    override fun onDetachedFromWindow() {
        spring.cancel()
        super.onDetachedFromWindow()
    }
}
