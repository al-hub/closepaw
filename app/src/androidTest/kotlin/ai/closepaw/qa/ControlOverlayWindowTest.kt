package ai.closepaw.qa

import ai.closepaw.app.AgentService
import ai.closepaw.app.PremiumControlDecoration
import ai.closepaw.chatgpt.control.OwnedPixelPolicy
import ai.closepaw.chatgpt.control.TapBounds
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.Region
import android.graphics.RegionIterator
import ai.closepaw.app.ServiceOverlayController
import ai.closepaw.chatgpt.control.ControlSession
import ai.closepaw.chatgpt.control.DisplayCapturePolicy
import ai.closepaw.chatgpt.control.VisualSourceCondition
import ai.closepaw.chatgpt.control.VisualSourceGate
import ai.closepaw.protocol.SessionEndReason
import android.app.UiAutomation
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Real accessibility-service windows. Test-only direct event injection never ships as an operation. */
@RunWith(AndroidJUnit4::class)
class ControlOverlayWindowTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private fun main(block: () -> Unit) = instrumentation.runOnMainSync(block)
    private fun field(owner: Any, name: String): Any? = owner.javaClass.getDeclaredField(name).run {
        isAccessible = true; get(owner)
    }
    private fun indicatorFor(service: AgentService): Any =
        (field(service, "remoteControlIndicator\$delegate") as Lazy<*>).value!!
    private fun view(host: Any): View? = field(host, "view") as? View
    private fun params(view: View) = view.layoutParams as WindowManager.LayoutParams
    private fun send(view: View, action: Int, down: Long, rawX: Float, rawY: Float) = main {
        val xy = IntArray(2); view.getLocationOnScreen(xy)
        val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, rawX, rawY, 0)
        event.offsetLocation(-xy[0].toFloat(), -xy[1].toFloat())
        try { view.dispatchTouchEvent(event) } finally { event.recycle() }
    }
    private fun drag(view: View, dx: Float, dy: Float) {
        var x = 0f; var y = 0f
        main { val xy = IntArray(2); view.getLocationOnScreen(xy); x = xy[0] + view.width / 2f; y = xy[1] + view.height / 2f }
        val down = SystemClock.uptimeMillis()
        send(view, MotionEvent.ACTION_DOWN, down, x, y)
        SystemClock.sleep(600)
        send(view, MotionEvent.ACTION_MOVE, down, x + dx, y + dy)
        SystemClock.sleep(80)
        send(view, MotionEvent.ACTION_UP, down, x + dx, y + dy)
        instrumentation.waitForIdleSync()
    }

    private fun assertDecorationMaskCoversActualCanvas(decoration: PremiumControlDecoration) {
        val origin = IntArray(2)
        decoration.getLocationOnScreen(origin)
        val width = decoration.width
        val height = decoration.height
        val pad = 16
        val bitmap = Bitmap.createBitmap(width + 2 * pad, height + 2 * pad, Bitmap.Config.ARGB_8888)
        val centerX = width / 2
        val centerY = height / 2
        try {
            // Exercise a point outside the supplied node bounds without injecting input.
            decoration.tap(Rect(origin[0], origin[1], origin[0] + 1, origin[1] + 1),
                (origin[0] + centerX).toFloat(), (origin[1] + centerY).toFloat())
            val canvas = Canvas(bitmap).apply { translate(pad.toFloat(), pad.toFloat()) }
            decoration.draw(canvas)
            decoration.drawTapFeedback(canvas, centerX.toFloat(), centerY.toFloat(),
                android.graphics.Color.WHITE, 1f, true, 1f)
            val mask = decoration.screenshotMask()
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            assertTrue(pixels[(centerY + pad) * bitmap.width + centerX + pad] ushr 24 != 0)
            pixels.forEachIndexed { index, pixel ->
                if (pixel ushr 24 != 0) {
                    val x = origin[0] + index % bitmap.width - pad
                    val y = origin[1] + index / bitmap.width - pad
                    if (!mask.contains(x, y)) fail("paint escapes screenshot mask at ($x, $y)")
                }
            }

            val patch = TapBounds(0, 0, 2, 2)
            val isolated = IntArray(4) { -1 }
            fun verified(visible: Region, display: IntArray): Boolean {
                val runs = mutableListOf<TapBounds>()
                val iterator = RegionIterator(visible)
                val rect = Rect()
                while (iterator.next(rect)) runs.add(TapBounds(rect.left, rect.top, rect.right, rect.bottom))
                return OwnedPixelPolicy.contains(
                    requireNotNull(OwnedPixelPolicy.verifiedRegions(display, 2, isolated, patch, runs)), patch,
                )
            }
            assertTrue(verified(Region(0, 0, 2, 2), isolated.copyOf()))
            assertFalse(verified(Region(0, 0, 1, 2), isolated.copyOf()))
            assertFalse(verified(Region(0, 0, 2, 2), isolated.copyOf().apply { this[0] = -16777216 }))
        } finally {
            decoration.clearEffects()
            bitmap.recycle()
        }
    }

    @Test fun sameLocationRecoveryAndHostRecreationNeverResumeEndedSession() {
        val automation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        automation.executeShellCommand("settings put secure enabled_accessibility_services ai.closepaw/.app.AgentService").close()
        automation.executeShellCommand("settings put secure accessibility_enabled 1").close()
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (AgentService.instance == null && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(100)
        val service = requireNotNull(AgentService.instance)
        lateinit var controller: ServiceOverlayController
        lateinit var host: ai.closepaw.ui.overlay.compose.IslandOverlayHost
        try {
            main {
                service.remoteControlSession.end(); service.remoteControlSession.start()
                controller = field(service, "overlayController") as ServiceOverlayController
                host = field(controller, "statusIslandManager") as ai.closepaw.ui.overlay.compose.IslandOverlayHost
                controller.handleWindowStateChanged("com.android.settings", "com.android.settings.Settings", 0)
                service.showRemoteControlActivity()
            }
            instrumentation.waitForIdleSync()
            val epoch = service.remoteControlSession.epoch
            main {
                controller.hideAll() // Simulate a lock broadcast preceding the unlock window event.
                assertFalse(host.isShowing())
                controller.handleWindowStateChanged("com.android.settings", "com.android.settings.Settings", 0)
            }
            instrumentation.waitForIdleSync()
            main {
                val bounds = requireNotNull(host.observedBounds())
                assertTrue(bounds.x >= 0 && bounds.y >= 0)
                assertTrue(bounds.x + bounds.width <= bounds.displayWidth)
                assertTrue(bounds.y + bounds.height <= bounds.displayHeight)
                assertEquals(epoch, service.remoteControlSession.epoch)
                host.hide(); host.show()
            }
            instrumentation.waitForIdleSync()
            var savedX = 0; var savedY = 0
            lateinit var oldRoot: View
            main {
                val before = requireNotNull(host.observedBounds())
                savedX = before.x; savedY = before.y
                oldRoot = field(requireNotNull(field(host, "composeHost")), "composeView") as View
                AgentService::class.java.getDeclaredMethod("onServiceConnected").apply { isAccessible = true }.invoke(service)
                controller = field(service, "overlayController") as ServiceOverlayController
                host = field(controller, "statusIslandManager") as ai.closepaw.ui.overlay.compose.IslandOverlayHost
            }
            instrumentation.waitForIdleSync()
            main {
                val recreated = requireNotNull(host.observedBounds())
                assertFalse("previous owner detached", oldRoot.isAttachedToWindow)
                assertEquals(savedX, recreated.x); assertEquals(savedY, recreated.y)
                assertEquals(epoch, service.remoteControlSession.epoch)
            }
            automation.setRotation(UiAutomation.ROTATION_FREEZE_90)
            instrumentation.waitForIdleSync()
            main { service.showRemoteControlActivity() }
            instrumentation.waitForIdleSync()
            main {
                val rotated = requireNotNull(host.observedBounds())
                assertTrue(rotated.x >= 0 && rotated.y >= 0)
                assertTrue(rotated.x + rotated.width <= rotated.displayWidth)
                assertTrue(rotated.y + rotated.height <= rotated.displayHeight)
                service.stopRemoteAndLocalControl()
                controller.handleWindowStateChanged("com.android.settings", "com.android.settings.Settings", 0)
                assertEquals(ControlSession.State.ENDED, service.remoteControlSession.state)
                assertFalse(host.isShowing())
            }
        } finally {
            automation.setRotation(UiAutomation.ROTATION_UNFREEZE)
            main { service.remoteControlSession.end(); service.hideRemoteControlActivity(force = true) }
        }
    }

    @Test fun realWindowsDragPersistArbitrateAndStopWithoutExposingRemoteMoveCommands() {
        val automation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        automation.executeShellCommand("settings put secure enabled_accessibility_services ai.closepaw/.app.AgentService").close()
        automation.executeShellCommand("settings put secure accessibility_enabled 1").close()
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (AgentService.instance == null && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(100)
        val service = requireNotNull(AgentService.instance) { "accessibility service not connected" }
        lateinit var controller: ServiceOverlayController
        lateinit var islandHost: Any
        lateinit var remoteX: Any
        lateinit var modernX: Any
        lateinit var island: View
        lateinit var x: View
        var priorDisplayGeneration = -1L
        try {
            instrumentation.waitForIdleSync()
            main {
                controller = field(service, "overlayController") as ServiceOverlayController
                islandHost = requireNotNull(field(controller, "statusIslandManager"))
                val indicator = (field(service, "remoteControlIndicator\$delegate") as Lazy<*>).value!!
                remoteX = requireNotNull(field(indicator, "xStopOverlay"))
                modernX = requireNotNull(field(controller, "xStopOverlay"))
                service.remoteControlSession.start()
                priorDisplayGeneration = service.remoteDisplayChanges.version()
                service.showRemoteControlActivity()
            }
            instrumentation.waitForIdleSync()
            main {
                island = field(requireNotNull(field(islandHost, "composeHost")), "composeView") as View
                x = requireNotNull(view(remoteX))
                assertTrue(island.isAttachedToWindow)
                // Draw the decoration alone: a second status capsule used to be painted
                // here even though WindowManager reported only one island window.
                val decoration = field(indicatorFor(service), "border") as View
                val bitmap = android.graphics.Bitmap.createBitmap(decoration.width, decoration.height,
                    android.graphics.Bitmap.Config.ARGB_8888)
                decoration.draw(android.graphics.Canvas(bitmap))
                val d = service.resources.displayMetrics.density
                val paintedCapsule = (94 * d).toInt() until (136 * d).toInt()
                for (row in paintedCapsule) {
                    assertEquals("decoration must not paint a second status island", 0,
                        android.graphics.Color.alpha(bitmap.getPixel(bitmap.width / 2, row)))
                }
                bitmap.recycle()
                assertDecorationMaskCoversActualCanvas(decoration as PremiumControlDecoration)
                assertTrue(x.isAttachedToWindow)
                assertNull(view(modernX))
                assertEquals(0, params(island).flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
                assertNotEquals(0, params(island).flags and WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL)
            }
            repeat(10) { index ->
                val delta = if (index % 2 == 0) 28f else -28f
                var beforeX = 0; var beforeY = 0
                main { beforeX = params(x).x; beforeY = params(island).y }
                drag(x, -delta, delta)
                drag(island, delta, delta)
                main {
                    assertNotEquals("X movement $index", beforeX, params(x).x)
                    assertNotEquals("island movement $index", beforeY, params(island).y)
                    assertEquals(ControlSession.State.ACTIVE, service.remoteControlSession.state)
                    assertTrue(x.isAttachedToWindow)
                }
            }
            // Accessibility events can arrive after the overlay window moves.
            val displayEventDeadline = SystemClock.uptimeMillis() + 2_500
            while (service.remoteDisplayChanges.version() <= priorDisplayGeneration &&
                SystemClock.uptimeMillis() < displayEventDeadline) {
                SystemClock.sleep(25)
            }
            val afterDisplayGeneration = service.remoteDisplayChanges.version()
            assertTrue("real overlay window changes must advance display generation",
                afterDisplayGeneration > priorDisplayGeneration)
            assertEquals("display_window_changed_during_capture",
                DisplayCapturePolicy.interveningChange(priorDisplayGeneration, afterDisplayGeneration))
            main {
                val priorDisplayGate = VisualSourceGate(
                    consentValid = { true },
                    displayValid = { priorDisplayGeneration == service.remoteDisplayChanges.version() },
                    sourceValid = { true },
                    sessionValid = { service.remoteControlSession.state == ControlSession.State.ACTIVE },
                )
                assertEquals(VisualSourceCondition.DISPLAY_WINDOW_CHANGED, priorDisplayGate.refusal())
            }
            var expectedX = 0
            var expectedY = 0
            main {
                expectedX = params(x).x
                expectedY = params(island).y
                assertEquals(expectedX, service.getSharedPreferences("x_stop_overlay", 0).getInt("x", -1))
                assertEquals(expectedY, service.getSharedPreferences("closepaw_island_position", 0).getInt("y", -1))
                service.remoteControlSession.feedback("화면 확인 중")
                controller.handleWindowStateChanged("com.android.settings", "com.android.settings.Settings", 0)
                controller.onTaskStarted("overlay-window-qa", "test-only state; no agent execution")
            }
            // addView registers a ViewRoot before its first traversal attaches the view.
            // Wait off Main before checking attachment or injecting the next gesture.
            instrumentation.waitForIdleSync()
            main {
                assertNull(view(remoteX))
                assertTrue("modern X must attach after traversal", requireNotNull(view(modernX)).isAttachedToWindow)
                assertSame(island, field(requireNotNull(field(islandHost, "composeHost")), "composeView"))
                controller.onSessionCompleted(SessionEndReason.USER_STOPPED)
                service.showRemoteControlActivity()
            }
            instrumentation.waitForIdleSync()
            main {
                x = requireNotNull(view(remoteX))
                assertNull(view(modernX))
                assertEquals(expectedX, params(x).x)
                // Status expansion can increase island height; the safety
                // position policy then deliberately moves the island away
                // from emergency X. Verify the corrected saved position.
                val correctedY = params(island).y
                assertEquals("corrected island position persisted", correctedY,
                    service.getSharedPreferences("closepaw_island_position", 0).getInt("y", -1))
                assertTrue("corrected island remains on display", correctedY >= 0 &&
                    correctedY + island.height <= service.resources.displayMetrics.heightPixels)
                val ix = IntArray(2); val xx = IntArray(2)
                island.getLocationOnScreen(ix); x.getLocationOnScreen(xx)
                val islandRect = android.graphics.Rect(ix[0], ix[1], ix[0] + island.width, ix[1] + island.height)
                val stopRect = android.graphics.Rect(xx[0], xx[1], xx[0] + x.width, xx[1] + x.height)
                assertFalse("status island must never cover emergency stop",
                    android.graphics.Rect.intersects(islandRect, stopRect))
            }
            var tapX = 0f; var tapY = 0f
            main { val xy = IntArray(2); x.getLocationOnScreen(xy); tapX = xy[0] + x.width / 2f; tapY = xy[1] + x.height / 2f }
            val tapAt = SystemClock.uptimeMillis()
            send(x, MotionEvent.ACTION_DOWN, tapAt, tapX, tapY)
            send(x, MotionEvent.ACTION_UP, tapAt, tapX, tapY)
            instrumentation.waitForIdleSync()
            main {
                assertEquals(ControlSession.State.ENDED, service.remoteControlSession.state)
                assertNull(view(remoteX)); assertNull(view(modernX))
                assertNull(field(requireNotNull(field(islandHost, "composeHost")), "composeView"))
                assertEquals("control_session_ended", service.remoteControlSession.refusal())
            }
        } finally {
            main {
                service.remoteControlSession.end()
                (field(service, "overlayController") as? ServiceOverlayController)?.onSessionCompleted(SessionEndReason.USER_STOPPED)
                service.hideRemoteControlActivity(force = true)
            }
        }
    }
    @Test fun userPresentRestoresWithoutAnotherAccessibilityEventAndNeverRestartsEndedControl() {
        val automation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        automation.executeShellCommand("settings put secure enabled_accessibility_services ai.closepaw/.app.AgentService").close()
        automation.executeShellCommand("settings put secure accessibility_enabled 1").close()
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (AgentService.instance == null && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(100)
        val service = requireNotNull(AgentService.instance)
        lateinit var controller: ServiceOverlayController
        lateinit var receiver: android.content.BroadcastReceiver
        var epoch = 0L
        try {
            main {
                service.remoteControlSession.end(); service.remoteControlSession.start()
                epoch = service.remoteControlSession.epoch
                controller = field(service, "overlayController") as ServiceOverlayController
                receiver = field(service, "controlScreenReceiver") as android.content.BroadcastReceiver
                controller.handleWindowStateChanged("com.android.settings", "com.android.settings.Settings", 0)
                service.showRemoteControlActivity()
            }
            instrumentation.waitForIdleSync()
            main {
                service.hideRemoteControlActivity(force = true)
                controller.hideAll()
                assertNull(controller.observedIsland())
                // Direct receiver invocation simulates the notification only, never unlocks the device.
                receiver.onReceive(service, android.content.Intent(android.content.Intent.ACTION_USER_PRESENT))
            }
            val restoredBy = SystemClock.uptimeMillis() + 2_500
            var restored = false
            while (!restored && SystemClock.uptimeMillis() < restoredBy) {
                instrumentation.waitForIdleSync()
                main { restored = controller.observedIsland() != null }
                if (!restored) SystemClock.sleep(25)
            }
            main {
                assertTrue("restored from USER_PRESENT without a window callback", restored)
                assertEquals(epoch, service.remoteControlSession.epoch)
                service.remoteControlSession.end()
                service.hideRemoteControlActivity(force = true)
                receiver.onReceive(service, android.content.Intent(android.content.Intent.ACTION_USER_PRESENT))
            }
            instrumentation.waitForIdleSync()
            main {
                assertEquals(ControlSession.State.ENDED, service.remoteControlSession.state)
                assertNull(controller.observedIsland())
                assertFalse(service.isRemoteControlActivityAttached())
            }
        } finally {
            main { service.remoteControlSession.end(); service.hideRemoteControlActivity(force = true) }
        }
    }

    /** Actual Compose accessibility overlay, synthetic progress only; no app launch/send. */
    @Test fun expandedGeminiStagesRenderInTheRealOwnedIsland() {
        val automation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        automation.executeShellCommand("settings put secure enabled_accessibility_services ai.closepaw/.app.AgentService").close()
        automation.executeShellCommand("settings put secure accessibility_enabled 1").close()
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (AgentService.instance == null && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(100)
        val service = requireNotNull(AgentService.instance)
        lateinit var host: ai.closepaw.ui.overlay.compose.IslandOverlayHost
        lateinit var root: View
        var collapsedHeight = 0
        try {
            main {
                service.remoteControlSession.end(); service.remoteControlSession.start()
                val controller = field(service, "overlayController") as ServiceOverlayController
                host = field(controller, "statusIslandManager") as ai.closepaw.ui.overlay.compose.IslandOverlayHost
                controller.handleWindowStateChanged("com.android.settings", "com.android.settings.Settings", 0)
                service.remoteControlSession.geminiProgress("waiting", service.remoteControlSession.epoch)
                service.showRemoteControlActivity()
            }
            instrumentation.waitForIdleSync()
            main {
                root = field(requireNotNull(field(host, "composeHost")), "composeView") as View
                assertTrue(root.isAttachedToWindow)
                collapsedHeight = root.height
            }
            var x = 0f; var y = 0f
            main { val xy = IntArray(2); root.getLocationOnScreen(xy); x = xy[0] + root.width / 2f; y = xy[1] + root.height / 2f }
            val down = SystemClock.uptimeMillis()
            send(root, MotionEvent.ACTION_DOWN, down, x, y)
            send(root, MotionEvent.ACTION_UP, down, x, y)
            instrumentation.waitForIdleSync()
            main { assertEquals(true, (field(host, "detailVisible\$delegate") as androidx.compose.runtime.State<*>).value) }
            for (stage in listOf("waiting", "completed", "failed", "interrupted")) {
                main {
                    service.remoteControlSession.geminiProgress(stage, service.remoteControlSession.epoch)
                    service.showRemoteControlActivity()
                    val detail = requireNotNull(service.remoteControlSession.progressDetail)
                    for (heading in listOf("목표:", "대상:", "완료:", "현재:", "다음:", "상태:")) assertTrue(detail.contains(heading))
                }
                instrumentation.waitForIdleSync()
                // Allow a bounded pair of frames for Compose measurement and WindowManager layout.
                val layoutDeadline = SystemClock.uptimeMillis() + 3_000
                var stable = 0; var lastHeight = -1
                while (stable < 2 && SystemClock.uptimeMillis() < layoutDeadline) {
                    main { stable = if (root.height > collapsedHeight && root.height == lastHeight) stable + 1 else 0; lastHeight = root.height }
                    SystemClock.sleep(50)
                }
                assertTrue("expanded layout must attach and settle", stable >= 2)
                val screen = requireNotNull(automation.takeScreenshot())
                var left = 0; var top = 0; var width = 0; var height = 0
                main {
                    val xy = IntArray(2); root.getLocationOnScreen(xy)
                    left = xy[0]; top = xy[1]; width = root.width; height = root.height
                    assertTrue(root.isAttachedToWindow); assertEquals(true, (field(host, "detailVisible\$delegate") as androidx.compose.runtime.State<*>).value)
                    assertEquals(ControlSession.State.ACTIVE, service.remoteControlSession.state)
                }
                assertTrue(left >= 0 && top >= 0 && left + width <= screen.width && top + height <= screen.height)
                val crop = android.graphics.Bitmap.createBitmap(screen, left, top, width, height)
                val file = java.io.File(instrumentation.targetContext.getExternalFilesDir(null), "island-detail-$stage.png")
                file.outputStream().use { assertTrue(crop.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)) }
                crop.recycle(); screen.recycle()
                fun shell(command: String) = android.os.ParcelFileDescriptor.AutoCloseInputStream(
                    automation.executeShellCommand(command)).use { it.bufferedReader().readText() }
                shell("mkdir -p /sdcard/Download/closepaw-premium-ux-qa")
                val destination = "/sdcard/Download/closepaw-premium-ux-qa/${file.name}"
                shell("cp ${file.absolutePath} $destination")
                assertTrue((shell("stat -c %s $destination").trim().toLongOrNull() ?: 0L) > 0L)
            }
        } finally {
            main { service.remoteControlSession.end(); service.hideRemoteControlActivity(force = true) }
        }
        instrumentation.waitForIdleSync()
        main { assertFalse(host.isShowing()); assertEquals(ControlSession.State.ENDED, service.remoteControlSession.state) }
    }

}
