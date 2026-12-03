package ai.closepaw.chatgpt.control

import ai.closepaw.model.ScreenImage
import ai.closepaw.model.ScreenImageSource
import ai.closepaw.security.ImageRevocationAuthority
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * R4 adversarial & regression tests for Option B:
 * - P1-A: Dedicated no-touch initial_proof_renewal ledger (N=12, 1 per checkpoint, no refund,
 *   survives invalidate/reconnect, 60s/10s boundaries, single-field tampering, UNKNOWN lock).
 * - P1-5: Observe keyboard JSON `cursor_proof_failure` strict 5-enum projection only when unverified.
 */
class OptionBInitialProofAndDiagnosticsTest {

    private class Harness(
        val ledger: InitialProofRenewalLedger = InitialProofRenewalLedger(),
        val active: ControlSession = ControlSession().apply { start() },
        var nowMs: Long = 1_000_000L,
    ) : ControlPort {
        val control = GenericControl(this, { allowed }, now = { nowMs }, initialProofRenewalLedger = ledger)
        init {
            ImageRevocationAuthority.grantConsent()
        }
        var allowed = true
        var appPackage = "com.android.chrome"
        var imePackage = "com.samsung.android.honeyboard"
        var windowId = 10
        var imeWindowId = 20
        var windowContext = "verified-window"
        var touchContext = "verified-touch"
        var configurationRevision = 1L
        var rotation = 0
        var imeBounds = "0 0 1200 150"
        var imageWidth = 1200
        var imageHeight = 150
        var pixelHash = "kb-pixels-stable"
        var displayGeneration = 1L
        var state = "ko"
        var keyOffset = 0
        var nextVisualFails: String? = null
        var onNextCapture: (() -> Unit)? = null
        var onVisualKeyboard: (() -> Unit)? = null
        var onBeforePerform: (() -> Unit)? = null
        var forceRuntimeDisplayRefusalCount = 0
        var forceUnknownOnPerform = false
        var forceSourceFailureOnInitial = false
        var cursorProofFailure: CursorProofFailure? = null
        var unverifiedSelection = false
        var boundEmptyCursorGeneration: Long? = null
        var editor = ControlNode(
            id = 1, text = "", resourceId = "com.android.chrome:id/url_bar",
            className = "android.widget.EditText", editable = true, focused = true, focusable = true,
            enabled = true, empty = true, selectionStart = 0, selectionEnd = 0,
            sourceWindowId = 10, sourcePackage = "com.android.chrome", nativeEditorId = "editor-1",
        )
        var extraNodes: List<ControlNode> = emptyList()
        val touched = mutableListOf<String>()
        val touchedProofIds = mutableListOf<String>()
        var visualCaptures = 0

        private val koKeys = HangulKeyComposer.labels("오늘 회의는 가 나 바 ").distinct() + "Space"
        private val enKeys = (('a'..'z').map(Char::toString) + "Space")
        private val rows = mapOf("ko" to koKeys.distinct(), "en" to enKeys)

        private fun ime() = ControlKeyboard(imeWindowId, imePackage, "$imePackage/.service.HoneyBoardService", true, true)
        private fun switchNode() = ControlNode(
            id = 91, text = "한/영", description = "한/영", keyboardKey = "한/영",
            clickable = true, enabled = true, bounds = "900 85 960 115",
            sourceWindowId = imeWindowId, sourcePackage = imePackage, visualKeyCandidate = true,
        )
        private fun keyNode(label: String): ControlNode {
            val idx = rows.getValue(state).indexOf(label)
            require(idx >= 0) { "Missing label $label in state $state" }
            val x = idx * 40 + 5 + keyOffset
            return ControlNode(
                id = 10 + idx, text = label, description = label, keyboardKey = label,
                clickable = true, enabled = true, textEntryKey = true,
                bounds = "$x 45 ${x + 35} 75",
                sourceWindowId = imeWindowId, sourcePackage = imePackage,
                visualKeyCandidate = true, visualKeyChildCount = 0,
            )
        }

        private fun currentEditorNode(): ControlNode = editor.copy(
            sourceWindowId = windowId,
            sourcePackage = appPackage,
            empty = editor.text.isEmpty(),
            selectionStart = if (unverifiedSelection) -1 else editor.selectionStart,
            selectionEnd = if (unverifiedSelection) -1 else editor.selectionEnd,
            keyboardCursorGeneration = boundEmptyCursorGeneration,
        )

        override val validatesAtNativeBoundary: Boolean = true
        override fun session(): ControlSession = active
        override suspend fun apps(filter: String): JsonArray = JsonArray(emptyList())
        override fun visualFailure(): String = nextVisualFails ?: "visual_observation_unavailable"

        override suspend fun capture(): ControlFrame {
            onNextCapture?.let { fn ->
                onNextCapture = null
                fn()
            }
            val ed = currentEditorNode()
            val keys = rows.getValue(state).map(::keyNode)
            return ControlFrame(
                packageName = appPackage,
                windowId = windowId,
                foregroundWindowId = windowId,
                fingerprint = "${ed.text}|$state|${ed.nativeEditorId}|${ed.selectionStart}|${ed.selectionEnd}|$windowId",
                nodes = listOf(ed, switchNode()) + extraNodes + keys,
                touchContext = touchContext,
                windowContext = windowContext,
                configurationRevision = configurationRevision,
                keyboard = ime(),
                inputTargetId = ed.id,
                inputTarget = ed,
                cursorProofFailure = cursorProofFailure,
            )
        }

        override suspend fun visualKeyboard(frame: ControlFrame): VisualTargetProof? {
            visualCaptures++
            onVisualKeyboard?.invoke()
            if (nextVisualFails != null) return null
            val gen = displayGeneration
            val forceChange = forceSourceFailureOnInitial.also { forceSourceFailureOnInitial = false }
            val capturedConsentEpoch = ImageRevocationAuthority.currentEpoch
            val gate = VisualSourceGate(
                consentValid = { ImageRevocationAuthority.isConsentStillValid(capturedConsentEpoch) },
                displayValid = { !forceChange },
                sourceValid = { true },
                sessionValid = { active.state == ControlSession.State.ACTIVE },
            )
            return VisualTargetProof(
                image = ScreenImage(imageWidth, imageHeight, "image/jpeg", byteArrayOf(1), ScreenImageSource.MEDIA_PROJECTION),
                pixelHash = pixelHash,
                window = TapBounds(0, 0, imageWidth, imageHeight),
                context = frame.fingerprint,
                at = nowMs,
                scope = "keyboard",
                sourceWindowId = imeWindowId,
                sourceImeWindowId = imeWindowId,
                sourceDisplayId = 0,
                displayGeneration = gen,
                rotation = rotation,
                imeBounds = imeBounds,
                disclosedRegions = listOf(TapBounds(0, 0, imageWidth, imageHeight)),
                sourceDisclosureGate = gate,
                sourceDisclosureAllowed = gate::allowed,
            )
        }

        override suspend fun perform(frame: ControlFrame, input: JsonObject, node: ControlNode?): ControlEffect {
            onBeforePerform?.invoke()
            if (forceRuntimeDisplayRefusalCount > 0) {
                forceRuntimeDisplayRefusalCount--
                displayGeneration++
                return ControlEffect(attempted = false, acknowledged = false, reason = "display_window_changed_during_capture")
            }
            val label = node?.keyboardKey ?: return ControlEffect(false, false, "target_missing")
            if (forceUnknownOnPerform) {
                touched += label
                frame.visual?.id?.let { touchedProofIds += it }
                return ControlEffect(attempted = true, acknowledged = false, reason = "post_observation_unavailable")
            }
            touched += label
            frame.visual?.id?.let { touchedProofIds += it }
            if (label == "한/영") {
                state = if (state == "ko") "en" else "ko"
                pixelHash = "kb-pixels-$state"
                return ControlEffect(attempted = true, acknowledged = true, reason = "ok")
            }
            val nextText = if (label == "Space") editor.text + " " else HangulKeyComposer.append(editor.text, label)
            editor = editor.copy(text = nextText, selectionStart = nextText.length, selectionEnd = nextText.length)
            return ControlEffect(attempted = true, acknowledged = true, reason = "ok")
        }

        override suspend fun captureAfter(frame: ControlFrame, input: JsonObject): ControlFrame = capture()

        suspend fun observeSequence(text: String, targetControl: GenericControl = control): Triple<String, String, JsonArray> {
            val labels = HangulKeyComposer.labels(text)
            val obs = targetControl.observe(includeImage = true, imageScope = "keyboard", keyboardSequenceLabels = labels.distinct())
            assertTrue(obs.summary, obs.success)
            val obsId = obs.data["observation_id"]!!.jsonPrimitive.content
            val visId = obs.data["visual"]!!.jsonObject["visual_id"]!!.jsonPrimitive.content
            val nodes = obs.data["nodes"]!!.jsonArray.map { it.jsonObject }
            val steps = buildJsonArray {
                for (label in labels) {
                    val match = nodes.single { it["keyboard_key"]?.jsonPrimitive?.content == label }
                    val b = KeyboardImageFallbackPolicy.bounds(match["bounds"]!!.jsonPrimitive.content)!!
                    add(buildJsonObject {
                        put("label", label)
                        put("node_id", match["node_id"]!!.jsonPrimitive.int)
                        put("image_rect", JsonArray(listOf(b.left, b.top, b.right, b.bottom).map(::JsonPrimitive)))
                    })
                }
            }
            return Triple(obsId, visId, steps)
        }

        suspend fun runSequence(
            text: String,
            prefix: String? = null,
            obsId: String,
            visId: String,
            steps: JsonArray,
            targetControl: GenericControl = control,
        ) = targetControl.visualKeySequence(buildJsonObject {
            put("session_id", active.id)
            put("observation_id", obsId)
            put("visual_id", visId)
            put("visual_target_confirmed", true)
            put("text", text)
            prefix?.let { put("expected_prefix", it) }
            put("reuse_key_map", true)
            put("steps", steps)
        })
    }

    // === P1-A Test ①: Expired 오늘 -> 회의 -> 는  -> 한/영 -> zoom (4/12 initial, 0/3 runtime, 0 old proof) ===
    @Test fun p1a_1_expiredMultiChunkSequenceAndLayoutSwitchUsesSeparateBudgetWithoutRuntimeCharge() = runBlocking {
        val h = Harness()
        val oldProofIds = mutableSetOf<String>()

        suspend fun runExpiredSegment(segment: String, prefix: String?, expectedUsed: Int) {
            val (obsId, visId, steps) = h.observeSequence(segment)
            oldProofIds += visId
            h.nowMs += 15_000L // expire 10s TTL while within 60s review window
            val res = h.runSequence(segment, prefix, obsId, visId, steps)
            assertTrue("segment=$segment failed: ${res.summary}", res.success)
            assertEquals(JsonPrimitive(1), res.data["initial_proof_renewals"])
            assertEquals(JsonPrimitive(expectedUsed), res.data["initial_proof_renewal_budget_used"])
            assertEquals(JsonPrimitive(12), res.data["initial_proof_renewal_budget_max"])
            assertEquals(JsonPrimitive(0), res.data["recovery_budget_total"])
            assertEquals(JsonPrimitive(0), res.data["pre_touch_retries"])
        }

        runExpiredSegment("오늘 ", null, 1)
        runExpiredSegment("회의", "오늘 ", 2)
        runExpiredSegment("는 ", "오늘 회의", 3)

        // Layout switch 한/영 with expired proof via layoutVisualKeyAction
        val swObs = h.control.observe(includeImage = true, imageScope = "keyboard", keyboardKeyExact = "한/영")
        assertTrue(swObs.success)
        val swObsId = swObs.data["observation_id"]!!.jsonPrimitive.content
        val swVisId = swObs.data["visual"]!!.jsonObject["visual_id"]!!.jsonPrimitive.content
        oldProofIds += swVisId
        val swNode = swObs.data["nodes"]!!.jsonArray.single().jsonObject
        val swBounds = KeyboardImageFallbackPolicy.bounds(swNode["bounds"]!!.jsonPrimitive.content)!!
        h.nowMs += 15_000L
        val swRes = h.control.action(buildJsonObject {
            put("action", "visual_key")
            put("session_id", h.active.id)
            put("observation_id", swObsId)
            put("visual_id", swVisId)
            put("visual_target_confirmed", true)
            put("node_id", swNode["node_id"]!!.jsonPrimitive.int)
            put("image_rect", JsonArray(listOf(swBounds.left, swBounds.top, swBounds.right, swBounds.bottom).map(::JsonPrimitive)))
        })
        assertTrue(swRes.summary, swRes.success)
        assertEquals("en", h.state)

        // 4th sequence segment ("zoom") on English layout with expired proof
        runExpiredSegment("zoom", "오늘 회의는 ", 4)

        assertEquals("오늘 회의는 zoom", h.editor.text)
        // Zero OS dispatches used any expired old proof ID!
        assertTrue(h.touchedProofIds.none { it in oldProofIds })
    }

    // === P1-A Test ②: Same checkpoint failed once -> re-observe / invalidate / reconnect / concurrent blocked (checkpoint_cap, 0 dispatch) ===
    @Test fun p1a_2_sameCheckpointFailedOnceBlocksReobserveInvalidateReconnectAndConcurrentClaims() = runBlocking {
        val sharedLedger = InitialProofRenewalLedger()
        val session = ControlSession().apply { start() }
        val h = Harness(ledger = sharedLedger, active = session)

        // 1st attempt at checkpoint(0, "") expires and fails during renewal capture -> claim consumed, NOT refunded
        val (obs1, vis1, steps1) = h.observeSequence("가 ")
        h.nowMs += 12_000L
        h.nextVisualFails = "display_isolated_screenshot_timeout"
        val fail1 = h.runSequence("가 ", null, obs1, vis1, steps1)
        assertFalse(fail1.success)
        assertEquals("keyboard_sequence_new_image_unavailable", fail1.summary)
        assertEquals(JsonPrimitive(1), fail1.data["initial_proof_renewal_budget_used"])
        assertEquals(JsonPrimitive(0), fail1.data["recovery_budget_total"])
        assertTrue(h.touched.isEmpty())

        // Re-observe + invalidate on same control -> MUST hit checkpoint_cap with 0 recapture and 0 dispatch
        h.nextVisualFails = null
        h.control.invalidate()
        val (obs2, vis2, steps2) = h.observeSequence("가 ")
        val capturesBefore2 = h.visualCaptures
        h.nowMs += 12_000L
        val blocked2 = h.runSequence("가 ", null, obs2, vis2, steps2)
        assertFalse(blocked2.success)
        assertEquals("initial_proof_renewal_budget_exhausted", blocked2.summary)
        assertEquals("checkpoint_cap", blocked2.data["initial_proof_renewal_budget_reason"]?.jsonPrimitive?.content)
        assertEquals(capturesBefore2, h.visualCaptures) // 0 recapture
        assertTrue(h.touched.isEmpty())

        // Same-process reconnect (brand-new GenericControl instance sharing process ledger) -> STILL blocked!
        val reconnectedControl = GenericControl(h, { h.allowed }, now = { h.nowMs }, initialProofRenewalLedger = sharedLedger)
        val (obs3, vis3, steps3) = h.observeSequence("가 ", targetControl = reconnectedControl)
        val capturesBefore3 = h.visualCaptures
        h.nowMs += 12_000L
        val blocked3 = h.runSequence("가 ", null, obs3, vis3, steps3, targetControl = reconnectedControl)
        assertFalse(blocked3.success)
        assertEquals("initial_proof_renewal_budget_exhausted", blocked3.summary)
        assertEquals("checkpoint_cap", blocked3.data["initial_proof_renewal_budget_reason"]?.jsonPrimitive?.content)
        assertEquals(capturesBefore3, h.visualCaptures)
        assertTrue(h.touched.isEmpty())

        // Concurrent ledger claims on a fresh checkpoint -> AT MOST 1 admitted!
        val concurrentLedger = InitialProofRenewalLedger()
        val goalKey = InitialProofRenewalLedger.resolveGoalEditorKey(h.capture())!!
        val results = (1..8).map {
            async(kotlinx.coroutines.Dispatchers.Default) {
                concurrentLedger.claim(goalKey, h.editor)
            }
        }.awaitAll()
        assertEquals(1, results.count { it.allowed })
        assertEquals(7, results.count { !it.allowed && it.denialReason == InitialProofRenewalDenialReason.CHECKPOINT_CAP })
    }

    // === P1-① (R4+Copilot): New session ID + new epoch + new consent + 65-goal saturation NEVER bypass or evict ===
    @Test fun p1a_9_newSessionEpochConsentAnd65GoalSaturationCannotBypassOrEvictExistingCapsOrUnknownLock() = runBlocking {
        val sharedLedger = InitialProofRenewalLedger()

        // 1) Editor A fails checkpoint renewal once under Session 1 / Consent 1
        val session1 = ControlSession().apply { start() }
        val h1 = Harness(ledger = sharedLedger, active = session1)
        val (obs1, vis1, steps1) = h1.observeSequence("가 ")
        h1.nowMs += 12_000L
        h1.nextVisualFails = "display_isolated_screenshot_timeout"
        assertFalse(h1.runSequence("가 ", null, obs1, vis1, steps1).success)
        assertEquals(1, sharedLedger.usedFor(InitialProofRenewalLedger.resolveGoalEditorKey(h1.capture())!!))

        // 2) Brand-new Session 2 (new ID + paused/resumed new epoch) + brand-new consent epoch on SAME Editor A
        val session2 = ControlSession().apply { start(); pause(); check(beginResume()); finishResume(epoch, true) }
        ImageRevocationAuthority.grantConsent()
        val h2 = Harness(ledger = sharedLedger, active = session2)
        val (obs2, vis2, steps2) = h2.observeSequence("가 ")
        val capturesBefore2 = h2.visualCaptures
        h2.nowMs += 12_000L
        val blockedNewSession = h2.runSequence("가 ", null, obs2, vis2, steps2)
        assertFalse(blockedNewSession.success)
        assertEquals("initial_proof_renewal_budget_exhausted", blockedNewSession.summary)
        assertEquals("checkpoint_cap", blockedNewSession.data["initial_proof_renewal_budget_reason"]?.jsonPrimitive?.content)
        assertEquals(capturesBefore2, h2.visualCaptures)
        assertTrue(h2.touched.isEmpty())

        // 3) Saturate ledger with 64 distinct tracked goals (including Editor A and an UNKNOWN-locked Editor B)
        val editorAKey = InitialProofRenewalLedger.resolveGoalEditorKey(h1.capture())!!
        val editorBKey = editorAKey.copy(stableEditor = "native:editor-unknown-b")
        sharedLedger.markUnknown(editorBKey)
        val editorCKey = editorAKey.copy(stableEditor = "native:editor-goalcap-c")
        for (i in 1..12) {
            val ed = h1.editor.copy(text = "a".repeat(i), selectionStart = i, selectionEnd = i)
            assertTrue(sharedLedger.claim(editorCKey, ed).allowed)
        }
        // Fill remaining slots up to MAX_TRACKED_GOALS (64)
        for (idx in 4..InitialProofRenewalLedger.MAX_TRACKED_GOALS) {
            val k = editorAKey.copy(stableEditor = "native:filler-$idx")
            assertTrue("slot $idx", sharedLedger.claim(k, h1.editor).allowed)
        }
        assertEquals(InitialProofRenewalLedger.MAX_TRACKED_GOALS, sharedLedger.trackedGoalCount())

        // 65th brand-new goal MUST fail closed (ledger_capacity_exhausted) and NEVER evict A, B, or C!
        val goal65 = editorAKey.copy(stableEditor = "native:goal-65")
        val claim65 = sharedLedger.claim(goal65, h1.editor)
        assertFalse(claim65.allowed)
        assertEquals(InitialProofRenewalDenialReason.LEDGER_CAPACITY_EXHAUSTED, claim65.denialReason)
        assertEquals(InitialProofRenewalLedger.MAX_TRACKED_GOALS, sharedLedger.trackedGoalCount())

        // 65th brand-new goal with a FRESH proof (0 renewals!) MUST ALSO fail closed before OS submission!
        val h65 = Harness(ledger = sharedLedger).apply {
            editor = editor.copy(
                nativeEditorId = "goal-65-fresh",
                resourceId = "com.android.chrome:id/url_bar_65",
            )
        }
        val (obs65, vis65, steps65) = h65.observeSequence("가 ")
        val blockedFresh65 = h65.runSequence("가 ", null, obs65, vis65, steps65)
        assertFalse(blockedFresh65.success)
        assertEquals("initial_proof_renewal_budget_exhausted", blockedFresh65.summary)
        assertEquals("ledger_capacity_exhausted", blockedFresh65.data["initial_proof_renewal_budget_reason"]?.jsonPrimitive?.content)
        assertEquals(false, blockedFresh65.data["action_attempted"]?.jsonPrimitive?.boolean)
        assertTrue(h65.touched.isEmpty())
        assertEquals(InitialProofRenewalLedger.MAX_TRACKED_GOALS, sharedLedger.trackedGoalCount())

        // Verify A (checkpoint_cap), B (unknownLocked), and C (goal_cap=12) are ALL still enforced!
        val editorAIdentity = InitialProofRenewalLedger.resolveEditorIdentity(h1.capture())!!
        val checkA = sharedLedger.claim(editorAIdentity, h1.editor)
        assertFalse(checkA.allowed)
        assertEquals(InitialProofRenewalDenialReason.CHECKPOINT_CAP, checkA.denialReason)

        assertTrue(sharedLedger.isUnknownLocked(editorBKey))
        val checkB = sharedLedger.claim(editorBKey, h1.editor)
        assertFalse(checkB.allowed)
        assertEquals(InitialProofRenewalDenialReason.UNKNOWN_OUTCOME_LOCKED, checkB.denialReason)

        val checkC = sharedLedger.claim(editorCKey, h1.editor.copy(text = "z".repeat(13), selectionStart = 13, selectionEnd = 13))
        assertFalse(checkC.allowed)
        assertEquals(InitialProofRenewalDenialReason.GOAL_CAP, checkC.denialReason)
        assertEquals(12, checkC.used)

        // Marking an unreserved 65th goal UNKNOWN must NOT grow the map past 64 and must fail-closed via overflow lock!
        sharedLedger.markUnknown(goal65)
        assertEquals(InitialProofRenewalLedger.MAX_TRACKED_GOALS, sharedLedger.trackedGoalCount())
        assertTrue(sharedLedger.isUnknownLocked(goal65))
        assertTrue(sharedLedger.isUnknownLocked(editorAKey))
        assertFalse(sharedLedger.reserveOrReject(editorAKey))
    }

