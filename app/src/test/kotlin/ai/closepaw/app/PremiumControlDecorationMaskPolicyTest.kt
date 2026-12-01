package ai.closepaw.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PremiumControlDecorationMaskPolicyTest {

    private fun covered(rects: List<PremiumControlDecorationMaskPolicy.PixelRect>, x: Int, y: Int): Boolean =
        rects.any { x in it.left until it.right && y in it.top until it.bottom }

    @Test
    fun coversEntirePaintedBorderAndRoundedCornersAtGalaxyS24Density() {
        val w = 1440
        val h = 3120
        val density = 3.5f
        val rects = PremiumControlDecorationMaskPolicy.borderMaskRects(0, 0, w, h, density)

        val edgePx = PremiumControlDecorationMaskPolicy.edgeMarginPx(density) // ceil(10 * 3.5) = 35
        val cornerPx = PremiumControlDecorationMaskPolicy.cornerSizePx(density) // ceil(34 * 3.5) = 119
        assertEquals(35, edgePx)
        assertEquals(119, cornerPx)
        assertEquals(140, PremiumControlDecorationMaskPolicy.effectMarginPx(density))

        // Painted outer glow reaches 3dp + 5.5dp = 8.5dp (~30px); straight edges masked to 35px.
        assertTrue(covered(rects, 0, 2200))
        assertTrue(covered(rects, 30, 2200))
        assertTrue(covered(rects, 34, 2200))
        assertTrue(covered(rects, w - 1, 2200))
        assertTrue(covered(rects, w - 31, 2200))
        assertTrue(covered(rects, w - 35, 2200))
        assertTrue(covered(rects, 720, 0))
        assertTrue(covered(rects, 720, 34))
        assertTrue(covered(rects, 720, h - 1))
        assertTrue(covered(rects, 720, h - 35))

        // Rounded corners (radius 25dp + 3dp + 5.5dp = 33.5dp ~ 117.25px) covered in all 4 corners.
        assertTrue(covered(rects, 118, 118))
        assertTrue(covered(rects, w - 119, 118))
        assertTrue(covered(rects, 118, h - 119))
        assertTrue(covered(rects, w - 119, h - 119))

        // Left/right keyboard key area (e.g. Shift / !#1 at x=40..190, y=2400..2800; Backspace at x=1250..1400)
        // is NO LONGER blindly masked by the old 40dp (140px) strip; OwnedPixelPolicy still verifies pixels!
        assertFalse(covered(rects, 35, 2500))
        assertFalse(covered(rects, 100, 2500))
        assertFalse(covered(rects, 139, 2500))
        assertFalse(covered(rects, w - 36, 2500))
        assertFalse(covered(rects, w - 100, 2500))
        assertFalse(covered(rects, w - 140, 2500))

        // Verify no pair of emitted rects overlaps.
        for (i in rects.indices) for (j in 0 until i) {
            val a = rects[i]; val b = rects[j]
            val overlap = maxOf(a.left, b.left) < minOf(a.right, b.right) &&
                maxOf(a.top, b.top) < minOf(a.bottom, b.bottom)
            assertFalse("Mask rects $a and $b must be disjoint", overlap)
        }
    }

    @Test
    fun handlesTinyAndInvalidDimensionsSafely() {
        assertTrue(PremiumControlDecorationMaskPolicy.borderMaskRects(0, 0, 0, 100, 3f).isEmpty())
        assertTrue(PremiumControlDecorationMaskPolicy.borderMaskRects(0, 0, 100, 0, 3f).isEmpty())
        val tiny = PremiumControlDecorationMaskPolicy.borderMaskRects(10, 20, 40, 40, 3f)
        assertEquals(listOf(PremiumControlDecorationMaskPolicy.PixelRect(10, 20, 50, 60)), tiny)
    }
}
