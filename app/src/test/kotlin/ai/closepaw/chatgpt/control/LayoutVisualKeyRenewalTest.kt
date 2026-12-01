package ai.closepaw.chatgpt.control

import ai.closepaw.chatgpt.operations.OperationResult
import ai.closepaw.model.ScreenImage
import ai.closepaw.model.ScreenImageSource
import ai.closepaw.security.ImageRevocationAuthority
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class LayoutVisualKeyRenewalTest {

    @Before
    fun grantConsent() {
        ImageRevocationAuthority.grantConsent()
    }

    @After
    fun clearState() {
        VisualImageCache.clear()
        ImageRevocationAuthority.revokeConsent()
    }

    private class Fixture {
        var nowMs = 1_000_000L
        var active = ControlSession().apply { start() }
        var state = "ko"
        var touchContext = "rot0"
        var windowContext = "verified-window"
        var configRevision = 1L
        var imeBounds = "0 0 1200 150"
        var hanEngBounds = "860 85 900 110"
        var windowVersion = 10L
        var capturePostDelayMs = 0L
        var nativePreScanDelayMs = 0L
        var nativeForceAttemptedOnExpired = false
        var oneShotShiftAutoReturn = false
        var freezeLayoutSwitch = false
        var nextCaptureFailsWith: String? = null
        var nextPixelHash: String? = null
        var onNextFrameCapture: (() -> Unit)? = null
        var nextFrameReason: String? = null
        var reuseProofIdOnNextCapture: String? = null
        var nextCaptureProofAgeOffsetMs = 0L
        var nextCaptureDisclosedAllowed = true
        var onBeforeSecondCapture: (() -> Unit)? = null
        var onBeforeSecondVisualCapture: (() -> Unit)? = null
        var frameCaptures = 0
        var captures = 0
        var nativeChecks = 0
        val dispatchedProofIds = mutableListOf<String>()
        val touchedLabels = mutableListOf<String>()

        private val imePackage = "com.samsung.android.honeyboard"
        private val ime = ControlKeyboard(20, imePackage, "$imePackage/.service.HoneyBoardService", true, true)
        private val frameBounds = TapBounds(0, 0, 1200, 150)

        var editor = ControlNode(
            id = 1,
            resourceId = "com.android.chrome:id/url_bar",
            className = "android.widget.EditText",
            text = "",
            empty = true,
            focused = true,
            editable = true,
            focusable = true,
            selectionStart = 0,
            selectionEnd = 0,
            bounds = "0 0 800 40",
            sourceWindowId = 10,
            sourcePackage = "com.android.chrome",
            nativeEditorId = "chrome-url-bar",
        )

        private val koRows = listOf("ㄱ", "ㅏ", "ㄴ")
        private val koShiftRows = listOf("ㄲ", "ㅏ", "ㄸ")
        private val enRows = listOf("a", "q", "b")
        private val enShiftRows = listOf("A", "Q", "Z")
        private val symRows = listOf("!", "?", "1")

        private fun charNodes(): List<ControlNode> {
            val labels = when (state) {
                "ko" -> koRows
                "ko_shift" -> koShiftRows
                "en" -> enRows
                "en_shift" -> enShiftRows
                "sym" -> symRows
                else -> koRows
            }
            return labels.mapIndexed { idx, label ->
                ControlNode(
                    id = 100 + idx,
                    text = label,
                    keyboardKey = label,
                    clickable = true,
                    textEntryKey = true,
                    visualKeyCandidate = true,
                    bounds = "${idx * 60} 20 ${idx * 60 + 50} 60",
                    parent = 80,
                    sourceWindowId = 20,
                    sourcePackage = imePackage,
                )
            }
        }

        fun shiftNode(): ControlNode = ControlNode(
            id = 338,
            text = "Shift",
            description = "",
            className = "android.widget.Button",
            keyboardKey = "Shift",
            clickable = true,
            textEntryKey = true,
            visualKeyCandidate = true,
            visualKeyChildCount = 0,
            bounds = "40 85 120 110",
            sourceWindowId = 20,
            sourcePackage = imePackage,
        )

        fun symbolOrReturnNode(): ControlNode {
            val label = if (state == "sym") "가나다" else "!#1"
            return ControlNode(
                id = 339,
                text = label,
                description = "",
                className = "android.widget.Button",
                keyboardKey = label,
                clickable = true,
                textEntryKey = true,
                visualKeyCandidate = true,
                visualKeyChildCount = 0,
                bounds = "40 115 120 140",
                sourceWindowId = 20,
                sourcePackage = imePackage,
            )
        }

        private fun spaceNode(): ControlNode = ControlNode(
            id = 199,
            text = "",
            description = "",
            className = "android.view.ViewGroup",
            bounds = "165 82 325 112",
            parent = 80,
            sourceWindowId = 20,
            sourcePackage = imePackage,
            clickable = false,
            textEntryKey = false,
            visualKeyCandidate = false,
            keyboardImageCandidate = true,
            visualKeyChildCount = 0,
        )

        private fun spaceNeighbors(): List<ControlNode> = listOf("," to "140 82 165 112", "." to "325 82 350 112").mapIndexed { idx, (label, bounds) ->
            ControlNode(
                id = 70 + idx,
                text = label,
                keyboardKey = label,
                bounds = bounds,
                parent = 80,
                sourceWindowId = 20,
                sourcePackage = imePackage,
                clickable = true,
                textEntryKey = true,
                visualKeyCandidate = true,
            )
        }

        fun hanEngNode(): ControlNode = ControlNode(
            id = 337,
            text = "",
            description = if (state == "ko") "영어(미국)로 변경" else "한국어로 변경",
            className = "android.view.ViewGroup",
            keyboardKey = "한/영",
            clickable = false,
            textEntryKey = false,
            visualKeyCandidate = true,
            visualKeyChildCount = 1,
            bounds = hanEngBounds,
            sourceWindowId = 20,
            sourcePackage = imePackage,
        )

        private var lastVisualFailure = "visual_observation_unavailable"

        val port = object : ControlPort {
            override val validatesAtNativeBoundary = true
            override fun session(): ControlSession? = active
            override suspend fun apps(filter: String): JsonArray = JsonArray(emptyList())
            override fun visualFailure(): String = lastVisualFailure

            override suspend fun capture(): ControlFrame {
                frameCaptures++
                if (frameCaptures == 2) onBeforeSecondCapture?.invoke()
                onNextFrameCapture?.also { onNextFrameCapture = null }?.invoke()
                return ControlFrame(
                    reason = nextFrameReason.also { nextFrameReason = null },
                    packageName = "com.android.chrome",
                    windowId = 10,
                    fingerprint = "${editor.text}/$state/$windowContext/$touchContext/$configRevision/$hanEngBounds/${editor.selectionEnd}",
                    nodes = listOf(editor, hanEngNode(), shiftNode(), symbolOrReturnNode(), spaceNode()) + charNodes() + spaceNeighbors(),
                    touchContext = touchContext,
                    windowContext = windowContext,
                    configurationRevision = configRevision,
                    keyboard = ime,
                    inputTargetId = editor.id,
                    inputTarget = editor,
                    foregroundWindowId = 10,
                )
            }

            override suspend fun visualKeyboard(frame: ControlFrame): VisualTargetProof? {
                captures++
                if (captures == 2) onBeforeSecondVisualCapture?.invoke()
                nextCaptureFailsWith?.let { reason ->
                    nextCaptureFailsWith = null
                    lastVisualFailure = reason
                    return null
                }
                val proofAt = nowMs - nextCaptureProofAgeOffsetMs
                nextCaptureProofAgeOffsetMs = 0L
                val allowedNow = nextCaptureDisclosedAllowed
                nextCaptureDisclosedAllowed = true
                // Simulate post-capture accessibility scan + 75ms drain BEFORE publish stamps observation.at
                nowMs += capturePostDelayMs
                val base = VisualTargetProof(
                    image = ScreenImage(1200, 150, "image/jpeg", byteArrayOf(1, 2, 3), ScreenImageSource.ACCESSIBILITY_SCREENSHOT),
                    pixelHash = nextPixelHash.also { nextPixelHash = null } ?: "kb-pixels-$state",
                    window = frameBounds,
                    context = "context",
                    at = proofAt,
                    scope = "keyboard",
                    sourceWindowId = 20,
                    sourceDisplayId = 0,
                    rotation = 0,
                    imeBounds = imeBounds,
                    sourceImeWindowId = 20,
                    displayGeneration = windowVersion,
                    disclosedRegions = listOf(frameBounds),
                    sourceDisclosureAllowed = { allowedNow },
                )
                val forcedId = reuseProofIdOnNextCapture?.also { reuseProofIdOnNextCapture = null }
                return if (forcedId != null) base.copy(id = forcedId) else base
            }

            override suspend fun perform(frame: ControlFrame, input: JsonObject, node: ControlNode?): ControlEffect {
                nativeChecks++
                nowMs += nativePreScanDelayMs
                val proof = frame.visual ?: return ControlEffect(false, false, "visual_observation_required")
                if (!proof.sourceDisclosureAllowed()) return ControlEffect(false, false, VISUAL_SOURCE_REFUSED)
                val age = nowMs - proof.at
                if (input["visual_id"]?.jsonPrimitive?.content != proof.id ||
                    input["visual_target_confirmed"]?.jsonPrimitive?.boolean != true ||
                    age !in 0L..VisualActionPolicy.maxProofAgeMs(proof)
                ) {
                    return ControlEffect(
                        attempted = nativeForceAttemptedOnExpired,
                        acknowledged = false,
                        reason = "visual_proof_invalid_or_expired",
                    )
                }
                dispatchedProofIds += proof.id
                val key = node?.let {
                    if (it.keyboardImageCandidate) KeyboardImageFallbackPolicy.key(input["image_key_label"]?.jsonPrimitive?.content)
                    else VisualKeyboardPolicy.identifyCandidate(it, frame.keyboard)
                } ?: return ControlEffect(false, false, "keyboard_key_unrecognized")
                touchedLabels += key.label
                if (key.kind == KeyboardKeyPolicy.Kind.LAYOUT) {
                    if (!freezeLayoutSwitch) {
                        state = when (key.label) {
                            "한/영" -> if (state == "ko" || state == "ko_shift") "en" else "ko"
                            "Shift" -> when (state) {
                                "ko" -> "ko_shift"
                                "ko_shift" -> "ko"
                                "en" -> "en_shift"
                                "en_shift" -> "en"
                                else -> state
                            }
                            "!#1" -> "sym"
                            "가나다" -> "ko"
                            else -> state
                        }
                    }
                } else {
                    val nextText = if (key.kind == KeyboardKeyPolicy.Kind.SPACE) {
                        editor.text + " "
                    } else {
                        HangulKeyComposer.append(editor.text, key.label)
                    }
                    editor = editor.copy(
                        text = nextText,
                        empty = nextText.isEmpty(),
                        selectionStart = nextText.length,
                        selectionEnd = nextText.length,
                    )
                    if (oneShotShiftAutoReturn && (state == "en_shift" || state == "ko_shift")) {
                        state = if (state == "en_shift") "en" else "ko"
                    }
                }
                return ControlEffect(true, true, "ok")
            }

            override suspend fun captureAfter(frame: ControlFrame, input: JsonObject): ControlFrame = capture()
        }

        val control = GenericControl(port, allowed = { true }, now = { nowMs })

        fun rectOf(bounds: String): JsonArray =
            JsonArray(bounds.split(' ').map { JsonPrimitive(it.toInt()) })

        fun actionInput(
            observed: OperationResult,
            node: ControlNode,
            confirmed: Boolean = true,
            overrideVisualId: String? = null,
        ): JsonObject = buildJsonObject {
            put("session_id", active.id)
            put("observation_id", observed.data["observation_id"]!!.jsonPrimitive.content)
            put("action", "visual_key")
            put("node_id", node.id)
            put("visual_id", overrideVisualId ?: observed.data["visual"]!!.let { (it as JsonObject)["visual_id"]!!.jsonPrimitive.content })
            put("visual_target_confirmed", confirmed)
            put("image_rect", rectOf(node.bounds))
        }
    }

    @Test
    fun preDispatchExpiredLayoutProofRenewsOnceAndSwitchesKoreanToEnglish() = runBlocking {
        val f = Fixture()
        val observed = f.control.observe(includeImage = true, imageScope = "keyboard", keyboardKeyExact = "한/영")
        assertTrue(observed.summary, observed.success)
        val oldVisualId = (observed.data["visual"] as JsonObject)["visual_id"]!!.jsonPrimitive.content

        // External visual review round-trip exceeds 10s proof TTL, still within 60s observation limit.
        f.nowMs += 12_500L
        val result = f.control.action(f.actionInput(observed, f.hanEngNode()))

        assertTrue(result.summary, result.success)
        assertEquals("en", f.state)
        assertEquals(2, f.captures)
        assertEquals(1, f.nativeChecks) // Expired proof never reached native dispatch!
        assertEquals(1, f.dispatchedProofIds.size)
        assertNotEquals(oldVisualId, f.dispatchedProofIds.single())
        assertEquals(1, result.data["initial_proof_renewals"]?.jsonPrimitive?.int)
        assertEquals(12_500L, result.data["initial_proof_age_ms"]?.jsonPrimitive?.long)
        assertEquals("image_expired", result.data["initial_proof_reason_code"]?.jsonPrimitive?.content)
        assertEquals("pre_dispatch", result.data["layout_renewal_trigger"]?.jsonPrimitive?.content)
        assertTrue((result.data["proof_age_ms"]?.jsonPrimitive?.long ?: Long.MAX_VALUE) <= 10_000L)
    }

    @Test
    fun nativeBoundaryExpiryDuringScanRenewsOnceAndSucceeds() = runBlocking {
        val f = Fixture().apply {
            capturePostDelayMs = 800L   // Δ1 = observation.at - proof.at
            nativePreScanDelayMs = 722L // Δ2 = native_action pre-scan before L1542
        }
        val observed = f.control.observe(includeImage = true, imageScope = "keyboard", keyboardKeyExact = "한/영")
        assertTrue(observed.summary, observed.success)
        val oldVisualId = (observed.data["visual"] as JsonObject)["visual_id"]!!.jsonPrimitive.content

        // Matches real device 60a74865: observation_age_ms=8634 (<10s), proof_age at entry=9434 (<10s),
        // crosses 10_000ms inside native pre-scan (9434 + 722 = 10156ms) with action_attempted=false!
        f.nowMs += 8_634L
        val result = f.control.action(f.actionInput(observed, f.hanEngNode()))

        assertTrue(result.summary, result.success)
        assertEquals("en", f.state)
        assertEquals(2, f.captures)
        assertEquals(2, f.nativeChecks) // 1st failed no-touch expiry, 2nd succeeded with fresh proof
        assertEquals(listOf("한/영"), f.touchedLabels)
        assertEquals(1, f.dispatchedProofIds.size)
        assertNotEquals(oldVisualId, f.dispatchedProofIds.single())
        assertEquals(1, result.data["initial_proof_renewals"]?.jsonPrimitive?.int)
        assertEquals("native_boundary", result.data["layout_renewal_trigger"]?.jsonPrimitive?.content)
        assertTrue((result.data["initial_proof_age_ms"]?.jsonPrimitive?.long ?: 0L) > 10_000L)
        assertTrue((result.data["proof_age_ms"]?.jsonPrimitive?.long ?: Long.MAX_VALUE) <= 10_000L)
    }

    @Test
    fun layoutRenewalPreservesKeyboardCheckpointForMixedPrefixContinuation() = runBlocking {
        val f = Fixture()
        // 1) Korean sequence with reuse_key_map=true establishes keyboardCheckpoint ("가")
        val koObs = f.control.observe(
            includeImage = true,
            imageScope = "keyboard",
            keyboardSequenceLabels = listOf("ㄱ", "ㅏ"),
        )
        assertTrue(koObs.summary, koObs.success)
        val koVisId = (koObs.data["visual"] as JsonObject)["visual_id"]!!.jsonPrimitive.content
        val koSeq = f.control.visualKeySequence(buildJsonObject {
            put("session_id", f.active.id)
            put("observation_id", koObs.data["observation_id"]!!.jsonPrimitive.content)
            put("visual_id", koVisId)
            put("visual_target_confirmed", true)
            put("reuse_key_map", true)
            put("text", "가")
            put("steps", buildJsonArray {
                listOf(Triple(100, "ㄱ", "0 20 50 60"), Triple(101, "ㅏ", "60 20 110 60"))
                    .forEach { (id, label, bounds) ->
                        add(buildJsonObject {
                            put("node_id", id); put("label", label); put("image_rect", f.rectOf(bounds))
                        })
                    }
            })
        })
        assertTrue(koSeq.summary, koSeq.success)
        assertEquals("가", f.editor.text)

        // 2) Layout switch ko -> en with >10s visual review delay triggers renewal and preserves checkpoint
        val swObs = f.control.observe(includeImage = true, imageScope = "keyboard", keyboardKeyExact = "한/영")
        assertTrue(swObs.summary, swObs.success)
        f.nowMs += 14_000L
        val swRes = f.control.action(f.actionInput(swObs, f.hanEngNode()))
        assertTrue(swRes.summary, swRes.success)
        assertEquals("en", f.state)
        assertEquals(1, swRes.data["initial_proof_renewals"]?.jsonPrimitive?.int)

        // 3) English continuation using expected_prefix="가" and layout_witness_labels=["a", "q"] succeeds
        val enObs = f.control.observe(
            includeImage = true,
            imageScope = "keyboard",
            keyboardSequenceLabels = listOf("a", "q", "b"),
        )
        assertTrue(enObs.summary, enObs.success)
        val enVisId = (enObs.data["visual"] as JsonObject)["visual_id"]!!.jsonPrimitive.content
        val enSeq = f.control.visualKeySequence(buildJsonObject {
            put("session_id", f.active.id)
            put("observation_id", enObs.data["observation_id"]!!.jsonPrimitive.content)
            put("visual_id", enVisId)
            put("visual_target_confirmed", true)
            put("reuse_key_map", true)
            put("expected_prefix", "가")
            put("layout_witness_labels", buildJsonArray { add(JsonPrimitive("a")); add(JsonPrimitive("q")) })
            put("text", "ab")
            put("steps", buildJsonArray {
                listOf(Triple(100, "a", "0 20 50 60"), Triple(102, "b", "120 20 170 60"))
                    .forEach { (id, label, bounds) ->
                        add(buildJsonObject {
                            put("node_id", id); put("label", label); put("image_rect", f.rectOf(bounds))
                        })
                    }
            })
        })
        assertTrue(enSeq.summary, enSeq.success)
        assertEquals("가ab", f.editor.text)
        assertEquals(3, f.editor.selectionEnd)
    }

    private suspend fun Fixture.typeKeys(
        text: String,
        prefix: String?,
        witnesses: List<String>,
        keys: List<Triple<Int, String, String>>,
    ): OperationResult {
        val proof = control.observe(includeImage = true, imageScope = "keyboard",
            keyboardSequenceLabels = (keys.map { it.second } + witnesses).distinct())
        assertTrue(proof.summary, proof.success)
        return control.visualKeySequence(buildJsonObject {
            put("session_id", active.id)
            put("observation_id", proof.data["observation_id"]!!.jsonPrimitive.content)
            put("visual_id", (proof.data["visual"] as JsonObject)["visual_id"]!!.jsonPrimitive.content)
            put("visual_target_confirmed", true)
            put("reuse_key_map", true)
            put("text", text)
            prefix?.let { put("expected_prefix", it) }
            if (witnesses.isNotEmpty()) put("layout_witness_labels", JsonArray(witnesses.map { JsonPrimitive(it) }))
            put("steps", buildJsonArray {
                keys.forEach { (id, label, bounds) ->
                    add(buildJsonObject {
                        put("node_id", id)
                        put("label", label)
                        put("image_rect", rectOf(bounds))
                    })
                }
            })
        })
    }

    @Test
    fun noTouchRenewalRefusalRequiresFreshEditorAndNewConfirmationBeforeResuming() = runBlocking {
        val scenarios = listOf("pixel_change", "capture_error", "missing_frame", "invalidated",
            "consent_changed", "editor_changed", "selection_changed", "session_changed", "unknown")
        for (scenario in scenarios) {
            val f = Fixture()
            val ko = f.typeKeys("가", null, emptyList(),
                listOf(Triple(100, "ㄱ", "0 20 50 60"), Triple(101, "ㅏ", "60 20 110 60")))
            assertTrue("$scenario: ${ko.summary}", ko.success)
            val unknown = scenario == "unknown"
            val nativeBoundary = scenario == "capture_error" || unknown
            if (nativeBoundary) f.capturePostDelayMs = 800L
            val anchor = f.control.observe(includeImage = true, imageScope = "keyboard", keyboardKeyExact = "한/영")
            assertTrue(anchor.summary, anchor.success)
            if (nativeBoundary) {
                f.nativePreScanDelayMs = 722L
                if (unknown) f.nativeForceAttemptedOnExpired = true
                else f.nextCaptureFailsWith = "screenshot_conversion_failed"
                f.nowMs += 8_634L
            } else {
                f.nextPixelHash = "changed-semantic-key-proof"
                f.nowMs += 12_000L
                if (scenario != "pixel_change") {
                    // First capture belongs to renewal. The next is the post-refusal editor recheck.
                    f.onNextFrameCapture = {
                        f.onNextFrameCapture = {
                            when (scenario) {
                                "missing_frame" -> f.nextFrameReason = "fixture_no_frame"
                                "invalidated" -> f.control.invalidate()
                                "editor_changed" -> f.editor = f.editor.copy(nativeEditorId = "other-editor")
                                "selection_changed" -> f.editor = f.editor.copy(selectionStart = 0)
                                "session_changed" -> f.active = ControlSession().apply { start() }
                                "consent_changed" -> {
                                    ImageRevocationAuthority.revokeConsent()
                                    ImageRevocationAuthority.grantConsent()
                                }
                                else -> Unit
                            }
                        }
                    }
                }
            }
            val checksBefore = f.nativeChecks
            val touchesBefore = f.touchedLabels.toList()
            val editorBefore = f.editor
            val failed = f.control.action(f.actionInput(anchor, f.hanEngNode()))
            assertFalse("$scenario: ${failed.summary}", failed.success)
            val reason = when {
                unknown -> "visual_proof_invalid_or_expired"
                nativeBoundary -> "keyboard_layout_proof_renewal_failed"
                else -> "keyboard_layout_reconfirmation_required"
            }
            assertEquals(reason, failed.data["reason_code"]?.jsonPrimitive?.content)
            assertEquals(unknown, failed.data["action_attempted"]?.jsonPrimitive?.boolean)
            assertEquals(unknown, failed.data["outcome_unknown"]?.jsonPrimitive?.boolean)
            assertEquals(if (nativeBoundary) 1 else 0, f.nativeChecks - checksBefore)
            assertEquals(touchesBefore, f.touchedLabels)
            assertEquals("가", f.editor.text)
            assertEquals(if (scenario == "selection_changed") 0 else 1, f.editor.selectionStart)
            assertEquals(1, f.editor.selectionEnd)
            val stale = f.control.action(f.actionInput(anchor, f.hanEngNode()))
            assertFalse(stale.success)
            if (!unknown) assertEquals("observation_required", stale.data["reason_code"]?.jsonPrimitive?.content)
            // Return to the original editor before the caller's fresh request to detect stale authority.
            f.editor = editorBefore
            f.nativePreScanDelayMs = 0L
            f.capturePostDelayMs = 0L
            val fresh = f.control.observe(includeImage = true, imageScope = "keyboard", keyboardKeyExact = "한/영")
            assertTrue(fresh.summary, fresh.success)
            val transitioned = f.control.action(f.actionInput(fresh, f.hanEngNode()))
            assertTrue(transitioned.summary, transitioned.success)
            assertEquals(touchesBefore + "한/영", f.touchedLabels)
            val continuation = f.typeKeys("ab", "가", listOf("a", "q"),
                listOf(Triple(100, "a", "0 20 50 60"), Triple(102, "b", "120 20 170 60")))
            if (scenario == "pixel_change" || scenario == "capture_error") {
                assertTrue("$scenario: ${continuation.summary}", continuation.success)
                assertEquals("가ab", f.editor.text)
            } else {
                assertEquals("keyboard_sequence_prefix_unverified",
                    continuation.data["reason_code"]?.jsonPrimitive?.content)
                assertEquals("가", f.editor.text)
                assertEquals(touchesBefore + "한/영", f.touchedLabels)
            }
        }
    }

    @Test
    fun observationPast60sLimitRefusesWithoutRenewal() = runBlocking {
        val f = Fixture()
        val observed = f.control.observe(includeImage = true, imageScope = "keyboard", keyboardKeyExact = "한/영")
        f.nowMs += 60_001L

        val result = f.control.action(f.actionInput(observed, f.hanEngNode()))
        assertFalse(result.success)
        assertEquals("observation_expired", result.data["reason_code"]?.jsonPrimitive?.content)
        assertEquals(false, result.data["action_attempted"]?.jsonPrimitive?.boolean)
        assertEquals(1, f.captures)
        assertEquals(0, f.nativeChecks)
    }

    @Test
    fun unconfirmedOrWrongVisualIdRefusesWithoutRenewal() = runBlocking {
        val f1 = Fixture()
        val obs1 = f1.control.observe(includeImage = true, imageScope = "keyboard", keyboardKeyExact = "한/영")
        f1.nowMs += 12_000L
        val r1 = f1.control.action(f1.actionInput(obs1, f1.hanEngNode(), confirmed = false))
        assertFalse(r1.success)
        assertEquals("visual_proof_invalid_or_expired", r1.data["reason_code"]?.jsonPrimitive?.content)
        assertEquals(12_000L, r1.data["proof_age_ms"]?.jsonPrimitive?.long)
        assertEquals(1, f1.captures)
        assertEquals(0, f1.nativeChecks)

        val f2 = Fixture()
        val obs2 = f2.control.observe(includeImage = true, imageScope = "keyboard", keyboardKeyExact = "한/영")
        f2.nowMs += 12_000L
        val r2 = f2.control.action(f2.actionInput(obs2, f2.hanEngNode(), overrideVisualId = "wrong-id"))
        assertFalse(r2.success)
        assertEquals("visual_proof_invalid_or_expired", r2.data["reason_code"]?.jsonPrimitive?.content)
        assertEquals(1, f2.captures)
        assertEquals(0, f2.nativeChecks)
    }

    @Test
    fun consentOrSessionRevocationDuringRenewalFailsClosed() = runBlocking {
        val fConsent = Fixture().apply {
            onBeforeSecondVisualCapture = { ImageRevocationAuthority.revokeConsent() }
        }
        val obs1 = fConsent.control.observe(includeImage = true, imageScope = "keyboard", keyboardKeyExact = "한/영")
        fConsent.nowMs += 12_000L
        val r1 = fConsent.control.action(fConsent.actionInput(obs1, fConsent.hanEngNode()))
        assertFalse(r1.success)
        assertEquals("screen_share_revoked", r1.data["reason_code"]?.jsonPrimitive?.content)
        assertEquals(false, r1.data["action_attempted"]?.jsonPrimitive?.boolean)
        assertEquals(0, fConsent.nativeChecks)

        ImageRevocationAuthority.grantConsent()
        val fSession = Fixture().apply {
            onBeforeSecondVisualCapture = { active.end() }
        }
        val obs2 = fSession.control.observe(includeImage = true, imageScope = "keyboard", keyboardKeyExact = "한/영")
        fSession.nowMs += 12_000L
        val r2 = fSession.control.action(fSession.actionInput(obs2, fSession.hanEngNode()))
        assertFalse(r2.success)
        assertEquals("control_session_changed_observe_again", r2.data["reason_code"]?.jsonPrimitive?.content)
        assertEquals(false, r2.data["action_attempted"]?.jsonPrimitive?.boolean)
        assertEquals(0, fSession.nativeChecks)
    }

    @Test
    fun environmentEditorGeometryOrProofDriftDuringRenewalFailsClosed() = runBlocking {
        val driftCases: List<Pair<String, Fixture.() -> Unit>> = listOf(
            "editor_value_changed" to {
                onBeforeSecondCapture = { editor = editor.copy(text = "x", empty = false, selectionStart = 1, selectionEnd = 1) }
            },
            "layout_key_moved" to {
                onBeforeSecondCapture = { hanEngBounds = "865 85 905 110" }
            },
            "touch_context_changed" to {
                onBeforeSecondCapture = { touchContext = "rot90" }
            },
            "ime_bounds_changed" to {
                onBeforeSecondVisualCapture = { imeBounds = "0 10 1200 150" }
            },
            "stale_proof_id_reused" to {
                onBeforeSecondVisualCapture = { /* set dynamically below */ }
            },
            "renewed_proof_expired" to {
                onBeforeSecondVisualCapture = { nextCaptureProofAgeOffsetMs = 10_001L }
            },
        )
        for ((name, configure) in driftCases) {
            val f = Fixture().apply(configure)
            val obs = f.control.observe(includeImage = true, imageScope = "keyboard", keyboardKeyExact = "한/영")
            val oldId = (obs.data["visual"] as JsonObject)["visual_id"]!!.jsonPrimitive.content
            if (name == "stale_proof_id_reused") {
                f.onBeforeSecondVisualCapture = { f.reuseProofIdOnNextCapture = oldId }
            }
            f.nowMs += 12_000L
            val res = f.control.action(f.actionInput(obs, f.hanEngNode()))
            assertFalse("$name must fail closed", res.success)
            assertEquals("$name reason", "keyboard_layout_environment_changed", res.data["reason_code"]?.jsonPrimitive?.content)
            assertEquals("$name zero touch", false, res.data["action_attempted"]?.jsonPrimitive?.boolean)
            assertEquals("$name not unknown", false, res.data["outcome_unknown"]?.jsonPrimitive?.boolean)
            assertEquals("$name zero native calls", 0, f.nativeChecks)
        }
    }

    @Test
    fun renewalObserveFailurePropagatesObservationReasonAndFailsClosed() = runBlocking {
        val f = Fixture().apply {
            onBeforeSecondVisualCapture = { nextCaptureFailsWith = "display_window_changed_during_capture" }
        }
        val obs = f.control.observe(includeImage = true, imageScope = "keyboard", keyboardKeyExact = "한/영")
        f.nowMs += 12_000L
        val res = f.control.action(f.actionInput(obs, f.hanEngNode()))
        assertFalse(res.success)
        assertEquals("keyboard_layout_proof_renewal_failed", res.data["reason_code"]?.jsonPrimitive?.content)
        assertEquals("display_window_changed_during_capture", res.data["observation_reason_code"]?.jsonPrimitive?.content)
        assertEquals(false, res.data["action_attempted"]?.jsonPrimitive?.boolean)
        assertEquals(false, res.data["outcome_unknown"]?.jsonPrimitive?.boolean)
        assertEquals(1, res.data["initial_proof_renewals"]?.jsonPrimitive?.int)
        assertEquals(0, f.nativeChecks)
    }

    @Test
    fun attemptedOutcomeNeverRetriesAndMaxOneRenewalCapped() = runBlocking {
        // Case A: native returned attempted=true -> MUST NOT renew or replay!
        val fAttempted = Fixture().apply {
            capturePostDelayMs = 800L
            nativePreScanDelayMs = 700L
            nativeForceAttemptedOnExpired = true
        }
        val obsA = fAttempted.control.observe(includeImage = true, imageScope = "keyboard", keyboardKeyExact = "한/영")
        fAttempted.nowMs += 8_700L
        val resA = fAttempted.control.action(fAttempted.actionInput(obsA, fAttempted.hanEngNode()))
        assertFalse(resA.success)
        assertEquals(true, resA.data["action_attempted"]?.jsonPrimitive?.boolean)
        assertEquals(true, resA.data["outcome_unknown"]?.jsonPrimitive?.boolean)
        assertEquals(1, fAttempted.captures)
        assertEquals(1, fAttempted.nativeChecks)

        // Case B: renewed proof ALSO expires during 2nd native pre-scan -> capped at 1 renewal!
        val fCap = Fixture().apply {
            nativePreScanDelayMs = 10_500L
        }
        val obsB = fCap.control.observe(includeImage = true, imageScope = "keyboard", keyboardKeyExact = "한/영")
        fCap.nowMs += 12_000L // Triggers pre_dispatch renewal #1, then 2nd proof expires inside native_action!
        val resB = fCap.control.action(fCap.actionInput(obsB, fCap.hanEngNode()))
        assertFalse(resB.success)
        assertEquals("visual_proof_invalid_or_expired", resB.data["reason_code"]?.jsonPrimitive?.content)
        assertEquals(false, resB.data["action_attempted"]?.jsonPrimitive?.boolean)
        assertEquals(1, resB.data["initial_proof_renewals"]?.jsonPrimitive?.int)
        assertEquals(2, fCap.captures) // Initial + exactly 1 renewal, never a 3rd capture!
        assertEquals(1, fCap.nativeChecks)
    }

    @Test
    fun nonLayoutVisualKeyAndRevokedSourceNeverRenew() = runBlocking {
        // Non-LAYOUT character key must NOT renew on expiry
        val fChar = Fixture()
        val obsChar = fChar.control.observe(includeImage = true, imageScope = "keyboard", keyboardKeyExact = "ㄱ")
        val charNode = ControlNode(
            id = 100, text = "ㄱ", keyboardKey = "ㄱ", clickable = true, textEntryKey = true,
            visualKeyCandidate = true, bounds = "0 20 50 60", parent = 80, sourceWindowId = 20,
            sourcePackage = "com.samsung.android.honeyboard",
        )
        fChar.nowMs += 12_000L
        val resChar = fChar.control.action(fChar.actionInput(obsChar, charNode))
        assertFalse(resChar.success)
        assertEquals("visual_proof_invalid_or_expired", resChar.data["reason_code"]?.jsonPrimitive?.content)
        assertEquals(1, fChar.captures)
        assertEquals(0, fChar.nativeChecks)

        // Revoked sourceDisclosureAllowed must fail VISUAL_SOURCE_REFUSED without renewal
        val fRevoked = Fixture().apply { nextCaptureDisclosedAllowed = false }
        val obsRevoked = fRevoked.control.observe(includeImage = true, imageScope = "keyboard", keyboardKeyExact = "한/영")
        fRevoked.nowMs += 12_000L
        val resRevoked = fRevoked.control.action(fRevoked.actionInput(obsRevoked, fRevoked.hanEngNode()))
        assertFalse(resRevoked.success)
        assertEquals(VISUAL_SOURCE_REFUSED, resRevoked.data["reason_code"]?.jsonPrimitive?.content)
        assertEquals(1, fRevoked.captures)
        assertEquals(0, fRevoked.nativeChecks)
    }

    @Test
    fun symbolPageAndReturnToKoreanRenewalWithWitnessAndMixedPrefix() = runBlocking {
        val f = Fixture()
        // 1) Type "가" on Korean keyboard
        val koObs = f.control.observe(includeImage = true, imageScope = "keyboard", keyboardSequenceLabels = listOf("ㄱ", "ㅏ"))
        assertTrue(koObs.summary, koObs.success)
        val koVis = (koObs.data["visual"] as JsonObject)["visual_id"]!!.jsonPrimitive.content
        val koSeq = f.control.visualKeySequence(buildJsonObject {
            put("session_id", f.active.id)
            put("observation_id", koObs.data["observation_id"]!!.jsonPrimitive.content)
            put("visual_id", koVis); put("visual_target_confirmed", true); put("reuse_key_map", true)
            put("text", "가")
            put("steps", buildJsonArray {
                listOf(Triple(100, "ㄱ", "0 20 50 60"), Triple(101, "ㅏ", "60 20 110 60")).forEach { (id, l, b) ->
                    add(buildJsonObject { put("node_id", id); put("label", l); put("image_rect", f.rectOf(b)) })
                }
            })
        })
        assertTrue(koSeq.summary, koSeq.success)

        // 2) Switch to symbol page via "!#1" with >10s external review delay (proof renewal!)
        val symSwitchObs = f.control.observe(includeImage = true, imageScope = "keyboard", keyboardKeyExact = "!#1")
        assertTrue(symSwitchObs.summary, symSwitchObs.success)
        f.nowMs += 13_000L
        val symSwitchRes = f.control.action(f.actionInput(symSwitchObs, f.symbolOrReturnNode()))
        assertTrue(symSwitchRes.summary, symSwitchRes.success)
        assertEquals("sym", f.state)
        assertEquals(1, symSwitchRes.data["initial_proof_renewals"]?.jsonPrimitive?.int)

        // 3) Type "!" with symbol witness ["!", "?"] and expected_prefix="가"
        val symObs = f.control.observe(includeImage = true, imageScope = "keyboard", keyboardSequenceLabels = listOf("!", "?"))
        assertTrue(symObs.summary, symObs.success)
        val symVis = (symObs.data["visual"] as JsonObject)["visual_id"]!!.jsonPrimitive.content
        val symSeq = f.control.visualKeySequence(buildJsonObject {
            put("session_id", f.active.id)
            put("observation_id", symObs.data["observation_id"]!!.jsonPrimitive.content)
            put("visual_id", symVis); put("visual_target_confirmed", true); put("reuse_key_map", true)
            put("expected_prefix", "가")
            put("layout_witness_labels", buildJsonArray { add(JsonPrimitive("!")); add(JsonPrimitive("?")) })
            put("text", "!")
            put("steps", buildJsonArray {
                add(buildJsonObject { put("node_id", 100); put("label", "!"); put("image_rect", f.rectOf("0 20 50 60")) })
            })
        })
        assertTrue(symSeq.summary, symSeq.success)
        assertEquals("가!", f.editor.text)

        // 4) Return to Korean via "가나다" with >10s delay, then continue "나" with Korean witness ["ㄱ", "ㅏ"]
        val retObs = f.control.observe(includeImage = true, imageScope = "keyboard", keyboardKeyExact = "가나다")
        assertTrue(retObs.summary, retObs.success)
        f.nowMs += 13_000L
        val retRes = f.control.action(f.actionInput(retObs, f.symbolOrReturnNode()))
        assertTrue(retRes.summary, retRes.success)
        assertEquals("ko", f.state)
        assertEquals(1, retRes.data["initial_proof_renewals"]?.jsonPrimitive?.int)

        val ko2Obs = f.control.observe(includeImage = true, imageScope = "keyboard", keyboardSequenceLabels = listOf("ㄴ", "ㅏ", "ㄱ"))
        assertTrue(ko2Obs.summary, ko2Obs.success)
        val ko2Vis = (ko2Obs.data["visual"] as JsonObject)["visual_id"]!!.jsonPrimitive.content
        val ko2Seq = f.control.visualKeySequence(buildJsonObject {
            put("session_id", f.active.id)
            put("observation_id", ko2Obs.data["observation_id"]!!.jsonPrimitive.content)
            put("visual_id", ko2Vis); put("visual_target_confirmed", true); put("reuse_key_map", true)
            put("expected_prefix", "가!")
            put("layout_witness_labels", buildJsonArray { add(JsonPrimitive("ㄱ")); add(JsonPrimitive("ㅏ")) })
            put("text", "나")
            put("steps", buildJsonArray {
                listOf(Triple(102, "ㄴ", "120 20 170 60"), Triple(101, "ㅏ", "60 20 110 60")).forEach { (id, l, b) ->
                    add(buildJsonObject { put("node_id", id); put("label", l); put("image_rect", f.rectOf(b)) })
                }
            })
        })
        assertTrue(ko2Seq.summary, ko2Seq.success)
        assertEquals("가!나", f.editor.text)
        assertEquals(3, f.editor.selectionEnd)
    }

    @Test
    fun oneShotShiftAutoReturnPreservesCheckpointAndBlocksWrongCaseFollowUp() = runBlocking {
        // Part A: 1-key shifted "Z" -> auto-returns to lowercase -> fresh observe -> lowercase continuation "ab"
        val f = Fixture().apply {
            state = "en"
            oneShotShiftAutoReturn = true
        }
        val shiftObs = f.control.observe(includeImage = true, imageScope = "keyboard", keyboardKeyExact = "Shift")
        assertTrue(shiftObs.summary, shiftObs.success)
        f.nowMs += 12_000L
        val shiftRes = f.control.action(f.actionInput(shiftObs, f.shiftNode()))
        assertTrue(shiftRes.summary, shiftRes.success)
        assertEquals("en_shift", f.state)

        val upperObs = f.control.observe(includeImage = true, imageScope = "keyboard", keyboardSequenceLabels = listOf("Z", "A"))
        assertTrue(upperObs.summary, upperObs.success)
        val upperVis = (upperObs.data["visual"] as JsonObject)["visual_id"]!!.jsonPrimitive.content
        val zRes = f.control.visualKeySequence(buildJsonObject {
            put("session_id", f.active.id)
            put("observation_id", upperObs.data["observation_id"]!!.jsonPrimitive.content)
            put("visual_id", upperVis); put("visual_target_confirmed", true); put("reuse_key_map", true)
            put("layout_witness_labels", buildJsonArray { add(JsonPrimitive("Z")); add(JsonPrimitive("A")) })
            put("text", "Z")
            put("steps", buildJsonArray {
                add(buildJsonObject { put("node_id", 102); put("label", "Z"); put("image_rect", f.rectOf("120 20 170 60")) })
            })
        })
        assertTrue(zRes.summary, zRes.success)
        assertEquals("Z", f.editor.text)
        assertEquals("en", f.state) // One-shot Shift auto-returned to lowercase!

        // Fresh observe confirms lowercase and continues with expected_prefix="Z"
        val lowerObs = f.control.observe(includeImage = true, imageScope = "keyboard", keyboardSequenceLabels = listOf("a", "q", "b"))
        assertTrue(lowerObs.summary, lowerObs.success)
        val lowerVis = (lowerObs.data["visual"] as JsonObject)["visual_id"]!!.jsonPrimitive.content
        val lowerRes = f.control.visualKeySequence(buildJsonObject {
            put("session_id", f.active.id)
            put("observation_id", lowerObs.data["observation_id"]!!.jsonPrimitive.content)
            put("visual_id", lowerVis); put("visual_target_confirmed", true); put("reuse_key_map", true)
            put("expected_prefix", "Z")
            put("layout_witness_labels", buildJsonArray { add(JsonPrimitive("a")); add(JsonPrimitive("q")) })
            put("text", "ab")
            put("steps", buildJsonArray {
                listOf(Triple(100, "a", "0 20 50 60"), Triple(102, "b", "120 20 170 60")).forEach { (id, l, b) ->
                    add(buildJsonObject { put("node_id", id); put("label", l); put("image_rect", f.rectOf(b)) })
                }
            })
        })
        assertTrue(lowerRes.summary, lowerRes.success)
        assertEquals("Zab", f.editor.text)
        assertEquals(3, f.editor.selectionEnd)

        // Part B: 2-key shifted "ZA" under one-shot Shift auto-return must STOP after Key 1 with zero wrong-case Key 2 touch!
        val f2 = Fixture().apply {
            state = "en_shift"
            oneShotShiftAutoReturn = true
        }
        val obs2 = f2.control.observe(includeImage = true, imageScope = "keyboard", keyboardSequenceLabels = listOf("Z", "A"))
        val vis2 = (obs2.data["visual"] as JsonObject)["visual_id"]!!.jsonPrimitive.content
        val zaRes = f2.control.visualKeySequence(buildJsonObject {
            put("session_id", f2.active.id)
            put("observation_id", obs2.data["observation_id"]!!.jsonPrimitive.content)
            put("visual_id", vis2); put("visual_target_confirmed", true); put("reuse_key_map", true)
            put("text", "ZA")
            put("steps", buildJsonArray {
                listOf(Triple(102, "Z", "120 20 170 60"), Triple(100, "A", "0 20 50 60")).forEach { (id, l, b) ->
                    add(buildJsonObject { put("node_id", id); put("label", l); put("image_rect", f2.rectOf(b)) })
                }
            })
        })
        assertFalse(zaRes.success)
        assertEquals("keyboard_sequence_layout_or_target_changed", zaRes.data["reason_code"]?.jsonPrimitive?.content)
        assertEquals(1, zaRes.data["completed_keys"]?.jsonPrimitive?.int)
        assertEquals(false, zaRes.data["outcome_unknown"]?.jsonPrimitive?.boolean)
        assertEquals(listOf("Z"), f2.touchedLabels) // Never touched "a" in place of "A"!
        assertEquals("Z", f2.editor.text)
    }

    @Test
    fun koreanShiftDoubleConsonantVerifiesDestinationAndUnchangedShiftFailsClosed() = runBlocking {
        val fOk = Fixture()
        val obsOk = fOk.control.observe(includeImage = true, imageScope = "keyboard", keyboardKeyExact = "Shift")
        fOk.nowMs += 11_500L
        val resOk = fOk.control.action(fOk.actionInput(obsOk, fOk.shiftNode()))
        assertTrue(resOk.summary, resOk.success)
        assertEquals("ko_shift", fOk.state)

        val fFrozen = Fixture().apply { freezeLayoutSwitch = true }
        val obsFrozen = fFrozen.control.observe(includeImage = true, imageScope = "keyboard", keyboardKeyExact = "Shift")
        val resFrozen = fFrozen.control.action(fFrozen.actionInput(obsFrozen, fFrozen.shiftNode()))
        assertFalse(resFrozen.success)
        assertEquals("keyboard_layout_unconfirmed", resFrozen.data["reason_code"]?.jsonPrimitive?.content)
        assertEquals(true, resFrozen.data["outcome_unknown"]?.jsonPrimitive?.boolean)
    }
}