    // === P1-② (R4): Anonymous editor (nativeEditorId=null, resourceId="") UNKNOWN & Throwable lock across new observe/session ===
    @Test fun p1a_12_anonymousEditorUnknownAndThrowableLockAcrossNewObserveAndNewSession() = runBlocking {
        // Case A: UNKNOWN outcome on anonymous editor -> follow-up with new observe + new session blocked (0 renewal, 0 dispatch)
        run {
            val sharedLedger = InitialProofRenewalLedger()
            val h1 = Harness(ledger = sharedLedger, active = ControlSession().apply { start() }).apply {
                editor = editor.copy(nativeEditorId = null, resourceId = "")
                forceUnknownOnPerform = true
            }
            val (obs1, vis1, steps1) = h1.observeSequence("가 ")
            val unknownRes = h1.runSequence("가 ", null, obs1, vis1, steps1)
            assertFalse(unknownRes.success)
            assertEquals(true, unknownRes.data["outcome_unknown"]?.jsonPrimitive?.boolean)
            assertEquals(1, h1.touched.size)

            val h2 = Harness(ledger = sharedLedger, active = ControlSession().apply { start() }).apply {
                editor = editor.copy(nativeEditorId = null, resourceId = "")
            }
            val (obs2, vis2, steps2) = h2.observeSequence("가 ")
            val capturesBefore2 = h2.visualCaptures
            val blockedFresh = h2.runSequence("가 ", null, obs2, vis2, steps2)
            assertFalse(blockedFresh.success)
            assertEquals("keyboard_goal_unknown_locked", blockedFresh.summary)
            assertEquals("unknown_outcome_locked", blockedFresh.data["initial_proof_renewal_budget_reason"]?.jsonPrimitive?.content)
            assertEquals(JsonPrimitive(0), blockedFresh.data["initial_proof_renewals"])
            assertEquals(false, blockedFresh.data["action_attempted"]?.jsonPrimitive?.boolean)
            assertEquals(capturesBefore2, h2.visualCaptures)
            assertTrue(h2.touched.isEmpty())

            // Expired follow-up on new session ALSO blocked with 0 recapture and 0 dispatch
            val (obs3, vis3, steps3) = h2.observeSequence("가 ")
            val capturesBefore3 = h2.visualCaptures
            h2.nowMs += 12_000L
            val blockedExpired = h2.runSequence("가 ", null, obs3, vis3, steps3)
            assertFalse(blockedExpired.success)
            assertEquals("keyboard_goal_unknown_locked", blockedExpired.summary)
            assertEquals(JsonPrimitive(0), blockedExpired.data["initial_proof_renewals"])
            assertEquals(capturesBefore3, h2.visualCaptures)
            assertTrue(h2.touched.isEmpty())
        }

        // Case B: In-flight perform() CancellationException & IllegalStateException on anonymous editor -> locked across new session
        for (throwable in listOf(
            kotlinx.coroutines.CancellationException("anon_cancelled_mid_key"),
            IllegalStateException("anon_binder_crash_mid_key"),
        )) {
            val sharedLedger = InitialProofRenewalLedger()
            val h1 = Harness(ledger = sharedLedger, active = ControlSession().apply { start() }).apply {
                editor = editor.copy(nativeEditorId = null, resourceId = "")
                onBeforePerform = { throw throwable }
            }
            val (obs1, vis1, steps1) = h1.observeSequence("가 ")
            var caught: Throwable? = null
            try {
                h1.runSequence("가 ", null, obs1, vis1, steps1)
            } catch (t: Throwable) {
                caught = t
            }
            assertTrue("expected throwable to propagate", caught != null)

            val h2 = Harness(ledger = sharedLedger, active = ControlSession().apply { start() }).apply {
                editor = editor.copy(nativeEditorId = null, resourceId = "")
            }
            val (obs2, vis2, steps2) = h2.observeSequence("가 ")
            val capturesBefore = h2.visualCaptures
            val blocked = h2.runSequence("가 ", null, obs2, vis2, steps2)
            assertFalse(blocked.success)
            assertEquals("keyboard_goal_unknown_locked", blocked.summary)
            assertEquals(JsonPrimitive(0), blocked.data["initial_proof_renewals"])
            assertEquals(capturesBefore, h2.visualCaptures)
            assertTrue(h2.touched.isEmpty())
        }

        // Case C: Anonymous UNKNOWN set stays strictly <= 64 and fails closed on 65th overflow
        run {
            val ledger = InitialProofRenewalLedger()
            for (i in 1..InitialProofRenewalLedger.MAX_TRACKED_GOALS) {
                ledger.markAnonymousUnknown(
                    InitialProofRenewalLedger.AnonymousEditorScope("app.$i", "app.$i", "android.widget.EditText"),
                )
            }
            assertEquals(InitialProofRenewalLedger.MAX_TRACKED_GOALS, ledger.trackedAnonymousUnknownCount())
            val overflowScope = InitialProofRenewalLedger.AnonymousEditorScope("app.65", "app.65", "android.widget.EditText")
            ledger.markAnonymousUnknown(overflowScope)
            assertEquals(InitialProofRenewalLedger.MAX_TRACKED_GOALS, ledger.trackedAnonymousUnknownCount())
            assertTrue(ledger.isAnonymousUnknownLocked(overflowScope))
            assertTrue(
                ledger.isAnonymousUnknownLocked(
                    InitialProofRenewalLedger.AnonymousEditorScope("app.brand.new", "app.brand.new", "android.widget.EditText"),
                ),
            )
        }
    }

    // === R4 P1 #1: Bidirectional anonymous <-> stable UNKNOWN lock without over-blocking distinct stable sibling ===
    @Test fun p1a_13_bidirectionalAnonymousAndStableUnknownTransitionBlocksBypassWithoutOverblockingSibling() = runBlocking {
        // Part A: Anonymous editor goes UNKNOWN -> next observation gains stable nativeEditorId/resourceId ->
        // MUST be blocked for BOTH fresh proof and expired proof (0 renewal, 0 OS dispatch)!
        run {
            val sharedLedger = InitialProofRenewalLedger()
            val hAnon = Harness(ledger = sharedLedger, active = ControlSession().apply { start() }).apply {
                editor = editor.copy(nativeEditorId = null, resourceId = "")
                forceUnknownOnPerform = true
            }
            val (obs1, vis1, steps1) = hAnon.observeSequence("가 ")
            val unknownRes = hAnon.runSequence("가 ", null, obs1, vis1, steps1)
            assertFalse(unknownRes.success)
            assertEquals(true, unknownRes.data["outcome_unknown"]?.jsonPrimitive?.boolean)
            assertEquals(1, hAnon.touched.size)

            // Same editor now appears with a stable nativeEditorId + resourceId and empty editor + fresh proof
            val hStableFresh = Harness(ledger = sharedLedger, active = ControlSession().apply { start() }).apply {
                editor = editor.copy(nativeEditorId = "gained-native-id", resourceId = "com.android.chrome:id/url_bar")
            }
            val (obs2, vis2, steps2) = hStableFresh.observeSequence("가 ")
            val capturesBefore2 = hStableFresh.visualCaptures
            val blockedFresh = hStableFresh.runSequence("가 ", null, obs2, vis2, steps2)
            assertFalse(blockedFresh.success)
            assertEquals("keyboard_goal_unknown_locked", blockedFresh.summary)
            assertEquals("unknown_outcome_locked", blockedFresh.data["initial_proof_renewal_budget_reason"]?.jsonPrimitive?.content)
            assertEquals(JsonPrimitive(0), blockedFresh.data["initial_proof_renewals"])
            assertEquals(false, blockedFresh.data["action_attempted"]?.jsonPrimitive?.boolean)
            assertEquals(capturesBefore2, hStableFresh.visualCaptures)
            assertTrue(hStableFresh.touched.isEmpty())

            // Same newly-stable editor with expired proof -> ALSO blocked with 0 renewal, 0 recapture, 0 OS dispatch
            val (obs3, vis3, steps3) = hStableFresh.observeSequence("가 ")
            val capturesBefore3 = hStableFresh.visualCaptures
            hStableFresh.nowMs += 12_000L
            val blockedExpired = hStableFresh.runSequence("가 ", null, obs3, vis3, steps3)
            assertFalse(blockedExpired.success)
            assertEquals("keyboard_goal_unknown_locked", blockedExpired.summary)
            assertEquals("unknown_outcome_locked", blockedExpired.data["initial_proof_renewal_budget_reason"]?.jsonPrimitive?.content)
            assertEquals(JsonPrimitive(0), blockedExpired.data["initial_proof_renewals"])
            assertEquals(capturesBefore3, hStableFresh.visualCaptures)
            assertTrue(hStableFresh.touched.isEmpty())
        }

        // Part B: Stable editor A goes UNKNOWN -> loses stable ID (becomes anonymous) -> blocked (0 dispatch),
        // while a distinct sibling editor B with a different stable ID in the same EditText class still succeeds!
        run {
            val sharedLedger = InitialProofRenewalLedger()
            val hStableA = Harness(ledger = sharedLedger, active = ControlSession().apply { start() }).apply {
                editor = editor.copy(nativeEditorId = "stable-editor-a", resourceId = "com.android.chrome:id/editor_a")
                forceUnknownOnPerform = true
            }
            val (obs1, vis1, steps1) = hStableA.observeSequence("가 ")
            val unknownRes = hStableA.runSequence("가 ", null, obs1, vis1, steps1)
            assertFalse(unknownRes.success)
            assertEquals(true, unknownRes.data["outcome_unknown"]?.jsonPrimitive?.boolean)
            assertEquals(1, hStableA.touched.size)

            // Same editor loses its stable ID (now anonymous: nativeEditorId=null, resourceId="") -> MUST be blocked!
            val hDemotedAnon = Harness(ledger = sharedLedger, active = ControlSession().apply { start() }).apply {
                editor = editor.copy(nativeEditorId = null, resourceId = "")
            }
            val (obs2, vis2, steps2) = hDemotedAnon.observeSequence("가 ")
            val blockedAnon = hDemotedAnon.runSequence("가 ", null, obs2, vis2, steps2)
            assertFalse(blockedAnon.success)
            assertEquals("keyboard_goal_unknown_locked", blockedAnon.summary)
            assertEquals("unknown_outcome_locked", blockedAnon.data["initial_proof_renewal_budget_reason"]?.jsonPrimitive?.content)
            assertEquals(false, blockedAnon.data["action_attempted"]?.jsonPrimitive?.boolean)
            assertTrue(hDemotedAnon.touched.isEmpty())

            // Distinct sibling stable editor B (same appPackage, sourcePackage, EditText className) -> NOT over-blocked!
            val hSiblingB = Harness(ledger = sharedLedger, active = ControlSession().apply { start() }).apply {
                editor = editor.copy(nativeEditorId = "stable-editor-b", resourceId = "com.android.chrome:id/editor_b")
            }
            val (obsB, visB, stepsB) = hSiblingB.observeSequence("가 ")
            val okSiblingB = hSiblingB.runSequence("가 ", null, obsB, visB, stepsB)
            assertTrue("distinct stable sibling editor must not be over-blocked: ${okSiblingB.summary}", okSiblingB.success)
            assertEquals(3, hSiblingB.touched.size)
        }
    }

    // === R4 P2 #1: Invalid requests across 64 distinct editors consume 0 ledger slots -> 65th valid request succeeds ===
    @Test fun p1a_14_invalidRequestsAcross64EditorsDoNotConsumeLedgerSlots() = runBlocking {
        val sharedLedger = InitialProofRenewalLedger()
        for (i in 1..InitialProofRenewalLedger.MAX_TRACKED_GOALS) {
            val h = Harness(ledger = sharedLedger).apply {
                editor = editor.copy(nativeEditorId = "invalid-req-editor-$i")
            }
            val (obsId, visId, steps) = h.observeSequence("가 ")
            // Missing "text" field fails pre-request validation before dispatch -> must NOT consume a slot!
            val invalidRes = h.control.visualKeySequence(buildJsonObject {
                put("session_id", h.active.id)
                put("observation_id", obsId)
                put("visual_id", visId)
                put("visual_target_confirmed", true)
                put("reuse_key_map", true)
                put("steps", steps)
            })
            assertFalse("editor $i invalid request must fail", invalidRes.success)
            assertEquals("keyboard_text_required", invalidRes.summary)
            assertTrue(h.touched.isEmpty())
        }
        assertEquals(0, sharedLedger.trackedGoalCount())

        // 65th editor with a valid fresh-proof request succeeds cleanly!
        val h65 = Harness(ledger = sharedLedger).apply {
            editor = editor.copy(nativeEditorId = "valid-editor-65")
        }
        val (obs65, vis65, steps65) = h65.observeSequence("가 ")
        val ok65 = h65.runSequence("가 ", null, obs65, vis65, steps65)
        assertTrue("65th valid editor must succeed after 64 invalid requests: ${ok65.summary}", ok65.success)
        assertEquals(1, sharedLedger.trackedGoalCount())
        assertEquals(3, h65.touched.size)
    }

    // === R4 P1 #1: Bidirectional native:X <-> resource:Y alias UNKNOWN lock without consuming 2 goal slots or blocking sibling ===
    @Test fun p1a_15_nativeAndResourceAliasTransitionBlocksUnknownBidirectionallyWithoutOverblockingSibling() = runBlocking {
        // Case A: native:X + resource:Y goes UNKNOWN -> re-observed with resource:Y only -> blocked (fresh & expired, 0 dispatch)
        run {
            val sharedLedger = InitialProofRenewalLedger()
            val hNativeAndRes = Harness(ledger = sharedLedger, active = ControlSession().apply { start() }).apply {
                editor = editor.copy(nativeEditorId = "native-x", resourceId = "com.android.chrome:id/alias_bar")
                forceUnknownOnPerform = true
            }
            val (obs1, vis1, steps1) = hNativeAndRes.observeSequence("가 ")
            val unknownRes = hNativeAndRes.runSequence("가 ", null, obs1, vis1, steps1)
            assertFalse(unknownRes.success)
            assertEquals(true, unknownRes.data["outcome_unknown"]?.jsonPrimitive?.boolean)
            assertEquals(1, sharedLedger.trackedGoalCount()) // single goal slot!
            assertEquals(1, sharedLedger.trackedUnknownAliasCount())

            // Re-observed with resource:Y only (nativeEditorId disappears)
            val hResOnly = Harness(ledger = sharedLedger, active = ControlSession().apply { start() }).apply {
                editor = editor.copy(nativeEditorId = null, resourceId = "com.android.chrome:id/alias_bar")
            }
            val (obs2, vis2, steps2) = hResOnly.observeSequence("가 ")
            val blockedFresh = hResOnly.runSequence("가 ", null, obs2, vis2, steps2)
            assertFalse(blockedFresh.success)
            assertEquals("keyboard_goal_unknown_locked", blockedFresh.summary)
            assertEquals("unknown_outcome_locked", blockedFresh.data["initial_proof_renewal_budget_reason"]?.jsonPrimitive?.content)
            assertEquals(false, blockedFresh.data["action_attempted"]?.jsonPrimitive?.boolean)
            assertTrue(hResOnly.touched.isEmpty())

            val (obs3, vis3, steps3) = hResOnly.observeSequence("가 ")
            val capturesBefore3 = hResOnly.visualCaptures
            hResOnly.nowMs += 12_000L
            val blockedExpired = hResOnly.runSequence("가 ", null, obs3, vis3, steps3)
            assertFalse(blockedExpired.success)
            assertEquals("keyboard_goal_unknown_locked", blockedExpired.summary)
            assertEquals(capturesBefore3, hResOnly.visualCaptures)
            assertTrue(hResOnly.touched.isEmpty())

            // Distinct sibling editor (native:B + resource:B) is NOT blocked!
            val hSibling = Harness(ledger = sharedLedger, active = ControlSession().apply { start() }).apply {
                editor = editor.copy(nativeEditorId = "native-b", resourceId = "com.android.chrome:id/other_bar")
            }
            val (obsB, visB, stepsB) = hSibling.observeSequence("가 ")
            val okSibling = hSibling.runSequence("가 ", null, obsB, visB, stepsB)
            assertTrue("distinct sibling must succeed: ${okSibling.summary}", okSibling.success)
            assertEquals(3, hSibling.touched.size)
        }

        // Case B: resource:Y only goes UNKNOWN -> re-observed with native:X + resource:Y -> blocked (fresh & expired, 0 dispatch)
        run {
            val sharedLedger = InitialProofRenewalLedger()
            val hResOnly = Harness(ledger = sharedLedger, active = ControlSession().apply { start() }).apply {
                editor = editor.copy(nativeEditorId = null, resourceId = "com.android.chrome:id/alias_bar_2")
                forceUnknownOnPerform = true
            }
            val (obs1, vis1, steps1) = hResOnly.observeSequence("가 ")
            val unknownRes = hResOnly.runSequence("가 ", null, obs1, vis1, steps1)
            assertFalse(unknownRes.success)
            assertEquals(true, unknownRes.data["outcome_unknown"]?.jsonPrimitive?.boolean)

            val hNativeAndRes = Harness(ledger = sharedLedger, active = ControlSession().apply { start() }).apply {
                editor = editor.copy(nativeEditorId = "native-x-2", resourceId = "com.android.chrome:id/alias_bar_2")
            }
            val (obs2, vis2, steps2) = hNativeAndRes.observeSequence("가 ")
            val blockedFresh = hNativeAndRes.runSequence("가 ", null, obs2, vis2, steps2)
            assertFalse(blockedFresh.success)
            assertEquals("keyboard_goal_unknown_locked", blockedFresh.summary)
            assertEquals("unknown_outcome_locked", blockedFresh.data["initial_proof_renewal_budget_reason"]?.jsonPrimitive?.content)
            assertTrue(hNativeAndRes.touched.isEmpty())

            val (obs3, vis3, steps3) = hNativeAndRes.observeSequence("가 ")
            val capturesBefore3 = hNativeAndRes.visualCaptures
            hNativeAndRes.nowMs += 12_000L
            val blockedExpired = hNativeAndRes.runSequence("가 ", null, obs3, vis3, steps3)
            assertFalse(blockedExpired.success)
            assertEquals("keyboard_goal_unknown_locked", blockedExpired.summary)
            assertEquals(capturesBefore3, hNativeAndRes.visualCaptures)
            assertTrue(hNativeAndRes.touched.isEmpty())
        }

        // Case C (R4 P1 #1): native:X + DUPLICATE resource:Y goes UNKNOWN -> next observation drops native:X
        // AND resource:Y becomes unique -> MUST still be blocked (0 renewal, 0 dispatch), while sibling resource:B succeeds!
        run {
            val sharedLedger = InitialProofRenewalLedger()
            val duplicateSibling = ControlNode(
                id = 2, text = "", resourceId = "com.android.chrome:id/dup_alias_bar",
                className = "android.widget.EditText", editable = true, focused = false, focusable = true,
                enabled = true, empty = true, sourceWindowId = 10, sourcePackage = "com.android.chrome",
            )
            val hDup = Harness(ledger = sharedLedger, active = ControlSession().apply { start() }).apply {
                editor = editor.copy(nativeEditorId = "native-dup-x", resourceId = "com.android.chrome:id/dup_alias_bar")
                extraNodes = listOf(duplicateSibling)
                forceUnknownOnPerform = true
            }
            val (obs1, vis1, steps1) = hDup.observeSequence("가 ")
            val unknownRes = hDup.runSequence("가 ", null, obs1, vis1, steps1)
            assertFalse(unknownRes.success)
            assertEquals(true, unknownRes.data["outcome_unknown"]?.jsonPrimitive?.boolean)
            assertEquals(1, sharedLedger.trackedUnknownAliasCount())

            // Next observation: nativeEditorId disappears AND duplicate sibling is gone (resource:Y is now unique)
            val hUniqueRes = Harness(ledger = sharedLedger, active = ControlSession().apply { start() }).apply {
                editor = editor.copy(nativeEditorId = null, resourceId = "com.android.chrome:id/dup_alias_bar")
                extraNodes = emptyList()
            }
            val (obs2, vis2, steps2) = hUniqueRes.observeSequence("가 ")
            val blockedFresh = hUniqueRes.runSequence("가 ", null, obs2, vis2, steps2)
            assertFalse(blockedFresh.success)
            assertEquals("keyboard_goal_unknown_locked", blockedFresh.summary)
            assertEquals("unknown_outcome_locked", blockedFresh.data["initial_proof_renewal_budget_reason"]?.jsonPrimitive?.content)
            assertEquals(false, blockedFresh.data["action_attempted"]?.jsonPrimitive?.boolean)
            assertTrue(hUniqueRes.touched.isEmpty())

            // Distinct sibling with different resourceId (resource:other_bar) is unaffected!
            val hOtherSibling = Harness(ledger = sharedLedger, active = ControlSession().apply { start() }).apply {
                editor = editor.copy(nativeEditorId = null, resourceId = "com.android.chrome:id/other_bar_c")
            }
            val (obsB, visB, stepsB) = hOtherSibling.observeSequence("가 ")
            val okSibling = hOtherSibling.runSequence("가 ", null, obsB, visB, stepsB)
            assertTrue("distinct resourceId sibling must succeed: ${okSibling.summary}", okSibling.success)
            assertEquals(3, hOtherSibling.touched.size)
        }
    }

    // === R4 P1 #2: External visual_key_sequence attaches PreTouchBoundaryGuard -> consent revocation blocks dispatchGesture ===
    @Test fun p1a_16_externalVisualKeySequenceEnforcesPreTouchBoundaryGuardOnConsentRevocationRightBeforeDispatch() = runBlocking {
        ImageRevocationAuthority.grantConsent()
        try {
            val h = Harness()
            var boundaryPresent = false
            var dispatchGestureCalls = 0
            var gateRefusal: String? = null
            val gatedPort = object : ControlPort by h {
                override suspend fun perform(frame: ControlFrame, input: JsonObject, node: ControlNode?): ControlEffect {
                    val boundary = GestureDispatchGate.resolveBoundaryRefusal(kotlinx.coroutines.currentCoroutineContext())
                    boundaryPresent = boundary != null
                    var refused: String? = null
                    val admitted = GestureDispatchGate.guardAndDispatch(
                        session = { h.active },
                        expectedEpoch = h.active.epoch,
                        active = { true },
                        boundaryRefusal = boundary,
                        policyRefusal = {
                            // Session stays ACTIVE and proof TTL is valid; ONLY image consent is revoked right before dispatch!
                            ImageRevocationAuthority.revokeConsent()
                            null
                        },
                        proof = frame.visual,
                        nowMs = { h.nowMs },
                        onRefused = { refused = it },
                        onMarkDispatch = {},
                        onDispatch = { dispatchGestureCalls++ },
                    )
                    gateRefusal = refused
                    return if (admitted) {
                        h.perform(frame, input, node)
                    } else {
                        ControlEffect(attempted = false, acknowledged = false, reason = refused ?: "refused")
                    }
                }
            }
            val ctrl = GenericControl(gatedPort, { h.allowed }, now = { h.nowMs })
            val obs = ctrl.observe(includeImage = true, imageScope = "keyboard", keyboardSequenceLabels = listOf("ㄱ", "ㅏ", "Space"))
            val obsId = obs.data["observation_id"]!!.jsonPrimitive.content
            val visId = obs.data["visual"]!!.jsonObject["visual_id"]!!.jsonPrimitive.content
            val nodesByKey = obs.data["nodes"]!!.jsonArray.map { it.jsonObject }.associateBy { it["keyboard_key"]!!.jsonPrimitive.content }
            val steps = JsonArray(listOf("ㄱ", "ㅏ", "Space").map { label ->
                val n = nodesByKey.getValue(label)
                val b = KeyboardImageFallbackPolicy.bounds(n["bounds"]!!.jsonPrimitive.content)!!
                buildJsonObject {
                    put("label", label)
                    put("node_id", n["node_id"]!!.jsonPrimitive.int)
                    put("image_rect", JsonArray(listOf(b.left, b.top, b.right, b.bottom).map(::JsonPrimitive)))
                }
            })
            val res = ctrl.visualKeySequence(buildJsonObject {
                put("session_id", h.active.id)
                put("observation_id", obsId)
                put("visual_id", visId)
                put("visual_target_confirmed", true)
                put("text", "가 ")
                put("steps", steps)
            })
            assertTrue("external visual_key_sequence must attach PreTouchBoundaryGuard", boundaryPresent)
            assertFalse(res.success)
            assertEquals("screen_share_revoked", gateRefusal)
            assertEquals(0, dispatchGestureCalls)
            assertEquals(false, res.data["action_attempted"]?.jsonPrimitive?.boolean)
            assertTrue(h.touched.isEmpty())
        } finally {
            ImageRevocationAuthority.grantConsent()
        }
        Unit
    }

    // === R4 P2 #1: Expired proof with invalid steps count across 64 editors consumes 0 ledger slots -> 65th valid renewal succeeds ===
    @Test fun p1a_17_expiredProofWithInvalidStepsAcross64EditorsConsumesZeroLedgerSlots() = runBlocking {
        val sharedLedger = InitialProofRenewalLedger()
        for (i in 1..InitialProofRenewalLedger.MAX_TRACKED_GOALS) {
            val h = Harness(ledger = sharedLedger).apply {
                editor = editor.copy(nativeEditorId = "expired-bad-steps-$i")
            }
            val (obsId, visId, steps) = h.observeSequence("가 ")
            val capturesBefore = h.visualCaptures
            h.nowMs += 12_000L
            // Mismatched steps count (1 step for 3-key "가 ") MUST be rejected BEFORE ledger claim()!
            val badSteps = JsonArray(listOf(steps[0]))
            val badRes = h.runSequence("가 ", null, obsId, visId, badSteps)
            assertFalse("editor $i mismatched steps must fail", badRes.success)
            assertEquals("keyboard_sequence_limit", badRes.summary)
            assertEquals(capturesBefore, h.visualCaptures)
            assertTrue(h.touched.isEmpty())
        }
        assertEquals(0, sharedLedger.trackedGoalCount())

        // 65th editor with expired proof + valid steps renews and completes cleanly!
        val h65 = Harness(ledger = sharedLedger).apply {
            editor = editor.copy(nativeEditorId = "expired-valid-65")
        }
        val (obs65, vis65, steps65) = h65.observeSequence("가 ")
        h65.nowMs += 12_000L
        val ok65 = h65.runSequence("가 ", null, obs65, vis65, steps65)
        assertTrue("65th valid expired renewal must succeed: ${ok65.summary}", ok65.success)
        assertEquals(JsonPrimitive(1), ok65.data["initial_proof_renewals"])
        assertEquals(1, sharedLedger.trackedGoalCount())
        assertEquals(3, h65.touched.size)
    }

