package app.lite.launcher

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min

/**
 * 右端のアルファベットバー。指でなぞると、指の位置を中心に文字が
 * 左へ膨らむ「波」エフェクト（Niagara 風）。
 */
class AlphabetView(ctx: Context, private val accent: Int) : View(ctx) {
    var letters: List<String> = emptyList()
        set(v) {
            field = v; sel = -1; updateExclusion(); invalidate()
        }
    var onStart: () -> Unit = {}
    var onLetter: (String) -> Unit = {}
    var onEnd: () -> Unit = {}

    private val d = resources.displayMetrics.density
    private val stripW = 60 * d
    private val maxShift = 96 * d
    private val radius = 96 * d
    private val maxStep = 44 * d
    private val baseSize = 14 * resources.displayMetrics.scaledDensity
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setShadowLayer(4 * d, 0f, 0f, 0x66000000)
    }
    /** 波の中心。指の位置ではなく「選択中の文字の中心」にスナップさせる */
    private var waveY = 0f
    private var sel = -1
    private var progress = 0f
    private var anim: ValueAnimator? = null
    private var waveAnim: ValueAnimator? = null

    /** 文字を並べる範囲: 画面の下半分（親指が届く範囲） */
    private fun areaTop() = maxOf(paddingTop.toFloat(), height * 0.5f)
    private fun areaBottom() = (height - paddingBottom).toFloat()

    private fun step(): Float {
        if (letters.isEmpty()) return 0f
        return min((areaBottom() - areaTop()) / letters.size, maxStep)
    }

    /** 範囲内で下寄せ */
    private fun startY(s: Float) = areaBottom() - s * letters.size

    override fun onDraw(c: Canvas) {
        val n = letters.size
        if (n == 0) return
        val s = step()
        val y0 = startY(s)
        // 文字は帯の内側寄りに置く（端末端のサイドセンス等と被りにくくする）
        val cx = width - stripW * 0.55f
        for (i in 0 until n) {
            val cy = y0 + s * (i + 0.5f)
            val dist = (cy - waveY) / radius
            val f = progress * exp(-dist * dist)
            paint.textSize = baseSize * (1f + 1.4f * f)
            paint.color = if (i == sel && progress > 0.01f) accent
            else Color.argb((150 + 105 * f).toInt(), 255, 255, 255)
            val ty = cy - (paint.descent() + paint.ascent()) / 2f
            c.drawText(letters[i], cx - maxShift * f, ty, paint)
        }
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) = updateExclusion()

    /** ジェスチャーナビの「戻る」と衝突しないよう、文字のある範囲を除外（最大200dp） */
    private fun updateExclusion() {
        if (Build.VERSION.SDK_INT < 29 || width == 0 || letters.isEmpty()) return
        val s = step()
        val top = startY(s)
        val bottom = top + s * letters.size
        val mid = (top + bottom) / 2
        val half = min((bottom - top) / 2, 100 * d)
        systemGestureExclusionRects = listOf(
            Rect((width - stripW).toInt(), (mid - half).toInt(), width, (mid + half).toInt())
        )
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (e.x < width - stripW || letters.isEmpty()) return false
                // 文字の並びより上（画面上半分）は反応させない
                if (e.y < startY(step()) - 24 * d) return false
                parent.requestDisallowInterceptTouchEvent(true)
                sel = -1
                onStart()
                update(e.y)
                animateTo(1f)
            }
            MotionEvent.ACTION_MOVE -> update(e.y)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                animateTo(0f)
                onEnd()
            }
        }
        return true
    }

    /**
     * ヒステリシス付きの選択: 隣の文字のマスに 30% 入り込むまでは今の文字を保持する。
     * 境界付近で選択がチラつかず、1文字ずつ「カチッ」と止まる。
     */
    private fun update(y: Float) {
        val s = step()
        val y0 = startY(s)
        val pos = (y - y0) / s
        val last = letters.size - 1
        val i = when {
            sel < 0 -> pos.toInt().coerceIn(0, last)
            pos < sel - HYST || pos > sel + 1 + HYST -> pos.toInt().coerceIn(0, last)
            else -> sel
        }
        if (i != sel) {
            val firstTouch = sel < 0
            sel = i
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            onLetter(letters[i])
            snapWaveTo(y0 + s * (i + 0.5f), immediate = firstTouch)
        }
    }

    private fun snapWaveTo(target: Float, immediate: Boolean) {
        waveAnim?.cancel()
        if (immediate) {
            waveY = target; invalidate(); return
        }
        waveAnim = ValueAnimator.ofFloat(waveY, target).apply {
            duration = 110
            interpolator = DecelerateInterpolator()
            addUpdateListener { waveY = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    private companion object {
        const val HYST = 0.3f
    }

    private fun animateTo(target: Float) {
        anim?.cancel()
        anim = ValueAnimator.ofFloat(progress, target).apply {
            duration = 180
            interpolator = DecelerateInterpolator()
            addUpdateListener { progress = it.animatedValue as Float; invalidate() }
            start()
        }
    }
}

/** 縦・横スワイプを拾うルート。方向ごとに奪うかどうかを判定する。 */
class GestureFrame(ctx: Context) : FrameLayout(ctx) {
    var allow: (up: Boolean) -> Boolean = { true }
    var allowH: (right: Boolean) -> Boolean = { false }
    var onSwipeUp: () -> Unit = {}
    var onSwipeDown: () -> Unit = {}
    var onSwipeRight: () -> Unit = {}
    var onSwipeLeft: () -> Unit = {}

    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop * 2f
    private var downX = 0f
    private var downY = 0f
    private var fired = false

    private fun vertical(dx: Float, dy: Float) = abs(dy) > abs(dx) * 1.5f && allow(dy < 0)
    private fun horizontal(dx: Float, dy: Float) = abs(dx) > abs(dy) * 1.5f && allowH(dx > 0)

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x; downY = ev.y; fired = false
            }
            MotionEvent.ACTION_MOVE -> {
                val dy = ev.y - downY
                val dx = ev.x - downX
                if (abs(dy) > slop && vertical(dx, dy)) return true
                if (abs(dx) > slop && horizontal(dx, dy)) return true
            }
        }
        return false
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x; downY = ev.y; fired = false
            }
            MotionEvent.ACTION_MOVE -> if (!fired) {
                val dy = ev.y - downY
                val dx = ev.x - downX
                if (abs(dy) > slop * 2 && vertical(dx, dy)) {
                    fired = true
                    if (dy < 0) onSwipeUp() else onSwipeDown()
                } else if (abs(dx) > slop * 2 && horizontal(dx, dy)) {
                    fired = true
                    if (dx > 0) onSwipeRight() else onSwipeLeft()
                }
            }
        }
        return true
    }
}
