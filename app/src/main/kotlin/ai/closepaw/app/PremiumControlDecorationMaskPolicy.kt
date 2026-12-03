package ai.closepaw.app

import kotlin.math.ceil

/**
 * Pure geometry policy for [PremiumControlDecoration.screenshotMask].
 *
 * Computes a conservative screen-space cover of every pixel [PremiumControlDecoration.onDraw]
 * can paint without over-masking the transparent straight-edge interior of the IME/app.
 *
 * Painted geometry in [PremiumControlDecoration.onDraw]:
 * - Rounded border inset by 3dp, max outer strokeWidth = 11dp (half-stroke inward = 5.5dp)
 *   -> straight-edge inward reach <= 8.5dp (conservatively masked to 10dp = 10dp).
 * - Rounded corner radius = 25dp from the 3dp edge + 5.5dp half-stroke = 33.5dp
 *   -> 4 corner squares conservatively masked to 34dp = 34dp.
 * - Transient target/effect ripples (cleared before keyboard capture) remain padded by
 *   [EFFECT_MARGIN_DP] = 40dp whenever active.
 *
 * Security invariant: every unmasked pixel is still independently pixel-compared against
 * the isolated window screenshot by OwnedPixelPolicy before any disclosure or touch.
 */
internal object PremiumControlDecorationMaskPolicy {
    internal const val BORDER_INSET_DP = 3f
    internal const val BORDER_RADIUS_DP = 25f
    internal const val MAIN_STROKE_DP = 2f
    internal const val BORDER_LAYERS = 3
    internal const val TAP_GLOW_DP = 28f
    internal const val TAP_RING_START_DP = 9f
    internal const val TAP_RING_SWEEP_DP = 28f
    internal const val TAP_RING_STILL_DP = 16f
    internal const val TAP_RING_STROKE_DP = 2f
    internal const val EFFECT_MARGIN_DP = 40.0

    fun layerStrokeDp(layer: Int): Float = MAIN_STROKE_DP + layer * 3f
    private val borderReachDp = BORDER_INSET_DP + layerStrokeDp(BORDER_LAYERS) / 2f

    internal data class PixelRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val isEmpty: Boolean get() = left >= right || top >= bottom
    }

    private fun coverPx(density: Float, reachDp: Float, minimumDp: Double): Int {
        if (density <= 0f || !density.isFinite()) return 0
        return maxOf(ceil(minimumDp * density).toInt(), ceil(reachDp.toDouble() * density).toInt() + 1)
    }

    fun edgeMarginPx(density: Float): Int = coverPx(density, borderReachDp, 10.0)

    fun cornerSizePx(density: Float): Int = coverPx(density, borderReachDp + BORDER_RADIUS_DP, 34.0)

    fun tapMarginPx(density: Float): Int = coverPx(
        density, TAP_RING_START_DP + TAP_RING_SWEEP_DP + TAP_RING_STROKE_DP / 2f, EFFECT_MARGIN_DP,
    )

    fun effectMarginPx(density: Float): Int =
        if (density > 0f && density.isFinite()) ceil(EFFECT_MARGIN_DP * density.toDouble()).toInt() else 0

    /** Returns conservative screen-space rectangles covering the static border + 4 rounded corners. */
    fun borderMaskRects(left: Int, top: Int, width: Int, height: Int, density: Float): List<PixelRect> {
        if (width <= 0 || height <= 0) return emptyList()
        val right = left + width
        val bottom = top + height
        val edge = edgeMarginPx(density).coerceAtMost(minOf(width, height))
        if (edge <= 0) return emptyList()
        if (edge * 2 >= width || edge * 2 >= height) {
            return listOf(PixelRect(left, top, right, bottom))
        }
        val corner = cornerSizePx(density).coerceIn(edge, minOf(width, height))
        val rects = mutableListOf(
            // Top and bottom full-width strips
            PixelRect(left, top, right, top + edge),
            PixelRect(left, bottom - edge, right, bottom),
            // Left and right straight strips between top and bottom strips
            PixelRect(left, top + edge, left + edge, bottom - edge),
            PixelRect(right - edge, top + edge, right, bottom - edge),
        )
        if (corner > edge) {
            val innerLeft = left + edge
            val innerRight = right - edge
            val innerTop = top + edge
            val innerBottom = bottom - edge
            val cRight = minOf(left + corner, innerRight)
            val cLeft = maxOf(right - corner, innerLeft)
            val cBottom = minOf(top + corner, innerBottom)
            val cTop = maxOf(bottom - corner, innerTop)
            listOf(
                PixelRect(innerLeft, innerTop, cRight, cBottom),     // Top-left corner interior
                PixelRect(cLeft, innerTop, innerRight, cBottom),     // Top-right corner interior
                PixelRect(innerLeft, cTop, cRight, innerBottom),     // Bottom-left corner interior
                PixelRect(cLeft, cTop, innerRight, innerBottom),     // Bottom-right corner interior
            ).filterNot { it.isEmpty }.forEach { rects.add(it) }
        }
        return rects
    }
}