    // === Non-reuse (reuse_key_map=false) UNKNOWN still locks reuse_key_map=true renewals AND preserves
    //     replay/nonempty/10s-TTL/consent-revocation invariants while allowing a freshly confirmed empty-editor sequence ===
    @Test fun p1a_18_nonReuseUnknownLocksReuseRenewalsWhileAllowingFreshExternalNonReuseSequence() = runBlocking {
        ImageRevocationAuthority.grantConsent()
        try {
            val sharedLedger = InitialProofRenewalLedger()
            val h1 = Harness(ledger = sharedLedger).apply { forceUnknownOnPerform = true }
            val (obs1, vis1, steps1) = h1.observeSequence("가 ")
            val nonReuseUnknown = h1.control.visualKeySequence(buildJsonObject {
                put("session_id", h1.active.id)
                put("observation_id", obs1)
                put("visual_id", vis1)
                put("visual_target_confirmed", true)
                put("text", "가 ")
                put("steps", steps1)
            })
            assertFalse(nonReuseUnknown.success)
            assertEquals(true, nonReuseUnknown.data["outcome_unknown"]?.jsonPrimitive?.boolean)
            assertEquals(1, h1.touched.size)

            // 1) Replay of the exact same (obs1, vis1, steps1) right after UNKNOWN -> MUST fail with 0 OS dispatch!
            h1.forceUnknownOnPerform = false
            val replayedSameObs = h1.control.visualKeySequence(buildJsonObject {
                put("session_id", h1.active.id)
                put("observation_id", obs1)
                put("visual_id", vis1)
                put("visual_target_confirmed", true)
                put("text", "가 ")
                put("steps", steps1)
            })
            assertFalse(replayedSameObs.success)
            assertEquals("observation_required", replayedSameObs.summary)
            assertEquals(false, replayedSameObs.data["action_attempted"]?.jsonPrimitive?.boolean)
            assertEquals(1, h1.touched.size)

            // 2) Non-empty editor residual text ("ㄱ", caret 1..1) after UNKNOWN -> BOTH expected_prefix=null
            //    and expected_prefix="ㄱ" MUST fail closed with 0 OS dispatch on reuse_key_map=false!
            val hNonEmpty = Harness(ledger = sharedLedger).apply {
                editor = editor.copy(text = "ㄱ", selectionStart = 1, selectionEnd = 1)
            }
            val (obsNonEmpty1, visNonEmpty1, stepsNonEmpty1) = hNonEmpty.observeSequence("가 ")
            val blockedNoPrefix = hNonEmpty.control.visualKeySequence(buildJsonObject {
                put("session_id", hNonEmpty.active.id)
                put("observation_id", obsNonEmpty1)
                put("visual_id", visNonEmpty1)
                put("visual_target_confirmed", true)
                put("text", "가 ")
                put("steps", stepsNonEmpty1)
            })
            assertFalse(blockedNoPrefix.success)
            assertEquals("keyboard_empty_editor_required", blockedNoPrefix.summary)
            assertEquals(false, blockedNoPrefix.data["action_attempted"]?.jsonPrimitive?.boolean)
            assertTrue(hNonEmpty.touched.isEmpty())

            val (obsNonEmpty2, visNonEmpty2, stepsNonEmpty2) = hNonEmpty.observeSequence("가 ")
            val blockedWithPrefix = hNonEmpty.control.visualKeySequence(buildJsonObject {
                put("session_id", hNonEmpty.active.id)
                put("observation_id", obsNonEmpty2)
                put("visual_id", visNonEmpty2)
                put("visual_target_confirmed", true)
                put("expected_prefix", "ㄱ")
                put("text", "가 ")
                put("steps", stepsNonEmpty2)
            })
            assertFalse(blockedWithPrefix.success)
            assertEquals("keyboard_sequence_prefix_unverified", blockedWithPrefix.summary)
            assertEquals(false, blockedWithPrefix.data["action_attempted"]?.jsonPrimitive?.boolean)
            assertTrue(hNonEmpty.touched.isEmpty())

            // 3) 10s TTL expiry on empty editor (reuse_key_map=false) -> keyboard_visual_proof_unavailable, 0 renewal, 0 dispatch!
            val hExpired = Harness(ledger = sharedLedger)
            val (obsExp, visExp, stepsExp) = hExpired.observeSequence("가 ")
            val capturesBeforeExp = hExpired.visualCaptures
            hExpired.nowMs += 12_000L
            val blockedExpiredNonReuse = hExpired.control.visualKeySequence(buildJsonObject {
                put("session_id", hExpired.active.id)
                put("observation_id", obsExp)
                put("visual_id", visExp)
                put("visual_target_confirmed", true)
                put("text", "가 ")
                put("steps", stepsExp)
            })
            assertFalse(blockedExpiredNonReuse.success)
            assertEquals("keyboard_visual_proof_unavailable", blockedExpiredNonReuse.summary)
            assertEquals(JsonPrimitive(0), blockedExpiredNonReuse.data["initial_proof_renewals"])
            assertEquals(false, blockedExpiredNonReuse.data["action_attempted"]?.jsonPrimitive?.boolean)
            assertEquals(capturesBeforeExp, hExpired.visualCaptures)
            assertTrue(hExpired.touched.isEmpty())

            // 4) Image consent revocation on empty editor (reuse_key_map=false) -> refused with 0 OS dispatch!
            val hRevoked = Harness(ledger = sharedLedger)
            val (obsRev, visRev, stepsRev) = hRevoked.observeSequence("가 ")
            ImageRevocationAuthority.revokeConsent()
            val blockedRevokedNonReuse = hRevoked.control.visualKeySequence(buildJsonObject {
                put("session_id", hRevoked.active.id)
                put("observation_id", obsRev)
                put("visual_id", visRev)
                put("visual_target_confirmed", true)
                put("text", "가 ")
                put("steps", stepsRev)
            })
            assertFalse(blockedRevokedNonReuse.success)
            assertEquals("keyboard_visual_proof_unavailable", blockedRevokedNonReuse.summary)
            assertEquals(false, blockedRevokedNonReuse.data["action_attempted"]?.jsonPrimitive?.boolean)
            assertTrue(hRevoked.touched.isEmpty())
            ImageRevocationAuthority.grantConsent()

            // 5a) Subsequent reuse_key_map=true request (expired OR fresh) MUST stay locked with 0 renewal, 0 dispatch!
            val hReuse = Harness(ledger = sharedLedger)
            val (obs2, vis2, steps2) = hReuse.observeSequence("가 ")
            val capturesBefore2 = hReuse.visualCaptures
            hReuse.nowMs += 12_000L
            val blockedReuseExpired = hReuse.runSequence("가 ", null, obs2, vis2, steps2)
            assertFalse(blockedReuseExpired.success)
            assertEquals("keyboard_goal_unknown_locked", blockedReuseExpired.summary)
            assertEquals("unknown_outcome_locked", blockedReuseExpired.data["initial_proof_renewal_budget_reason"]?.jsonPrimitive?.content)
            assertEquals(capturesBefore2, hReuse.visualCaptures)
            assertTrue(hReuse.touched.isEmpty())

            val (obs3, vis3, steps3) = hReuse.observeSequence("가 ")
            val blockedReuseFresh = hReuse.runSequence("가 ", null, obs3, vis3, steps3)
            assertFalse(blockedReuseFresh.success)
            assertEquals("keyboard_goal_unknown_locked", blockedReuseFresh.summary)
            assertTrue(hReuse.touched.isEmpty())

            // 5b) Freshly re-observed, externally confirmed empty-editor non-reuse (reuse_key_map=false) sequence succeeds!
            val hNonReuse = Harness(ledger = sharedLedger)
            val (obs4, vis4, steps4) = hNonReuse.observeSequence("가 ")
            val okNonReuse = hNonReuse.control.visualKeySequence(buildJsonObject {
                put("session_id", hNonReuse.active.id)
                put("observation_id", obs4)
                put("visual_id", vis4)
                put("visual_target_confirmed", true)
                put("text", "가 ")
                put("steps", steps4)
            })
            assertTrue("fresh external non-reuse sequence must succeed: ${okNonReuse.summary}", okNonReuse.success)
            assertEquals(3, hNonReuse.touched.size)
        } finally {
            ImageRevocationAuthority.grantConsent()
        }
        Unit
    }

    // === Part A Test 1: Bidirectional alias shares budget, checkpoint_cap, confirmedKeyOrdinal, and persists binding on cap denial ===
    @Test fun p1a_19_bidirectionalAliasSharesBudgetCheckpointOrdinalAndPersistsBindingOnCapDenial() = runBlocking {
        val sharedLedger = InitialProofRenewalLedger()

        // 1) resource:Y claims once on expired proof (capture fails -> 0 refund, used=1, trackedGoalCount=1)
        val hRes = Harness(ledger = sharedLedger).apply {
            editor = editor.copy(nativeEditorId = null, resourceId = "com.android.chrome:id/shared_bar")
        }
        val (obs1, vis1, steps1) = hRes.observeSequence("가 ")
        hRes.nowMs += 12_000L
        hRes.nextVisualFails = "display_isolated_screenshot_timeout"
        assertFalse(hRes.runSequence("가 ", null, obs1, vis1, steps1).success)
        assertEquals(1, sharedLedger.trackedGoalCount())

        // 2) Same window native:X + unique resource:Y on same checkpoint -> CHECKPOINT_CAP (2nd claim blocked, 1 slot),
        //    AND alias binding native:X <-> resource:Y MUST persist despite CHECKPOINT_CAP denial!
        val hBoth = Harness(ledger = sharedLedger).apply {
            editor = editor.copy(nativeEditorId = "native-shared-x", resourceId = "com.android.chrome:id/shared_bar")
        }
        val (obs2, vis2, steps2) = hBoth.observeSequence("가 ")
        val capturesBefore2 = hBoth.visualCaptures
        hBoth.nowMs += 12_000L
        val blockedAlias = hBoth.runSequence("가 ", null, obs2, vis2, steps2)
        assertFalse(blockedAlias.success)
        assertEquals("initial_proof_renewal_budget_exhausted", blockedAlias.summary)
        assertEquals("checkpoint_cap", blockedAlias.data["initial_proof_renewal_budget_reason"]?.jsonPrimitive?.content)
        assertEquals(JsonPrimitive(1), blockedAlias.data["initial_proof_renewal_budget_used"])
        assertEquals(capturesBefore2, hBoth.visualCaptures)
        assertEquals(1, sharedLedger.trackedGoalCount())

        // 3) Next, native:X ALONE (resourceId="") MUST reuse the already-persisted canonical GoalState (still 1 slot, still CHECKPOINT_CAP)!
        val hNativeOnly = Harness(ledger = sharedLedger).apply {
            editor = editor.copy(nativeEditorId = "native-shared-x", resourceId = "")
        }
        val (obs3, vis3, steps3) = hNativeOnly.observeSequence("가 ")
        val capturesBefore3 = hNativeOnly.visualCaptures
        hNativeOnly.nowMs += 12_000L
        val blockedNativeOnly = hNativeOnly.runSequence("가 ", null, obs3, vis3, steps3)
        assertFalse(blockedNativeOnly.success)
        assertEquals("checkpoint_cap", blockedNativeOnly.data["initial_proof_renewal_budget_reason"]?.jsonPrimitive?.content)
        assertEquals(JsonPrimitive(1), blockedNativeOnly.data["initial_proof_renewal_budget_used"])
        assertEquals(capturesBefore3, hNativeOnly.visualCaptures)
        assertEquals(1, sharedLedger.trackedGoalCount())

        // 4) Alternating native:X + unique resource:Y and resource:Y across 12 total renewals on the SAME empty
        //    editor text ("") proves confirmedKeyOrdinal is shared across both aliases (otherwise cycle 2 with
        //    identical empty editor text would fail CHECKPOINT_CAP) AND total renewals share one N=12 cap!
        val hCycle = Harness(ledger = sharedLedger).apply {
            editor = editor.copy(nativeEditorId = "native-cycle-x", resourceId = "com.android.chrome:id/cycle_bar")
        }
        for (i in 1..12) {
            // Reset editor to empty ("") while alternating between native+resource and resource-only on same window.
            // Without shared confirmedKeyOrdinal progression, reusing "" on the other alias would trip CHECKPOINT_CAP!
            hCycle.editor = hCycle.editor.copy(
                text = "",
                selectionStart = 0,
                selectionEnd = 0,
                nativeEditorId = if (i % 2 == 1) "native-cycle-x" else null,
                resourceId = "com.android.chrome:id/cycle_bar",
            )
            val (o, v, s) = hCycle.observeSequence("가 ")
            hCycle.nowMs += 12_000L
            val res = hCycle.runSequence("가 ", null, o, v, s)
            assertTrue("cycle $i failed: ${res.summary}", res.success)
            assertEquals(JsonPrimitive(i), res.data["initial_proof_renewal_budget_used"])
        }
        // Only 2 total tracked goals in ledger (shared_bar + cycle_bar), never duplicated!
        assertEquals(2, sharedLedger.trackedGoalCount())

        // 13th renewal (as resource:Y alone) MUST hit GOAL_CAP = 12!
        hCycle.editor = hCycle.editor.copy(
            text = "",
            selectionStart = 0,
            selectionEnd = 0,
            nativeEditorId = null,
            resourceId = "com.android.chrome:id/cycle_bar",
        )
        val (o13, v13, s13) = hCycle.observeSequence("가 ")
        val capturesBefore13 = hCycle.visualCaptures
        hCycle.nowMs += 12_000L
        val blocked13 = hCycle.runSequence("가 ", null, o13, v13, s13)
        assertFalse(blocked13.success)
        assertEquals("initial_proof_renewal_budget_exhausted", blocked13.summary)
        assertEquals("goal_cap", blocked13.data["initial_proof_renewal_budget_reason"]?.jsonPrimitive?.content)
        assertEquals(JsonPrimitive(12), blocked13.data["initial_proof_renewal_budget_used"])
        assertEquals(capturesBefore13, hCycle.visualCaptures)
    }

    // === Part A Test 2: Cross-window alias binding rejected with EDITOR_IDENTITY_CONFLICT ===
    @Test fun p1a_20_crossWindowAliasBindingRejectedWithEditorIdentityConflict() = runBlocking {
        val sharedLedger = InitialProofRenewalLedger()

        // Window A (windowId=10): resource:Y claims once
        val hWinA = Harness(ledger = sharedLedger).apply {
            windowId = 10
            editor = editor.copy(nativeEditorId = null, resourceId = "com.android.chrome:id/cross_win_bar")
        }
        val (obsA, visA, stepsA) = hWinA.observeSequence("가 ")
        hWinA.nowMs += 12_000L
        assertTrue(hWinA.runSequence("가 ", null, obsA, visA, stepsA).success)
        assertEquals(1, sharedLedger.trackedGoalCount())

        // Window B (windowId=20): native:X + unique resource:Y attempts renewal -> MUST fail with EDITOR_IDENTITY_CONFLICT!
        val hWinB = Harness(ledger = sharedLedger).apply {
            windowId = 20
            editor = editor.copy(nativeEditorId = "native-win-b", resourceId = "com.android.chrome:id/cross_win_bar")
        }
        val (obsB, visB, stepsB) = hWinB.observeSequence("가 ")
        val capturesBeforeB = hWinB.visualCaptures
        hWinB.nowMs += 12_000L
        val conflictExpired = hWinB.runSequence("가 ", null, obsB, visB, stepsB)
        assertFalse(conflictExpired.success)
        assertEquals("editor_identity_conflict", conflictExpired.summary)
        assertEquals("editor_identity_conflict", conflictExpired.data["initial_proof_renewal_budget_reason"]?.jsonPrimitive?.content)
        assertEquals(capturesBeforeB, hWinB.visualCaptures)
        assertTrue(hWinB.touched.isEmpty())

        // Fresh proof on Window B ALSO rejected at reserveOrReject with EDITOR_IDENTITY_CONFLICT (0 dispatch)!
        val (obsB2, visB2, stepsB2) = hWinB.observeSequence("가 ")
        val conflictFresh = hWinB.runSequence("가 ", null, obsB2, visB2, stepsB2)
        assertFalse(conflictFresh.success)
        assertEquals("editor_identity_conflict", conflictFresh.summary)
        assertEquals("editor_identity_conflict", conflictFresh.data["initial_proof_renewal_budget_reason"]?.jsonPrimitive?.content)
        assertTrue(hWinB.touched.isEmpty())
    }

    // === Part A Test 3: Distinct states / boundNative / boundResource conflicts fail closed with EDITOR_IDENTITY_CONFLICT ===
    @Test fun p1a_21_distinctStateAndBindingConflictsFailClosed() = runBlocking {
        // Case A: Separate native:X state AND separate resource:Y state exist -> native:X + unique resource:Y MUST NOT merge!
        run {
            val sharedLedger = InitialProofRenewalLedger()
            val hNative = Harness(ledger = sharedLedger).apply {
                editor = editor.copy(nativeEditorId = "native-sep-x", resourceId = "")
            }
            val (o1, v1, s1) = hNative.observeSequence("가 ")
            assertTrue(hNative.runSequence("가 ", null, o1, v1, s1).success)

            val hRes = Harness(ledger = sharedLedger).apply {
                editor = editor.copy(nativeEditorId = null, resourceId = "com.android.chrome:id/sep_y")
            }
            val (o2, v2, s2) = hRes.observeSequence("가 ")
            assertTrue(hRes.runSequence("가 ", null, o2, v2, s2).success)
            assertEquals(2, sharedLedger.trackedGoalCount())

            val hCombined = Harness(ledger = sharedLedger).apply {
                editor = editor.copy(nativeEditorId = "native-sep-x", resourceId = "com.android.chrome:id/sep_y")
            }
            val (o3, v3, s3) = hCombined.observeSequence("가 ")
            val capturesBefore = hCombined.visualCaptures
            hCombined.nowMs += 12_000L
            val conflict = hCombined.runSequence("가 ", null, o3, v3, s3)
            assertFalse(conflict.success)
            assertEquals("editor_identity_conflict", conflict.summary)
            assertEquals("editor_identity_conflict", conflict.data["initial_proof_renewal_budget_reason"]?.jsonPrimitive?.content)
            assertEquals(capturesBefore, hCombined.visualCaptures)
            assertTrue(hCombined.touched.isEmpty())
            assertEquals(2, sharedLedger.trackedGoalCount())
        }

        // Case B: native:X1 + unique resource:Y bound -> native:X2 + unique resource:Y MUST conflict!
        // Case C: native:X1 + unique resource:Y bound -> native:X1 + unique resource:Z MUST conflict!
        run {
            val sharedLedger = InitialProofRenewalLedger()
            val hBound = Harness(ledger = sharedLedger).apply {
                editor = editor.copy(nativeEditorId = "native-x1", resourceId = "com.android.chrome:id/bound_y")
            }
            val (o1, v1, s1) = hBound.observeSequence("가 ")
            assertTrue(hBound.runSequence("가 ", null, o1, v1, s1).success)
            assertEquals(1, sharedLedger.trackedGoalCount())

            // Case B: different native key with same resource:Y
            val hOtherNative = Harness(ledger = sharedLedger).apply {
                editor = editor.copy(nativeEditorId = "native-x2", resourceId = "com.android.chrome:id/bound_y")
            }
            val (o2, v2, s2) = hOtherNative.observeSequence("가 ")
            val conflictB = hOtherNative.runSequence("가 ", null, o2, v2, s2)
            assertFalse(conflictB.success)
            assertEquals("editor_identity_conflict", conflictB.summary)
            assertTrue(hOtherNative.touched.isEmpty())

            // Case C: same native:X1 with different resource:Z
            val hOtherRes = Harness(ledger = sharedLedger).apply {
                editor = editor.copy(nativeEditorId = "native-x1", resourceId = "com.android.chrome:id/bound_z")
            }
            val (o3, v3, s3) = hOtherRes.observeSequence("가 ")
            val conflictC = hOtherRes.runSequence("가 ", null, o3, v3, s3)
            assertFalse(conflictC.success)
            assertEquals("editor_identity_conflict", conflictC.summary)
            assertTrue(hOtherRes.touched.isEmpty())
        }
    }

    // === Part A Test 4: Duplicate resourceId isolation & ambiguity bypass fail-closed ===
    @Test fun p1a_22_duplicateResourceIsolationAndAmbiguityBypassFailClosed() = runBlocking {
        // Case A: resource:Y previously claimed -> native:X + DUPLICATE resource:Y -> EDITOR_IDENTITY_CONFLICT (no bypass!)
        run {
            val sharedLedger = InitialProofRenewalLedger()
            val hRes = Harness(ledger = sharedLedger).apply {
                editor = editor.copy(nativeEditorId = null, resourceId = "com.android.chrome:id/dup_bypass_y")
            }
            val (o1, v1, s1) = hRes.observeSequence("가 ")
            hRes.nowMs += 12_000L
            assertTrue(hRes.runSequence("가 ", null, o1, v1, s1).success)

            val dupSibling = ControlNode(
                id = 2, text = "", resourceId = "com.android.chrome:id/dup_bypass_y",
                className = "android.widget.EditText", editable = true, focused = false, focusable = true,
                enabled = true, empty = true, sourceWindowId = 10, sourcePackage = "com.android.chrome",
            )
            val hBypass = Harness(ledger = sharedLedger).apply {
                editor = editor.copy(nativeEditorId = "native-bypass-x", resourceId = "com.android.chrome:id/dup_bypass_y")
                extraNodes = listOf(dupSibling)
            }
            val (o2, v2, s2) = hBypass.observeSequence("가 ")
            hBypass.nowMs += 12_000L
            val conflict = hBypass.runSequence("가 ", null, o2, v2, s2)
            assertFalse(conflict.success)
            assertEquals("editor_identity_conflict", conflict.summary)
            assertTrue(hBypass.touched.isEmpty())
        }

        // Case B: native:X1 + dup resource:Y and native:X2 + dup resource:Y run independently (0 mis-merge),
        //         then resource:Y alone AND new native:X3 + unique resource:Y BOTH fail with EDITOR_IDENTITY_CONFLICT!
        run {
            val sharedLedger = InitialProofRenewalLedger()
            val dupSibling = ControlNode(
                id = 2, text = "", resourceId = "com.android.chrome:id/shared_dup_y",
                className = "android.widget.EditText", editable = true, focused = false, focusable = true,
                enabled = true, empty = true, sourceWindowId = 10, sourcePackage = "com.android.chrome",
            )
            val hX1 = Harness(ledger = sharedLedger).apply {
                editor = editor.copy(nativeEditorId = "native-dup-x1", resourceId = "com.android.chrome:id/shared_dup_y")
                extraNodes = listOf(dupSibling)
            }
            val (o1, v1, s1) = hX1.observeSequence("가 ")
            hX1.nowMs += 12_000L
            assertTrue(hX1.runSequence("가 ", null, o1, v1, s1).success)

            val hX2 = Harness(ledger = sharedLedger).apply {
                editor = editor.copy(nativeEditorId = "native-dup-x2", resourceId = "com.android.chrome:id/shared_dup_y")
                extraNodes = listOf(dupSibling)
            }
            val (o2, v2, s2) = hX2.observeSequence("가 ")
            hX2.nowMs += 12_000L
            assertTrue(hX2.runSequence("가 ", null, o2, v2, s2).success)
            assertEquals(2, sharedLedger.trackedGoalCount()) // independent states, 0 mis-merge!

            // Later resource:Y alone -> EDITOR_IDENTITY_CONFLICT
            val hResAlone = Harness(ledger = sharedLedger).apply {
                editor = editor.copy(nativeEditorId = null, resourceId = "com.android.chrome:id/shared_dup_y")
            }
            val (o3, v3, s3) = hResAlone.observeSequence("가 ")
            val conflictAlone = hResAlone.runSequence("가 ", null, o3, v3, s3)
            assertFalse(conflictAlone.success)
            assertEquals("editor_identity_conflict", conflictAlone.summary)
            assertTrue(hResAlone.touched.isEmpty())

            // Later brand-new native:X3 + unique resource:Y -> EDITOR_IDENTITY_CONFLICT
            val hX3 = Harness(ledger = sharedLedger).apply {
                editor = editor.copy(nativeEditorId = "native-dup-x3", resourceId = "com.android.chrome:id/shared_dup_y")
            }
            val (o4, v4, s4) = hX3.observeSequence("가 ")
            val conflictX3 = hX3.runSequence("가 ", null, o4, v4, s4)
            assertFalse(conflictX3.success)
            assertEquals("editor_identity_conflict", conflictX3.summary)
            assertTrue(hX3.touched.isEmpty())
        }

        // Case C: Anonymous frame (nativeEditorId=null) with duplicate resource:Y records ambiguity!
        run {
            val sharedLedger = InitialProofRenewalLedger()
            val dupKey = InitialProofRenewalLedger.GoalEditorKey(
                "com.android.chrome", "com.android.chrome",
                "resource:com.android.chrome:id/anon_dup_y", "android.widget.EditText",
            )
            val dupSibling = ControlNode(
                id = 2, text = "", resourceId = "com.android.chrome:id/anon_dup_y",
                className = "android.widget.EditText", editable = true, focused = false, focusable = true,
                enabled = true, empty = true, sourceWindowId = 10, sourcePackage = "com.android.chrome",
            )
            val hAnonDup = Harness(ledger = sharedLedger).apply {
                editor = editor.copy(nativeEditorId = null, resourceId = "com.android.chrome:id/anon_dup_y")
                extraNodes = listOf(dupSibling)
            }
            val (o1, v1, s1) = hAnonDup.observeSequence("가 ")
            hAnonDup.nowMs += 12_000L
            val anonRes = hAnonDup.runSequence("가 ", null, o1, v1, s1)
            assertFalse(anonRes.success)
            assertEquals("editor_identity_conflict", anonRes.summary)
            assertTrue("anonymous duplicate resourceId must be recorded as ambiguous", sharedLedger.isResourceKeyAmbiguous(dupKey))

            // Later resource:Y alone -> EDITOR_IDENTITY_CONFLICT!
            val hLater = Harness(ledger = sharedLedger).apply {
                editor = editor.copy(nativeEditorId = null, resourceId = "com.android.chrome:id/anon_dup_y")
            }
            val (o2, v2, s2) = hLater.observeSequence("가 ")
            val blockedLater = hLater.runSequence("가 ", null, o2, v2, s2)
            assertFalse(blockedLater.success)
            assertEquals("editor_identity_conflict", blockedLater.summary)
            assertTrue(hLater.touched.isEmpty())
        }
    }

