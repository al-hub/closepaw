package ai.closepaw.app

import ai.closepaw.chatgpt.control.ControlSession
import android.accessibilityservice.AccessibilityService
import android.animation.ValueAnimator
import android.content.res.Configuration
import android.graphics.*
import android.os.PowerManager
import android.os.SystemClock
import android.view.View
import android.view.accessibility.AccessibilityManager
import kotlin.math.sin

/** Pixel-only overlay. Never receives input, stores text, or infers action success. */
internal open class PremiumControlDecoration(
    private val service: AccessibilityService,
    private val session: ControlSession,
) : View(service) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val density get() = resources.displayMetrics.density
    private var target: RectF? = null
    private var targetAt = 0L
    private var effect: Effect? = null
    private val position = IntArray(2)
    private data class Effect(val bounds: RectF, val kind: String, val at: Long, val completed: Boolean?,
        val x: Float? = null, val y: Float? = null)
    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        isClickable = false; isFocusable = false
    }
    fun target(rect: Rect) {
        if (session.state != ControlSession.State.ACTIVE) return
        target = RectF(rect); targetAt = SystemClock.elapsedRealtime(); effect = null; invalidate()
    }
    /** `completed` is a native acknowledgement, never a verified external-app outcome. */
    fun action(rect: Rect, kind: String, completed: Boolean?) {
        if (session.state != ControlSession.State.ACTIVE) return
        target = null
        effect = Effect(RectF(rect), kind, SystemClock.elapsedRealtime(), completed); invalidate()
    }
    /** Exact injected screen point, emitted only after dispatchGesture was submitted. */
    fun tap(rect: Rect, x: Float, y: Float) {
        if (session.state != ControlSession.State.ACTIVE) return
        target = null
        effect = Effect(RectF(rect), "tap", SystemClock.elapsedRealtime(), null, x, y); invalidate()
    }
    fun clearEffects() { target = null; effect = null; invalidate() }
    override fun onDetachedFromWindow() { target = null; effect = null; super.onDetachedFromWindow() }
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        // Never keep geometry from the pre-rotation/fold screen.
        target = null; effect = null
    }
    /** Conservative screen-space bounds of every pixel this trusted decoration
     * can paint. Its transparent full-screen interior is not an opaque window. */
    internal fun screenshotMask(): Region {
        getLocationOnScreen(position)
        val left=position[0]; val top=position[1]
        val region=Region()
        for (r in PremiumControlDecorationMaskPolicy.borderMaskRects(left, top, width, height, density)) {
            region.op(Rect(r.left, r.top, r.right, r.bottom), Region.Op.UNION)
        }
        val effectMargin = PremiumControlDecorationMaskPolicy.effectMarginPx(density)
        fun mask(rect: RectF, padding: Int) {
            val covered=Rect(); rect.roundOut(covered); covered.inset(-padding,-padding)
            region.op(covered,Region.Op.UNION)
        }
        target?.let { mask(it, effectMargin) }
        effect?.let { event ->
            mask(event.bounds, effectMargin)
            if (event.kind == "tap" && event.x != null && event.y != null) {
                mask(RectF(event.x, event.y, event.x, event.y),
                    PremiumControlDecorationMaskPolicy.tapMarginPx(density))
            }
        }
        return region
    }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val interactive = service.getSystemService(PowerManager::class.java).isInteractive
        if (!interactive || session.state == ControlSession.State.ENDED) { target = null; effect = null; return }
        val userControlled = session.state != ControlSession.State.ACTIVE
        if (userControlled) { target = null; effect = null }
        if (session.visualPhase == ControlSession.VisualPhase.FAILED) target = null
        val animate = PremiumMotionPolicy.animate(interactive, isAttachedToWindow,
            ValueAnimator.areAnimatorsEnabled(),
            service.getSystemService(AccessibilityManager::class.java).isTouchExplorationEnabled,
            session.state in setOf(ControlSession.State.PAUSED, ControlSession.State.ENDED))
        val now = SystemClock.elapsedRealtime()
        val dark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        val accent = when (session.state) {
            ControlSession.State.WAITING -> Color.rgb(225, 171, 83)
            ControlSession.State.PAUSED -> Color.rgb(139, 159, 178)
            ControlSession.State.REOBSERVING -> Color.rgb(141, 164, 239)
            else -> when (session.visualPhase) {
                ControlSession.VisualPhase.FAILED -> if (dark) Color.rgb(255, 157, 170) else Color.rgb(179, 49, 69)
                ControlSession.VisualPhase.COMPLETED -> if (dark) Color.rgb(115, 212, 221) else Color.rgb(0, 109, 122)
                else -> if (dark) Color.rgb(96, 212, 232) else Color.rgb(0, 113, 146)
            }
        }
        val breath = if (animate) (.5 + .5 * sin(now / 1050.0)).toFloat() else .5f
        val geometry = PremiumControlDecorationMaskPolicy
        val inset = geometry.BORDER_INSET_DP * density
        val radius = geometry.BORDER_RADIUS_DP * density
        val edge = RectF(inset, inset, width - inset, height - inset)
        val borderClip = canvas.save()
        try {
            // The capture mask covers the border inside these same view bounds.
            canvas.clipRect(0, 0, width, height)
            paint.shader = null; paint.style = Paint.Style.STROKE; paint.color = accent
            for (layer in geometry.BORDER_LAYERS downTo 1) {
                paint.strokeWidth = geometry.layerStrokeDp(layer) * density
                paint.alpha = (5 + 7 * breath).toInt()
                canvas.drawRoundRect(edge, radius, radius, paint)
            }
            paint.strokeWidth = geometry.MAIN_STROKE_DP * density
            paint.alpha = (115 + 45 * breath).toInt()
            canvas.drawRoundRect(edge, radius, radius, paint)
        } finally {
            canvas.restoreToCount(borderClip)
        }
        getLocationOnScreen(position)
        target?.let { bounds ->
            val age = now - targetAt
            if (age >= PremiumMotionPolicy.TARGET_MS) target = null
            else drawTarget(canvas, local(bounds), accent, 1f, planned = true)
        }
        effect?.let { event ->
            val progress = PremiumMotionPolicy.progress(now, event.at, PremiumMotionPolicy.ACTION_MS)
            if (progress >= 1f) effect = null else {
                val rect = local(event.bounds)
                val tint = if (event.completed == false) Color.rgb(209, 139, 112) else accent
                val opacity = if (animate) PremiumMotionPolicy.fade(progress) else 1f
                drawTarget(canvas, rect, tint, opacity, planned = false)
                // A native node click/scroll has no known finger path. Only tap gets a point ripple.
                if (event.kind == "tap" && event.x != null && event.y != null) {
                    val x = event.x - position[0]; val y = event.y - position[1]
                    drawTapFeedback(canvas, x, y, tint, opacity, animate, progress)
                }
                if (event.kind.startsWith("scroll")) drawDirection(canvas, rect, event.kind.endsWith("up"), tint, opacity)
            }
        }
        // Status text belongs exclusively to IslandOverlayHost. Painting a label
        // here produced a second, non-draggable capsule invisible to window counts.
        if (animate) postInvalidateDelayed(PremiumMotionPolicy.FRAME_MS)
        else {
            // Reduced motion gets one expiry invalidation, no 30fps static redraw loop.
            val targetRemaining = if (target != null) (targetAt + PremiumMotionPolicy.TARGET_MS - now).coerceAtLeast(1) else Long.MAX_VALUE
            val effectRemaining = effect?.let { (it.at + PremiumMotionPolicy.ACTION_MS - now).coerceAtLeast(1) } ?: Long.MAX_VALUE
            val remaining = minOf(targetRemaining, effectRemaining)
            if (remaining != Long.MAX_VALUE) postInvalidateDelayed(remaining)
        }
    }
    internal fun drawTapFeedback(
        canvas: Canvas, x: Float, y: Float, tint: Int, opacity: Float, animate: Boolean, progress: Float,
    ) {
        val geometry = PremiumControlDecorationMaskPolicy
        val glowRadius = geometry.TAP_GLOW_DP * density
        paint.shader = RadialGradient(x, y, glowRadius, intArrayOf(withAlpha(tint, (65 * opacity).toInt()), Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
        paint.style = Paint.Style.FILL; paint.alpha = 255
        canvas.drawCircle(x, y, glowRadius, paint); paint.shader = null
        paint.style = Paint.Style.STROKE; paint.strokeWidth = geometry.TAP_RING_STROKE_DP * density
        paint.color = tint; paint.alpha = (190 * opacity).toInt()
        val ringRadius = if (animate) geometry.TAP_RING_START_DP + geometry.TAP_RING_SWEEP_DP * progress
            else geometry.TAP_RING_STILL_DP
        canvas.drawCircle(x, y, ringRadius * density, paint)
    }

    private fun local(rect: RectF) = RectF(rect).apply { offset(-position[0].toFloat(), -position[1].toFloat()) }
    private fun withAlpha(color: Int, alpha: Int) = (color and 0x00ffffff) or (alpha.coerceIn(0, 255) shl 24)
    private fun drawTarget(canvas: Canvas, rect: RectF, color: Int, opacity: Float, planned: Boolean) {
        paint.shader = null; paint.color = color; paint.style = Paint.Style.FILL; paint.alpha = (18 * opacity).toInt()
        canvas.drawRoundRect(rect, 12 * density, 12 * density, paint)
        paint.style = Paint.Style.STROKE; paint.strokeWidth = 2 * density; paint.alpha = (170 * opacity).toInt()
        paint.pathEffect = if (planned) DashPathEffect(floatArrayOf(7 * density, 5 * density), 0f) else null
        canvas.drawRoundRect(rect, 12 * density, 12 * density, paint); paint.pathEffect = null
    }
    private fun drawDirection(canvas: Canvas, rect: RectF, up: Boolean, color: Int, opacity: Float) {
        val x = rect.centerX(); val y = rect.centerY(); val sign = if (up) -1 else 1
        paint.style = Paint.Style.STROKE; paint.strokeWidth = 3 * density; paint.strokeCap = Paint.Cap.ROUND
        paint.color = color; paint.alpha = (160 * opacity).toInt()
        canvas.drawLine(x, y - sign * 12 * density, x, y + sign * 12 * density, paint)
        canvas.drawLine(x, y + sign * 12 * density, x - 6 * density, y + sign * 6 * density, paint)
        canvas.drawLine(x, y + sign * 12 * density, x + 6 * density, y + sign * 6 * density, paint)
        paint.strokeCap = Paint.Cap.BUTT
    }
}
