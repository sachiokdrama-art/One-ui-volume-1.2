package com.oneuivolume.panel

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.media.AudioManager
import android.os.SystemClock
import android.widget.Toast
import android.view.MotionEvent
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.view.View
import androidx.dynamicanimation.animation.FloatValueHolder
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce

/**
 * Panel volume gaya One UI 9 dark.
 * Ringkas: 1 bar + tombol titik tiga. Diperluas: semua bar keluar dari balik bar utama (spring + stagger).
 */
class VolumePanelView(
    context: Context,
    private val streams: List<StreamDef>,
    private val right: Boolean,
    prefs: Prefs
) : FrameLayout(context) {

    var onActivity: (() -> Unit)? = null
    var onTouching: ((Boolean) -> Unit)? = null
    var onDismissRequest: (() -> Unit)? = null
    var isLeaving = false
        private set

    private val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    // ---- ukuran ----
    private val n = streams.size
    private val pad = context.dp(12)
    private val barW = context.dp(40)
    private val barH = context.dp(180)
    private val gap = context.dp(8)
    private val dotsSize = context.dp(36)
    private val dotsGap = context.dp(4)
    private val edgeM = context.dp(8)
    private val vM = context.dp(10)
    private val collapsedW = 2 * pad + barW
    private val expandedW = 2 * pad + n * barW + (n - 1) * gap
    private val cardH = pad + barH + dotsGap + dotsSize + context.dp(6)
    val panelWidth = expandedW + edgeM + context.dp(28)
    val panelHeight = cardH + 2 * vM
    private val primaryX = if (right) panelWidth - edgeM - pad - barW else edgeM + pad
    private fun barX(i: Int) = if (right) primaryX - i * (barW + gap) else primaryX + i * (barW + gap)
    private val radius = context.dpf(30)

    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xF01C1C1E.toInt() }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = context.dpf(1); color = 0x22FFFFFF
    }

    private val bars: List<VolumeBar> = streams.map { VolumeBar(context, it).apply { haptic = prefs.haptic } }
    private val dots = ImageView(context)
    private val savedVolume = HashMap<Int, Int>()

    private var expanded = false
    private var expandP = 0f

    private val expandSpring = SpringAnimation(FloatValueHolder(0f))
        .setSpring(SpringForce().setStiffness(380f).setDampingRatio(0.68f))
        .also { it.addUpdateListener { _, v, _ -> applyExpand(v / 1000f) } }

    private val appearHolder = FloatValueHolder(0f)
    private val appearSpring = SpringAnimation(appearHolder)
        .setSpring(SpringForce().setStiffness(420f).setDampingRatio(0.8f))
        .also {
            it.addUpdateListener { _, v, _ -> applyAppear(v / 1000f) }
            it.addEndListener { _, canceled, _, _ ->
                if (!canceled && !isLeaving) setLayerType(LAYER_TYPE_NONE, null)
            }
        }
    private var appear = 0f
    private var outAnim: ValueAnimator? = null

    init {
        setWillNotDraw(false)
        clipChildren = false
        bars.forEachIndexed { i, b ->
            val s = streams[i].stream
            b.onUserChange = { lvl -> setVol(s, lvl, b); onActivity?.invoke() }
            b.onIconTap = { toggleMute(s, b); onActivity?.invoke() }
            b.onTouching = { t -> onTouching?.invoke(t) }
            addView(b)
        }
        dots.apply {
            setImageResource(R.drawable.ic_more)
            setColorFilter(0xFFE0E0E5.toInt())
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(context.dp(6), context.dp(6), context.dp(6), context.dp(6))
            setOnClickListener { toggleExpand() }
            setOnTouchListener { v, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> v.animate().scaleX(0.82f).scaleY(0.82f).setDuration(100).start()
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                        v.animate().scaleX(1f).scaleY(1f).setDuration(160).start()
                }
                false
            }
        }
        addView(dots)
        applyExpand(0f)
        applyAppear(0f)
    }

    // ---- layout manual ----
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val bw = MeasureSpec.makeMeasureSpec(barW, MeasureSpec.EXACTLY)
        val bh = MeasureSpec.makeMeasureSpec(barH, MeasureSpec.EXACTLY)
        bars.forEach { it.measure(bw, bh) }
        val d = MeasureSpec.makeMeasureSpec(dotsSize, MeasureSpec.EXACTLY)
        dots.measure(d, d)
        setMeasuredDimension(panelWidth, panelHeight)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val top = vM + pad
        bars.forEachIndexed { i, bar -> val x = barX(i); bar.layout(x, top, x + barW, top + barH) }
        val dx = primaryX + (barW - dotsSize) / 2
        val dy = top + barH + dotsGap
        dots.layout(dx, dy, dx + dotsSize, dy + dotsSize)
        pivotX = if (right) panelWidth.toFloat() else 0f
        pivotY = panelHeight / 2f
    }

    private fun cardRect(p: Float): RectF {
        val cw = collapsedW + (expandedW - collapsedW) * p
        val top = vM.toFloat()
        val bottom = top + cardH
        return if (right) RectF(panelWidth - edgeM - cw, top, (panelWidth - edgeM).toFloat(), bottom)
        else RectF(edgeM.toFloat(), top, edgeM + cw, bottom)
    }

    override fun onDraw(canvas: Canvas) {
        val r = cardRect(expandP.coerceAtLeast(0f))
        canvas.drawRoundRect(r, radius, radius, bg)
        canvas.drawRoundRect(r, radius, radius, stroke)
    }

    // ---- animasi ----
    private fun applyExpand(p: Float) {
        expandP = p
        val denom = 1f - (n - 2) * 0.04f
        for (i in 1 until n) {
            val b = bars[i]
            val t = ((p - (i - 1) * 0.04f) / denom).coerceIn(0f, 1f)
            b.alpha = t
            val vis = if (t < 0.01f) View.INVISIBLE else View.VISIBLE
            if (b.visibility != vis) b.visibility = vis
            b.translationX = (primaryX - barX(i)) * (1f - p)
            b.scaleY = 0.82f + 0.18f * p.coerceIn(0f, 1f)
        }
        dots.rotation = 180f * p.coerceIn(0f, 1f)
        invalidate()
    }

    private fun applyAppear(a: Float) {
        appear = a
        alpha = (a * 1.6f).coerceIn(0f, 1f)
        translationX = (1f - a) * context.dp(56) * (if (right) 1 else -1)
        val sc = 0.86f + 0.14f * a
        scaleX = sc; scaleY = sc
    }

    private fun springIn(from: Float) {
        appearSpring.cancel()
        appearHolder.value = from * 1000f
        appearSpring.spring.setStiffness(420f).setDampingRatio(0.8f)
        appearSpring.animateToFinalPosition(1000f)
    }

    fun animateIn() {
        setLayerType(LAYER_TYPE_HARDWARE, null)   // transform + alpha murni di GPU, tanpa gambar ulang
        applyAppear(0f)
        springIn(0f)
    }

    /** Keluar dengan animasi singkat dan pasti selesai (tanpa spring yang bisa "nyangkut"/loncat). */
    fun animateOut(onDone: () -> Unit) {
        if (isLeaving) return
        isLeaving = true
        appearSpring.cancel()
        setLayerType(LAYER_TYPE_HARDWARE, null)
        val from = appear.coerceAtLeast(0f)
        var cancelled = false
        outAnim = ValueAnimator.ofFloat(from, 0f).apply {
            duration = (170 + 70 * from.coerceAtMost(1f)).toLong()
            interpolator = PathInterpolator(0.4f, 0f, 1f, 1f)
            addUpdateListener { applyAppear(it.animatedValue as Float) }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationCancel(animation: Animator) { cancelled = true }
                override fun onAnimationEnd(animation: Animator) {
                    if (!cancelled) {
                        this@VolumePanelView.visibility = View.INVISIBLE   // tidak ada frame sisa
                        onDone()
                    }
                }
            })
            start()
        }
    }

    /** Dipanggil kalau panel dipicu lagi saat sedang menghilang: balik masuk dari posisi sekarang. */
    fun cancelLeave() {
        if (!isLeaving) return
        outAnim?.cancel(); outAnim = null
        isLeaving = false
        springIn(appear)
    }

    private fun toggleExpand() {
        expanded = !expanded
        expandSpring.animateToFinalPosition(if (expanded) 1000f else 0f)
        onActivity?.invoke()
    }

    // ---- volume ----
    fun refresh(animate: Boolean = true) {
        bars.forEachIndexed { i, b ->
            val s = streams[i].stream
            b.setLevel(audio.getStreamVolume(s), audio.getStreamMaxVolume(s), animate)
        }
    }

    private var lastWarn = 0L

    private fun setVol(stream: Int, v: Int, bar: VolumeBar) {
        val max = audio.getStreamMaxVolume(stream)
        val res = VolumeOps.set(audio, stream, v)
        bar.setLevel(res, max)
        if (stream != AudioManager.STREAM_VOICE_CALL && res != v.coerceIn(0, max)) {
            val now = SystemClock.uptimeMillis()
            if (now - lastWarn > 2500) {
                lastWarn = now
                Toast.makeText(context, "Sistem menolak ubah volume ini. Coba beri akses Jangan Ganggu di app.", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun toggleMute(stream: Int, bar: VolumeBar) {
        val cur = audio.getStreamVolume(stream)
        if (cur > 0) {
            savedVolume[stream] = cur
            setVol(stream, 0, bar)
        } else {
            setVol(stream, savedVolume[stream] ?: (audio.getStreamMaxVolume(stream) / 2).coerceAtLeast(1), bar)
        }
    }

    // ---- sentuhan di area kosong = tutup ----
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_OUTSIDE -> onDismissRequest?.invoke()
            MotionEvent.ACTION_DOWN -> {
                if (!cardRect(expandP.coerceAtLeast(0f)).contains(e.x, e.y)) onDismissRequest?.invoke()
                else onActivity?.invoke()
            }
        }
        return true
    }

    override fun onDetachedFromWindow() {
        expandSpring.cancel(); appearSpring.cancel(); outAnim?.cancel()
        super.onDetachedFromWindow()
    }
}