    // === Part A Test 5: Concurrent claim(native:X, uniqueAlias=resource:Y) vs claim(resource:Y) admits exactly 1 ===
    @Test fun p1a_23_concurrentAliasClaimsAdmitExactlyOne() = runBlocking {
        for (round in 1..8) {
            val ledger = InitialProofRenewalLedger()
            val anon = InitialProofRenewalLedger.AnonymousEditorScope(
                "com.android.chrome", "com.android.chrome", "android.widget.EditText",
            )
            val nativeKey = InitialProofRenewalLedger.GoalEditorKey(
                "com.android.chrome", "com.android.chrome", "native:race-$round", "android.widget.EditText",
            )
            val resKey = InitialProofRenewalLedger.GoalEditorKey(
                "com.android.chrome", "com.android.chrome", "resource:com.android.chrome:id/race_$round", "android.widget.EditText",
            )
            val descBoth = InitialProofRenewalLedger.EditorIdentityDescriptor(nativeKey, resKey, null, anon, windowId = 10)
            val descRes = InitialProofRenewalLedger.EditorIdentityDescriptor(resKey, null, null, anon, windowId = 10)
            val editorNode = ControlNode(
                id = 1, text = "", resourceId = "com.android.chrome:id/race_$round",
                className = "android.widget.EditText", editable = true, focused = true, focusable = true,
                enabled = true, empty = true, selectionStart = 0, selectionEnd = 0,
                sourceWindowId = 10, sourcePackage = "com.android.chrome", nativeEditorId = "race-$round",
            )
            val claims = listOf(
                async(kotlinx.coroutines.Dispatchers.Default) { ledger.claim(descBoth, editorNode) },
                async(kotlinx.coroutines.Dispatchers.Default) { ledger.claim(descRes, editorNode) },
            ).awaitAll()
            assertEquals("round $round must admit exactly 1", 1, claims.count { it.allowed })
            assertEquals(
                "round $round second caller must hit CHECKPOINT_CAP",
                1,
                claims.count { !it.allowed && it.denialReason == InitialProofRenewalDenialReason.CHECKPOINT_CAP },
            )
            assertEquals("round $round must consume only 1 slot", 1, ledger.trackedGoalCount())
        }
    }

    // === Part B Test 6 (P2): Expired proof pre-validation rejects invalid requests BEFORE claim() (0 slot, 0 capture, 0 cache clear) ===
    @Test fun p1a_24_p2ExpiredProofPreValidationRejectsInvalidRequestsBeforeLedgerClaim() = runBlocking {
        val sharedLedger = InitialProofRenewalLedger()

        // 1) Correct step count, wrong first label -> keyboard_sequence_literal_only BEFORE claim
        run {
            val h = Harness(ledger = sharedLedger).apply { editor = editor.copy(nativeEditorId = "p2-bad-label") }
            val (obsId, visId, steps) = h.observeSequence("가 ")
            val capturesBefore = h.visualCaptures
            h.nowMs += 12_000L
            val badFirst = buildJsonObject {
                put("label", "ㄴ") // expected "ㄱ"
                put("node_id", steps[0].jsonObject["node_id"]!!)
                put("image_rect", steps[0].jsonObject["image_rect"]!!)
            }
            val badSteps = JsonArray(listOf(badFirst, steps[1], steps[2]))
            val res = h.runSequence("가 ", null, obsId, visId, badSteps)
            assertFalse(res.success)
            assertEquals("keyboard_sequence_literal_only", res.summary)
            assertEquals(capturesBefore, h.visualCaptures)
            assertEquals(0, sharedLedger.trackedGoalCount())
        }

        // 2) Wrong JSON type ("steps": "bad" and "layout_witness_labels": "bad") -> rejected BEFORE claim
        run {
            val h = Harness(ledger = sharedLedger).apply { editor = editor.copy(nativeEditorId = "p2-bad-type") }
            val (obsId, visId, _) = h.observeSequence("가 ")
            val capturesBefore = h.visualCaptures
            h.nowMs += 12_000L
            val resBadSteps = h.control.visualKeySequence(buildJsonObject {
                put("session_id", h.active.id)
                put("observation_id", obsId)
                put("visual_id", visId)
                put("visual_target_confirmed", true)
                put("text", "가 ")
                put("reuse_key_map", true)
                put("steps", "bad")
            })
            assertFalse(resBadSteps.success)
            assertEquals("keyboard_sequence_step_invalid", resBadSteps.summary)
            assertEquals(capturesBefore, h.visualCaptures)
            assertEquals(0, sharedLedger.trackedGoalCount())

            val (obs2, vis2, steps2) = h.observeSequence("가 ")
            val capturesBefore2 = h.visualCaptures
            h.nowMs += 12_000L
            val resBadWitness = h.control.visualKeySequence(buildJsonObject {
                put("session_id", h.active.id)
                put("observation_id", obs2)
                put("visual_id", vis2)
                put("visual_target_confirmed", true)
                put("text", "가 ")
                put("reuse_key_map", true)
                put("steps", steps2)
                put("layout_witness_labels", "bad")
            })
            assertFalse(resBadWitness.success)
            assertEquals("keyboard_sequence_layout_witness_mismatch", resBadWitness.summary)
            assertEquals(capturesBefore2, h.visualCaptures)
            assertEquals(0, sharedLedger.trackedGoalCount())
        }

        // 3) Out-of-frame / inverted image_rect AND out-of-node image_rect -> deterministic geometry failure BEFORE claim
        run {
            val h = Harness(ledger = sharedLedger).apply { editor = editor.copy(nativeEditorId = "p2-bad-geom") }
            val (obs1, vis1, steps1) = h.observeSequence("가 ")
            val capturesBefore1 = h.visualCaptures
            h.nowMs += 12_000L
            val invertedStep = buildJsonObject {
                put("label", steps1[0].jsonObject["label"]!!)
                put("node_id", steps1[0].jsonObject["node_id"]!!)
                put("image_rect", JsonArray(listOf(50, 50, 10, 10).map(::JsonPrimitive))) // inverted -> outside frame
            }
            val resOutsideFrame = h.runSequence("가 ", null, obs1, vis1, JsonArray(listOf(invertedStep, steps1[1], steps1[2])))
            assertFalse(resOutsideFrame.success)
            assertEquals("keyboard_sequence_pixels_unverified", resOutsideFrame.summary)
            assertEquals("image_rect_outside_frame", resOutsideFrame.data["pixel_failure_stage"]?.jsonPrimitive?.content)
            assertEquals(JsonPrimitive(1), resOutsideFrame.data["pixel_failure_key"])
            assertEquals(capturesBefore1, h.visualCaptures)
            assertEquals(0, sharedLedger.trackedGoalCount())

            val (obs2, vis2, steps2) = h.observeSequence("가 ")
            val capturesBefore2 = h.visualCaptures
            h.nowMs += 12_000L
            val outsideNodeStep = buildJsonObject {
                put("label", steps2[0].jsonObject["label"]!!)
                put("node_id", steps2[0].jsonObject["node_id"]!!)
                put("image_rect", JsonArray(listOf(1000, 10, 1020, 30).map(::JsonPrimitive))) // valid in frame, outside key node
            }
            val resOutsideNode = h.runSequence("가 ", null, obs2, vis2, JsonArray(listOf(outsideNodeStep, steps2[1], steps2[2])))
            assertFalse(resOutsideNode.success)
            assertEquals("keyboard_sequence_pixels_unverified", resOutsideNode.summary)
            assertEquals("image_rect_outside_node", resOutsideNode.data["pixel_failure_stage"]?.jsonPrimitive?.content)
            assertEquals(JsonPrimitive(1), resOutsideNode.data["pixel_failure_key"])
            assertEquals(capturesBefore2, h.visualCaptures)
            assertEquals(0, sharedLedger.trackedGoalCount())
        }

        // 4) Non-empty editor (expected_prefix=null) AND sensitive input -> rejected BEFORE claim
        run {
            val hNonEmpty = Harness(ledger = sharedLedger).apply {
                editor = editor.copy(nativeEditorId = "p2-nonempty", text = "기존", selectionStart = 2, selectionEnd = 2)
            }
            val (o1, v1, s1) = hNonEmpty.observeSequence("가 ")
            val capBefore1 = hNonEmpty.visualCaptures
            hNonEmpty.nowMs += 12_000L
            val resNonEmpty = hNonEmpty.runSequence("가 ", null, o1, v1, s1)
            assertFalse(resNonEmpty.success)
            assertEquals("keyboard_empty_editor_required", resNonEmpty.summary)
            assertEquals(capBefore1, hNonEmpty.visualCaptures)
            assertEquals(0, sharedLedger.trackedGoalCount())

            // Sensitive prefix + text exceeding 2000 chars rejected before claim
            val hSens = Harness(ledger = sharedLedger).apply {
                editor = editor.copy(nativeEditorId = "p2-sensitive")
            }
            val (o2, v2, s2) = hSens.observeSequence("가 ")
            val capBefore2 = hSens.visualCaptures
            hSens.nowMs += 12_000L
            // Valid literal but empty text -> keyboard_text_required / sensitive check via plan
            val resEmptyText = hSens.control.visualKeySequence(buildJsonObject {
                put("session_id", hSens.active.id)
                put("observation_id", o2)
                put("visual_id", v2)
                put("visual_target_confirmed", true)
                put("reuse_key_map", true)
                put("steps", s2)
            })
            assertFalse(resEmptyText.success)
            assertEquals("keyboard_text_required", resEmptyText.summary)
            assertEquals(capBefore2, hSens.visualCaptures)
            assertEquals(0, sharedLedger.trackedGoalCount())
        }

        // 5) Key-map miss (steps=null) on expired proof rejects BEFORE claim AND VisualKeyMapCache.peek does NOT clear existing cache!
        run {
            val hMap = Harness(ledger = sharedLedger).apply { editor = editor.copy(nativeEditorId = "p2-keymap-miss") }
            val (o1, v1, _) = hMap.observeSequence("가 ")
            val capBefore = hMap.visualCaptures
            hMap.nowMs += 12_000L
            val resMiss = hMap.control.visualKeySequence(buildJsonObject {
                put("session_id", hMap.active.id)
                put("observation_id", o1)
                put("visual_id", v1)
                put("visual_target_confirmed", true)
                put("text", "가 ")
                put("reuse_key_map", true)
            })
            assertFalse(resMiss.success)
            assertEquals("keyboard_sequence_key_map_miss", resMiss.summary)
            assertEquals(capBefore, hMap.visualCaptures)
            assertEquals(0, sharedLedger.trackedGoalCount())

            // Direct pure read-only check on VisualKeyMapCache.peek: owner mismatch never clears cached entries!
            val cache = VisualKeyMapCache()
            val ime = ControlKeyboard(20, "com.samsung.android.honeyboard", "com.samsung.android.honeyboard/.Ime", true, true)
            val ownerA = VisualKeyMapCache.Owner("s1", 1L, 1L, 1L, "wc", ime, "native:a", "EditText")
            val ownerB = VisualKeyMapCache.Owner("s1", 1L, 1L, 1L, "wc", ime, "native:b", "EditText")
            val layout = VisualKeyMapCache.Layout("fp", TapBounds(0, 0, 1200, 150), "0 0 1200 150", 0, 1200, 150)
            val entry = VisualKeyMapCache.Entry(TapBounds(5, 45, 40, 75), TapBounds(5, 45, 40, 75), false)
            cache.remember(ownerA, layout, "ㄱ", entry)
            assertNull(cache.peek(ownerB, layout, "ㄱ")) // miss on other owner
            assertEquals(entry, cache.peek(ownerA, layout, "ㄱ")) // ownerA entry still intact!
        }

        // 6) Valid expired-proof request passing all pre-validations whose real capture fails DOES charge 1 (0 refund)!
        run {
            val hValid = Harness(ledger = sharedLedger).apply { editor = editor.copy(nativeEditorId = "p2-valid-fail-capture") }
            val (o1, v1, s1) = hValid.observeSequence("가 ")
            hValid.nowMs += 12_000L
            hValid.nextVisualFails = "display_isolated_screenshot_timeout"
            val failedCapture = hValid.runSequence("가 ", null, o1, v1, s1)
            assertFalse(failedCapture.success)
            assertEquals("keyboard_sequence_new_image_unavailable", failedCapture.summary)
            assertEquals(JsonPrimitive(1), failedCapture.data["initial_proof_renewals"])
            assertEquals(JsonPrimitive(1), failedCapture.data["initial_proof_renewal_budget_used"])
            assertEquals(1, sharedLedger.trackedGoalCount())
        }
    }

    // === Matrix Test 1 (Invariants 2 & 4): X+Y -> X+Z -> Z alone & X2+dup Z -> X2 alone blocked; X1+Y -> X2+Y -> X2 alone blocked; healthy states survive ===
    @Test fun p1a_25_quarantineTransitiveAndSoloKeyBypassBlockedWhileHealthyStateSurvives() = runBlocking {
        // Part A: X+Y -> X+Z -> Z alone -> X2+dup Z -> X2 alone all blocked, while healthy X+Y still works!
        run {
            val sharedLedger = InitialProofRenewalLedger()
            val hXY = Harness(ledger = sharedLedger).apply {
                editor = editor.copy(nativeEditorId = "mat-x", resourceId = "com.android.chrome:id/mat_y")
            }
            val (o1, v1, s1) = hXY.observeSequence("가 ")
            hXY.nowMs += 12_000L
            assertTrue(hXY.runSequence("가 ", null, o1, v1, s1).success)
            assertEquals(1, sharedLedger.trackedGoalCount())

            // X + Z conflicts with bound X+Y -> quarantines Z (and records Z ambiguous), leaves X+Y healthy
            val hXZ = Harness(ledger = sharedLedger).apply {
                editor = editor.copy(nativeEditorId = "mat-x", resourceId = "com.android.chrome:id/mat_z")
            }
            val (o2, v2, s2) = hXZ.observeSequence("가 ")
            val resXZ = hXZ.runSequence("가 ", null, o2, v2, s2)
            assertFalse(resXZ.success)
            assertEquals("editor_identity_conflict", resXZ.summary)
            assertTrue(hXZ.touched.isEmpty())

            // Z alone MUST fail closed (quarantined)
            val hZ = Harness(ledger = sharedLedger).apply {
                editor = editor.copy(nativeEditorId = null, resourceId = "com.android.chrome:id/mat_z")
            }
            val (o3, v3, s3) = hZ.observeSequence("가 ")
            val resZ = hZ.runSequence("가 ", null, o3, v3, s3)
            assertFalse(resZ.success)
            assertEquals("editor_identity_conflict", resZ.summary)
            assertTrue(hZ.touched.isEmpty())

            // X2 + dup Z hits quarantined Z -> transitively quarantines unbound X2 in the same lock!
            val dupZ = ControlNode(
                id = 2, text = "", resourceId = "com.android.chrome:id/mat_z",
                className = "android.widget.EditText", editable = true, focused = false, focusable = true,
                enabled = true, empty = true, sourceWindowId = 10, sourcePackage = "com.android.chrome",
            )
            val hX2DupZ = Harness(ledger = sharedLedger).apply {
                editor = editor.copy(nativeEditorId = "mat-x2", resourceId = "com.android.chrome:id/mat_z")
                extraNodes = listOf(dupZ)
            }
            val (o4, v4, s4) = hX2DupZ.observeSequence("가 ")
            val resX2DupZ = hX2DupZ.runSequence("가 ", null, o4, v4, s4)
            assertFalse(resX2DupZ.success)
            assertEquals("editor_identity_conflict", resX2DupZ.summary)
            assertTrue(hX2DupZ.touched.isEmpty())

            // X2 alone MUST ALSO be permanently blocked (transitively quarantined!)
            val hX2 = Harness(ledger = sharedLedger).apply {
                editor = editor.copy(nativeEditorId = "mat-x2", resourceId = "")
            }
            val (o5, v5, s5) = hX2.observeSequence("가 ")
            val resX2 = hX2.runSequence("가 ", null, o5, v5, s5)
            assertFalse(resX2.success)
            assertEquals("editor_identity_conflict", resX2.summary)
            assertTrue(hX2.touched.isEmpty())

            // Meanwhile healthy X+Y continues cleanly on its next checkpoint!
            hXY.editor = hXY.editor.copy(text = "", selectionStart = 0, selectionEnd = 0)
            val (o6, v6, s6) = hXY.observeSequence("가 ")
            hXY.nowMs += 12_000L
            val okXY = hXY.runSequence("가 ", null, o6, v6, s6)
            assertTrue("healthy X+Y must survive single new-key conflicts: ${okXY.summary}", okXY.success)
            assertEquals(JsonPrimitive(2), okXY.data["initial_proof_renewal_budget_used"])
        }

        // Part B: X1+Y -> X2+Y -> X2 alone blocked, while healthy X1+Y still works!
        run {
            val sharedLedger = InitialProofRenewalLedger()
            val hX1Y = Harness(ledger = sharedLedger).apply {
                editor = editor.copy(nativeEditorId = "mat-x1", resourceId = "com.android.chrome:id/mat_y2")
            }
            val (o1, v1, s1) = hX1Y.observeSequence("가 ")
            hX1Y.nowMs += 12_000L
            assertTrue(hX1Y.runSequence("가 ", null, o1, v1, s1).success)

            val hX2Y = Harness(ledger = sharedLedger).apply {
                editor = editor.copy(nativeEditorId = "mat-x2b", resourceId = "com.android.chrome:id/mat_y2")
            }
            val (o2, v2, s2) = hX2Y.observeSequence("가 ")
            val resX2Y = hX2Y.runSequence("가 ", null, o2, v2, s2)
            assertFalse(resX2Y.success)
            assertEquals("editor_identity_conflict", resX2Y.summary)
            assertTrue(hX2Y.touched.isEmpty())

            val hX2Alone = Harness(ledger = sharedLedger).apply {
                editor = editor.copy(nativeEditorId = "mat-x2b", resourceId = "")
            }
            val (o3, v3, s3) = hX2Alone.observeSequence("가 ")
            val resX2Alone = hX2Alone.runSequence("가 ", null, o3, v3, s3)
            assertFalse(resX2Alone.success)
            assertEquals("editor_identity_conflict", resX2Alone.summary)
            assertTrue(hX2Alone.touched.isEmpty())

            // Healthy X1+Y still works!
            hX1Y.editor = hX1Y.editor.copy(text = "", selectionStart = 0, selectionEnd = 0)
            val (o4, v4, s4) = hX1Y.observeSequence("가 ")
            hX1Y.nowMs += 12_000L
            val okX1Y = hX1Y.runSequence("가 ", null, o4, v4, s4)
            assertTrue("healthy X1+Y must survive X2+Y conflict: ${okX1Y.summary}", okX1Y.success)
            assertEquals(JsonPrimitive(2), okX1Y.data["initial_proof_renewal_budget_used"])
        }
    }

    // === Matrix Test 2 (Invariant 2): 2-state conflict (X alone + Y alone -> X+Y) quarantines ALL bound keys of BOTH states ===
    @Test fun p1a_26_twoStateConflictQuarantinesAllBoundKeysOfBothStates() = runBlocking {
        val sharedLedger = InitialProofRenewalLedger()
        val hX = Harness(ledger = sharedLedger).apply {
            editor = editor.copy(nativeEditorId = "two-x", resourceId = "")
        }
        val (o1, v1, s1) = hX.observeSequence("가 ")
        assertTrue(hX.runSequence("가 ", null, o1, v1, s1).success)

        val hY = Harness(ledger = sharedLedger).apply {
            editor = editor.copy(nativeEditorId = null, resourceId = "com.android.chrome:id/two_y")
        }
        val (o2, v2, s2) = hY.observeSequence("가 ")
        assertTrue(hY.runSequence("가 ", null, o2, v2, s2).success)
        assertEquals(2, sharedLedger.trackedGoalCount())

        // Combining two separately tracked states -> 2-state conflict quarantines BOTH states + ALL bound keys!
        val hBoth = Harness(ledger = sharedLedger).apply {
            editor = editor.copy(nativeEditorId = "two-x", resourceId = "com.android.chrome:id/two_y")
        }
        val (o3, v3, s3) = hBoth.observeSequence("가 ")
        val conflict = hBoth.runSequence("가 ", null, o3, v3, s3)
        assertFalse(conflict.success)
        assertEquals("editor_identity_conflict", conflict.summary)
        assertTrue(hBoth.touched.isEmpty())

        // Both X alone AND Y alone MUST now be quarantined and blocked (0 dispatch)!
        val hXAfter = Harness(ledger = sharedLedger).apply {
            editor = editor.copy(nativeEditorId = "two-x", resourceId = "")
        }
        val (o4, v4, s4) = hXAfter.observeSequence("가 ")
        val blockedX = hXAfter.runSequence("가 ", null, o4, v4, s4)
        assertFalse(blockedX.success)
        assertEquals("editor_identity_conflict", blockedX.summary)
        assertTrue(hXAfter.touched.isEmpty())

        val hYAfter = Harness(ledger = sharedLedger).apply {
            editor = editor.copy(nativeEditorId = null, resourceId = "com.android.chrome:id/two_y")
        }
        val (o5, v5, s5) = hYAfter.observeSequence("가 ")
        val blockedY = hYAfter.runSequence("가 ", null, o5, v5, s5)
        assertFalse(blockedY.success)
        assertEquals("editor_identity_conflict", blockedY.summary)
        assertTrue(hYAfter.touched.isEmpty())
    }

    // === Matrix Test 3 (Invariant 3): X1+Y UNKNOWN -> X2+Y returns UNKNOWN_OUTCOME_LOCKED AND quarantines/locks X2 -> X2 alone blocked ===
    @Test fun p1a_27_unknownScopeQuarantinesAndLocksConflictingNewKeySimultaneously() = runBlocking {
        val sharedLedger = InitialProofRenewalLedger()
        val hX1Y = Harness(ledger = sharedLedger).apply {
            editor = editor.copy(nativeEditorId = "unk-x1", resourceId = "com.android.chrome:id/unk_y")
            forceUnknownOnPerform = true
        }
        val (o1, v1, s1) = hX1Y.observeSequence("가 ")
        val unkRes = hX1Y.runSequence("가 ", null, o1, v1, s1)
        assertFalse(unkRes.success)
        assertEquals(true, unkRes.data["outcome_unknown"]?.jsonPrimitive?.boolean)
        assertEquals(1, hX1Y.touched.size)

        // X2+Y arrives on UNKNOWN-locked Y -> MUST return UNKNOWN_OUTCOME_LOCKED AND lock/quarantine X2!
        val hX2Y = Harness(ledger = sharedLedger).apply {
            editor = editor.copy(nativeEditorId = "unk-x2", resourceId = "com.android.chrome:id/unk_y")
        }
        val (o2, v2, s2) = hX2Y.observeSequence("가 ")
        val capturesBefore2 = hX2Y.visualCaptures
        hX2Y.nowMs += 12_000L
        val blockedX2Y = hX2Y.runSequence("가 ", null, o2, v2, s2)
        assertFalse(blockedX2Y.success)
        assertEquals("keyboard_goal_unknown_locked", blockedX2Y.summary)
        assertEquals("unknown_outcome_locked", blockedX2Y.data["initial_proof_renewal_budget_reason"]?.jsonPrimitive?.content)
        assertEquals(capturesBefore2, hX2Y.visualCaptures)
        assertTrue(hX2Y.touched.isEmpty())

        // Subsequent X2 ALONE (fresh & expired) MUST be blocked (0 renewal, 0 dispatch)!
        val hX2Alone = Harness(ledger = sharedLedger).apply {
            editor = editor.copy(nativeEditorId = "unk-x2", resourceId = "")
        }
        val (o3, v3, s3) = hX2Alone.observeSequence("가 ")
        val blockedX2Fresh = hX2Alone.runSequence("가 ", null, o3, v3, s3)
        assertFalse(blockedX2Fresh.success)
        assertEquals("keyboard_goal_unknown_locked", blockedX2Fresh.summary)
        assertEquals("unknown_outcome_locked", blockedX2Fresh.data["initial_proof_renewal_budget_reason"]?.jsonPrimitive?.content)
        assertTrue(hX2Alone.touched.isEmpty())

        val (o4, v4, s4) = hX2Alone.observeSequence("가 ")
        val capturesBefore4 = hX2Alone.visualCaptures
        hX2Alone.nowMs += 12_000L
        val blockedX2Expired = hX2Alone.runSequence("가 ", null, o4, v4, s4)
        assertFalse(blockedX2Expired.success)
        assertEquals("keyboard_goal_unknown_locked", blockedX2Expired.summary)
        assertEquals(capturesBefore4, hX2Alone.visualCaptures)
        assertTrue(hX2Alone.touched.isEmpty())
    }

