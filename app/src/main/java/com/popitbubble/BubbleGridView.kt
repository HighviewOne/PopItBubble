package com.popitbubble

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.os.Build
import android.os.Bundle
import android.os.Parcelable
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.animation.OvershootInterpolator
import androidx.annotation.VisibleForTesting
import androidx.core.os.BundleCompat
import androidx.core.graphics.createBitmap
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.customview.widget.ExploreByTouchHelper
import kotlin.math.roundToInt

/** One cell of the grid; mutable state, so a plain class rather than a data class. */
class Bubble(
    val row: Int,
    val col: Int,
    var cx: Float = 0f,
    var cy: Float = 0f,
    var radius: Float = 0f,
    var color: Int,
    var isPopped: Boolean = false,
    var animScale: Float = 1f
)

class BubbleGridView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    // Grid dimensions
    private var cols = 5
    private var rows = 5

    // Bubble data
    private val bubbles = mutableListOf<Bubble>()

    // Theme management
    var theme: Theme = Theme.RAINBOW
        set(value) {
            field = value
            recolorBubbles()
        }

    // Paints
    // Fills use shaders and must stay fully opaque: a shader fill is multiplied
    // by the paint's alpha, so strokes get their own paint.
    private val bubblePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(50, 0, 0, 0)
    }
    private val spritePaint = Paint(Paint.FILTER_BITMAP_FLAG)

    // Shader Caches
    private val inflatedShaders = mutableMapOf<Int, Shader>()
    private val poppedShaders = mutableMapOf<Int, Shader>()
    private val innerPoppedShaders = mutableMapOf<Int, Shader>()
    private var specShader: Shader? = null

    // Pre-rendered bubbles, one per colour and state. Rendering them once in
    // software keeps BlurMaskFilter working while onDraw stays on the GPU.
    private val inflatedSprites = mutableMapOf<Int, Bitmap>()
    private val poppedSprites = mutableMapOf<Int, Bitmap>()
    private var spriteHalf = 0

    // Animators per bubble index
    private val animators = HashMap<Int, ValueAnimator>()

    // Callbacks
    var onAllPoppedListener: (() -> Unit)? = null
    var onPopListener: ((poppedCount: Int, total: Int) -> Unit)? = null
    /** Fired whenever the grid is (re)built, e.g. after first layout or a size change. */
    var onGridChangedListener: ((total: Int) -> Unit)? = null

    private val allPoppedRunnable = Runnable { onAllPoppedListener?.invoke() }

    // Haptic
    private val vibrator: Vibrator? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }

    /**
     * The system's predefined click where the hardware supports it natively
     * (crisper, tuned per device), otherwise a short one-shot buzz.
     */
    private val popEffect: VibrationEffect? by lazy {
        val v = vibrator ?: return@lazy null
        when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                v.areAllEffectsSupported(VibrationEffect.EFFECT_CLICK) ==
                Vibrator.VIBRATION_EFFECT_SUPPORT_YES ->
                VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK)
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O -> VibrationEffect.createOneShot(25, 180)
            else -> null
        }
    }

    private var lastVibrateMs = 0L

    // Last position of each pointer id, so a move pops everything along the
    // finger's path, not just where it is when the frame's event arrives.
    private val lastX = FloatArray(MAX_POINTERS)
    private val lastY = FloatArray(MAX_POINTERS)

    // Popped flags restored from saved state, applied once the grid is built.
    private var pendingPopped: BooleanArray? = null

    // Sound
    var soundManager: SoundManager? = null

    // Background gradient
    private val bgPaint = Paint()

    // ─── Public API ────────────────────────────────────────────────

    fun setGridSize(c: Int, r: Int) {
        cols = c; rows = r
        pendingPopped = null
        initBubbles()
    }

    fun reset() {
        removeCallbacks(allPoppedRunnable)
        animators.values.forEach { it.cancel() }
        animators.clear()
        bubbles.forEach { it.isPopped = false; it.animScale = 1f }
        invalidate()
        a11yHelper.invalidateRoot()
    }

    fun getPoppedCount() = bubbles.count { it.isPopped }
    fun getTotalCount() = bubbles.size

    // ─── Layout ───────────────────────────────────────────────────

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)

        bgPaint.shader = LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            Color.parseColor("#1A1A2E"),
            Color.parseColor("#16213E"),
            Shader.TileMode.CLAMP
        )

        // A resize (split screen, foldable) re-lays out the same game rather than starting a new one.
        val keep = pendingPopped ?: poppedFlags().takeIf { it.size == cols * rows }
        pendingPopped = null
        initBubbles(keep)
    }

    private fun poppedFlags() = BooleanArray(bubbles.size) { bubbles[it].isPopped }

    /** Builds the grid for the current size; [keepPopped] carries popped state over from an earlier layout. */
    private fun initBubbles(keepPopped: BooleanArray? = null) {
        if (width == 0 || height == 0) return

        // Same game re-laid out: a pending celebration still applies.
        if (keepPopped == null) removeCallbacks(allPoppedRunnable)
        animators.values.forEach { it.cancel() }
        animators.clear()
        bubbles.clear()
        clearShaderCaches()

        val paddingH = width * 0.04f
        val paddingV = height * 0.04f
        val cellW = (width - paddingH * 2) / cols
        val cellH = (height - paddingV * 2) / rows
        val radius = GridMath.bubbleRadius(cellW, cellH)

        val colorList = theme.colors
        var idx = 0

        for (row in 0 until rows) {
            for (col in 0 until cols) {
                val (cx, cy) = GridMath.bubbleCenter(col, row, cellW, cellH, paddingH, paddingV)
                val color = colorList[idx % colorList.size]
                val popped = keepPopped?.getOrNull(idx) == true
                bubbles.add(
                    Bubble(
                        row = row, col = col,
                        cx = cx, cy = cy, radius = radius,
                        color = color,
                        isPopped = popped,
                        animScale = if (popped) POPPED_SCALE else 1f
                    )
                )
                idx++
            }
        }

        prepareRendering(radius)
        invalidate()
        a11yHelper.invalidateRoot()
        onGridChangedListener?.invoke(bubbles.size)
    }

    override fun onSaveInstanceState(): Parcelable = Bundle().apply {
        putParcelable(KEY_SUPER, super.onSaveInstanceState())
        putInt(KEY_COLS, cols)
        putInt(KEY_ROWS, rows)
        // Saved again before the first layout: the restored flags are still pending.
        putBooleanArray(KEY_POPPED, pendingPopped ?: poppedFlags())
    }

    override fun onRestoreInstanceState(state: Parcelable?) {
        if (state !is Bundle) {
            super.onRestoreInstanceState(state)
            return
        }
        super.onRestoreInstanceState(BundleCompat.getParcelable(state, KEY_SUPER, Parcelable::class.java))
        val flags = state.getBooleanArray(KEY_POPPED) ?: return
        // Restore only an unfinished game of the same size; a cleared grid starts fresh.
        if (state.getInt(KEY_COLS) != cols || state.getInt(KEY_ROWS) != rows) return
        if (flags.size != cols * rows || flags.all { it }) return
        if (width > 0 && height > 0) initBubbles(flags) else pendingPopped = flags
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(allPoppedRunnable)
        animators.values.forEach { it.cancel() }
        animators.clear()
        super.onDetachedFromWindow()
    }

    /** Applies the current theme's colours in place, keeping popped state and animations. */
    private fun recolorBubbles() {
        if (bubbles.isEmpty()) return  // not laid out yet; initBubbles() will colour them
        val colorList = theme.colors
        bubbles.forEachIndexed { i, b -> b.color = colorList[i % colorList.size] }
        clearShaderCaches()
        prepareRendering(bubbles[0].radius)
        invalidate()
    }

    private fun prepareRendering(r: Float) {
        prepareShaders(r)
        buildSprites(r)
    }

    private fun buildSprites(r: Float) {
        inflatedSprites.clear()
        poppedSprites.clear()
        spriteHalf = GridMath.spriteHalfSize(r)
        val size = spriteHalf * 2
        theme.colors.distinct().forEach { color ->
            inflatedSprites[color] = renderSprite(size) { drawInflatedBubble(it, r, color) }
            poppedSprites[color] = renderSprite(size) { drawPoppedBubble(it, r, color) }
        }
    }

    private inline fun renderSprite(size: Int, draw: (Canvas) -> Unit): Bitmap {
        val bmp = createBitmap(size, size)
        val c = Canvas(bmp)
        c.translate(size / 2f, size / 2f)
        draw(c)
        return bmp
    }

    @VisibleForTesting
    internal fun spritesForTest(): List<Bitmap> = inflatedSprites.values + poppedSprites.values

    private fun clearShaderCaches() {
        inflatedShaders.clear()
        poppedShaders.clear()
        innerPoppedShaders.clear()
        specShader = null
    }

    private fun prepareShaders(r: Float) {
        val colorList = theme.colors
        
        // Specular highlight is the same for all bubbles
        specShader = RadialGradient(
            -r * 0.28f, -r * 0.32f, r * 0.55f,
            intArrayOf(Color.argb(200, 255, 255, 255), Color.argb(0, 255, 255, 255)),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )

        colorList.distinct().forEach { color ->
            // Inflated Shader
            val (lr, lg, lb) = GridMath.lighten(Color.red(color), Color.green(color), Color.blue(color), 0.70f)
            val (dr, dg, db) = GridMath.darken(Color.red(color), Color.green(color), Color.blue(color), 0.30f)
            
            inflatedShaders[color] = RadialGradient(
                -r * 0.28f, -r * 0.28f, r * 1.4f,
                intArrayOf(Color.rgb(lr, lg, lb), color, Color.rgb(dr, dg, db)),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )

            // Popped Shaders
            val (d1r, d1g, d1b) = GridMath.darken(Color.red(color), Color.green(color), Color.blue(color), 0.55f)
            val (d2r, d2g, d2b) = GridMath.darken(Color.red(color), Color.green(color), Color.blue(color), 0.35f)
            val (d3r, d3g, d3b) = GridMath.darken(Color.red(color), Color.green(color), Color.blue(color), 0.20f)
            
            poppedShaders[color] = RadialGradient(
                0f, 0f, r,
                intArrayOf(Color.rgb(d1r, d1g, d1b), Color.rgb(d2r, d2g, d2b), Color.rgb(d3r, d3g, d3b)),
                floatArrayOf(0.0f, 0.72f, 1f),
                Shader.TileMode.CLAMP
            )

            val (d4r, d4g, d4b) = GridMath.darken(Color.red(color), Color.green(color), Color.blue(color), 0.70f)
            val (d5r, d5g, d5b) = GridMath.darken(Color.red(color), Color.green(color), Color.blue(color), 0.50f)

            innerPoppedShaders[color] = RadialGradient(
                0f, 0f, r * 0.7f,
                intArrayOf(Color.rgb(d4r, d4g, d4b), Color.rgb(d5r, d5g, d5b)),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP
            )
        }
    }

    // ─── Drawing ──────────────────────────────────────────────────
    // drawInflatedBubble / drawPoppedBubble render into the sprite bitmaps
    // (centred at 0,0); onDraw only blits those sprites.

    override fun onDraw(canvas: Canvas) {
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)

        for (bubble in bubbles) {
            drawBubble(canvas, bubble)
        }
        drawFocusRing(canvas)
    }

    private fun drawBubble(canvas: Canvas, b: Bubble) {
        val sprite = (if (b.isPopped) poppedSprites else inflatedSprites)[b.color] ?: return
        canvas.save()
        // Whole-pixel centre so unscaled sprites are drawn 1:1, without filtering blur.
        canvas.translate(b.cx.roundToInt().toFloat(), b.cy.roundToInt().toFloat())
        canvas.scale(b.animScale, b.animScale)
        canvas.drawBitmap(sprite, -spriteHalf.toFloat(), -spriteHalf.toFloat(), spritePaint)
        canvas.restore()
    }

    /** Rings the bubble that has keyboard (or D-pad) focus. */
    private fun drawFocusRing(canvas: Canvas) {
        val b = bubbles.getOrNull(a11yHelper.keyboardFocusedVirtualViewId) ?: return
        strokePaint.strokeWidth = b.radius * 0.1f
        strokePaint.color = Color.WHITE
        canvas.drawCircle(b.cx, b.cy, b.radius * 1.08f, strokePaint)
    }

    private fun drawInflatedBubble(canvas: Canvas, r: Float, color: Int) {
        // Drop shadow
        shadowPaint.maskFilter = BlurMaskFilter(r * 0.25f, BlurMaskFilter.Blur.NORMAL)
        canvas.drawCircle(r * 0.08f, r * 0.12f, r * 0.92f, shadowPaint)

        // Main body
        bubblePaint.shader = inflatedShaders[color]
        canvas.drawCircle(0f, 0f, r, bubblePaint)

        // Specular
        bubblePaint.shader = specShader
        canvas.drawCircle(-r * 0.14f, -r * 0.18f, r * 0.5f, bubblePaint)
        bubblePaint.shader = null

        // Soft rim
        strokePaint.strokeWidth = r * 0.06f
        val (dr, dg, db) = GridMath.darken(Color.red(color), Color.green(color), Color.blue(color), 0.15f)
        strokePaint.color = Color.rgb(dr, dg, db)
        canvas.drawCircle(0f, 0f, r - r * 0.03f, strokePaint)
    }

    private fun drawPoppedBubble(canvas: Canvas, r: Float, color: Int) {
        // Outer ring
        bubblePaint.shader = poppedShaders[color]
        canvas.drawCircle(0f, 0f, r, bubblePaint)

        // Inner concave
        bubblePaint.shader = innerPoppedShaders[color]
        canvas.drawCircle(0f, 0f, r * 0.68f, bubblePaint)
        bubblePaint.shader = null

        // Subtle highlight
        strokePaint.strokeWidth = r * 0.05f
        strokePaint.color = Color.argb(60, 255, 255, 255)
        canvas.drawCircle(0f, 0f, r * 0.68f, strokePaint)
    }

    // ─── Touch ────────────────────────────────────────────────────

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN,
            MotionEvent.ACTION_POINTER_DOWN -> {
                val i = event.actionIndex
                val id = event.getPointerId(i)
                val x = event.getX(i)
                val y = event.getY(i)
                if (id in 0 until MAX_POINTERS) { lastX[id] = x; lastY[id] = y }
                popAlong(x, y, x, y)
            }
            MotionEvent.ACTION_MOVE -> {
                for (p in 0 until event.pointerCount) tracePointer(event, p)
            }
            // A lift carries the finger's last stretch of movement: a quick flick
            // can go from DOWN straight to UP with no MOVE in between.
            MotionEvent.ACTION_POINTER_UP -> tracePointer(event, event.actionIndex)
            MotionEvent.ACTION_UP -> {
                tracePointer(event, event.actionIndex)
                // Report the gesture as a click for accessibility services.
                performClick()
            }
        }
        return true
    }

    override fun performClick(): Boolean = super.performClick()

    /** Pops along pointer [p]'s path: its batched samples since the last event, then its current position. */
    private fun tracePointer(event: MotionEvent, p: Int) {
        val id = event.getPointerId(p)
        if (id !in 0 until MAX_POINTERS) return
        for (h in 0 until event.historySize) {
            traceTo(id, event.getHistoricalX(p, h), event.getHistoricalY(p, h))
        }
        traceTo(id, event.getX(p), event.getY(p))
    }

    private fun traceTo(id: Int, x: Float, y: Float) {
        popAlong(lastX[id], lastY[id], x, y)
        lastX[id] = x
        lastY[id] = y
    }

    /** Pops every bubble the finger crossed moving from (x0, y0) to (x1, y1). */
    private fun popAlong(x0: Float, y0: Float, x1: Float, y1: Float) {
        for ((index, bubble) in bubbles.withIndex()) {
            if (!bubble.isPopped &&
                GridMath.segmentTouches(x0, y0, x1, y1, bubble.cx, bubble.cy, GridMath.touchRadius(bubble.radius))
            ) {
                popBubble(index)
            }
        }
    }

    // ─── Pop Logic ────────────────────────────────────────────────

    private fun popBubble(index: Int) {
        val bubble = bubbles[index]
        if (bubble.isPopped) return
        bubble.isPopped = true

        if (Prefs.soundEnabled) soundManager?.playPop()
        if (Prefs.hapticEnabled) vibrate()

        animators[index]?.cancel()
        val anim = ValueAnimator.ofFloat(1f, 0.60f, POPPED_SCALE).apply {
            duration = 220
            interpolator = OvershootInterpolator(1.8f)
            addUpdateListener {
                bubble.animScale = it.animatedValue as Float
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (animators[index] === animation) animators.remove(index)
                }
            })
        }
        animators[index] = anim
        anim.start()
        a11yHelper.invalidateVirtualView(index)

        onPopListener?.invoke(getPoppedCount(), bubbles.size)
        if (getPoppedCount() == bubbles.size) {
            postDelayed(allPoppedRunnable, 400)
        }
    }

    @Suppress("DEPRECATION")
    private fun vibrate() {
        // Each call restarts the effect, so a fast swipe would blur into one long buzz.
        val now = SystemClock.uptimeMillis()
        if (now - lastVibrateMs < MIN_VIBRATE_GAP_MS) return
        lastVibrateMs = now
        try {
            val vibrator = vibrator ?: return
            val effect = popEffect
            if (effect != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(effect)
            } else {
                vibrator.vibrate(25)
            }
        } catch (_: Exception) { }
    }

    // ─── Accessibility ────────────────────────────────────────────
    // The grid is a single View, so each bubble is exposed to TalkBack as a
    // virtual view: announced by row/column and state, poppable by double-tap.

    private val a11yHelper = BubbleAccessibilityHelper()

    init {
        ViewCompat.setAccessibilityDelegate(this, a11yHelper)
    }

    override fun dispatchHoverEvent(event: MotionEvent): Boolean =
        a11yHelper.dispatchHoverEvent(event) || super.dispatchHoverEvent(event)

    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        a11yHelper.dispatchKeyEvent(event) || super.dispatchKeyEvent(event)

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        a11yHelper.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
    }

    /** Pops bubble [index] through the accessibility click action, as TalkBack would. */
    @VisibleForTesting
    internal fun accessibilityClickForTest(index: Int): Boolean =
        a11yHelper.getAccessibilityNodeProvider(this)
            ?.performAction(index, AccessibilityNodeInfoCompat.ACTION_CLICK, null) == true

    @VisibleForTesting
    internal fun bubbleCenterForTest(index: Int): PointF = bubbles[index].let { PointF(it.cx, it.cy) }

    @VisibleForTesting
    internal fun accessibilityDescriptionForTest(index: Int): CharSequence? =
        a11yHelper.getAccessibilityNodeProvider(this)?.createAccessibilityNodeInfo(index)?.contentDescription

    private inner class BubbleAccessibilityHelper : ExploreByTouchHelper(this@BubbleGridView) {
        private val bounds = Rect()

        override fun getVirtualViewAt(x: Float, y: Float): Int {
            val index = bubbles.indexOfFirst { GridMath.isTouching(x, y, it.cx, it.cy, GridMath.touchRadius(it.radius)) }
            return if (index >= 0) index else INVALID_ID
        }

        override fun onVirtualViewKeyboardFocusChanged(virtualViewId: Int, hasFocus: Boolean) = invalidate()

        override fun getVisibleVirtualViews(virtualViewIds: MutableList<Int>) {
            virtualViewIds.addAll(bubbles.indices)
        }

        @Suppress("DEPRECATION") // ExploreByTouchHelper still requires bounds in parent.
        override fun onPopulateNodeForVirtualView(virtualViewId: Int, node: AccessibilityNodeInfoCompat) {
            val b = bubbles.getOrNull(virtualViewId)
            if (b == null) {
                // Stale id after the grid shrank: report an empty node.
                node.contentDescription = ""
                bounds.set(0, 0, 1, 1)
                node.setBoundsInParent(bounds)
                return
            }
            node.contentDescription = context.getString(
                if (b.isPopped) R.string.bubble_popped_description else R.string.bubble_description,
                b.row + 1, b.col + 1
            )
            bounds.set(
                (b.cx - b.radius).toInt(), (b.cy - b.radius).toInt(),
                (b.cx + b.radius).toInt(), (b.cy + b.radius).toInt()
            )
            node.setBoundsInParent(bounds)
            node.isClickable = !b.isPopped
            if (!b.isPopped) node.addAction(AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_CLICK)
        }

        override fun onPerformActionForVirtualView(virtualViewId: Int, action: Int, arguments: Bundle?): Boolean {
            if (action != AccessibilityNodeInfoCompat.ACTION_CLICK) return false
            val b = bubbles.getOrNull(virtualViewId) ?: return false
            if (b.isPopped) return false
            popBubble(virtualViewId)
            sendEventForVirtualView(virtualViewId, AccessibilityEvent.TYPE_VIEW_CLICKED)
            return true
        }
    }

    private companion object {
        /** MotionEvent pointer ids run 0..31. */
        const val MAX_POINTERS = 32
        /** Resting scale of a popped bubble, where the pop animation ends. */
        const val POPPED_SCALE = 0.88f
        const val MIN_VIBRATE_GAP_MS = 40L
        const val KEY_SUPER = "super"
        const val KEY_COLS = "cols"
        const val KEY_ROWS = "rows"
        const val KEY_POPPED = "popped"
    }
}