    // === Matrix Test 4 (Invariant 4): Window A/B/A (10->20->10) & same-window bounds/windowContext/configurationRevision replacement ===
    @Test fun p1a_28_windowAbaAndSameWindowEditorReplacementEnforceContinuityWithoutOrdinalPollution() = runBlocking {
        // Part A: Window A -> Window B -> Window A (10 -> 20 -> 10) breaks continuity permanently,
        //         preserves used & checkpoints, and prevents ordinal pollution on a stale handle!
        run {
            val ledger = InitialProofRenewalLedger()
            val hA = Harness(ledger = ledger).apply {
                windowId = 10
                editor = editor.copy(nativeEditorId = "aba-x", resourceId = "com.android.chrome:id/aba_y")
            }
            val frameA = hA.capture()
            val editorA = checkNotNull(frameA.inputTarget)
            val idA = InitialProofRenewalLedger.resolveEditorIdentity(frameA)!!
            val claimA = ledger.claim(idA, editorA)
            assertTrue(claimA.allowed)
            assertEquals(1, claimA.used)
            val staleHandle = checkNotNull(claimA.handle)

            // Same key appears in Window B (windowId = 20) -> BOTH claim and reserveOrReject fail closed!
            val hB = Harness(ledger = ledger).apply {
                windowId = 20
                editor = editor.copy(nativeEditorId = "aba-x", resourceId = "com.android.chrome:id/aba_y")
            }
            val frameB = hB.capture()
            val editorB = checkNotNull(frameB.inputTarget)
            val idB = InitialProofRenewalLedger.resolveEditorIdentity(frameB)!!
            val claimB = ledger.claim(idB, editorB)
            assertFalse(claimB.allowed)
            assertEquals(InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT, claimB.denialReason)
            assertEquals(1, claimB.used) // existing used preserved!

            val reserveB = ledger.reserveOrReject(idB)
            assertFalse(reserveB.allowed)
            assertEquals(InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT, reserveB.denialReason)

            // Returning to Window A (windowId = 10) after continuity broke MUST STILL fail closed!
            val claimAReturn = ledger.claim(idA, editorA)
            assertFalse(claimAReturn.allowed)
            assertEquals(InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT, claimAReturn.denialReason)
            assertEquals(1, claimAReturn.used)

            val reserveAReturn = ledger.reserveOrReject(idA)
            assertFalse(reserveAReturn.allowed)
            assertEquals(InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT, reserveAReturn.denialReason)

            // Stale handle MUST NOT advance confirmedKeyOrdinal once continuityBroken is set!
            val ordinalBefore = staleHandle.state.confirmedKeyOrdinal
            ledger.recordConfirmedProgress(staleHandle, 5)
            assertEquals(ordinalBefore, staleHandle.state.confirmedKeyOrdinal)

            // Existing UNKNOWN lock on broken-continuity state still takes highest precedence!
            ledger.markUnknown(idA, staleHandle)
            val claimAfterUnk = ledger.claim(idA, editorA)
            assertFalse(claimAfterUnk.allowed)
            assertEquals(InitialProofRenewalDenialReason.UNKNOWN_OUTCOME_LOCKED, claimAfterUnk.denialReason)
        }

        // Part B: Same windowId=10 editor replacement via bounds / windowContext / configurationRevision change
        val replacements = listOf<Pair<String, Harness.() -> Unit>>(
            "bounds_changed" to { editor = editor.copy(bounds = "10 20 500 120") },
            "window_context_changed" to { windowContext = "replaced-window-context" },
            "configuration_revision_changed" to { configurationRevision = 2L },
        )
        for ((name, mutate) in replacements) {
            val sharedLedger = InitialProofRenewalLedger()
            val h1 = Harness(ledger = sharedLedger).apply {
                windowId = 10
                editor = editor.copy(
                    nativeEditorId = "rep-$name",
                    resourceId = "com.android.chrome:id/rep_$name",
                    bounds = "0 0 400 80",
                )
            }
            val (o1, v1, s1) = h1.observeSequence("가 ")
            h1.nowMs += 12_000L
            assertTrue("initial $name must succeed", h1.runSequence("가 ", null, o1, v1, s1).success)

            val h2 = Harness(ledger = sharedLedger).apply {
                windowId = 10
                editor = editor.copy(
                    nativeEditorId = "rep-$name",
                    resourceId = "com.android.chrome:id/rep_$name",
                    bounds = "0 0 400 80",
                )
                mutate()
            }
            // Fresh proof (reserveOrReject) -> EDITOR_IDENTITY_CONFLICT, 0 dispatch
            val (o2, v2, s2) = h2.observeSequence("가 ")
            val resFresh = h2.runSequence("가 ", null, o2, v2, s2)
            assertFalse("fresh $name must fail", resFresh.success)
            assertEquals("editor_identity_conflict", resFresh.summary)
            assertTrue(h2.touched.isEmpty())

            // Expired proof (claim) -> EDITOR_IDENTITY_CONFLICT, 0 capture, 0 dispatch
            val (o3, v3, s3) = h2.observeSequence("가 ")
            val capBefore = h2.visualCaptures
            h2.nowMs += 12_000L
            val resExpired = h2.runSequence("가 ", null, o3, v3, s3)
            assertFalse("expired $name must fail", resExpired.success)
            assertEquals("editor_identity_conflict", resExpired.summary)
            assertEquals(capBefore, h2.visualCaptures)
            assertTrue(h2.touched.isEmpty())
        }
    }

    // === Matrix Test 5 (Invariants 3 & 5): Duplicate resourceId + native=null fresh/expired symmetry & pure-anonymous overflow gate ===
    @Test fun p1a_29_duplicateResourceAnonymousFreshAndExpiredSymmetricAndPureAnonymousOverflowGate() = runBlocking {
        // Part A: Duplicate resourceId + nativeEditorId == null (reuseMaps=true): BOTH fresh AND expired fail closed with 0 OS dispatch!
        run {
            val sharedLedger = InitialProofRenewalLedger()
            val dupSibling = ControlNode(
                id = 2, text = "", resourceId = "com.android.chrome:id/sym_dup",
                className = "android.widget.EditText", editable = true, focused = false, focusable = true,
                enabled = true, empty = true, sourceWindowId = 10, sourcePackage = "com.android.chrome",
            )
            val h = Harness(ledger = sharedLedger).apply {
                editor = editor.copy(nativeEditorId = null, resourceId = "com.android.chrome:id/sym_dup")
                extraNodes = listOf(dupSibling)
            }
            // Fresh proof -> EDITOR_IDENTITY_CONFLICT (0 OS dispatch)
            val (oFresh, vFresh, sFresh) = h.observeSequence("가 ")
            val resFresh = h.runSequence("가 ", null, oFresh, vFresh, sFresh)
            assertFalse(resFresh.success)
            assertEquals("editor_identity_conflict", resFresh.summary)
            assertEquals("editor_identity_conflict", resFresh.data["initial_proof_renewal_budget_reason"]?.jsonPrimitive?.content)
            assertEquals(false, resFresh.data["action_attempted"]?.jsonPrimitive?.boolean)
            assertTrue(h.touched.isEmpty())

            // Expired proof -> EDITOR_IDENTITY_CONFLICT (0 recapture, 0 OS dispatch)
            val (oExp, vExp, sExp) = h.observeSequence("가 ")
            val capBefore = h.visualCaptures
            h.nowMs += 12_000L
            val resExp = h.runSequence("가 ", null, oExp, vExp, sExp)
            assertFalse(resExp.success)
            assertEquals("editor_identity_conflict", resExp.summary)
            assertEquals("editor_identity_conflict", resExp.data["initial_proof_renewal_budget_reason"]?.jsonPrimitive?.content)
            assertEquals(capBefore, h.visualCaptures)
            assertTrue(h.touched.isEmpty())
        }

        // Part B: Pure anonymous (native=null, resourceId="") fresh-proof succeeds normally,
        //         and fails closed on ambiguousResourceOverflow OR quarantineOverflow!
        run {
            val normalLedger = InitialProofRenewalLedger()
            val hOk = Harness(ledger = normalLedger).apply {
                editor = editor.copy(nativeEditorId = null, resourceId = "")
            }
            val (oOk, vOk, sOk) = hOk.observeSequence("가 ")
            val resOk = hOk.runSequence("가 ", null, oOk, vOk, sOk)
            assertTrue("pure anonymous normal fresh-proof must succeed: ${resOk.summary}", resOk.success)
            assertEquals(3, hOk.touched.size)

            // Trip ambiguousResourceOverflow with maxTrackedGoals = 2
            val ambOverflowLedger = InitialProofRenewalLedger(maxTrackedGoals = 2)
            val anonScope = InitialProofRenewalLedger.AnonymousEditorScope(
                "com.android.chrome", "com.android.chrome", "android.widget.EditText",
            )
            for (i in 1..3) {
                val dupKey = InitialProofRenewalLedger.GoalEditorKey(
                    "com.android.chrome", "com.android.chrome", "resource:com.android.chrome:id/ov_$i", "android.widget.EditText",
                )
                ambOverflowLedger.recordObservedAmbiguity(
                    InitialProofRenewalLedger.EditorIdentityDescriptor(null, null, dupKey, anonScope, windowId = 10),
                )
            }
            val hAmbBlocked = Harness(ledger = ambOverflowLedger).apply {
                editor = editor.copy(nativeEditorId = null, resourceId = "")
            }
            val (oAmb, vAmb, sAmb) = hAmbBlocked.observeSequence("가 ")
            val resAmb = hAmbBlocked.runSequence("가 ", null, oAmb, vAmb, sAmb)
            assertFalse(resAmb.success)
            assertEquals("editor_identity_conflict", resAmb.summary)
            assertEquals("editor_identity_conflict", resAmb.data["initial_proof_renewal_budget_reason"]?.jsonPrimitive?.content)
            assertTrue(hAmbBlocked.touched.isEmpty())

            // Trip quarantineOverflow with maxTrackedGoals = 2
            val quarOverflowLedger = InitialProofRenewalLedger(maxTrackedGoals = 2)
            val baseX = InitialProofRenewalLedger.GoalEditorKey(
                "com.android.chrome", "com.android.chrome", "native:q-base", "android.widget.EditText",
            )
            val baseY = InitialProofRenewalLedger.GoalEditorKey(
                "com.android.chrome", "com.android.chrome", "resource:com.android.chrome:id/q_y", "android.widget.EditText",
            )
            assertTrue(
                quarOverflowLedger.reserveOrReject(
                    InitialProofRenewalLedger.EditorIdentityDescriptor(baseX, baseY, null, anonScope, windowId = 10),
                ).allowed,
            )
            for (i in 1..3) {
                val badZ = InitialProofRenewalLedger.GoalEditorKey(
                    "com.android.chrome", "com.android.chrome", "resource:com.android.chrome:id/q_z_$i", "android.widget.EditText",
                )
                assertFalse(
                    quarOverflowLedger.reserveOrReject(
                        InitialProofRenewalLedger.EditorIdentityDescriptor(baseX, badZ, null, anonScope, windowId = 10),
                    ).allowed,
                )
            }
            val hQuarBlocked = Harness(ledger = quarOverflowLedger).apply {
                editor = editor.copy(nativeEditorId = null, resourceId = "")
            }
            val (oQuar, vQuar, sQuar) = hQuarBlocked.observeSequence("가 ")
            val resQuar = hQuarBlocked.runSequence("가 ", null, oQuar, vQuar, sQuar)
            assertFalse(resQuar.success)
            assertEquals("editor_identity_conflict", resQuar.summary)
            assertEquals("editor_identity_conflict", resQuar.data["initial_proof_renewal_budget_reason"]?.jsonPrimitive?.content)
            assertTrue(hQuarBlocked.touched.isEmpty())
        }
    }

    // === Matrix Test 6 (Invariant 6): verifyAdmittedContinuation blocks unique->duplicate Y on newer AND mid-loop recovery observe ===
    @Test fun p1a_30_midSequenceVerifyAdmittedContinuationBlocksUniqueToDuplicateOnNewerAndRecoveryObserve() = runBlocking {
        // Case A: Expired renewal observe() returns `newer` where Y transitioned unique -> duplicate ->
        //         verifyAdmittedContinuation blocks immediately (0 OS dispatch, 0 refund)!
        run {
            val sharedLedger = InitialProofRenewalLedger()
            val h = Harness(ledger = sharedLedger).apply {
                editor = editor.copy(nativeEditorId = "cont-x1", resourceId = "com.android.chrome:id/cont_y1")
            }
            val (o1, v1, s1) = h.observeSequence("가 ")
            h.nowMs += 12_000L
            h.onNextCapture = {
                h.extraNodes = listOf(
                    ControlNode(
                        id = 2, text = "", resourceId = "com.android.chrome:id/cont_y1",
                        className = "android.widget.EditText", editable = true, focused = false, focusable = true,
                        enabled = true, empty = true, sourceWindowId = 10, sourcePackage = "com.android.chrome",
                    ),
                )
            }
            val res = h.runSequence("가 ", null, o1, v1, s1)
            assertFalse(res.success)
            assertEquals("editor_identity_conflict", res.summary)
            assertEquals("editor_identity_conflict", res.data["initial_proof_renewal_budget_reason"]?.jsonPrimitive?.content)
            assertEquals(JsonPrimitive(1), res.data["initial_proof_renewal_budget_used"]) // 0 refund!
            assertEquals(false, res.data["action_attempted"]?.jsonPrimitive?.boolean)
            assertTrue(h.touched.isEmpty())
        }

        // Case B: Mid-loop pre-touch recovery observe() returns a frame where Y transitioned unique -> duplicate ->
        //         verifyAdmittedContinuation blocks immediately (0 additional OS dispatch, 0 refund)!
        run {
            val sharedLedger = InitialProofRenewalLedger()
            val h = Harness(ledger = sharedLedger).apply {
                editor = editor.copy(nativeEditorId = "cont-x2", resourceId = "com.android.chrome:id/cont_y2")
            }
            val (o1, v1, s1) = h.observeSequence("가 ")
            // Trigger 1 pre-touch display refusal on key 1 so the main loop executes recovery observe(),
            // and mutate the frame right before that recovery capture so Y becomes duplicate!
            h.forceRuntimeDisplayRefusalCount = 1
            h.onBeforePerform = {
                h.onBeforePerform = null
                h.onNextCapture = {
                    h.extraNodes = listOf(
                        ControlNode(
                            id = 2, text = "", resourceId = "com.android.chrome:id/cont_y2",
                            className = "android.widget.EditText", editable = true, focused = false, focusable = true,
                            enabled = true, empty = true, sourceWindowId = 10, sourcePackage = "com.android.chrome",
                        ),
                    )
                }
            }
            val res = h.runSequence("가 ", null, o1, v1, s1)
            assertFalse(res.success)
            assertEquals("editor_identity_conflict", res.summary)
            assertEquals("editor_identity_conflict", res.data["initial_proof_renewal_budget_reason"]?.jsonPrimitive?.content)
            assertEquals(false, res.data["outcome_unknown"]?.jsonPrimitive?.boolean)
            assertTrue("zero OS dispatches allowed after mid-loop unique->duplicate transition", h.touched.isEmpty())
        }
    }

    // === Matrix Test 7 (Invariant 7): Strict single-pass parser rejects malformed JSON types BEFORE claim() (0 slot/ambiguity/capture/dispatch) ===
    @Test fun p1a_31_strictSinglePassParserRejectsMalformedTypesBeforeLedgerClaim() = runBlocking {
        val sharedLedger = InitialProofRenewalLedger()

        suspend fun assertMalformedRejected(
            caseName: String,
            expectedSummary: String,
            expireProof: Boolean,
            buildInput: (Harness, String, String, JsonArray) -> JsonObject,
        ) {
            val h = Harness(ledger = sharedLedger).apply {
                editor = editor.copy(
                    nativeEditorId = "parser-$caseName-$expireProof",
                    resourceId = "com.android.chrome:id/parser_${caseName}_$expireProof",
                )
            }
            val (obsId, visId, steps) = h.observeSequence("가 ")
            val capturesBefore = h.visualCaptures
            if (expireProof) h.nowMs += 12_000L
            val res = h.control.visualKeySequence(buildInput(h, obsId, visId, steps))
            assertFalse("$caseName (expired=$expireProof) must fail", res.success)
            assertEquals("$caseName (expired=$expireProof) summary", expectedSummary, res.summary)
            assertEquals("$caseName (expired=$expireProof) 0 recapture", capturesBefore, h.visualCaptures)
            assertEquals("$caseName (expired=$expireProof) 0 dispatch", 0, h.touched.size)
            assertEquals("$caseName (expired=$expireProof) 0 ledger slots", 0, sharedLedger.trackedGoalCount())
            assertEquals("$caseName (expired=$expireProof) 0 ambiguity", 0, sharedLedger.trackedAmbiguousResourceCount())
            assertEquals("$caseName (expired=$expireProof) 0 quarantine", 0, sharedLedger.trackedQuarantinedKeyCount())
        }

        for (expired in listOf(false, true)) {
            // 1) Non-string expected_prefix: integer 123
            assertMalformedRejected("prefix_int", "keyboard_sequence_prefix_unverified", expired) { h, o, v, s ->
                buildJsonObject {
                    put("session_id", h.active.id); put("observation_id", o); put("visual_id", v)
                    put("visual_target_confirmed", true); put("reuse_key_map", true)
                    put("expected_prefix", 123); put("text", "가 "); put("steps", s)
                }
            }
            // 2) Non-string expected_prefix: boolean true
            assertMalformedRejected("prefix_bool", "keyboard_sequence_prefix_unverified", expired) { h, o, v, s ->
                buildJsonObject {
                    put("session_id", h.active.id); put("observation_id", o); put("visual_id", v)
                    put("visual_target_confirmed", true); put("reuse_key_map", true)
                    put("expected_prefix", true); put("text", "가 "); put("steps", s)
                }
            }
            // 3) String "true" for reuse_key_map (must NOT fallback to false!)
            assertMalformedRejected("reuse_str", "keyboard_sequence_step_invalid", expired) { h, o, v, s ->
                buildJsonObject {
                    put("session_id", h.active.id); put("observation_id", o); put("visual_id", v)
                    put("visual_target_confirmed", true); put("reuse_key_map", "true")
                    put("text", "가 "); put("steps", s)
                }
            }
            // 4) String "true" for visual_target_confirmed -> image_not_confirmed
            assertMalformedRejected("confirmed_str", "image_not_confirmed", expired) { h, o, v, s ->
                buildJsonObject {
                    put("session_id", h.active.id); put("observation_id", o); put("visual_id", v)
                    put("visual_target_confirmed", "true"); put("reuse_key_map", true)
                    put("text", "가 "); put("steps", s)
                }
            }
            // 5) String "123" for steps[0].node_id -> keyboard_sequence_step_invalid
            assertMalformedRejected("node_id_str", "keyboard_sequence_step_invalid", expired) { h, o, v, s ->
                val badStep0 = buildJsonObject {
                    put("label", s[0].jsonObject["label"]!!)
                    put("node_id", s[0].jsonObject["node_id"]!!.jsonPrimitive.int.toString())
                    put("image_rect", s[0].jsonObject["image_rect"]!!)
                }
                buildJsonObject {
                    put("session_id", h.active.id); put("observation_id", o); put("visual_id", v)
                    put("visual_target_confirmed", true); put("reuse_key_map", true)
                    put("text", "가 "); put("steps", JsonArray(listOf(badStep0, s[1], s[2])))
                }
            }
        }
    }

    // === Matrix Test 8 (Invariant 7): Invalid session / stale observation / bad visual_id with duplicate resourceId NEVER pollutes ledger ===
    @Test fun p1a_32_untrustedSessionOrObservationWithDuplicateResourceNeverPollutesLedger() = runBlocking {
        val sharedLedger = InitialProofRenewalLedger()
        val dupKey = InitialProofRenewalLedger.GoalEditorKey(
            "com.android.chrome", "com.android.chrome",
            "resource:com.android.chrome:id/untrusted_dup", "android.widget.EditText",
        )
        val dupSibling = ControlNode(
            id = 2, text = "", resourceId = "com.android.chrome:id/untrusted_dup",
            className = "android.widget.EditText", editable = true, focused = false, focusable = true,
            enabled = true, empty = true, sourceWindowId = 10, sourcePackage = "com.android.chrome",
        )
        val h = Harness(ledger = sharedLedger).apply {
            editor = editor.copy(nativeEditorId = null, resourceId = "com.android.chrome:id/untrusted_dup")
            extraNodes = listOf(dupSibling)
        }
        // 1) Wrong session_id
        val (o1, v1, s1) = h.observeSequence("가 ")
        val badSession = h.control.visualKeySequence(buildJsonObject {
            put("session_id", "wrong-session-id")
            put("observation_id", o1)
            put("visual_id", v1)
            put("visual_target_confirmed", true)
            put("reuse_key_map", true)
            put("text", "가 ")
            put("steps", s1)
        })
        assertFalse(badSession.success)
        assertEquals("explicit_active_session_required", badSession.summary)

        // 2) Stale observation_id
        val (o2, v2, s2) = h.observeSequence("가 ")
        val badObs = h.control.visualKeySequence(buildJsonObject {
            put("session_id", h.active.id)
            put("observation_id", "stale-obs-id")
            put("visual_id", v2)
            put("visual_target_confirmed", true)
            put("reuse_key_map", true)
            put("text", "가 ")
            put("steps", s2)
        })
        assertFalse(badObs.success)
        assertEquals("stale_observation", badObs.summary)

        // 3) Mismatched visual_id
        val (o3, _, s3) = h.observeSequence("가 ")
        val badVis = h.control.visualKeySequence(buildJsonObject {
            put("session_id", h.active.id)
            put("observation_id", o3)
            put("visual_id", "wrong-visual-id")
            put("visual_target_confirmed", true)
            put("reuse_key_map", true)
            put("text", "가 ")
            put("steps", s3)
        })
        assertFalse(badVis.success)
        assertEquals("keyboard_visual_proof_unavailable", badVis.summary)

        // 4) Non-string expected_prefix on trusted session with duplicate resourceId
        val (o4, v4, s4) = h.observeSequence("가 ")
        val badPrefix = h.control.visualKeySequence(buildJsonObject {
            put("session_id", h.active.id)
            put("observation_id", o4)
            put("visual_id", v4)
            put("visual_target_confirmed", true)
            put("reuse_key_map", true)
            put("expected_prefix", 42)
            put("text", "가 ")
            put("steps", s4)
        })
        assertFalse(badPrefix.success)
        assertEquals("keyboard_sequence_prefix_unverified", badPrefix.summary)

        // Verify ZERO pollution across ALL ledger structures!
        assertEquals(0, sharedLedger.trackedGoalCount())
        assertEquals(0, sharedLedger.trackedAmbiguousResourceCount())
        assertEquals(0, sharedLedger.trackedQuarantinedKeyCount())
        assertFalse(sharedLedger.isResourceKeyAmbiguous(dupKey))
        assertFalse(sharedLedger.isKeyQuarantined(dupKey))
        assertTrue(h.touched.isEmpty())
    }

    // === P1 Fix 1 (Copilot P1): Y healthy -> X separate UNKNOWN -> same-continuity X+Y locks & quarantines Y -> Y alone blocked with UNKNOWN_OUTCOME_LOCKED ===
    @Test fun p1a_33_unknownPairRequestQuarantinesAndLocksAlreadyBoundPartnerState() = runBlocking {
        val sharedLedger = InitialProofRenewalLedger()

        // 1) Y alone creates a healthy bound state
        val hY = Harness(ledger = sharedLedger).apply {
            editor = editor.copy(nativeEditorId = null, resourceId = "com.android.chrome:id/cop_partner_y")
        }
        val (o1, v1, s1) = hY.observeSequence("가 ")
        assertTrue(hY.runSequence("가 ", null, o1, v1, s1).success)
        assertEquals(1, sharedLedger.trackedGoalCount())

        // 2) X alone creates a separate state and enters UNKNOWN
        val hX = Harness(ledger = sharedLedger).apply {
            editor = editor.copy(nativeEditorId = "cop-unk-x", resourceId = "")
            forceUnknownOnPerform = true
        }
        val (o2, v2, s2) = hX.observeSequence("가 ")
        val unkX = hX.runSequence("가 ", null, o2, v2, s2)
        assertFalse(unkX.success)
        assertEquals(true, unkX.data["outcome_unknown"]?.jsonPrimitive?.boolean)
        assertEquals(2, sharedLedger.trackedGoalCount())

        // 3) Same-continuity X+Y arrives -> UNKNOWN_OUTCOME_LOCKED AND locks + quarantines Y's existing state!
        val hXY = Harness(ledger = sharedLedger).apply {
            editor = editor.copy(nativeEditorId = "cop-unk-x", resourceId = "com.android.chrome:id/cop_partner_y")
        }
        val (o3, v3, s3) = hXY.observeSequence("가 ")
        val capBefore3 = hXY.visualCaptures
        hXY.nowMs += 12_000L
        val blockedXY = hXY.runSequence("가 ", null, o3, v3, s3)
        assertFalse(blockedXY.success)
        assertEquals("keyboard_goal_unknown_locked", blockedXY.summary)
        assertEquals("unknown_outcome_locked", blockedXY.data["initial_proof_renewal_budget_reason"]?.jsonPrimitive?.content)
        assertEquals(capBefore3, hXY.visualCaptures)
        assertTrue(hXY.touched.isEmpty())

        // 4) Subsequent Y ALONE (both fresh AND expired) MUST be blocked with UNKNOWN_OUTCOME_LOCKED!
        val hYAfter = Harness(ledger = sharedLedger).apply {
            editor = editor.copy(nativeEditorId = null, resourceId = "com.android.chrome:id/cop_partner_y")
        }
        val (o4, v4, s4) = hYAfter.observeSequence("가 ")
        val blockedYFresh = hYAfter.runSequence("가 ", null, o4, v4, s4)
        assertFalse(blockedYFresh.success)
        assertEquals("keyboard_goal_unknown_locked", blockedYFresh.summary)
        assertEquals("unknown_outcome_locked", blockedYFresh.data["initial_proof_renewal_budget_reason"]?.jsonPrimitive?.content)
        assertTrue(hYAfter.touched.isEmpty())

        val (o5, v5, s5) = hYAfter.observeSequence("가 ")
        val capBefore5 = hYAfter.visualCaptures
        hYAfter.nowMs += 12_000L
        val blockedYExpired = hYAfter.runSequence("가 ", null, o5, v5, s5)
        assertFalse(blockedYExpired.success)
        assertEquals("keyboard_goal_unknown_locked", blockedYExpired.summary)
        assertEquals("unknown_outcome_locked", blockedYExpired.data["initial_proof_renewal_budget_reason"]?.jsonPrimitive?.content)
        assertEquals(capBefore5, hYAfter.visualCaptures)
        assertTrue(hYAfter.touched.isEmpty())
    }

    // === P1 Fix 2 (R4 P1 #1): Same windowId/bounds/unique resource:Y with different parent or webEditorContainer fails closed with 0 ordinal pollution ===
    @Test fun p1a_34_sameWindowAndBoundsDifferentParentOrWebContainerBlockedWithoutOrdinalPollution() = runBlocking {
        // Part A: Different parent ID & parent structure -> EDITOR_IDENTITY_CONFLICT + 0 ordinal pollution on A's handle
        run {
            val ledger = InitialProofRenewalLedger()
            val parentA = ControlNode(
                id = 50, className = "android.widget.LinearLayout", resourceId = "com.android.chrome:id/parent_a",
                bounds = "0 0 1080 200", parent = 5, sourceWindowId = 10, sourcePackage = "com.android.chrome",
            )
            val parentB = ControlNode(
                id = 60, className = "android.widget.FrameLayout", resourceId = "com.android.chrome:id/parent_b",
                bounds = "0 0 1080 200", parent = 6, sourceWindowId = 10, sourcePackage = "com.android.chrome",
            )
            val hA = Harness(ledger = ledger).apply {
                windowId = 10
                editor = editor.copy(
                    nativeEditorId = null,
                    resourceId = "com.android.chrome:id/struct_y",
                    bounds = "0 0 400 80",
                    parent = 50,
                    webEditorContainer = -1,
                )
                extraNodes = listOf(parentA)
            }
            val frameA = hA.capture()
            val idA = InitialProofRenewalLedger.resolveEditorIdentity(frameA)!!
            val claimA = ledger.claim(idA, checkNotNull(frameA.inputTarget))
            assertTrue(claimA.allowed)
            val handleA = checkNotNull(claimA.handle)

            val hB = Harness(ledger = ledger).apply {
                windowId = 10
                editor = editor.copy(
                    nativeEditorId = null,
                    resourceId = "com.android.chrome:id/struct_y",
                    bounds = "0 0 400 80",
                    parent = 60,
                    webEditorContainer = -1,
                )
                extraNodes = listOf(parentB)
            }
            val frameB = hB.capture()
            val idB = InitialProofRenewalLedger.resolveEditorIdentity(frameB)!!
            assertTrue("different parent must yield distinct continuityAnchor", idA.continuityAnchor != idB.continuityAnchor)

            val claimB = ledger.claim(idB, checkNotNull(frameB.inputTarget))
            assertFalse(claimB.allowed)
            assertEquals(InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT, claimB.denialReason)

            val reserveB = ledger.reserveOrReject(idB)
            assertFalse(reserveB.allowed)
            assertEquals(InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT, reserveB.denialReason)

            // Handle A must suffer 0 ordinal pollution once continuity broke!
            val ordinalBefore = handleA.state.confirmedKeyOrdinal
            ledger.recordConfirmedProgress(handleA, 4)
            assertEquals(ordinalBefore, handleA.state.confirmedKeyOrdinal)
        }

        // Part B: Different webEditorContainer (same windowId, bounds, parent, unique resource:Y) -> EDITOR_IDENTITY_CONFLICT
        run {
            val ledger = InitialProofRenewalLedger()
            val webA = ControlNode(
                id = 70, className = "android.webkit.WebView", resourceId = "com.android.chrome:id/web_a",
                bounds = "0 100 1080 1800", parent = 5, sourceWindowId = 10, sourcePackage = "com.android.chrome",
            )
            val webB = ControlNode(
                id = 80, className = "android.webkit.WebView", resourceId = "com.android.chrome:id/web_b",
                bounds = "0 100 1080 1800", parent = 5, sourceWindowId = 10, sourcePackage = "com.android.chrome",
            )
            val hWebA = Harness(ledger = ledger).apply {
                windowId = 10
                editor = editor.copy(
                    nativeEditorId = null,
                    resourceId = "com.android.chrome:id/web_struct_y",
                    bounds = "0 0 400 80",
                    parent = 50,
                    webEditorContainer = 70,
                )
                extraNodes = listOf(webA)
            }
            val (o1, v1, s1) = hWebA.observeSequence("가 ")
            hWebA.nowMs += 12_000L
            assertTrue(hWebA.runSequence("가 ", null, o1, v1, s1).success)

            val hWebB = Harness(ledger = ledger).apply {
                windowId = 10
                editor = editor.copy(
                    nativeEditorId = null,
                    resourceId = "com.android.chrome:id/web_struct_y",
                    bounds = "0 0 400 80",
                    parent = 50,
                    webEditorContainer = 80,
                )
                extraNodes = listOf(webB)
            }
            val (o2, v2, s2) = hWebB.observeSequence("가 ")
            val resWebB = hWebB.runSequence("가 ", null, o2, v2, s2)
            assertFalse(resWebB.success)
            assertEquals("editor_identity_conflict", resWebB.summary)
            assertTrue(hWebB.touched.isEmpty())
        }
    }

    // === P1 Fix 3 (R4 P1 #2): verifyAdmittedContinuation allocates 0 GoalStates on unregistered X2+Z and quarantines X2 & Z ===
    @Test fun p1a_35_verifyAdmittedContinuationZeroAllocOnUnregisteredForeignKeysAndQuarantinesAll() = runBlocking {
        val sharedLedger = InitialProofRenewalLedger()
        val h = Harness(ledger = sharedLedger).apply {
            editor = editor.copy(nativeEditorId = "zalloc-x1", resourceId = "com.android.chrome:id/zalloc_y1")
        }
        val (o1, v1, s1) = h.observeSequence("가 ")
        h.nowMs += 12_000L
        // During renewal re-observe, frame swaps to brand-new unregistered X2+Z on same continuity anchor
        h.onNextCapture = {
            h.editor = h.editor.copy(nativeEditorId = "zalloc-x2", resourceId = "com.android.chrome:id/zalloc_z2")
        }
        val resSwap = h.runSequence("가 ", null, o1, v1, s1)
        assertFalse(resSwap.success)
        assertEquals("editor_identity_conflict", resSwap.summary)
        assertEquals("editor_identity_conflict", resSwap.data["initial_proof_renewal_budget_reason"]?.jsonPrimitive?.content)
        assertEquals(JsonPrimitive(1), resSwap.data["initial_proof_renewal_budget_used"]) // 0 refund
        assertTrue(h.touched.isEmpty())
        // CRITICAL: ZERO new GoalState allocated for unregistered X2+Z!
        assertEquals(1, sharedLedger.trackedGoalCount())

        // Subsequent independent requests for X2+Z, X2 alone, and Z alone MUST ALL fail closed!
        val hX2Z = Harness(ledger = sharedLedger).apply {
            editor = editor.copy(nativeEditorId = "zalloc-x2", resourceId = "com.android.chrome:id/zalloc_z2")
        }
        val (o2, v2, s2) = hX2Z.observeSequence("가 ")
        val resX2Z = hX2Z.runSequence("가 ", null, o2, v2, s2)
        assertFalse(resX2Z.success)
        assertEquals("editor_identity_conflict", resX2Z.summary)
        assertTrue(hX2Z.touched.isEmpty())

        val hX2Alone = Harness(ledger = sharedLedger).apply {
            editor = editor.copy(nativeEditorId = "zalloc-x2", resourceId = "")
        }
        val (o3, v3, s3) = hX2Alone.observeSequence("가 ")
        val resX2Alone = hX2Alone.runSequence("가 ", null, o3, v3, s3)
        assertFalse(resX2Alone.success)
        assertEquals("editor_identity_conflict", resX2Alone.summary)
        assertTrue(hX2Alone.touched.isEmpty())

        val hZAlone = Harness(ledger = sharedLedger).apply {
            editor = editor.copy(nativeEditorId = null, resourceId = "com.android.chrome:id/zalloc_z2")
        }
        val (o4, v4, s4) = hZAlone.observeSequence("가 ")
        val resZAlone = hZAlone.runSequence("가 ", null, o4, v4, s4)
        assertFalse(resZAlone.success)
        assertEquals("editor_identity_conflict", resZAlone.summary)
        assertTrue(hZAlone.touched.isEmpty())

        // Tracked goals never grew past 1!
        assertEquals(1, sharedLedger.trackedGoalCount())
    }

    // === P1 Fix 4 (R4 P1 #3): finalFrame unique->duplicate Y transition blocks commit, ordinal increment, checkpoint, and reclaim ===
    @Test fun p1a_36_finalFrameUniqueToDuplicateTransitionBlocksCommitOrdinalAndCheckpointAndBlocksReclaim() = runBlocking {
        val sharedLedger = InitialProofRenewalLedger()
        val baseHarness = Harness(ledger = sharedLedger).apply {
            editor = editor.copy(nativeEditorId = "final-x", resourceId = "com.android.chrome:id/final_y")
        }
        var postLastKeyCaptures = 0
        val finalReadPort = object : ControlPort by baseHarness {
            override suspend fun capture(): ControlFrame {
                // After all 3 keys ("ㄱ", "ㅏ", "Space") are performed:
                // 1st capture is actionNative's captureAfter (confirmedFrame -> passes),
                // 2nd capture is finalFrame = port.capture() -> inject duplicate resource:Y!
                if (baseHarness.touched.size == 3) {
                    postLastKeyCaptures++
                    if (postLastKeyCaptures == 2) {
                        baseHarness.extraNodes = listOf(
                            ControlNode(
                                id = 2, text = "", resourceId = "com.android.chrome:id/final_y",
                                className = "android.widget.EditText", editable = true, focused = false, focusable = true,
                                enabled = true, empty = true, sourceWindowId = 10, sourcePackage = "com.android.chrome",
                            ),
                        )
                    }
                }
                return baseHarness.capture()
            }

            override suspend fun captureAfter(frame: ControlFrame, input: JsonObject): ControlFrame = capture()
        }
        val ctrl = GenericControl(finalReadPort, { baseHarness.allowed }, now = { baseHarness.nowMs }, initialProofRenewalLedger = sharedLedger)
        val (o1, v1, s1) = baseHarness.observeSequence("가 ", targetControl = ctrl)
        baseHarness.nowMs += 12_000L
        val res = baseHarness.runSequence("가 ", null, o1, v1, s1, targetControl = ctrl)
        assertFalse("finalFrame duplicate transition must fail", res.success)
        assertEquals("editor_identity_conflict", res.summary)
        assertEquals("editor_identity_conflict", res.data["initial_proof_renewal_budget_reason"]?.jsonPrimitive?.content)
        assertEquals(false, res.data["outcome_unknown"]?.jsonPrimitive?.boolean)
        assertEquals(JsonPrimitive(1), res.data["initial_proof_renewal_budget_used"]) // 0 refund!
        val finalGoalKey = InitialProofRenewalLedger.resolveGoalEditorKey(baseHarness.capture())!!
        assertEquals(0, sharedLedger.confirmedKeyOrdinalFor(finalGoalKey)) // 0 ordinal increment!

        // Checkpoint was cleared (NOT updated to "가 ") -> continuation with expected_prefix="가 " fails closed!
        baseHarness.extraNodes = emptyList()
        val (oCont, vCont, sCont) = baseHarness.observeSequence("나 ", targetControl = ctrl)
        val resCont = baseHarness.runSequence("나 ", "가 ", oCont, vCont, sCont, targetControl = ctrl)
        assertFalse(resCont.success)
        assertEquals("keyboard_sequence_prefix_unverified", resCont.summary)

        // Subsequent expired-proof re-claim at the same empty checkpoint MUST be blocked (0 recapture, 0 dispatch, used==1)!
        baseHarness.editor = baseHarness.editor.copy(text = "", selectionStart = 0, selectionEnd = 0)
        val (oReclaim, vReclaim, sReclaim) = baseHarness.observeSequence("가 ", targetControl = ctrl)
        val capturesBeforeReclaim = baseHarness.visualCaptures
        val touchedBeforeReclaim = baseHarness.touched.size
        baseHarness.nowMs += 12_000L
        val resReclaim = baseHarness.runSequence("가 ", null, oReclaim, vReclaim, sReclaim, targetControl = ctrl)
        assertFalse(resReclaim.success)
        assertEquals("editor_identity_conflict", resReclaim.summary)
        assertEquals(capturesBeforeReclaim, baseHarness.visualCaptures)
        assertEquals(touchedBeforeReclaim, baseHarness.touched.size)
        assertEquals(1, sharedLedger.usedFor(InitialProofRenewalLedger.resolveGoalEditorKey(baseHarness.capture())!!))
    }

    // === R4 P1 #1 (Round 2): Omitted non-interactive parent in frame.nodes still distinguished via ancestorStructureHash ===
    @Test fun p1a_37_omittedParentNodeStillDistinguishedByAncestorStructureHashWithZeroOrdinalPollution() = runBlocking {
        val ledger = InitialProofRenewalLedger()
        // Both frames omit parent node id=50 from frame.nodes (parentSignature == "none"), share identical
        // windowId=10, bounds, parent=50, webEditorContainer=-1, and unique resourceId, differing ONLY
        // in ancestorStructureHash captured from OS traversal!
        val hA = Harness(ledger = ledger).apply {
            windowId = 10
            editor = editor.copy(
                nativeEditorId = null,
                resourceId = "com.android.chrome:id/omitted_parent_y",
                bounds = "0 0 400 80",
                parent = 50,
                webEditorContainer = -1,
                ancestorStructureHash = "ancestor-hash-container-A",
            )
            extraNodes = emptyList() // parent id=50 is omitted from frame.nodes!
        }
        val frameA = hA.capture()
        val idA = InitialProofRenewalLedger.resolveEditorIdentity(frameA)!!
        val claimA = ledger.claim(idA, checkNotNull(frameA.inputTarget))
        assertTrue(claimA.allowed)
        val handleA = checkNotNull(claimA.handle)

        val hB = Harness(ledger = ledger).apply {
            windowId = 10
            editor = editor.copy(
                nativeEditorId = null,
                resourceId = "com.android.chrome:id/omitted_parent_y",
                bounds = "0 0 400 80",
                parent = 50,
                webEditorContainer = -1,
                ancestorStructureHash = "ancestor-hash-container-B",
            )
            extraNodes = emptyList() // parent id=50 is omitted from frame.nodes!
        }
        val frameB = hB.capture()
        val idB = InitialProofRenewalLedger.resolveEditorIdentity(frameB)!!
        assertTrue(
            "different ancestorStructureHash must produce distinct continuityAnchor even when parent node is omitted",
            idA.continuityAnchor != idB.continuityAnchor,
        )

        val claimB = ledger.claim(idB, checkNotNull(frameB.inputTarget))
        assertFalse(claimB.allowed)
        assertEquals(InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT, claimB.denialReason)

        val reserveB = ledger.reserveOrReject(idB)
        assertFalse(reserveB.allowed)
        assertEquals(InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT, reserveB.denialReason)

        // Editor A handle suffers ZERO ordinal pollution once continuity broke!
        val ordinalBefore = handleA.state.confirmedKeyOrdinal
        ledger.recordConfirmedProgress(handleA, 3)
        assertEquals(ordinalBefore, handleA.state.confirmedKeyOrdinal)
    }

    // === R4 P1 #2 (Round 2): confirmedFrame unique->duplicate transition aligns outcome_unknown=false with non-UNKNOWN ledger ===
    @Test fun p1a_38_confirmedFrameUniqueToDuplicateConflictDoesNotFalseLockUnknownAndKeepsZeroOrdinal() = runBlocking {
        val sharedLedger = InitialProofRenewalLedger()
        val baseHarness = Harness(ledger = sharedLedger).apply {
            editor = editor.copy(nativeEditorId = "postkey-x", resourceId = "com.android.chrome:id/postkey_y")
        }
        var postKey1Injected = false
        val postKeyPort = object : ControlPort by baseHarness {
            override suspend fun captureAfter(frame: ControlFrame, input: JsonObject): ControlFrame {
                if (!postKey1Injected && baseHarness.touched.size == 1) {
                    postKey1Injected = true
                    baseHarness.extraNodes = listOf(
                        ControlNode(
                            id = 2, text = "", resourceId = "com.android.chrome:id/postkey_y",
                            className = "android.widget.EditText", editable = true, focused = false, focusable = true,
                            enabled = true, empty = true, sourceWindowId = 10, sourcePackage = "com.android.chrome",
                        ),
                    )
                }
                return baseHarness.capture()
            }
        }
        val ctrl = GenericControl(postKeyPort, { baseHarness.allowed }, now = { baseHarness.nowMs }, initialProofRenewalLedger = sharedLedger)
        val (o1, v1, s1) = baseHarness.observeSequence("가 ", targetControl = ctrl)
        baseHarness.nowMs += 12_000L
        val res = baseHarness.runSequence("가 ", null, o1, v1, s1, targetControl = ctrl)
        assertFalse("confirmedFrame duplicate transition must fail", res.success)
        assertEquals("editor_identity_conflict", res.summary)
        assertEquals("editor_identity_conflict", res.data["initial_proof_renewal_budget_reason"]?.jsonPrimitive?.content)
        assertEquals(false, res.data["outcome_unknown"]?.jsonPrimitive?.boolean)
        assertEquals(1, baseHarness.touched.size) // stopped immediately after key 1, never dispatched key 2!

        // Internal ledger MUST NOT be false-locked as UNKNOWN (continuityBroken isolates it instead) AND ordinal == 0!
        baseHarness.extraNodes = emptyList()
        val cleanId = InitialProofRenewalLedger.resolveEditorIdentity(baseHarness.capture())!!
        assertFalse("EDITOR_IDENTITY_CONFLICT must NOT false-lock ledger as UNKNOWN", sharedLedger.isScopeUnknownLocked(cleanId))
        assertEquals(0, sharedLedger.confirmedKeyOrdinalFor(cleanId.primaryKey!!))
        val recheck = sharedLedger.reserveOrReject(cleanId)
        assertFalse(recheck.allowed)
        assertEquals(InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT, recheck.denialReason)
    }

    private fun awaitThreadBlockedOnMonitor(
        thread: Thread,
        expectedMonitor: Any,
        expectedOwnerId: Long,
        timeoutMs: Long = 5_000L,
    ) {
        val factoryClass = Class.forName("java.lang.management.ManagementFactory")
        val mxBean = checkNotNull(factoryClass.getMethod("getThreadMXBean").invoke(null))
        val mxBeanClass = Class.forName("java.lang.management.ThreadMXBean")
        val getThreadInfoMethod = mxBeanClass.getMethod("getThreadInfo", Long::class.javaPrimitiveType)
        val threadInfoClass = Class.forName("java.lang.management.ThreadInfo")
        val getThreadStateMethod = threadInfoClass.getMethod("getThreadState")
        val getLockInfoMethod = threadInfoClass.getMethod("getLockInfo")
        val getLockOwnerIdMethod = threadInfoClass.getMethod("getLockOwnerId")
        val lockInfoClass = Class.forName("java.lang.management.LockInfo")
        val getIdentityHashCodeMethod = lockInfoClass.getMethod("getIdentityHashCode")

        val expectedHash = System.identityHashCode(expectedMonitor)
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        var lastState: Any? = null
        var lastLockHash: Any? = null
        var lastOwnerId: Any? = null
        while (System.nanoTime() < deadline) {
            @Suppress("DEPRECATION")
            val info = getThreadInfoMethod.invoke(mxBean, thread.id)
            if (info != null) {
                lastState = getThreadStateMethod.invoke(info)
                val lockInfo = getLockInfoMethod.invoke(info)
                lastLockHash = lockInfo?.let { getIdentityHashCodeMethod.invoke(it) }
                lastOwnerId = getLockOwnerIdMethod.invoke(info)
                if (lastState == Thread.State.BLOCKED &&
                    lastLockHash == expectedHash &&
                    lastOwnerId == expectedOwnerId) {
                    return
                }
            }
            assertTrue("thread ${thread.name} terminated before blocking on expected monitor", thread.isAlive)
            Thread.sleep(1L)
        }
        fail(
            "thread ${thread.name} did not block on expected monitor within ${timeoutMs}ms " +
                "(state=$lastState, lockHash=$lastLockHash, expectedHash=$expectedHash, " +
                "lockOwnerId=$lastOwnerId, expectedOwnerId=$expectedOwnerId)",
        )
    }

    private fun buildPostPublishHookedControl(
        h: Harness,
        onPostPublishPreCommit: () -> Unit,
    ): GenericControl {
        val finalFrameCaptured = AtomicBoolean(false)
        val finalPublished = AtomicBoolean(false)
        val hookFired = AtomicBoolean(false)
        var postLastKeyCaptures = 0
        val hookedPort = object : ControlPort by h {
            override suspend fun capture(): ControlFrame {
                val frame = h.capture()
                if (h.touched.size == 3) {
                    postLastKeyCaptures++
                    if (postLastKeyCaptures == 2) {
                        finalFrameCaptured.set(true)
                    }
                }
                return frame
            }

            override suspend fun captureAfter(frame: ControlFrame, input: JsonObject): ControlFrame = capture()
        }
        return GenericControl(
            port = hookedPort,
            allowed = {
                if (finalPublished.get() && hookFired.compareAndSet(false, true)) {
                    onPostPublishPreCommit()
                }
                h.allowed
            },
            now = {
                if (finalFrameCaptured.get()) finalPublished.set(true)
                h.nowMs
            },
            initialProofRenewalLedger = h.ledger,
        )
    }

    // === Linearized Commit Test 1: Success control + capture-time revoke + deterministic latch Revoke-first ===
    @Test fun p1a_39_finalFrameConsentRevocationAndRevokeFirstLinearizationWithLatch() = runBlocking {
        val workerThreads = mutableListOf<Thread>()
        ImageRevocationAuthority.grantConsent()
        try {
            // Control: normal reuse_key_map=true sequence advances real ledger confirmedKeyOrdinal == 3
            run {
                val ctrlLedger = InitialProofRenewalLedger()
                val hCtrl = Harness(ledger = ctrlLedger).apply {
                    editor = editor.copy(nativeEditorId = "ctrl-ok-x", resourceId = "com.android.chrome:id/ctrl_ok_y")
                }
                val (o, v, s) = hCtrl.observeSequence("가 ")
                hCtrl.nowMs += 12_000L
                val ok = hCtrl.runSequence("가 ", null, o, v, s)
                assertTrue(ok.summary, ok.success)
                assertEquals(false, ok.data["outcome_unknown"]?.jsonPrimitive?.boolean)
                val goalKey = InitialProofRenewalLedger.resolveGoalEditorKey(hCtrl.capture())!!
                assertEquals(3, ctrlLedger.confirmedKeyOrdinalForTesting(goalKey))
            }

            // Case A: Revocation during finalFrame capture (session still ACTIVE)
            run {
                val sharedLedger = InitialProofRenewalLedger()
                val baseHarness = Harness(ledger = sharedLedger).apply {
                    editor = editor.copy(nativeEditorId = "consent-final-x", resourceId = "com.android.chrome:id/consent_final_y")
                }
                var postLastKeyCaptures = 0
                val revokingPort = object : ControlPort by baseHarness {
                    override suspend fun capture(): ControlFrame {
                        if (baseHarness.touched.size == 3) {
                            postLastKeyCaptures++
                            if (postLastKeyCaptures == 2) {
                                ImageRevocationAuthority.revokeConsent()
                            }
                        }
                        return baseHarness.capture()
                    }

                    override suspend fun captureAfter(frame: ControlFrame, input: JsonObject): ControlFrame = capture()
                }
                val ctrl = GenericControl(revokingPort, { baseHarness.allowed }, now = { baseHarness.nowMs }, initialProofRenewalLedger = sharedLedger)
                val (o1, v1, s1) = baseHarness.observeSequence("가 ", targetControl = ctrl)
                baseHarness.nowMs += 12_000L
                val res = baseHarness.runSequence("가 ", null, o1, v1, s1, targetControl = ctrl)
                assertFalse("finalFrame consent revocation must fail closed", res.success)
                assertEquals("screen_share_revoked", res.summary)
                assertEquals(true, res.data["outcome_unknown"]?.jsonPrimitive?.boolean)
                assertEquals(ControlSession.State.ACTIVE, baseHarness.active.state)
                val goalKey = InitialProofRenewalLedger.resolveGoalEditorKey(baseHarness.capture())!!
                assertEquals(0, sharedLedger.confirmedKeyOrdinalForTesting(goalKey))
                ImageRevocationAuthority.grantConsent()
                val (oCont, vCont, sCont) = baseHarness.observeSequence("나 ", targetControl = ctrl)
                val resCont = baseHarness.runSequence("나 ", "가 ", oCont, vCont, sCont, targetControl = ctrl)
                assertFalse(resCont.success)
                assertEquals("keyboard_sequence_prefix_unverified", resCont.summary)
            }

            // Case B (Revoke-first via deterministic latches): pause commit thread after publish(finalFrame)
            // outside all monitors -> complete revokeConsent() on separate daemon thread -> resume commit!
            run {
                ImageRevocationAuthority.grantConsent()
                val ledger = InitialProofRenewalLedger()
                val h = Harness(ledger = ledger).apply {
                    editor = editor.copy(nativeEditorId = "latch-rev-x", resourceId = "com.android.chrome:id/latch_rev_y")
                }
                val reachedPreCommit = CountDownLatch(1)
                val proceedToCommit = CountDownLatch(1)
                val ctrl = buildPostPublishHookedControl(h) {
                    reachedPreCommit.countDown()
                    assertTrue("proceedToCommit timed out", proceedToCommit.await(5, TimeUnit.SECONDS))
                }
                val (o, v, s) = h.observeSequence("가 ", targetControl = ctrl)
                h.nowMs += 12_000L
                val resultRef = AtomicReference<ai.closepaw.chatgpt.operations.OperationResult>()
                val errorRef = AtomicReference<Throwable>()
                val commitThread = Thread({
                    try {
                        resultRef.set(runBlocking { h.runSequence("가 ", null, o, v, s, targetControl = ctrl) })
                    } catch (t: Throwable) {
                        errorRef.set(t)
                    }
                }, "commit-revoke-first").apply { isDaemon = true }
                workerThreads += commitThread
                commitThread.start()
                assertTrue("commit thread did not reach pre-commit boundary", reachedPreCommit.await(5, TimeUnit.SECONDS))

                val revokerThread = Thread({ ImageRevocationAuthority.revokeConsent() }, "revoker-first").apply { isDaemon = true }
                workerThreads += revokerThread
                revokerThread.start()
                revokerThread.join(5_000L)
                assertFalse("revoker thread hung", revokerThread.isAlive)

                proceedToCommit.countDown()
                commitThread.join(5_000L)
                assertFalse("commit thread hung", commitThread.isAlive)
                assertNull("commit thread threw: ${errorRef.get()}", errorRef.get())

                val res = checkNotNull(resultRef.get())
                assertFalse(res.success)
                assertEquals("screen_share_revoked", res.summary)
                assertEquals(true, res.data["outcome_unknown"]?.jsonPrimitive?.boolean)

                // current cleared -> stale action fails observation_required
                val staleAction = ctrl.action(buildJsonObject {
                    put("action", "click"); put("session_id", h.active.id); put("observation_id", o); put("node_id", 1)
                })
                assertFalse(staleAction.success)
                assertEquals("observation_required", staleAction.data["reason_code"]?.jsonPrimitive?.content)

                // Real ledger ordinal == 0, UNKNOWN-locked, AND both bound keys quarantined!
                val id = InitialProofRenewalLedger.resolveEditorIdentity(h.capture())!!
                val primaryKey = checkNotNull(id.primaryKey)
                val aliasKey = checkNotNull(id.uniqueAliasKey)
                assertEquals(0, ledger.confirmedKeyOrdinalForTesting(primaryKey))
                assertTrue(ledger.isScopeUnknownLocked(id))
                assertTrue(ledger.isKeyQuarantined(primaryKey))
                assertTrue(ledger.isKeyQuarantined(aliasKey))

                // Follow-up continuation, expired re-claim, and fresh reuse ALL rejected!
                ImageRevocationAuthority.grantConsent()
                val ctrlFollow = GenericControl(h, { h.allowed }, now = { h.nowMs }, initialProofRenewalLedger = ledger)
                val (oCont, vCont, sCont) = h.observeSequence("나 ", targetControl = ctrl)
                assertEquals("keyboard_sequence_prefix_unverified", h.runSequence("나 ", "가 ", oCont, vCont, sCont, targetControl = ctrl).summary)

                h.editor = h.editor.copy(text = "", selectionStart = 0, selectionEnd = 0)
                val (oRec, vRec, sRec) = h.observeSequence("가 ", targetControl = ctrlFollow)
                val capBefore = h.visualCaptures
                val touchBefore = h.touched.size
                h.nowMs += 12_000L
                val recRes = h.runSequence("가 ", null, oRec, vRec, sRec, targetControl = ctrlFollow)
                assertFalse(recRes.success)
                assertEquals("keyboard_goal_unknown_locked", recRes.summary)
                assertEquals(capBefore, h.visualCaptures)
                assertEquals(touchBefore, h.touched.size)

                val (oFresh, vFresh, sFresh) = h.observeSequence("가 ", targetControl = ctrlFollow)
                val freshRes = h.runSequence("가 ", null, oFresh, vFresh, sFresh, targetControl = ctrlFollow)
                assertFalse(freshRes.success)
                assertEquals("keyboard_goal_unknown_locked", freshRes.summary)
                assertEquals(touchBefore, h.touched.size)
            }
        } finally {
            if (workerThreads.none { it.isAlive }) {
                ImageRevocationAuthority.grantConsent()
            }
        }
        Unit
    }

    // === Linearized Commit Test 2: Commit-first proving exact monitor & owner contention (Ledger & ImageRevocationAuthority) ===
    @Test fun p1a_40_commitFirstProvesRealLedgerAndConsentMonitorContentionWithZeroDeadlock() = runBlocking {
        val workerThreads = mutableListOf<Thread>()
        ImageRevocationAuthority.grantConsent()
        try {
            val ledger = InitialProofRenewalLedger()
            val h = Harness(ledger = ledger).apply {
                editor = editor.copy(nativeEditorId = "commit-first-x", resourceId = "com.android.chrome:id/commit_first_y")
            }
            val reachedPreCommit = CountDownLatch(1)
            val ledgerLocked = CountDownLatch(1)
            val ctrl = buildPostPublishHookedControl(h) {
                reachedPreCommit.countDown()
                // Wait outside all monitors until test thread holds the real ledger monitor,
                // then proceed straight into ControlSession -> ImageRevocationAuthority -> Ledger.
                assertTrue("ledgerLocked timed out", ledgerLocked.await(5, TimeUnit.SECONDS))
            }
            val (o, v, s) = h.observeSequence("가 ", targetControl = ctrl)
            h.nowMs += 12_000L

            val commitResult = AtomicReference<ai.closepaw.chatgpt.operations.OperationResult>()
            val commitError = AtomicReference<Throwable>()
            val commitThread = Thread({
                try {
                    commitResult.set(runBlocking { h.runSequence("가 ", null, o, v, s, targetControl = ctrl) })
                } catch (t: Throwable) {
                    commitError.set(t)
                }
            }, "commit-first-thread").apply { isDaemon = true }
            workerThreads += commitThread
            commitThread.start()
            assertTrue("commit thread did not reach pre-commit", reachedPreCommit.await(5, TimeUnit.SECONDS))

            val revokerThread = Thread({
                ImageRevocationAuthority.revokeConsent()
            }, "consent-revoker-contender").apply { isDaemon = true }
            workerThreads += revokerThread

            // Test thread directly acquires the real ledger monitor so:
            // 1) commitThread blocks on ledger.ledgerMonitorForTesting (owner == test thread)
            // 2) revokerThread blocks on ImageRevocationAuthority (owner == commitThread)
            ledger.withLedgerLockForTesting {
                @Suppress("DEPRECATION")
                val testThreadId = Thread.currentThread().id
                ledgerLocked.countDown()
                awaitThreadBlockedOnMonitor(commitThread, ledger.ledgerMonitorForTesting, testThreadId, 5_000L)
                revokerThread.start()
                @Suppress("DEPRECATION")
                awaitThreadBlockedOnMonitor(revokerThread, ImageRevocationAuthority, commitThread.id, 5_000L)
            }

            commitThread.join(5_000L)
            revokerThread.join(5_000L)
            assertFalse("commitThread hung (deadlock!)", commitThread.isAlive)
            assertFalse("revokerThread hung (deadlock!)", revokerThread.isAlive)
            assertNull("commitThread threw: ${commitError.get()}", commitError.get())

            val res = checkNotNull(commitResult.get())
            assertTrue("commit-first must succeed: ${res.summary}", res.success)
            assertEquals(false, res.data["outcome_unknown"]?.jsonPrimitive?.boolean)
            val id = InitialProofRenewalLedger.resolveEditorIdentity(h.capture())!!
            assertEquals(3, ledger.confirmedKeyOrdinalForTesting(id.primaryKey!!))
            assertFalse("commit-first must not UNKNOWN-lock ledger", ledger.isScopeUnknownLocked(id))
        } finally {
            if (workerThreads.none { it.isAlive }) {
                ImageRevocationAuthority.grantConsent()
            }
        }
        Unit
    }

    // === Linearized Commit Test 3: Session pause() & end() both Pause/End-first and Commit-first with exact monitor ownership ===
    @Test fun p1a_41_sessionPauseAndEndBothLinearizationOrdersWithRealMonitorContention() = runBlocking {
        val workerThreads = mutableListOf<Thread>()
        ImageRevocationAuthority.grantConsent()
        try {
            val transitions: List<Pair<String, (ControlSession) -> Unit>> = listOf(
                "pause" to { s -> s.pause() },
                "end" to { s -> s.end() },
            )
            for ((name, transition) in transitions) {
                // Sub-case 1: Pause/End-first via latch
                run {
                    ImageRevocationAuthority.grantConsent()
                    val ledger = InitialProofRenewalLedger()
                    val h = Harness(ledger = ledger).apply {
                        editor = editor.copy(nativeEditorId = "sess-$name-first-x", resourceId = "com.android.chrome:id/sess_${name}_first_y")
                    }
                    val reachedPreCommit = CountDownLatch(1)
                    val proceedToCommit = CountDownLatch(1)
                    val ctrl = buildPostPublishHookedControl(h) {
                        reachedPreCommit.countDown()
                        assertTrue(proceedToCommit.await(5, TimeUnit.SECONDS))
                    }
                    val (o, v, s) = h.observeSequence("가 ", targetControl = ctrl)
                    h.nowMs += 12_000L
                    val resultRef = AtomicReference<ai.closepaw.chatgpt.operations.OperationResult>()
                    val errRef = AtomicReference<Throwable>()
                    val commitThread = Thread({
                        try {
                            resultRef.set(runBlocking { h.runSequence("가 ", null, o, v, s, targetControl = ctrl) })
                        } catch (t: Throwable) {
                            errRef.set(t)
                        }
                    }, "commit-$name-first").apply { isDaemon = true }
                    workerThreads += commitThread
                    commitThread.start()
                    assertTrue(reachedPreCommit.await(5, TimeUnit.SECONDS))

                    val transitionThread = Thread({ transition(h.active) }, "session-$name-first").apply { isDaemon = true }
                    workerThreads += transitionThread
                    transitionThread.start()
                    transitionThread.join(5_000L)
                    assertFalse(transitionThread.isAlive)

                    proceedToCommit.countDown()
                    commitThread.join(5_000L)
                    assertFalse(commitThread.isAlive)
                    assertNull(errRef.get())

                    val res = checkNotNull(resultRef.get())
                    assertFalse("$name-first must fail", res.success)
                    assertEquals("control_session_changed_observe_again", res.summary)
                    assertEquals(true, res.data["outcome_unknown"]?.jsonPrimitive?.boolean)
                    val id = InitialProofRenewalLedger.resolveEditorIdentity(h.capture())!!
                    val primaryKey = checkNotNull(id.primaryKey)
                    val aliasKey = checkNotNull(id.uniqueAliasKey)
                    assertEquals(0, ledger.confirmedKeyOrdinalForTesting(primaryKey))
                    assertTrue(ledger.isScopeUnknownLocked(id))
                    assertTrue(ledger.isKeyQuarantined(primaryKey))
                    assertTrue(ledger.isKeyQuarantined(aliasKey))
                }

                // Sub-case 2: Commit-first while session.pause()/end() blocks on h.active (ControlSession monitor owned by commitThread)!
                run {
                    ImageRevocationAuthority.grantConsent()
                    val ledger = InitialProofRenewalLedger()
                    val h = Harness(ledger = ledger).apply {
                        editor = editor.copy(nativeEditorId = "sess-$name-after-x", resourceId = "com.android.chrome:id/sess_${name}_after_y")
                    }
                    val reachedPreCommit = CountDownLatch(1)
                    val ledgerLocked = CountDownLatch(1)
                    val ctrl = buildPostPublishHookedControl(h) {
                        reachedPreCommit.countDown()
                        assertTrue("ledgerLocked timed out ($name)", ledgerLocked.await(5, TimeUnit.SECONDS))
                    }
                    val (o, v, s) = h.observeSequence("가 ", targetControl = ctrl)
                    h.nowMs += 12_000L

                    val resultRef = AtomicReference<ai.closepaw.chatgpt.operations.OperationResult>()
                    val errRef = AtomicReference<Throwable>()
                    val commitThread = Thread({
                        try {
                            resultRef.set(runBlocking { h.runSequence("가 ", null, o, v, s, targetControl = ctrl) })
                        } catch (t: Throwable) {
                            errRef.set(t)
                        }
                    }, "commit-$name-after").apply { isDaemon = true }
                    workerThreads += commitThread
                    commitThread.start()
                    assertTrue(reachedPreCommit.await(5, TimeUnit.SECONDS))

                    val transitionThread = Thread({
                        transition(h.active)
                    }, "session-$name-contender").apply { isDaemon = true }
                    workerThreads += transitionThread

                    ledger.withLedgerLockForTesting {
                        @Suppress("DEPRECATION")
                        val testThreadId = Thread.currentThread().id
                        ledgerLocked.countDown()
                        awaitThreadBlockedOnMonitor(commitThread, ledger.ledgerMonitorForTesting, testThreadId, 5_000L)
                        transitionThread.start()
                        @Suppress("DEPRECATION")
                        awaitThreadBlockedOnMonitor(transitionThread, h.active, commitThread.id, 5_000L)
                    }

                    commitThread.join(5_000L)
                    transitionThread.join(5_000L)
                    assertFalse(commitThread.isAlive)
                    assertFalse(transitionThread.isAlive)
                    assertNull(errRef.get())

                    val res = checkNotNull(resultRef.get())
                    assertTrue("commit before $name must succeed: ${res.summary}", res.success)
                    assertEquals(false, res.data["outcome_unknown"]?.jsonPrimitive?.boolean)
                    val id = InitialProofRenewalLedger.resolveEditorIdentity(h.capture())!!
                    assertEquals(3, ledger.confirmedKeyOrdinalForTesting(id.primaryKey!!))
                    assertFalse(ledger.isScopeUnknownLocked(id))
                }
            }
        } finally {
            if (workerThreads.none { it.isAlive }) {
                ImageRevocationAuthority.grantConsent()
            }
        }
        Unit
    }

    // === Linearized Commit Test 4: Simultaneous CyclicBarrier(2) race across revokeConsent / pause / end ===
    @Test fun p1a_42_cyclicBarrierSimultaneousRacesOnlyAllowLegalLinearizationsWithZeroDeadlock() = runBlocking {
        val workerThreads = mutableListOf<Thread>()
        ImageRevocationAuthority.grantConsent()
        try {
            val racers: List<Pair<String, (ControlSession) -> Unit>> = listOf(
                "revokeConsent" to { _ -> ImageRevocationAuthority.revokeConsent() },
                "sessionPause" to { s -> s.pause() },
                "sessionEnd" to { s -> s.end() },
            )
            for ((racerName, raceAction) in racers) {
                repeat(6) { round ->
                    ImageRevocationAuthority.grantConsent()
                    val ledger = InitialProofRenewalLedger()
                    val h = Harness(ledger = ledger).apply {
                        editor = editor.copy(
                            nativeEditorId = "barrier-$racerName-$round-x",
                            resourceId = "com.android.chrome:id/barrier_${racerName}_${round}_y",
                        )
                    }
                    val barrier = CyclicBarrier(2)
                    val ctrl = buildPostPublishHookedControl(h) {
                        barrier.await(5, TimeUnit.SECONDS)
                    }
                    val (o, v, s) = h.observeSequence("가 ", targetControl = ctrl)
                    h.nowMs += 12_000L

                    val resultRef = AtomicReference<ai.closepaw.chatgpt.operations.OperationResult>()
                    val commitErr = AtomicReference<Throwable>()
                    val racerErr = AtomicReference<Throwable>()

                    val commitThread = Thread({
                        try {
                            resultRef.set(runBlocking { h.runSequence("가 ", null, o, v, s, targetControl = ctrl) })
                        } catch (t: Throwable) {
                            commitErr.set(t)
                        }
                    }, "barrier-commit-$racerName-$round").apply { isDaemon = true }
                    val racerThread = Thread({
                        try {
                            barrier.await(5, TimeUnit.SECONDS)
                            raceAction(h.active)
                        } catch (t: Throwable) {
                            racerErr.set(t)
                        }
                    }, "barrier-racer-$racerName-$round").apply { isDaemon = true }
                    workerThreads += commitThread
                    workerThreads += racerThread

                    commitThread.start()
                    racerThread.start()
                    commitThread.join(5_000L)
                    racerThread.join(5_000L)
                    assertFalse("commitThread hung ($racerName#$round)", commitThread.isAlive)
                    assertFalse("racerThread hung ($racerName#$round)", racerThread.isAlive)
                    assertNull("commitErr ($racerName#$round): ${commitErr.get()}", commitErr.get())
                    assertNull("racerErr ($racerName#$round): ${racerErr.get()}", racerErr.get())

                    val res = checkNotNull(resultRef.get())
                    val id = InitialProofRenewalLedger.resolveEditorIdentity(h.capture())!!
                    val primaryKey = checkNotNull(id.primaryKey)
                    val aliasKey = checkNotNull(id.uniqueAliasKey)
                    val ordinal = ledger.confirmedKeyOrdinalForTesting(primaryKey)
                    val unknownLocked = ledger.isScopeUnknownLocked(id)
                    val outcomeUnknown = res.data["outcome_unknown"]?.jsonPrimitive?.boolean

                    if (res.success) {
                        // Legal linearization (A): Commit-first
                        assertEquals("commit-first outcome_unknown ($racerName#$round)", false, outcomeUnknown)
                        assertEquals("commit-first ordinal ($racerName#$round)", 3, ordinal)
                        assertFalse("commit-first must not be UNKNOWN-locked ($racerName#$round)", unknownLocked)
                    } else {
                        // Legal linearization (B): Revoke/Pause/End-first
                        assertEquals("racer-first outcome_unknown ($racerName#$round)", true, outcomeUnknown)
                        assertEquals("racer-first ordinal ($racerName#$round)", 0, ordinal)
                        assertTrue("racer-first must be UNKNOWN-locked ($racerName#$round)", unknownLocked)
                        assertTrue("racer-first primary quarantined ($racerName#$round)", ledger.isKeyQuarantined(primaryKey))
                        assertTrue("racer-first alias quarantined ($racerName#$round)", ledger.isKeyQuarantined(aliasKey))
                    }
                }
            }
        } finally {
            if (workerThreads.none { it.isAlive }) {
                ImageRevocationAuthority.grantConsent()
            }
        }
        Unit
    }

    // === Copilot P2: Valid session & consent but ledger state already locked/corrupted before commit -> fail closed (0 false success) ===
    @Test fun p1a_43_preCommitLedgerLockOrCorruptionFailsClosedWithZeroFalseSuccess() = runBlocking {
        ImageRevocationAuthority.grantConsent()
        try {
            // Sub-case A: State externally marked UNKNOWN right before commit -> keyboard_goal_unknown_locked, outcome_unknown=true, ordinal=0
            run {
                val ledger = InitialProofRenewalLedger()
                val h = Harness(ledger = ledger).apply {
                    editor = editor.copy(nativeEditorId = "precommit-unk-x", resourceId = "com.android.chrome:id/precommit_unk_y")
                }
                val initialId = InitialProofRenewalLedger.resolveEditorIdentity(h.capture())!!
                val ctrl = buildPostPublishHookedControl(h) {
                    ledger.markUnknown(initialId)
                }
                val (o, v, s) = h.observeSequence("가 ", targetControl = ctrl)
                h.nowMs += 12_000L
                val res = h.runSequence("가 ", null, o, v, s, targetControl = ctrl)
                assertFalse("locked ledger before commit must fail closed", res.success)
                assertEquals("keyboard_goal_unknown_locked", res.summary)
                assertEquals("unknown_outcome_locked", res.data["initial_proof_renewal_budget_reason"]?.jsonPrimitive?.content)
                assertEquals(true, res.data["outcome_unknown"]?.jsonPrimitive?.boolean)
                assertEquals(0, ledger.confirmedKeyOrdinalForTesting(checkNotNull(initialId.primaryKey)))
            }

            // Sub-case B: State continuity externally broken (window B mismatch) right before commit -> editor_identity_conflict, outcome_unknown=false, ordinal=0
            run {
                val ledger = InitialProofRenewalLedger()
                val h = Harness(ledger = ledger).apply {
                    windowId = 10
                    editor = editor.copy(nativeEditorId = "precommit-brk-x", resourceId = "com.android.chrome:id/precommit_brk_y")
                }
                val initialId = InitialProofRenewalLedger.resolveEditorIdentity(h.capture())!!
                val competingWindowB = initialId.copy(
                    windowId = 20,
                    continuityAnchor = InitialProofRenewalLedger.computeContinuityAnchor(20, 20, "", "verified-window", 1L),
                )
                val ctrl = buildPostPublishHookedControl(h) {
                    assertFalse(ledger.reserveOrReject(competingWindowB).allowed)
                }
                val (o, v, s) = h.observeSequence("가 ", targetControl = ctrl)
                h.nowMs += 12_000L
                val res = h.runSequence("가 ", null, o, v, s, targetControl = ctrl)
                assertFalse("continuity-broken ledger before commit must fail closed", res.success)
                assertEquals("editor_identity_conflict", res.summary)
                assertEquals("editor_identity_conflict", res.data["initial_proof_renewal_budget_reason"]?.jsonPrimitive?.content)
                assertEquals(false, res.data["outcome_unknown"]?.jsonPrimitive?.boolean)
                assertEquals(0, ledger.confirmedKeyOrdinalForTesting(checkNotNull(initialId.primaryKey)))
            }
        } finally {
            ImageRevocationAuthority.grantConsent()
        }
        Unit
    }

    // === Codex P2 #1: 35 distinct UNKNOWN native+resource pairs do NOT trip quarantineOverflow; 36th healthy editor succeeds ===
    @Test fun p1a_44_thirtyFiveUnknownEditorPairsDoNotTriggerQuarantineOverflowForHealthyEditor() = runBlocking {
        ImageRevocationAuthority.grantConsent()
        try {
            val sharedLedger = InitialProofRenewalLedger()
            val unknownPairs = mutableListOf<Pair<String, String>>()
            for (i in 1..35) {
                val nativeId = "unk-pair-native-$i"
                val resId = "com.android.chrome:id/unk_pair_res_$i"
                unknownPairs += nativeId to resId
                val h = Harness(ledger = sharedLedger).apply {
                    editor = editor.copy(nativeEditorId = nativeId, resourceId = resId)
                    forceUnknownOnPerform = true
                }
                val (o, v, s) = h.observeSequence("가 ")
                val res = h.runSequence("가 ", null, o, v, s)
                assertFalse("pair $i must fail UNKNOWN", res.success)
                assertEquals(true, res.data["outcome_unknown"]?.jsonPrimitive?.boolean)
            }
            assertEquals(35, sharedLedger.trackedGoalCount())
            assertEquals("normal UNKNOWN must not saturate global quarantinedKeys", 0, sharedLedger.trackedQuarantinedKeyCount())

            // 36th unrelated healthy native+resource editor MUST succeed cleanly (no premature quarantineOverflow)!
            val h36 = Harness(ledger = sharedLedger).apply {
                editor = editor.copy(nativeEditorId = "healthy-pair-36", resourceId = "com.android.chrome:id/healthy_res_36")
            }
            val (o36, v36, s36) = h36.observeSequence("가 ")
            h36.nowMs += 12_000L
            val ok36 = h36.runSequence("가 ", null, o36, v36, s36)
            assertTrue("36th unrelated healthy editor must succeed: ${ok36.summary}", ok36.success)
            assertEquals(3, h36.touched.size)
            assertEquals(36, sharedLedger.trackedGoalCount())

            // All 35 UNKNOWN editors remain blocked with UNKNOWN_OUTCOME_LOCKED via BOTH native and resource keys!
            for ((nativeId, resId) in unknownPairs) {
                val nativeOnlyFrame = Harness(ledger = sharedLedger).apply {
                    editor = editor.copy(nativeEditorId = nativeId, resourceId = "")
                }.capture()
                val resOnlyFrame = Harness(ledger = sharedLedger).apply {
                    editor = editor.copy(nativeEditorId = null, resourceId = resId)
                }.capture()
                val nativeRes = sharedLedger.reserveOrReject(InitialProofRenewalLedger.resolveEditorIdentity(nativeOnlyFrame)!!)
                assertFalse("native $nativeId must stay locked", nativeRes.allowed)
                assertEquals(InitialProofRenewalDenialReason.UNKNOWN_OUTCOME_LOCKED, nativeRes.denialReason)

                val resourceRes = sharedLedger.reserveOrReject(InitialProofRenewalLedger.resolveEditorIdentity(resOnlyFrame)!!)
                assertFalse("resource $resId must stay locked", resourceRes.allowed)
                assertEquals(InitialProofRenewalDenialReason.UNKNOWN_OUTCOME_LOCKED, resourceRes.denialReason)
            }
        } finally {
            ImageRevocationAuthority.grantConsent()
        }
        Unit
    }

    // === P1-② (R4): In-flight perform() exception / CancellationException locks UNKNOWN across new observe & new session ===
    @Test fun p1a_10_inFlightPerformExceptionAndCancellationLockGoalAcrossNewObserveAndNewSession() = runBlocking {
        for (throwable in listOf(
            kotlinx.coroutines.CancellationException("cancelled_mid_key"),
            IllegalStateException("binder_crash_mid_key"),
        )) {
            val sharedLedger = InitialProofRenewalLedger()
            val session1 = ControlSession().apply { start() }
            val h1 = Harness(ledger = sharedLedger, active = session1)
            val (obs1, vis1, steps1) = h1.observeSequence("가 ")
            h1.onBeforePerform = { throw throwable }
            var caught: Throwable? = null
            try {
                h1.runSequence("가 ", null, obs1, vis1, steps1)
            } catch (t: Throwable) {
                caught = t
            }
            assertTrue("expected throwable to propagate", caught != null)

            // Subsequent request on SAME editor with brand-new observation AND brand-new session -> 0 renewal, 0 dispatch!
            val session2 = ControlSession().apply { start() }
            val h2 = Harness(ledger = sharedLedger, active = session2)
            val (obs2, vis2, steps2) = h2.observeSequence("가 ")
            val capturesBefore2 = h2.visualCaptures
            h2.nowMs += 12_000L
            val blockedExpired = h2.runSequence("가 ", null, obs2, vis2, steps2)
            assertFalse(blockedExpired.success)
            assertEquals("keyboard_goal_unknown_locked", blockedExpired.summary)
            assertEquals("unknown_outcome_locked", blockedExpired.data["initial_proof_renewal_budget_reason"]?.jsonPrimitive?.content)
            assertEquals(JsonPrimitive(0), blockedExpired.data["initial_proof_renewals"])
            assertEquals(capturesBefore2, h2.visualCaptures)
            assertTrue(h2.touched.isEmpty())

            // Fresh proof on new session ALSO blocked with 0 dispatch!
            val (obs3, vis3, steps3) = h2.observeSequence("가 ")
            val blockedFresh = h2.runSequence("가 ", null, obs3, vis3, steps3)
            assertFalse(blockedFresh.success)
            assertEquals("keyboard_goal_unknown_locked", blockedFresh.summary)
            assertEquals(false, blockedFresh.data["action_attempted"]?.jsonPrimitive?.boolean)
            assertTrue(h2.touched.isEmpty())
        }
    }

    // === P1-③ (R4+Copilot): Real GestureDispatchGate passes Stage 1 at 9,999ms, expires at 10,001ms inside policyRefusal -> 0 dispatchGesture ===
    @Test fun p1a_11_preGestureProofTtlRecheckRefusesExpiryAtFinalTapBoundaryAfterEntryPasses() = runBlocking {
        val h = Harness()
        val capturedFrame = h.capture()
        val proof = checkNotNull(h.visualKeyboard(capturedFrame))
        val session = ControlSession().apply { start() }

        // Direct policy contract checks
        assertNull(VisualActionPolicy.preGestureProofTtlRefusal(proof, proof.at + 9_999L))
        assertNull(VisualActionPolicy.preGestureProofTtlRefusal(proof, proof.at + 10_000L))
        assertEquals("image_expired", VisualActionPolicy.preGestureProofTtlRefusal(proof, proof.at + 10_001L))
        assertEquals("image_clock_invalid", VisualActionPolicy.preGestureProofTtlRefusal(proof, proof.at - 1L))
        assertEquals("image_expired", VisualActionPolicy.preGestureProofTtlRefusal(null, proof.at))

        // Real production GestureDispatchGate.guardAndDispatch:
        // Enters at 9,999ms (Stage 1 passes, policyRefusal runs), clock crosses 10,001ms inside policyRefusal ->
        // Stage 2 immediately refuses with "image_expired" and ZERO onMarkDispatch / dispatchGesture calls!
        var clock = proof.at + 9_999L
        var policyCalls = 0
        var markCalls = 0
        var dispatchGestureCalls = 0
        var refusedReason: String? = null
        val admittedExpired = GestureDispatchGate.guardAndDispatch(
            session = { session },
            expectedEpoch = session.epoch,
            active = { true },
            policyRefusal = {
                policyCalls++
                clock += 2L // 9,999ms -> 10,001ms right before final OS dispatchGesture!
                null
            },
            proof = proof,
            nowMs = { clock },
            onRefused = { refusedReason = it },
            onMarkDispatch = { markCalls++ },
            onDispatch = { dispatchGestureCalls++ },
        )
        assertFalse(admittedExpired)
        assertEquals(1, policyCalls)
        assertEquals("image_expired", refusedReason)
        assertEquals(0, markCalls)
        assertEquals(0, dispatchGestureCalls)

        // Clock moves backward inside policyRefusal -> "image_clock_invalid" with 0 dispatchGesture!
        var backClock = proof.at + 5_000L
        var backRefused: String? = null
        var backDispatches = 0
        val admittedClockInvalid = GestureDispatchGate.guardAndDispatch(
            session = { session },
            expectedEpoch = session.epoch,
            active = { true },
            policyRefusal = {
                backClock = proof.at - 1L
                null
            },
            proof = proof,
            nowMs = { backClock },
            onRefused = { backRefused = it },
            onMarkDispatch = { backDispatches++ },
            onDispatch = { backDispatches++ },
        )
        assertFalse(admittedClockInvalid)
        assertEquals("image_clock_invalid", backRefused)
        assertEquals(0, backDispatches)

        // Already expired before entry (10,001ms) -> Stage 1 fail-fast with 0 Binder/policyRefusal calls and 0 dispatchGesture!
        var fastPolicyCalls = 0
        var fastDispatches = 0
        var fastRefused: String? = null
        val admittedFailFast = GestureDispatchGate.guardAndDispatch(
            session = { session },
            expectedEpoch = session.epoch,
            active = { true },
            policyRefusal = { fastPolicyCalls++; null },
            proof = proof,
            nowMs = { proof.at + 10_001L },
            onRefused = { fastRefused = it },
            onMarkDispatch = { fastDispatches++ },
            onDispatch = { fastDispatches++ },
        )
        assertFalse(admittedFailFast)
        assertEquals("image_expired", fastRefused)
        assertEquals(0, fastPolicyCalls)
        assertEquals(0, fastDispatches)

        // R4 P1 #2: Passes evaluateTwoStageRefusal at 9,999ms -> clock crosses 10,001ms INSIDE onMarkDispatch() ->
        // post-mark gate refuses with "image_expired" and ZERO onDispatch (dispatchGesture) calls!
        var postMarkClock = proof.at + 9_999L
        var postMarkPolicyCalls = 0
        var postMarkMarkCalls = 0
        var postMarkDispatchCalls = 0
        var postMarkRefused: String? = null
        val admittedPostMark = GestureDispatchGate.guardAndDispatch(
            session = { session },
            expectedEpoch = session.epoch,
            active = { true },
            policyRefusal = { postMarkPolicyCalls++; null },
            proof = proof,
            nowMs = { postMarkClock },
            onRefused = { postMarkRefused = it },
            onMarkDispatch = {
                postMarkMarkCalls++
                postMarkClock += 2L // 9,999ms -> 10,001ms inside onMarkDispatch() right before onDispatch()!
            },
            onDispatch = { postMarkDispatchCalls++ },
        )
        assertFalse(admittedPostMark)
        assertEquals(1, postMarkPolicyCalls)
        assertEquals(1, postMarkMarkCalls)
        assertEquals("image_expired", postMarkRefused)
        assertEquals(0, postMarkDispatchCalls)
    }

    // === P1-A Test ③: 12 distinct checkpoints succeed, 13th blocked with goal_cap (0 recapture, 0 dispatch) ===
    @Test fun p1a_3_twelveDistinctCheckpointsSucceedAndThirteenthBlockedWithGoalCap() = runBlocking {
        val h = Harness()
        var prefix: String? = null
        for (i in 1..12) {
            val (obsId, visId, steps) = h.observeSequence("가 ")
            h.nowMs += 12_000L
            val res = h.runSequence("가 ", prefix, obsId, visId, steps)
            assertTrue("round $i failed: ${res.summary}", res.success)
            assertEquals(JsonPrimitive(i), res.data["initial_proof_renewal_budget_used"])
            assertEquals(JsonPrimitive(12), res.data["initial_proof_renewal_budget_max"])
            assertEquals(JsonPrimitive(0), res.data["recovery_budget_total"])
            prefix = h.editor.text
        }
        val touchedBefore13 = h.touched.size
        val (obs13, vis13, steps13) = h.observeSequence("가 ")
        val capturesBefore13 = h.visualCaptures
        h.nowMs += 12_000L
        val blocked13 = h.runSequence("가 ", prefix, obs13, vis13, steps13)
        assertFalse(blocked13.success)
        assertEquals("initial_proof_renewal_budget_exhausted", blocked13.summary)
        assertEquals("goal_cap", blocked13.data["initial_proof_renewal_budget_reason"]?.jsonPrimitive?.content)
        assertEquals(JsonPrimitive(12), blocked13.data["initial_proof_renewal_budget_used"])
        assertEquals(JsonPrimitive(12), blocked13.data["initial_proof_renewal_budget_max"])
        assertEquals(capturesBefore13, h.visualCaptures) // 0 recapture
        assertEquals(touchedBefore13, h.touched.size) // 0 dispatch
    }

    // === P1-A Test ④: Runtime recovery exhausted (3/3) -> 4th blocked without touching initial renewal count ===
    @Test fun p1a_4_runtimeRecoveryExhaustionDoesNotAffectInitialProofRenewalBudget() = runBlocking {
        val h = Harness()
        // First do 1 expired initial renewal -> initial_proof_renewal_budget_used = 1, runtime = 0
        val (obs1, vis1, steps1) = h.observeSequence("가 ")
        h.nowMs += 12_000L
        assertTrue(h.runSequence("가 ", null, obs1, vis1, steps1).success)

        // Now trigger 4 runtime pre-touch display refusals on next segment (fresh proof, 0 initial renewal)
        val (obs2, vis2, steps2) = h.observeSequence("나 ")
        h.forceRuntimeDisplayRefusalCount = 4
        val res = h.runSequence("나 ", "가 ", obs2, vis2, steps2)
        assertFalse(res.success)
        assertEquals(
            "attempt_cap",
            res.data["last_inner_recovery_decision"]?.jsonObject?.get("rejection_reason")?.jsonPrimitive?.content,
        )
        assertEquals(JsonPrimitive(3), res.data["recovery_budget_total"])
        assertEquals(JsonPrimitive(3), res.data["pre_touch_retries"])
        assertEquals(JsonPrimitive(0), res.data["initial_proof_renewals"])
        assertEquals(JsonPrimitive(1), res.data["initial_proof_renewal_budget_used"]) // unchanged!
    }

    // === P1-A Test ⑤: 10s TTL boundary (9999/10000/10001ms + expiry right before OS submission) ===
    @Test fun p1a_5_tenSecondTtlBoundaryAndPreDispatchExpiry() = runBlocking {
        // 9999ms and 10000ms succeed without renewal
        for (age in listOf(9_999L, 10_000L)) {
            val h = Harness()
            val (obsId, visId, steps) = h.observeSequence("가 ")
            h.nowMs += age
            val res = h.runSequence("가 ", null, obsId, visId, steps)
            assertTrue("age=$age failed: ${res.summary}", res.success)
            assertEquals(JsonPrimitive(0), res.data["initial_proof_renewals"])
        }
        // 10001ms triggers initial renewal (fresh proof), and if renewed proof is already 10001ms old -> refused
        run {
            val h = Harness()
            val (obsId, visId, steps) = h.observeSequence("가 ")
            h.nowMs += 10_001L
            // Valid renewal succeeds
            val ok = h.runSequence("가 ", null, obsId, visId, steps)
            assertTrue(ok.summary, ok.success)
            assertEquals(JsonPrimitive(1), ok.data["initial_proof_renewals"])
        }
        // Proof crosses 10s TTL right before OS submission (during actionNative before port.perform) -> 0 OS dispatch!
        run {
            val h = Harness()
            val obs = h.control.observe(includeImage = true, imageScope = "keyboard", keyboardKeyExact = "ㄱ")
            val obsId = obs.data["observation_id"]!!.jsonPrimitive.content
            val visId = obs.data["visual"]!!.jsonObject["visual_id"]!!.jsonPrimitive.content
            val node = obs.data["nodes"]!!.jsonArray.single().jsonObject
            val b = KeyboardImageFallbackPolicy.bounds(node["bounds"]!!.jsonPrimitive.content)!!
            // At 10_000ms it passes line 2129, then advancing clock during presentation/before perform must fail at pre-perform TTL check!
            var calls = 0
            val tickingPort = object : ControlPort by h {
                override suspend fun presentation(phase: ControlSession.VisualPhase, expectedEpoch: Long?) {
                    if (phase == ControlSession.VisualPhase.EXECUTING && calls++ == 0) {
                        h.nowMs += 2L // 10_000 -> 10_002 right before perform()!
                    }
                }
            }
            val ctrl = GenericControl(tickingPort, { true }, now = { h.nowMs })
            val obs2 = ctrl.observe(includeImage = true, imageScope = "keyboard", keyboardKeyExact = "ㄱ")
            val o2 = obs2.data["observation_id"]!!.jsonPrimitive.content
            val v2 = obs2.data["visual"]!!.jsonObject["visual_id"]!!.jsonPrimitive.content
            val n2 = obs2.data["nodes"]!!.jsonArray.single().jsonObject
            val b2 = KeyboardImageFallbackPolicy.bounds(n2["bounds"]!!.jsonPrimitive.content)!!
            h.nowMs += 10_000L
            val res = ctrl.action(buildJsonObject {
                put("action", "visual_key")
                put("session_id", h.active.id)
                put("observation_id", o2)
                put("visual_id", v2)
                put("visual_target_confirmed", true)
                put("node_id", n2["node_id"]!!.jsonPrimitive.int)
                put("image_rect", JsonArray(listOf(b2.left, b2.top, b2.right, b2.bottom).map(::JsonPrimitive)))
            })
            assertFalse(res.success)
            assertEquals("visual_proof_invalid_or_expired", res.data["reason_code"]?.jsonPrimitive?.content)
            assertEquals(false, res.data["action_attempted"]?.jsonPrimitive?.boolean)
            assertTrue(h.touched.isEmpty())
            assertTrue(obsId.isNotEmpty() && visId.isNotEmpty() && b.valid)
        }
    }

    // === P1-A Test ⑥: 60s reviewed-evidence limit (60000 ok, 60001 expired, crossing 60s mid-recapture -> observation_expired, 0 dispatch) ===
    @Test fun p1a_6_sixtySecondReviewLimitBeforeAndDuringRecapture() = runBlocking {
        // 60_000ms exactly -> allowed
        run {
            val h = Harness()
            val (obsId, visId, steps) = h.observeSequence("가 ")
            h.nowMs += 60_000L
            val res = h.runSequence("가 ", null, obsId, visId, steps)
            assertTrue(res.summary, res.success)
            assertEquals(JsonPrimitive(1), res.data["initial_proof_renewals"])
        }
        // 60_001ms -> observation_expired with 0 recapture and 0 dispatch
        run {
            val h = Harness()
            val (obsId, visId, steps) = h.observeSequence("가 ")
            val capturesBefore = h.visualCaptures
            h.nowMs += 60_001L
            val res = h.runSequence("가 ", null, obsId, visId, steps)
            assertFalse(res.success)
            assertEquals("observation_expired", res.summary)
            assertEquals(capturesBefore, h.visualCaptures)
            assertTrue(h.touched.isEmpty())
        }
        // Starts at 59_500ms, crosses 60_000ms DURING recapture -> discards new capture, returns observation_expired, 0 dispatch
        run {
            val h = Harness()
            val (obsId, visId, steps) = h.observeSequence("가 ")
            h.nowMs += 59_500L
            h.onVisualKeyboard = { h.nowMs += 600L } // 59_500 + 600 = 60_100 during recapture!
            val res = h.runSequence("가 ", null, obsId, visId, steps)
            assertFalse(res.success)
            assertEquals("observation_expired", res.summary)
            assertEquals(false, res.data["action_attempted"]?.jsonPrimitive?.boolean)
            assertTrue(h.touched.isEmpty())
        }
    }

    // === P1-A Test ⑦: Single-field tampering during initial proof renewal rejected (0 dispatch, 0 runtime charge) ===
    @Test fun p1a_7_singleFieldTamperingDuringInitialRenewalRefusedWithZeroDispatchAndZeroRuntimeCharge() = runBlocking {
        val mutations = listOf<Pair<String, Harness.() -> Unit>>(
            "allowed_false" to { allowed = false },
            "session_epoch_changed" to { active.pause() },
            "consent_revoked" to { ImageRevocationAuthority.revokeConsent() },
            "editor_replaced" to { editor = editor.copy(nativeEditorId = "different-editor") },
            "caret_or_text_changed" to { editor = editor.copy(text = "x", selectionStart = 1, selectionEnd = 1) },
            "window_changed" to { windowId = 99 },
            "ime_owner_changed" to { imePackage = "com.other.ime" },
            "geometry_changed" to { keyOffset = 8 },
            "pixel_hash_changed" to { pixelHash = "kb-pixels-tampered" },
            "non_increasing_display_generation" to { /* display_window_changed without increasing displayGeneration */ },
        )
        for ((name, mutate) in mutations) {
            val h = Harness()
            if (name == "non_increasing_display_generation") {
                h.forceSourceFailureOnInitial = true
            }
            val (obsId, visId, steps) = h.observeSequence("가 ")
            if (name != "non_increasing_display_generation") {
                h.nowMs += 12_000L
            }
            h.onNextCapture = { h.mutate() }
            val res = h.runSequence("가 ", null, obsId, visId, steps)
            assertFalse("mutation=$name must fail", res.success)
            assertEquals("mutation=$name must not dispatch", 0, h.touched.size)
            assertEquals("mutation=$name action_attempted", false, res.data["action_attempted"]?.jsonPrimitive?.boolean)
            assertEquals("mutation=$name runtime recovery must be 0", JsonPrimitive(0), res.data["recovery_budget_total"])
            assertEquals("mutation=$name pre_touch_retries must be 0", JsonPrimitive(0), res.data["pre_touch_retries"])
        }
        ImageRevocationAuthority.grantConsent()
        Unit
    }

    // === P1-A Test ⑧: 1-key UNKNOWN locks goal -> subsequent same-goal request blocked (0 renewal, 0 dispatch) ===
    @Test fun p1a_8_unknownAfterKeySubmissionLocksGoalAgainstFollowUpRenewalsAndDispatches() = runBlocking {
        val h = Harness()
        val (obs1, vis1, steps1) = h.observeSequence("가 ")
        h.forceUnknownOnPerform = true
        val unknownRes = h.runSequence("가 ", null, obs1, vis1, steps1)
        assertFalse(unknownRes.success)
        assertEquals(true, unknownRes.data["action_attempted"]?.jsonPrimitive?.boolean)
        assertEquals(true, unknownRes.data["outcome_unknown"]?.jsonPrimitive?.boolean)
        assertEquals(1, h.touched.size)

        // Follow-up expired request on same goal -> MUST be blocked immediately with 0 renewal, 0 recapture, 0 dispatch
        h.forceUnknownOnPerform = false
        val (obs2, vis2, steps2) = h.observeSequence("가 ")
        val capturesBefore2 = h.visualCaptures
        h.nowMs += 12_000L
        val blockedExpired = h.runSequence("가 ", null, obs2, vis2, steps2)
        assertFalse(blockedExpired.success)
        assertEquals("keyboard_goal_unknown_locked", blockedExpired.summary)
        assertEquals("unknown_outcome_locked", blockedExpired.data["initial_proof_renewal_budget_reason"]?.jsonPrimitive?.content)
        assertEquals(JsonPrimitive(0), blockedExpired.data["initial_proof_renewals"])
        assertEquals(capturesBefore2, h.visualCaptures)
        assertEquals(1, h.touched.size)

        // Follow-up fresh-proof request on same goal -> ALSO blocked with 0 dispatch!
        val (obs3, vis3, steps3) = h.observeSequence("가 ")
        val blockedFresh = h.runSequence("가 ", null, obs3, vis3, steps3)
        assertFalse(blockedFresh.success)
        assertEquals("keyboard_goal_unknown_locked", blockedFresh.summary)
        assertEquals(false, blockedFresh.data["action_attempted"]?.jsonPrimitive?.boolean)
        assertEquals(1, h.touched.size)
    }

    // === P1-5 Tests (3 cases): cursor_proof_failure 5-enum projection only when selection_source == unverified ===
    @Test fun p1_5_unverifiedSelectionExposesAllFiveCursorProofFailureEnums() = runBlocking {
        val expected = listOf(
            CursorProofFailure.SCREEN_CHANGE_RACE to "screen_change_race",
            CursorProofFailure.IPC_NULL to "ipc_null",
            CursorProofFailure.NONEMPTY_OR_SELECTION to "nonempty_or_selection",
            CursorProofFailure.EDITOR_MISMATCH to "editor_mismatch",
            CursorProofFailure.UNAVAILABLE to "unavailable",
        )
        for ((failure, code) in expected) {
            val h = Harness().apply {
                unverifiedSelection = true
                cursorProofFailure = failure
            }
            val obs = h.control.observe()
            assertTrue(obs.success)
            val kb = obs.data["keyboard"]!!.jsonObject
            assertEquals("unverified", kb["selection_source"]?.jsonPrimitive?.content)
            assertEquals(code, kb["cursor_proof_failure"]?.jsonPrimitive?.content)
        }
    }

    @Test fun p1_5_boundEmptyEditorAndAccessibilityOmitCursorProofFailureKey() = runBlocking {
        // bound_empty_editor -> key MUST be absent even if frame.cursorProofFailure is non-null
        run {
            val h = Harness().apply {
                unverifiedSelection = true
                boundEmptyCursorGeneration = 42L
                cursorProofFailure = CursorProofFailure.IPC_NULL
            }
            val kb = h.control.observe().data["keyboard"]!!.jsonObject
            assertEquals("bound_empty_editor", kb["selection_source"]?.jsonPrimitive?.content)
            assertFalse(kb.containsKey("cursor_proof_failure"))
        }
        // accessibility -> key MUST be absent
        run {
            val h = Harness().apply {
                unverifiedSelection = false
                boundEmptyCursorGeneration = null
                cursorProofFailure = CursorProofFailure.SCREEN_CHANGE_RACE
            }
            val kb = h.control.observe().data["keyboard"]!!.jsonObject
            assertEquals("accessibility", kb["selection_source"]?.jsonPrimitive?.content)
            assertFalse(kb.containsKey("cursor_proof_failure"))
        }
        // unverified with null failure -> key MUST be absent
        run {
            val h = Harness().apply {
                unverifiedSelection = true
                cursorProofFailure = null
            }
            val kb = h.control.observe().data["keyboard"]!!.jsonObject
            assertEquals("unverified", kb["selection_source"]?.jsonPrimitive?.content)
            assertFalse(kb.containsKey("cursor_proof_failure"))
        }
    }

    @Test fun p1_5_keyboardObserveJsonContainsNoUntrustedStrings() = runBlocking {
        val h = Harness().apply {
            unverifiedSelection = true
            cursorProofFailure = CursorProofFailure.EDITOR_MISMATCH
            editor = editor.copy(text = "https://private.invalid/secret private_draft_123")
        }
        val kb = h.control.observe().data["keyboard"]!!.jsonObject
        val serialized = kb.toString()
        assertEquals("unverified", kb["selection_source"]?.jsonPrimitive?.content)
        assertEquals("editor_mismatch", kb["cursor_proof_failure"]?.jsonPrimitive?.content)
        assertNull(kb["text"])
        assertFalse(serialized.contains("private.invalid"))
        assertFalse(serialized.contains("private_draft_123"))
    }
}
