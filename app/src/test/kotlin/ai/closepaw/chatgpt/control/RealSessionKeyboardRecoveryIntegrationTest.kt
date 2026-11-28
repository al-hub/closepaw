package ai.closepaw.chatgpt.control

import ai.closepaw.chatgpt.operations.OperationResult
import ai.closepaw.model.ScreenImage
import ai.closepaw.model.ScreenImageSource
import ai.closepaw.security.ImageRevocationAuthority
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/**
 * Real ControlSession + real GenericControl + real VisualImageCache + real
 * AutonomousSequenceLedger integration tests for #147 P0/P1 structural fixes.
 */
class RealSessionKeyboardRecoveryIntegrationTest {
    private val chrome = "com.android.chrome"
    private val samsungIme = "com.samsung.android.honeyboard"
    private val imeId = "$samsungIme/.service.HoneyBoardService"
    private val ime = ControlKeyboard(20, samsungIme, imeId, readAllowed = true, interactAllowed = true)

    @Before
    fun resetAuthorityAndCache() {
        ImageRevocationAuthority.revokeConsent()
        ImageRevocationAuthority.grantConsent()
        VisualImageCache.clear()
    }

    private fun editor(
        text: String = "",
        selStart: Int = text.length,
        selEnd: Int = text.length,
        focusable: Boolean = true,
        cursorGen: Long? = 100L,
        nativeId: String = "chrome-url-1",
    ) = ControlNode(
        id = 1, text = text, resourceId = "$chrome:id/url_bar",
        clickable = true, editable = true, enabled = true, empty = text.isEmpty(),
        bounds = "0 100 1080 220", className = "android.widget.EditText",
        focused = true, focusable = focusable, selectionStart = selStart, selectionEnd = selEnd,
        sourceWindowId = 10, sourcePackage = chrome, nativeEditorId = nativeId,
        keyboardCursorGeneration = cursorGen,
    )

    private fun hangulNodes(): List<ControlNode> {
        val row1 = listOf("ㅂ", "ㅈ", "ㄷ", "ㄱ", "ㅅ", "ㅛ", "ㅕ", "ㅑ")
        val row2 = listOf("ㅁ", "ㄴ", "ㅇ", "ㄹ", "ㅎ", "ㅗ", "ㅓ", "ㅏ")
        val keys1 = row1.mapIndexed { i, label ->
            val left = 20 + i * 120
            ControlNode(
                id = 101 + i, text = label, description = label,
                bounds = "$left 1600 ${left + 100} 1720", parent = 500,
                className = "android.widget.Button", enabled = true, clickable = true,
                sourceWindowId = 20, sourcePackage = samsungIme,
                keyboardKey = label, visualKeyCandidate = true, textEntryKey = true,
                visualKeyChildCount = 0,
            )
        }
        val keys2 = row2.mapIndexed { i, label ->
            val left = 20 + i * 120
            ControlNode(
                id = 121 + i, text = label, description = label,
                bounds = "$left 1750 ${left + 100} 1870", parent = 501,
                className = "android.widget.Button", enabled = true, clickable = true,
                sourceWindowId = 20, sourcePackage = samsungIme,
                keyboardKey = label, visualKeyCandidate = true, textEntryKey = true,
                visualKeyChildCount = 0,
            )
        }
        val leftAnchor = ControlNode(
            id = 149, text = ",", description = ",",
            bounds = "190 2000 290 2120", parent = 502,
            className = "android.widget.Button", enabled = true, clickable = true,
            sourceWindowId = 20, sourcePackage = samsungIme,
            keyboardKey = ",", visualKeyCandidate = true, textEntryKey = true,
            visualKeyChildCount = 0,
        )
        val space = ControlNode(
            id = 150, bounds = "300 2000 780 2120", parent = 502,
            className = "android.view.View", enabled = true, clickable = true,
            sourceWindowId = 20, sourcePackage = samsungIme,
            keyboardImageCandidate = true, visualKeyChildCount = 0,
        )
        val rightAnchor = ControlNode(
            id = 151, text = ".", description = ".",
            bounds = "790 2000 890 2120", parent = 502,
            className = "android.widget.Button", enabled = true, clickable = true,
            sourceWindowId = 20, sourcePackage = samsungIme,
            keyboardKey = ".", visualKeyCandidate = true, textEntryKey = true,
            visualKeyChildCount = 0,
        )
        return keys1 + keys2 + listOf(leftAnchor, space, rightAnchor)
    }

    private fun latinNodes(): List<ControlNode> {
        val row1 = listOf("q", "w", "e", "r", "t", "y", "u", "i")
        val row2 = listOf("a", "s", "d", "f", "g", "h", "j", "k")
        val keys1 = row1.mapIndexed { i, label ->
            val left = 20 + i * 120
            ControlNode(
                id = 201 + i, text = label, description = label,
                bounds = "$left 1600 ${left + 100} 1720", parent = 600,
                className = "android.widget.Button", enabled = true, clickable = true,
                sourceWindowId = 20, sourcePackage = samsungIme,
                keyboardKey = label, visualKeyCandidate = true, textEntryKey = true,
                visualKeyChildCount = 0,
            )
        }
        val keys2 = row2.mapIndexed { i, label ->
            val left = 20 + i * 120
            ControlNode(
                id = 221 + i, text = label, description = label,
                bounds = "$left 1750 ${left + 100} 1870", parent = 601,
                className = "android.widget.Button", enabled = true, clickable = true,
                sourceWindowId = 20, sourcePackage = samsungIme,
                keyboardKey = label, visualKeyCandidate = true, textEntryKey = true,
                visualKeyChildCount = 0,
            )
        }
        val switchKey = ControlNode(
            id = 250, text = "", description = "한국어로 변경",
            bounds = "120 2000 260 2120", parent = 602,
            className = "android.view.ViewGroup", enabled = true, clickable = false,
            sourceWindowId = 20, sourcePackage = samsungIme,
            keyboardKey = "한/영", visualKeyCandidate = true, textEntryKey = false,
            visualKeyChildCount = 1,
        )
        return keys1 + keys2 + switchKey
    }

    private fun frame(
        nodes: List<ControlNode>,
        ed: ControlNode = editor(),
        fp: String = "fp-1",
        touchContext: String = "rot0-w10-w20",
        windowContext: String = "wctx-1",
        kb: ControlKeyboard? = ime,
        cursorFailure: CursorProofFailure? = null,
    ) = ControlFrame(
        packageName = chrome, windowId = 10, foregroundWindowId = 10,
        fingerprint = fp, nodes = listOf(ed) + nodes,
        touchContext = touchContext, windowContext = windowContext,
        configurationRevision = 1L, keyboard = kb,
        inputTargetId = ed.id, inputTarget = ed,
        cursorProofFailure = cursorFailure,
    )

    private fun makeProof(
        id: String,
        displayGen: Long,
        displayValid: () -> Boolean,
        session: ControlSession,
        consentEpoch: Long = ImageRevocationAuthority.currentEpoch,
        at: Long = System.currentTimeMillis(),
    ): VisualTargetProof {
        val gate = VisualSourceGate(
            consentValid = { ImageRevocationAuthority.isConsentStillValid(consentEpoch) },
            displayValid = displayValid,
            sourceValid = { true },
            sessionValid = { session.explicit && session.state == ControlSession.State.ACTIVE },
        )
        return VisualTargetProof(
            image = ScreenImage(432, 960, "image/jpeg", ByteArray(64) { 7 }, ScreenImageSource.MEDIA_PROJECTION),
            pixelHash = "px-$id",
            window = TapBounds(0, 0, 1080, 2400),
            context = "rot0-w10-w20",
            at = at,
            id = id,
            scope = "keyboard",
            sourceWindowId = 20,
            sourceDisplayId = 0,
            rotation = 0,
            applicationBounds = "0 0 1080 1500",
            imeBounds = "0 1500 1080 2400",
            sourceImeWindowId = 20,
            displayGeneration = displayGen,
            disclosedRegions = listOf(TapBounds(0, 1500, 1080, 2400)),
            editorPrivacyGeneration = 7L,
            sourceDisclosureAllowed = gate::allowed,
            sourceDisclosureGate = gate,
        )
    }

    @Test
    fun bidirectionalCursorProofMismatchClassifier_allowsOnlyStrictOneSidedScreenChangeRace() {
        val provenEd = editor(text = "", selStart = 0, selEnd = 0, cursorGen = 55L)
        val unprovedEd = editor(text = "", selStart = -1, selEnd = -1, cursorGen = null)

        val provenFrame = frame(hangulNodes(), ed = provenEd, cursorFailure = null)
        val raceFrame = frame(hangulNodes(), ed = unprovedEd, cursorFailure = CursorProofFailure.SCREEN_CHANGE_RACE)

        // AFTER race: before has valid gen, after hit SCREEN_CHANGE_RACE -> recoverable
        val afterRace = KeyboardCursorProof.classifyContextMismatch(provenFrame, raceFrame)
        assertEquals(KeyboardContextMismatchKind.CURSOR_PROOF_CHANGED, afterRace.kind)
        assertEquals(CursorRaceLocation.AFTER, afterRace.location)
        assertNull(afterRace.beforeFailure)
        assertEquals(CursorProofFailure.SCREEN_CHANGE_RACE, afterRace.afterFailure)
        assertTrue(afterRace.recoverableReadOnlyCursorRace)

        // BEFORE race: before hit SCREEN_CHANGE_RACE, after has valid gen -> recoverable
        val beforeRace = KeyboardCursorProof.classifyContextMismatch(raceFrame, provenFrame)
        assertEquals(KeyboardContextMismatchKind.CURSOR_PROOF_CHANGED, beforeRace.kind)
        assertEquals(CursorRaceLocation.BEFORE, beforeRace.location)
        assertEquals(CursorProofFailure.SCREEN_CHANGE_RACE, beforeRace.beforeFailure)
        assertNull(beforeRace.afterFailure)
        assertTrue(beforeRace.recoverableReadOnlyCursorRace)

        // Non-race cursor failure causes MUST fail closed
        for (cause in listOf(
            CursorProofFailure.IPC_NULL,
            CursorProofFailure.NONEMPTY_OR_SELECTION,
            CursorProofFailure.EDITOR_MISMATCH,
            CursorProofFailure.UNAVAILABLE,
            null,
        )) {
            val bad = frame(hangulNodes(), ed = unprovedEd, cursorFailure = cause)
            assertFalse("after cause=$cause must fail closed",
                KeyboardCursorProof.classifyContextMismatch(provenFrame, bad).recoverableReadOnlyCursorRace)
            assertFalse("before cause=$cause must fail closed",
                KeyboardCursorProof.classifyContextMismatch(bad, provenFrame).recoverableReadOnlyCursorRace)
        }

        // Different non-null generations -> editor changed -> fail closed
        val otherGen = frame(hangulNodes(), ed = provenEd.copy(keyboardCursorGeneration = 56L))
        val diffGen = KeyboardCursorProof.classifyContextMismatch(provenFrame, otherGen)
        assertEquals(CursorRaceLocation.BOTH, diffGen.location)
        assertFalse(diffGen.recoverableReadOnlyCursorRace)

        // Same inputTargetId alone is NEVER sufficient if focusable, editor identity, touchContext, windowContext, or value changed
        assertFalse(KeyboardCursorProof.classifyContextMismatch(
            provenFrame, raceFrame.copy(inputTarget = unprovedEd.copy(focusable = false)),
        ).recoverableReadOnlyCursorRace)
        assertFalse(KeyboardCursorProof.classifyContextMismatch(
            provenFrame, raceFrame.copy(inputTarget = unprovedEd.copy(nativeEditorId = "other-editor")),
        ).recoverableReadOnlyCursorRace)
        assertFalse(KeyboardCursorProof.classifyContextMismatch(
            provenFrame, raceFrame.copy(touchContext = "rot1-landscape"),
        ).recoverableReadOnlyCursorRace)
        assertFalse(KeyboardCursorProof.classifyContextMismatch(
            provenFrame, raceFrame.copy(windowContext = "wctx-overlay"),
        ).recoverableReadOnlyCursorRace)
        assertFalse(KeyboardCursorProof.classifyContextMismatch(
            provenFrame, raceFrame.copy(inputTarget = unprovedEd.copy(text = "x", empty = false)),
        ).recoverableReadOnlyCursorRace)
        assertFalse(KeyboardCursorProof.classifyContextMismatch(
            provenFrame, raceFrame.copy(keyboard = ime.copy(interactAllowed = false)),
        ).recoverableReadOnlyCursorRace)
        assertEquals(
            KeyboardContextMismatchKind.KEYBOARD_CHANGED,
            KeyboardCursorProof.classifyContextMismatch(provenFrame, raceFrame.copy(keyboard = null)).kind,
        )
        assertEquals(
            KeyboardContextMismatchKind.INPUT_TARGET_CHANGED,
            KeyboardCursorProof.classifyContextMismatch(provenFrame, raceFrame.copy(inputTargetId = 999)).kind,
        )
    }

    @Test
    fun visualImageCache_preservesDisplayWindowChangedWithoutDisclosingPixels_andConsentTakesPrecedence() {
        val session = ControlSession().apply { assertTrue(start()) }
        var displayGen = 10L
        val proof = makeProof("vis-toctou-1", displayGen = 10L, displayValid = { displayGen == 10L }, session = session)
        VisualImageCache.put(proof) { true }

        // Live hit returns proof
        val live = VisualImageCache.proofForOrFailure(proof.id, proof, VisualSourceStage.ACTION_VALIDATION)
        assertSame(proof, live.proof)
        assertNull(live.failure)

        // Display window changes -> prune() evicts entry, pixels NEVER disclosed, structured DISPLAY_WINDOW_CHANGED preserved
        displayGen = 11L
        val afterChange = VisualImageCache.proofForOrFailure(proof.id, proof, VisualSourceStage.ACTION_VALIDATION)
        assertNull("Evicted pixels must NEVER be disclosed", afterChange.proof)
        assertEquals(VisualSourceStage.ACTION_VALIDATION, afterChange.failure?.stage)
        assertEquals(VisualSourceCondition.DISPLAY_WINDOW_CHANGED, afterChange.failure?.condition)

        // Subsequent lookup (entry already pruned from map) still preserves DISPLAY_WINDOW_CHANGED via fallbackProof without exposing pixels
        val afterEvicted = VisualImageCache.proofForOrFailure(proof.id, proof, VisualSourceStage.ACTION_VALIDATION)
        assertNull(afterEvicted.proof)
        assertEquals(VisualSourceCondition.DISPLAY_WINDOW_CHANGED, afterEvicted.failure?.condition)

        // When consent is ALSO revoked, IMAGE_CONSENT_CHANGED MUST win over DISPLAY_WINDOW_CHANGED
        ImageRevocationAuthority.revokeConsent()
        val consentRevoked = VisualImageCache.proofForOrFailure(proof.id, proof, VisualSourceStage.ACTION_VALIDATION)
        assertNull(consentRevoked.proof)
        assertEquals(VisualSourceCondition.IMAGE_CONSENT_CHANGED, consentRevoked.failure?.condition)
        session.end()
    }

    @Test
    fun realControlSessionAndGenericControl_recoversAcrossDisplayChangeAndCursorRace_andBlocksPreGestureAndUnknown() = runBlocking {
        val session = ControlSession()
        assertTrue(session.start())
        assertEquals(ControlSession.State.ACTIVE, session.state)

        var displayGen = 1L
        var proofSeq = 0
        var layoutHangul = false
        var editorText = ""
        val ledger = AutonomousSequenceLedger()
        val phases = mutableListOf<ControlSession.VisualPhase>()
        val dispatchedNonces = mutableListOf<String>()

        var nextVisualFail: String? = null
        var nextCursorMismatch: KeyboardContextMismatch? = null
        var injectActionValidationChangeBeforeKey = -1
        var injectNativeValidationChangeBeforeKey = -1
        var injectPreGestureChangeBeforeKey = -1
        var injectUnknownAtKey = -1

        val port = object : ControlPort {
            override val validatesAtNativeBoundary: Boolean = true
            override val allowsAutonomousDebugKeyboardProof: Boolean = true
            private var lastFail = "visual_observation_unavailable"
            override fun session(): ControlSession = session
            override fun visualFailure(): String = lastFail
            override fun visualKeyboardContextMismatch(): KeyboardContextMismatch? = nextCursorMismatch
            override fun summarizeDisplayWindowChangesFor(proof: VisualTargetProof?): JsonObject = buildJsonObject {
                put("elapsed_ms", 120)
                put("unrecorded_count", 0)
                put("events", buildJsonArray {
                    add(buildJsonObject {
                        put("type", "windows_changed")
                        put("reported_owner", "unknown")
                        put("event_window_match", "other")
                        put("event_display_class", "default")
                        put("window_change_mask", 8)
                        put("unknown_change_bits", false)
                    })
                })
            }
            override fun beginAutonomousKeyboardSequence(sequenceNonce: String, sessionId: String, epoch: Long, totalSteps: Int): Boolean =
                ledger.begin(sequenceNonce, sessionId, epoch, totalSteps)
            override fun advanceAutonomousKeyboardStep(sequenceNonce: String, completedStepIndex: Int) {
                ledger.advance(sequenceNonce, completedStepIndex)
            }
            override fun endAutonomousKeyboardSequence(sequenceNonce: String) {
                ledger.end(sequenceNonce)
            }
            override suspend fun presentation(phase: ControlSession.VisualPhase, expectedEpoch: Long?) {
                phases += phase
                session.present(phase, expectedEpoch)
            }
            override suspend fun capture(): ControlFrame {
                val ed = editor(text = editorText, selStart = editorText.length, selEnd = editorText.length)
                val nodes = if (layoutHangul) hangulNodes() else latinNodes()
                val fp = "fp-${if (layoutHangul) "ko" else "en"}-$editorText"
                return frame(nodes, ed = ed, fp = fp)
            }
            override suspend fun visualKeyboard(frame: ControlFrame): VisualTargetProof? {
                val fail = nextVisualFail
                if (fail != null) {
                    nextVisualFail = null
                    lastFail = fail
                    return null
                }
                val gen = displayGen
                val proof = makeProof("vis-${++proofSeq}", displayGen = gen, displayValid = { displayGen == gen }, session = session)
                return proof
            }
            override suspend fun perform(frame: ControlFrame, input: JsonObject, node: ControlNode?): ControlEffect {
                val ctx = currentCoroutineContext()[AutonomousKeyboardDispatchContext]
                    ?: return ControlEffect(false, false, "visual_proof_invalid_or_expired")
                val proof = frame.visual ?: return ControlEffect(false, false, "visual_observation_required")
                if (injectNativeValidationChangeBeforeKey == ctx.stepIndex) {
                    injectNativeValidationChangeBeforeKey = -1
                    displayGen++
                }
                proof.sourceFailure(VisualSourceStage.NATIVE_ACTION_VALIDATION)?.let { failure ->
                    val enriched = if (failure.condition == VisualSourceCondition.DISPLAY_WINDOW_CHANGED) {
                        failure.copy(windowEvents = summarizeDisplayWindowChangesFor(proof))
                    } else failure
                    return ControlEffect(false, false, VISUAL_SOURCE_REFUSED, enriched)
                }
                if (injectPreGestureChangeBeforeKey == ctx.stepIndex) {
                    injectPreGestureChangeBeforeKey = -1
                    displayGen++
                    val failure = proof.sourceFailure(VisualSourceStage.PRE_GESTURE)!!
                    return ControlEffect(false, false, VISUAL_SOURCE_REFUSED, failure)
                }
                if (!ledger.verifyAndConsumeDispatch(ctx)) {
                    return ControlEffect(false, false, "visual_proof_invalid_or_expired")
                }
                dispatchedNonces += ctx.nonce
                if (ctx.kind == AutonomousDispatchKind.KOREAN_LAYOUT_SWITCH) {
                    layoutHangul = true
                    return ControlEffect(true, true, "visual_key_acknowledged")
                }
                if (injectUnknownAtKey == ctx.stepIndex) {
                    injectUnknownAtKey = -1
                    return ControlEffect(true, false, "gesture_cancelled")
                }
                editorText = if (ctx.label == "Space") editorText + " " else HangulKeyComposer.append(editorText, ctx.label)
                return ControlEffect(true, true, "visual_key_acknowledged")
            }
            override suspend fun apps(filter: String): JsonArray = buildJsonArray {}
            override fun invalidate() { ledger.clearActive() }
        }

        val control = GenericControl(port, allowed = { session.state == ControlSession.State.ACTIVE })

        // 1. Observe failure with visual_post_keyboard_context_changed (one-side SCREEN_CHANGE_RACE) MUST NOT end ControlSession!
        val provenFrame = frame(latinNodes(), ed = editor(text = "", selStart = 0, selEnd = 0, cursorGen = 100L))
        val raceFrame = frame(latinNodes(), ed = editor(text = "", selStart = -1, selEnd = -1, cursorGen = null),
            cursorFailure = CursorProofFailure.SCREEN_CHANGE_RACE)
        val mismatch = KeyboardCursorProof.classifyContextMismatch(provenFrame, raceFrame)
        nextCursorMismatch = mismatch
        assertTrue(mismatch.recoverableReadOnlyCursorRace)
        nextVisualFail = "visual_post_keyboard_context_changed"

        val failedObs = control.observe(includeImage = true, imageScope = "keyboard", keyboardKeyExact = "한/영")
        assertFalse(failedObs.success)
        assertEquals("visual_post_keyboard_context_changed", failedObs.data["reason_code"]?.jsonPrimitive?.content)
        // Session stayed ACTIVE even after VisualPhase.FAILED!
        assertEquals(ControlSession.State.ACTIVE, session.state)
        assertTrue(phases.contains(ControlSession.VisualPhase.FAILED))
        nextCursorMismatch = null

        // 2. certifiedKeyboardObservationDetailed preserves ACTION_VALIDATION + DISPLAY_WINDOW_CHANGED + window_events
        val switchObs1 = control.observe(includeImage = true, imageScope = "keyboard", keyboardKeyExact = "한/영")
        assertTrue(switchObs1.success)
        val obsId1 = switchObs1.data["observation_id"]!!.jsonPrimitive.content
        val visId1 = switchObs1.data["visual"]!!.jsonObject["visual_id"]!!.jsonPrimitive.content
        displayGen++ // invalidate display right after observe!
        val detailedLookup = control.certifiedKeyboardObservationDetailed(obsId1, visId1, session.epoch)
        assertNull(detailedLookup.certified)
        assertEquals(VisualSourceStage.ACTION_VALIDATION, detailedLookup.visualSourceFailure?.stage)
        assertEquals(VisualSourceCondition.DISPLAY_WINDOW_CHANGED, detailedLookup.visualSourceFailure?.condition)
        assertNotNull(detailedLookup.captureWindowChanges)

        // 3. Fresh observe + Korean layout switch succeeds via real visualKoreanLayoutSwitchAutonomous
        val switchObs2 = control.observe(includeImage = true, imageScope = "keyboard", keyboardKeyExact = "한/영")
        assertTrue(switchObs2.success)
        val swObsId = switchObs2.data["observation_id"]!!.jsonPrimitive.content
        val swVisId = switchObs2.data["visual"]!!.jsonObject["visual_id"]!!.jsonPrimitive.content
        val swCert = control.certifiedKeyboardObservationDetailed(swObsId, swVisId, session.epoch).certified!!
        val swNode = swCert.frame.nodes.single { it.keyboardKey == "한/영" }
        val swCrop = NativeKeyboardStructuralCertification.verifyKoreanLayoutSwitch(swCert.frame, swCert.proof, swNode).crop!!
        val swProof = AutonomousKeyboardSequenceProof(
            nonce = "sw-nonce-1", sessionId = session.id, sessionEpoch = session.epoch,
            observationId = swObsId, visualId = swVisId,
            steps = listOf(AutonomousCertifiedKeyStep("한/영", swNode.id, false, swCrop, "native_layout_switch_and_live_surface")),
        )
        val swRes = control.visualKoreanLayoutSwitchAutonomous(buildJsonObject {
            put("session_id", session.id); put("observation_id", swObsId); put("visual_id", swVisId)
            put("visual_target_confirmed", false); put("node_id", swNode.id)
        }, swProof)
        assertTrue("Expected Korean layout switch PASS: ${swRes.data}", swRes.success)
        assertTrue(layoutHangul)

        // 4. Full 6-key sequence ("가 나 ") with shared budget + 1 NATIVE_ACTION_VALIDATION DISPLAY_WINDOW_CHANGED
        //    on key #3 (index 2) + 1 recoverable cursor race during follow-up observe -> recovers without replaying keys 1..2!
        val seqLabels = listOf("ㄱ", "ㅏ", "ㄴ", "Space")
        val seqObs = control.observe(includeImage = true, imageScope = "keyboard", keyboardSequenceLabels = seqLabels)
        assertTrue(seqObs.success)
        val seqObsId = seqObs.data["observation_id"]!!.jsonPrimitive.content
        val seqVisId = seqObs.data["visual"]!!.jsonObject["visual_id"]!!.jsonPrimitive.content
        val seqCert = control.certifiedKeyboardObservationDetailed(seqObsId, seqVisId, session.epoch).certified!!

        val keyByLabel = mapOf(
            "ㄱ" to seqCert.frame.nodes.single { it.keyboardKey == "ㄱ" },
            "ㅏ" to seqCert.frame.nodes.single { it.keyboardKey == "ㅏ" },
            "ㄴ" to seqCert.frame.nodes.single { it.keyboardKey == "ㄴ" },
            "Space" to seqCert.frame.nodes.single { it.keyboardImageCandidate },
        )
        val cropByLabel = keyByLabel.mapValues { (label, node) ->
            if (node.keyboardImageCandidate) {
                KeyboardImageFallbackPolicy.crop(seqCert.proof, KeyboardImageFallbackPolicy.bounds(node.bounds)!!)!!
            } else {
                NativeKeyboardStructuralCertification.verify(seqCert.frame, seqCert.proof, node, label, listOf("ㄱ", "ㅏ", "ㄴ")).crop!!
            }
        }
        val sixLabels = listOf("ㄱ", "ㅏ", "Space", "ㄴ", "ㅏ", "Space")
        val proofSteps = sixLabels.map { label ->
            val node = keyByLabel.getValue(label)
            AutonomousCertifiedKeyStep(
                label = label, nodeId = node.id, imageOnly = node.keyboardImageCandidate,
                crop = cropByLabel.getValue(label),
                method = if (node.keyboardImageCandidate) "space_glyph" else "native_structural_and_live_surface",
            )
        }
        val seqStepsJson = buildJsonArray {
            for (s in proofSteps) {
                add(buildJsonObject {
                    put("label", s.label); put("node_id", s.nodeId)
                    put("image_rect", JsonArray(listOf(s.crop.left, s.crop.top, s.crop.right, s.crop.bottom).map(::JsonPrimitive)))
                })
            }
        }
        val sharedBudget = SharedQaRecoveryBudget(maxAttempts = 3)
        injectNativeValidationChangeBeforeKey = 2 // key #3 (Space) hits NATIVE_ACTION_VALIDATION + DISPLAY_WINDOW_CHANGED
        val seqProof = AutonomousKeyboardSequenceProof(
            nonce = "seq-nonce-1", sessionId = session.id, sessionEpoch = session.epoch,
            observationId = seqObsId, visualId = seqVisId, steps = proofSteps,
        )
        val seqRes = control.visualKeySequenceAutonomous(buildJsonObject {
            put("session_id", session.id); put("observation_id", seqObsId); put("visual_id", seqVisId)
            put("visual_target_confirmed", false); put("text", "가 나 "); put("reuse_key_map", false)
            put("steps", seqStepsJson)
        }, seqProof, recoveryBudget = sharedBudget)
        assertTrue("Expected 6-key PASS after mid-sequence recovery: ${seqRes.data}", seqRes.success)
        assertEquals(6, seqRes.data["completed_keys"]?.jsonPrimitive?.int)
        assertEquals("가 나 ", editorText)
        assertEquals(1, sharedBudget.used)
        assertEquals(7, dispatchedNonces.distinct().size) // 1 switch + 6 keys, zero replays!

        // 5. PRE_GESTURE + DISPLAY_WINDOW_CHANGED MUST hard-stop with 0 recoveries!
        editorText = ""
        displayGen++
        val preObs = control.observe(includeImage = true, imageScope = "keyboard", keyboardSequenceLabels = seqLabels)
        val preObsId = preObs.data["observation_id"]!!.jsonPrimitive.content
        val preVisId = preObs.data["visual"]!!.jsonObject["visual_id"]!!.jsonPrimitive.content
        val preBudget = SharedQaRecoveryBudget(maxAttempts = 3)
        injectPreGestureChangeBeforeKey = 0
        val preProof = seqProof.copy(nonce = "seq-nonce-pre", observationId = preObsId, visualId = preVisId)
        val preRes = control.visualKeySequenceAutonomous(buildJsonObject {
            put("session_id", session.id); put("observation_id", preObsId); put("visual_id", preVisId)
            put("visual_target_confirmed", false); put("text", "가 나 "); put("reuse_key_map", false)
            put("steps", seqStepsJson)
        }, preProof, recoveryBudget = preBudget)
        assertFalse(preRes.success)
        assertEquals(VISUAL_SOURCE_REFUSED, preRes.data["reason_code"]?.jsonPrimitive?.content)
        assertEquals(0, preBudget.used)
        assertEquals(false, preRes.data["action_attempted"]?.jsonPrimitive?.booleanOrNull)

        // 6. UNKNOWN after partial progress MUST hard-stop with zero replay!
        editorText = ""
        displayGen++
        val unkObs = control.observe(includeImage = true, imageScope = "keyboard", keyboardSequenceLabels = seqLabels)
        val unkObsId = unkObs.data["observation_id"]!!.jsonPrimitive.content
        val unkVisId = unkObs.data["visual"]!!.jsonObject["visual_id"]!!.jsonPrimitive.content
        val noncesBeforeUnknown = dispatchedNonces.size
        injectUnknownAtKey = 1 // key #1 succeeds ("ㄱ"), key #2 returns attempted=true, acknowledged=false (UNKNOWN)
        val unkRes = control.visualKeySequenceAutonomous(buildJsonObject {
            put("session_id", session.id); put("observation_id", unkObsId); put("visual_id", unkVisId)
            put("visual_target_confirmed", false); put("text", "가 나 "); put("reuse_key_map", false)
            put("steps", seqStepsJson)
        }, seqProof.copy(nonce = "seq-nonce-unk", observationId = unkObsId, visualId = unkVisId))
        assertFalse(unkRes.success)
        assertEquals(true, unkRes.data["outcome_unknown"]?.jsonPrimitive?.booleanOrNull)
        assertEquals(1, unkRes.data["completed_keys"]?.jsonPrimitive?.int)
        assertEquals(noncesBeforeUnknown + 2, dispatchedNonces.size) // exactly key 1 + failed key 2, zero replay!

        // 7. Reusing consumed nonce or stale visualId fails closed!
        val staleRes = control.visualKeySequenceAutonomous(buildJsonObject {
            put("session_id", session.id); put("observation_id", unkObsId); put("visual_id", unkVisId)
            put("visual_target_confirmed", false); put("text", "가 나 "); put("reuse_key_map", false)
            put("steps", seqStepsJson)
        }, seqProof.copy(nonce = "seq-nonce-unk", observationId = unkObsId, visualId = unkVisId))
        assertFalse(staleRes.success)

        // Clean end only after work completes
        assertEquals(ControlSession.State.ACTIVE, session.state)
        session.end()
        assertEquals(ControlSession.State.ENDED, session.state)
    }

    @Test
    fun sharedQaRecoveryBudget_enforcesAttemptCapAndWallClockCeiling() {
        var nowMs = 1_000L
        val budget = SharedQaRecoveryBudget(maxAttempts = 3, maxElapsedMs = 15_000L, clockMs = { nowMs })
        assertTrue(budget.tryClaim())
        assertEquals(1, budget.used)
        nowMs += 5_000L
        assertTrue(budget.tryClaim())
        assertEquals(2, budget.used)
        // Wall-clock exceeds 15_000ms -> 3rd attempt blocked!
        nowMs += 10_001L
        assertFalse(budget.withinWindow())
        assertFalse(budget.tryClaim())
        assertEquals(2, budget.used)

        // Fresh budget within window caps strictly at 3
        val budget2 = SharedQaRecoveryBudget(maxAttempts = 3, maxElapsedMs = 15_000L, clockMs = { 100L })
        assertTrue(budget2.tryClaim())
        assertTrue(budget2.tryClaim())
        assertTrue(budget2.tryClaim())
        assertFalse(budget2.tryClaim())
        assertEquals(3, budget2.used)
        assertEquals(0, budget2.remaining())
    }

    @Test
    fun recoveryDecision_exact15000msPassesAnd15001msRejectsWithElapsedBudgetTelemetry() {
        var nowMs = 5_000L
        val budget = SharedQaRecoveryBudget(maxAttempts = 3, maxElapsedMs = 15_000L, clockMs = { nowMs })
        // 1st claim at t=0
        val d1 = DisplayObservationRecoveryPolicy.evaluateAndClaimPreExecution(
            budget = budget,
            reason = "display_window_changed_during_capture",
            actionAttempted = false,
            outcomeUnknown = false,
            authorityActive = true,
            observationOnly = true,
        )
        assertTrue(d1.allowed)
        assertNull(d1.rejectionReason)
        assertEquals(1, d1.used)
        assertEquals(0L, d1.elapsedMs)
        assertTrue(d1.withinWindow)

        // 2nd claim at exact 15_000ms boundary -> STILL within window!
        nowMs = 5_000L + 15_000L
        val d2 = DisplayObservationRecoveryPolicy.evaluateAndClaimPreExecution(
            budget = budget,
            reason = VISUAL_SOURCE_REFUSED,
            actionAttempted = false,
            outcomeUnknown = false,
            authorityActive = true,
            visualSourceStage = VisualSourceStage.NATIVE_ACTION_VALIDATION.code,
            visualSourceCondition = VisualSourceCondition.DISPLAY_WINDOW_CHANGED.code,
        )
        assertTrue("15_000ms exact boundary must pass", d2.allowed)
        assertNull(d2.rejectionReason)
        assertEquals(2, d2.used)
        assertEquals(15_000L, d2.elapsedMs)
        assertTrue(d2.withinWindow)

        // 3rd attempt at 15_001ms -> rejected specifically for ELAPSED_BUDGET (not attempt_cap!)
        nowMs = 5_000L + 15_001L
        val d3 = DisplayObservationRecoveryPolicy.evaluateAndClaimPreExecution(
            budget = budget,
            reason = "display_window_changed_during_capture",
            actionAttempted = false,
            outcomeUnknown = false,
            authorityActive = true,
            observationOnly = true,
        )
        assertFalse("15_001ms must reject", d3.allowed)
        assertEquals(RecoveryRejectionReason.ELAPSED_BUDGET, d3.rejectionReason)
        assertEquals(2, d3.used)
        assertEquals(15_001L, d3.elapsedMs)
        assertFalse(d3.withinWindow)
        assertTrue(d3.authorityActive)

        // Authority revoked takes precedence over budget checks
        val dAuth = DisplayObservationRecoveryPolicy.evaluateAndClaimPreExecution(
            budget = budget,
            reason = "display_window_changed_during_capture",
            actionAttempted = false,
            outcomeUnknown = false,
            authorityActive = false,
            observationOnly = true,
        )
        assertFalse(dAuth.allowed)
        assertEquals(RecoveryRejectionReason.AUTHORITY_REVOKED, dAuth.rejectionReason)
        assertFalse(dAuth.authorityActive)

        // PRE_GESTURE is strictly non-recoverable (REASON_NOT_ALLOWLISTED)
        val freshBudget = SharedQaRecoveryBudget(maxAttempts = 3, maxElapsedMs = 15_000L, clockMs = { 100L })
        val dPre = DisplayObservationRecoveryPolicy.evaluateAndClaimPreExecution(
            budget = freshBudget,
            reason = VISUAL_SOURCE_REFUSED,
            actionAttempted = false,
            outcomeUnknown = false,
            authorityActive = true,
            visualSourceStage = VisualSourceStage.PRE_GESTURE.code,
            visualSourceCondition = VisualSourceCondition.DISPLAY_WINDOW_CHANGED.code,
        )
        assertFalse(dPre.allowed)
        assertEquals(RecoveryRejectionReason.REASON_NOT_ALLOWLISTED, dPre.rejectionReason)
        assertEquals(0, freshBudget.used)

        // 4th attempt within window rejects with ATTEMPT_CAP
        repeat(3) { assertTrue(freshBudget.tryClaim()) }
        val dCap = DisplayObservationRecoveryPolicy.evaluateAndClaimPreExecution(
            budget = freshBudget,
            reason = "display_window_changed_during_capture",
            actionAttempted = false,
            outcomeUnknown = false,
            authorityActive = true,
            observationOnly = true,
        )
        assertFalse(dCap.allowed)
        assertEquals(RecoveryRejectionReason.ATTEMPT_CAP, dCap.rejectionReason)
        assertEquals(3, dCap.used)
    }

    @Test
    fun genericControlFinalPostconditionReadOnlyRetriesTransientScreenChanged_andFailsClosedIfPersistent() = runBlocking {
        val session = ControlSession()
        assertTrue(session.start())
        val displayChanges = ControlChangeSignal()
        val journal = DisplayWindowChangeJournal()
        journal.observeKnownWindows(10, 20)
        var editorText = ""
        var key6PostObserved = false
        var finalTransientFailuresRemaining = 2 // 2 transient screen_changed on final post-read -> recovers!
        var keyDispatches = 0
        val ledger = AutonomousSequenceLedger()

        val port = object : ControlPort {
            override val validatesAtNativeBoundary: Boolean = true
            override val allowsAutonomousDebugKeyboardProof: Boolean = true
            override fun session(): ControlSession = session
            override fun summarizeDisplayWindowChangesFor(proof: VisualTargetProof?): JsonObject? =
                proof?.let {
                    journal.summarize(
                        DisplayWindowChangeJournal.Mark(it.displayGeneration, 0L, 1, 1),
                        displayChanges.version(),
                    )
                }
            override fun beginAutonomousKeyboardSequence(sequenceNonce: String, sessionId: String, epoch: Long, totalSteps: Int) =
                ledger.begin(sequenceNonce, sessionId, epoch, totalSteps)
            override fun advanceAutonomousKeyboardStep(sequenceNonce: String, completedStepIndex: Int) =
                ledger.advance(sequenceNonce, completedStepIndex)
            override fun endAutonomousKeyboardSequence(sequenceNonce: String) =
                ledger.end(sequenceNonce)
            override suspend fun apps(filter: String) = buildJsonArray {}
            override suspend fun capture(): ControlFrame {
                if (editorText == "가 나 ") {
                    if (!key6PostObserved) {
                        key6PostObserved = true
                        return frame(hangulNodes(), ed = editor(text = editorText))
                    }
                    if (finalTransientFailuresRemaining > 0) {
                        finalTransientFailuresRemaining--
                        return frame(hangulNodes(), ed = editor(text = editorText)).copy(reason = "screen_changed")
                    }
                }
                return frame(hangulNodes(), ed = editor(text = editorText))
            }
            override suspend fun visualKeyboard(frame: ControlFrame): VisualTargetProof {
                val g = displayChanges.version()
                return makeProof(
                    id = "vis-${System.nanoTime()}",
                    displayGen = g,
                    displayValid = { displayChanges.version() == g },
                    session = session,
                )
            }
            override suspend fun visualKeyboardSequenceFollowUp(frame: ControlFrame, onPostCheckRefusal: (JsonObject) -> Unit): CertifiedKeyboardFrame {
                val p = visualKeyboard(frame)
                return CertifiedKeyboardFrame(frame, p)
            }
            override suspend fun perform(frame: ControlFrame, input: JsonObject, node: ControlNode?): ControlEffect {
                val ctx = currentCoroutineContext()[AutonomousKeyboardDispatchContext]
                    ?: return ControlEffect(false, false, "visual_proof_invalid_or_expired")
                val proof = frame.visual ?: return ControlEffect(false, false, "visual_observation_required")
                val failure = proof.sourceFailure(VisualSourceStage.NATIVE_ACTION_VALIDATION)
                if (failure != null) {
                    val enriched = if (failure.condition == VisualSourceCondition.DISPLAY_WINDOW_CHANGED) {
                        failure.copy(windowEvents = summarizeDisplayWindowChangesFor(proof))
                    } else failure
                    return ControlEffect(false, false, VISUAL_SOURCE_REFUSED, enriched)
                }
                if (!ledger.verifyAndConsumeDispatch(ctx)) {
                    return ControlEffect(false, false, "visual_proof_invalid_or_expired")
                }
                keyDispatches++
                editorText = if (ctx.label == "Space") "$editorText " else HangulKeyComposer.append(editorText, ctx.label)
                return ControlEffect(true, true, "visual_key_dispatched")
            }
        }

        val control = GenericControl(port, allowed = { true })
        val seqLabels = listOf("ㄱ", "ㅏ", "ㄴ", "Space")
        val obs = control.observe(includeImage = true, imageScope = "keyboard", keyboardSequenceLabels = seqLabels)
        assertTrue(obs.success)
        val obsId = obs.data["observation_id"]!!.jsonPrimitive.content
        val visId = obs.data["visual"]!!.jsonObject["visual_id"]!!.jsonPrimitive.content
        val cert = control.certifiedKeyboardObservationDetailed(obsId, visId, session.epoch).certified!!
        val nodesByLabel = mapOf(
            "ㄱ" to cert.frame.nodes.single { it.keyboardKey == "ㄱ" },
            "ㅏ" to cert.frame.nodes.single { it.keyboardKey == "ㅏ" },
            "ㄴ" to cert.frame.nodes.single { it.keyboardKey == "ㄴ" },
            "Space" to cert.frame.nodes.single { it.keyboardImageCandidate },
        )
        val cropByLabel = nodesByLabel.mapValues { (label, node) ->
            if (node.keyboardImageCandidate) {
                KeyboardImageFallbackPolicy.crop(cert.proof, KeyboardImageFallbackPolicy.bounds(node.bounds)!!)!!
            } else {
                NativeKeyboardStructuralCertification.verify(cert.frame, cert.proof, node, label, listOf("ㄱ", "ㅏ", "ㄴ")).crop!!
            }
        }
        val seqKeys = listOf("ㄱ", "ㅏ", "Space", "ㄴ", "ㅏ", "Space")
        val proofSteps = seqKeys.map { label ->
            val n = nodesByLabel.getValue(label)
            AutonomousCertifiedKeyStep(label, n.id, n.keyboardImageCandidate, cropByLabel.getValue(label),
                if (n.keyboardImageCandidate) "space_glyph" else "native_structural_and_live_surface")
        }
        val stepsJson = JsonArray(proofSteps.map { s ->
            buildJsonObject {
                put("label", s.label); put("node_id", s.nodeId)
                put("image_rect", JsonArray(listOf(s.crop.left, s.crop.top, s.crop.right, s.crop.bottom).map(::JsonPrimitive)))
            }
        })
        val budget = SharedQaRecoveryBudget(maxAttempts = 3)
        val res = control.visualKeySequenceAutonomous(
            buildJsonObject {
                put("session_id", session.id); put("observation_id", obsId); put("visual_id", visId)
                put("visual_target_confirmed", false); put("text", "가 나 "); put("reuse_key_map", false)
                put("steps", stepsJson)
            },
            AutonomousKeyboardSequenceProof("nonce-post-1", session.id, session.epoch, obsId, visId, proofSteps),
            recoveryBudget = budget,
        )
        assertTrue("2 transient screen_changed on final capture must recover read-only: ${res.data}", res.success)
        assertEquals(6, keyDispatches) // ZERO touch replay!
        assertEquals(0, budget.used)   // Does NOT consume pre-dispatch recovery budget!
        assertEquals(false, res.data["outcome_unknown"]?.jsonPrimitive?.booleanOrNull)

        // Now test 3 consecutive screen_changed on final capture -> exceeds max 2 retries -> fail-closed UNKNOWN!
        editorText = ""
        key6PostObserved = false
        keyDispatches = 0
        finalTransientFailuresRemaining = 5
        displayChanges.changed()
        val obs2 = control.observe(includeImage = true, imageScope = "keyboard", keyboardSequenceLabels = seqLabels)
        val obsId2 = obs2.data["observation_id"]!!.jsonPrimitive.content
        val visId2 = obs2.data["visual"]!!.jsonObject["visual_id"]!!.jsonPrimitive.content
        val res2 = control.visualKeySequenceAutonomous(
            buildJsonObject {
                put("session_id", session.id); put("observation_id", obsId2); put("visual_id", visId2)
                put("visual_target_confirmed", false); put("text", "가 나 "); put("reuse_key_map", false)
                put("steps", stepsJson)
            },
            AutonomousKeyboardSequenceProof("nonce-post-2", session.id, session.epoch, obsId2, visId2, proofSteps),
            recoveryBudget = SharedQaRecoveryBudget(maxAttempts = 3),
        )
        assertFalse(res2.success)
        assertEquals("keyboard_final_text_unconfirmed", res2.data["reason_code"]?.jsonPrimitive?.content)
        assertEquals(true, res2.data["outcome_unknown"]?.jsonPrimitive?.booleanOrNull)
        assertEquals(6, keyDispatches) // Still ZERO touch replay!

        // Foreign/unknown mask=8 display generation bump STILL invalidates VisualSourceGate fail-closed
        // even when overlay is classified as control_overlay and endpoint geometry matches!
        editorText = ""
        val obs3 = control.observe(includeImage = true, imageScope = "keyboard", keyboardSequenceLabels = seqLabels)
        val obsId3 = obs3.data["observation_id"]!!.jsonPrimitive.content
        val visId3 = obs3.data["visual"]!!.jsonObject["visual_id"]!!.jsonPrimitive.content
        displayChanges.changed()
        journal.record(displayChanges.version(), DisplayWindowChangeJournal.Type.WINDOWS_CHANGED,
            DisplayWindowChangeJournal.Owner.UNKNOWN, eventWindowId = 9999, windowChanges = 8,
            eventDisplayId = 0, isControlOverlay = true)
        val res3 = control.visualKeySequenceAutonomous(
            buildJsonObject {
                put("session_id", session.id); put("observation_id", obsId3); put("visual_id", visId3)
                put("visual_target_confirmed", false); put("text", "가 나 "); put("reuse_key_map", false)
                put("steps", stepsJson)
            },
            AutonomousKeyboardSequenceProof("nonce-post-3", session.id, session.epoch, obsId3, visId3, proofSteps),
            recoveryBudget = SharedQaRecoveryBudget(maxAttempts = 3),
        )
        assertFalse("control_overlay display bump must STILL fail closed at ACTION_VALIDATION", res3.success)
        assertEquals(VISUAL_SOURCE_REFUSED, res3.data["reason_code"]?.jsonPrimitive?.content)
        val failureObj = res3.data["visual_source_failure"]!!.jsonObject
        val intervalEvents = failureObj["window_event_interval"]!!.jsonObject["events"]!!.jsonArray
        assertEquals("control_overlay", intervalEvents.last().jsonObject["event_window_match"]!!.jsonPrimitive.content)

        session.end()
    }

    @Test
    fun controlSessionActiveToken_enforcesAtomicStartSameIdPauseResumeCommitAndCompareAndEnd() {
        val session = ControlSession()
        // 1. Atomic startAndSnapshot returns immutable (id, epoch)
        val t1 = session.startAndSnapshot()
        assertNotNull(t1)
        assertTrue(session.isCurrentActive(t1))
        assertNull("Cannot start second session while ACTIVE", session.startAndSnapshot())

        // 2. Same-ID pause -> beginResume -> finishResume changes epoch while preserving id!
        //    Old token t1 MUST be rejected by isCurrentActive, commitIfCurrentActive, and endIfCurrentActive!
        session.pause()
        assertFalse(session.isCurrentActive(t1))
        assertNull(session.commitIfCurrentActive(t1) { "SHOULD_NOT_COMMIT" })
        assertFalse("Old token must NOT end paused session", session.endIfCurrentActive(t1))
        assertEquals(ControlSession.State.PAUSED, session.state)

        assertTrue(session.beginResume())
        val reobservingEpoch = session.epoch
        session.finishResume(reobservingEpoch, safe = true)
        assertEquals(ControlSession.State.ACTIVE, session.state)
        assertEquals(t1!!.id, session.id) // Same ID!
        assertNotEquals(t1.epoch, session.epoch) // Different epoch!
        assertFalse("Same-ID resumed session with newer epoch must NOT match t1", session.isCurrentActive(t1))
        assertNull(session.commitIfCurrentActive(t1) { "SHOULD_NOT_COMMIT" })
        assertFalse("Old token t1 must NOT end resumed same-ID session", session.endIfCurrentActive(t1))
        assertEquals(ControlSession.State.ACTIVE, session.state)

        // 3. Manual takeover preserves PAUSED state against stale token endIfCurrentActive
        val tResumed = ControlSession.ActiveToken(session.id, session.epoch)
        assertTrue(session.isCurrentActive(tResumed))
        session.manualTakeover()
        assertEquals(ControlSession.State.PAUSED, session.state)
        assertFalse("Takeover pause must NOT be ended by stale token", session.endIfCurrentActive(tResumed))
        assertEquals(ControlSession.State.PAUSED, session.state)

        // 4. End + replacement startAndSnapshot -> t2 is owned, t1/tResumed cannot touch t2, t2 commits & ends cleanly
        session.end()
        val t2 = session.startAndSnapshot()
        assertNotNull(t2)
        assertNotEquals(t1.id, t2!!.id)
        assertFalse(session.isCurrentActive(t1))
        assertFalse(session.endIfCurrentActive(t1))
        assertEquals("COMMITTED", session.commitIfCurrentActive(t2) { "COMMITTED" })
        assertTrue(session.endIfCurrentActive(t2))
        assertEquals(ControlSession.State.ENDED, session.state)
        assertFalse(session.endIfCurrentActive(t2))
    }

    @Test
    fun keyboardEditorContinuity_rejectsNullIdDuplicateAndStructuralReplacement_andPreservesStableAnonymous() {
        val baseNullId = ControlNode(
            id = 1, text = "", resourceId = "$chrome:id/url_bar",
            clickable = true, editable = true, enabled = true, empty = true,
            bounds = "0 100 1080 220", parent = 50, className = "android.widget.EditText",
            focused = true, focusable = true, selectionStart = 0, selectionEnd = 0,
            sourceWindowId = 10, sourcePackage = chrome, nativeEditorId = null,
        )
        val afterSame = baseNullId.copy(text = "가 나 ", empty = false, selectionStart = 4, selectionEnd = 4)
        val beforeFrame = frame(hangulNodes(), ed = baseNullId)
        val afterSameFrame = frame(hangulNodes(), ed = afterSame)

        // Normal matching null-ID editor with identical parent/bounds/container and unique resourceId -> true
        assertTrue(KeyboardEditorContinuity.sameFocusedEditor(beforeFrame, afterSameFrame, allowAnonymousResize = false))

        // Mixed null vs non-null nativeEditorId -> false
        assertFalse(KeyboardEditorContinuity.sameFocusedEditor(
            beforeFrame, frame(hangulNodes(), ed = afterSame.copy(nativeEditorId = "different-id")), false,
        ))

        // Simultaneous duplicate same-resource node in same window -> false
        val dupPeer = baseNullId.copy(id = 2, focused = false, bounds = "0 300 1080 420")
        assertFalse(KeyboardEditorContinuity.sameFocusedEditor(
            beforeFrame, afterSameFrame.copy(nodes = afterSameFrame.nodes + dupPeer), true,
        ))

        // One-for-one replacement with changed parent -> false!
        assertFalse(KeyboardEditorContinuity.sameFocusedEditor(
            beforeFrame, frame(hangulNodes(), ed = afterSame.copy(parent = 99)), true,
        ))

        // One-for-one replacement with shifted bounds (moved vertically) -> false!
        assertFalse(KeyboardEditorContinuity.sameFocusedEditor(
            beforeFrame, frame(hangulNodes(), ed = afterSame.copy(bounds = "0 400 1080 520")), true,
        ))

        // Genuine stable anonymous WebView editor (blank resourceId, null nativeEditorId, same container/parent/bounds) -> true!
        val anonBefore = ControlNode(
            id = 7, text = "", resourceId = "",
            clickable = true, editable = true, enabled = true, empty = true,
            bounds = "40 500 1000 620", parent = 70, webEditorContainer = 70,
            className = "android.widget.EditText", focused = true, focusable = true,
            selectionStart = 0, selectionEnd = 0, sourceWindowId = 10, sourcePackage = chrome,
            nativeEditorId = null,
        )
        val anonAfter = anonBefore.copy(text = "가 나 ", empty = false, selectionStart = 4, selectionEnd = 4)
        assertTrue(KeyboardEditorContinuity.sameFocusedEditor(
            frame(hangulNodes(), ed = anonBefore),
            frame(hangulNodes(), ed = anonAfter),
            allowAnonymousResize = true,
        ))
    }

    @Test
    fun lazyRecoveryBudget_lateFirstClaimAt25s_15000Allowed15001DeniedAcrossKeys_4thDenied_rejectedNeverStartsClock() {
        var nowMs = 1_000L
        val budget = SharedQaRecoveryBudget(maxAttempts = 3, maxElapsedMs = 15_000L, clockMs = { nowMs })
        assertFalse(budget.isEpisodeStarted())
        assertEquals(0L, budget.elapsedMs())

        // Advance normal execution past 25_000ms with 0 claims: rejected calls must NEVER start the clock!
        nowMs = 26_174L
        assertEquals(25_174L, budget.totalElapsedMs())
        assertEquals(0L, budget.elapsedMs())
        assertTrue(budget.withinWindow())

        val rejNotAllowlisted = DisplayObservationRecoveryPolicy.evaluateAndClaimPreExecution(
            budget = budget, reason = "secure_window_changed",
            actionAttempted = false, outcomeUnknown = false, authorityActive = true, observationOnly = true,
        )
        assertFalse(rejNotAllowlisted.allowed)
        assertEquals(RecoveryRejectionReason.REASON_NOT_ALLOWLISTED, rejNotAllowlisted.rejectionReason)
        assertFalse(budget.isEpisodeStarted())
        assertEquals(0, budget.used)

        val rejAuth = budget.claimDetailed(authorityActive = false)
        assertFalse(rejAuth.allowed)
        assertEquals(RecoveryRejectionReason.AUTHORITY_REVOKED, rejAuth.rejectionReason)
        assertFalse(budget.isEpisodeStarted())
        assertEquals(0, budget.used)

        val rejAttempted = DisplayObservationRecoveryPolicy.evaluateAndClaimPreExecution(
            budget = budget, reason = "display_window_changed_during_capture",
            actionAttempted = true, outcomeUnknown = false, authorityActive = true, completedKeys = 3,
        )
        assertFalse(rejAttempted.allowed)
        assertEquals(RecoveryRejectionReason.ACTION_ATTEMPTED, rejAttempted.rejectionReason)
        assertFalse(budget.isEpisodeStarted())
        assertEquals(0, budget.used)

        // Late 1st eligible claim at runElapsed = 25_174ms -> ALLOWED, starts ONE 15_000ms episode at t=26_174!
        val c1 = budget.claimDetailed(authorityActive = true)
        assertTrue(c1.allowed)
        assertEquals(1, c1.used)
        assertEquals(0L, c1.elapsedMs)
        assertEquals(25_174L, c1.runElapsedMs)
        assertTrue(c1.episodeStarted)
        assertTrue(budget.isEpisodeStarted())

        // 2nd claim at exact +15_000ms from first claim (41_174ms) -> ALLOWED!
        nowMs = 26_174L + 15_000L
        val c2 = budget.claimDetailed(authorityActive = true)
        assertTrue("Exact +15_000ms from first claim must pass", c2.allowed)
        assertEquals(2, c2.used)
        assertEquals(15_000L, c2.elapsedMs)
        assertEquals(40_174L, c2.runElapsedMs)

        // 3rd claim at +15_001ms from first claim -> REJECTED ELAPSED_BUDGET (no per-key reset!)
        nowMs = 26_174L + 15_001L
        val c3 = budget.claimDetailed(authorityActive = true)
        assertFalse("+15_001ms from first claim must reject", c3.allowed)
        assertEquals(RecoveryRejectionReason.ELAPSED_BUDGET, c3.rejectionReason)
        assertEquals(2, c3.used)
        assertEquals(15_001L, c3.elapsedMs)
        assertFalse(c3.withinWindow)

        // Separate budget: 4th claim within 15s rejected with ATTEMPT_CAP
        var t2 = 10_000L
        val capBudget = SharedQaRecoveryBudget(maxAttempts = 3, maxElapsedMs = 15_000L, clockMs = { t2 })
        t2 = 40_000L // late start at +30s
        assertTrue(capBudget.claimDetailed().allowed)
        t2 += 1_000L
        assertTrue(capBudget.claimDetailed().allowed)
        t2 += 1_000L
        assertTrue(capBudget.claimDetailed().allowed)
        val c4 = capBudget.claimDetailed()
        assertFalse(c4.allowed)
        assertEquals(RecoveryRejectionReason.ATTEMPT_CAP, c4.rejectionReason)
        assertEquals(3, c4.used)
    }

    @Test
    fun code170ExactScenario_lateFirstRecoveryAfter25sRecoversKey4AndCompletes6Of6WithoutPrefixReplay() = runBlocking {
        val session = ControlSession()
        assertTrue(session.start())
        var nowMs = 1_000L
        var displayGen = 1L
        var proofSeq = 0
        var editorText = ""
        val ledger = AutonomousSequenceLedger()
        val dispatchedLabels = mutableListOf<String>()
        var failKey4ObserveOnce = true

        val sharedBudget = SharedQaRecoveryBudget(maxAttempts = 3, maxElapsedMs = 15_000L, clockMs = { nowMs })
        val port = object : ControlPort {
            override val validatesAtNativeBoundary: Boolean = true
            override val allowsAutonomousDebugKeyboardProof: Boolean = true
            private var lastFail = "visual_observation_unavailable"
            private var lastFailedGen: Long? = null
            private var lastWindowChanges: JsonObject? = null
            override fun session(): ControlSession = session
            override fun visualFailure(): String = lastFail
            override fun resetDebugCaptureEvidence() {
                lastFailedGen = null
                lastWindowChanges = null
            }
            override fun lastFailedDisplayCaptureGeneration(): Long? = lastFailedGen
            override fun debugCaptureWindowChangeEvidence(): JsonObject? = lastWindowChanges
            override fun beginAutonomousKeyboardSequence(sequenceNonce: String, sessionId: String, epoch: Long, totalSteps: Int): Boolean =
                ledger.begin(sequenceNonce, sessionId, epoch, totalSteps)
            override fun advanceAutonomousKeyboardStep(sequenceNonce: String, completedStepIndex: Int) =
                ledger.advance(sequenceNonce, completedStepIndex)
            override fun endAutonomousKeyboardSequence(sequenceNonce: String) =
                ledger.end(sequenceNonce)
            override suspend fun capture(): ControlFrame =
                frame(hangulNodes(), ed = editor(text = editorText, selStart = editorText.length, selEnd = editorText.length), fp = "fp-$editorText")
            override suspend fun visualKeyboard(frame: ControlFrame): VisualTargetProof? {
                if (editorText == "가 " && failKey4ObserveOnce) {
                    failKey4ObserveOnce = false
                    // Simulate 25.174s normal execution elapsed across keys 1..3 before key 4 observe fails!
                    nowMs = 26_174L
                    lastFailedGen = displayGen
                    displayGen++
                    lastFail = "display_window_changed_during_capture"
                    lastWindowChanges = buildJsonObject {
                        put("elapsed_ms", 12L); put("unrecorded_count", 0L)
                        put("events", buildJsonArray {
                            add(buildJsonObject {
                                put("type", "windows_changed"); put("reported_owner", "unknown")
                                put("event_window_match", "other"); put("window_change_mask", 8)
                            })
                        })
                    }
                    return null
                }
                val gen = displayGen
                return makeProof("vis-c170-${++proofSeq}", displayGen = gen, displayValid = { displayGen == gen }, session = session, at = nowMs)
            }
            override suspend fun perform(frame: ControlFrame, input: JsonObject, node: ControlNode?): ControlEffect {
                val ctx = currentCoroutineContext()[AutonomousKeyboardDispatchContext]
                    ?: return ControlEffect(false, false, "visual_proof_invalid_or_expired")
                assertTrue(ledger.verifyAndConsumeDispatch(ctx))
                dispatchedLabels += ctx.label
                editorText = if (ctx.label == "Space") "$editorText " else HangulKeyComposer.append(editorText, ctx.label)
                nowMs += 3_000L
                return ControlEffect(true, true, "gesture_completed")
            }
            override suspend fun apps(filter: String): JsonArray = buildJsonArray {}
        }
        val control = GenericControl(port, allowed = { true }, now = { nowMs })
        val seqLabels = listOf("ㄱ", "ㅏ", "ㄴ", "Space")
        val initialObs = control.observe(includeImage = true, imageScope = "keyboard", keyboardSequenceLabels = seqLabels)
        assertTrue(initialObs.success)
        val obsId = initialObs.data["observation_id"]!!.jsonPrimitive.content
        val visId = initialObs.data["visual"]!!.jsonObject["visual_id"]!!.jsonPrimitive.content
        val cert = control.certifiedKeyboardObservationDetailed(obsId, visId, session.epoch).certified!!
        val nodesByLabel = listOf("ㄱ", "ㅏ", "ㄴ", "Space").associateWith { lbl ->
            if (lbl == "Space") cert.frame.nodes.single { it.keyboardImageCandidate }
            else cert.frame.nodes.single { it.keyboardKey == lbl }
        }
        val sixLabels = listOf("ㄱ", "ㅏ", "Space", "ㄴ", "ㅏ", "Space")
        val proofSteps = sixLabels.map { lbl ->
            val n = nodesByLabel.getValue(lbl)
            val crop = KeyboardImageFallbackPolicy.crop(cert.proof, KeyboardImageFallbackPolicy.bounds(n.bounds)!!)!!
            AutonomousCertifiedKeyStep(lbl, n.id, n.keyboardImageCandidate, crop,
                if (n.keyboardImageCandidate) "space_glyph" else "native_structural_and_live_surface")
        }
        val stepsJson = JsonArray(proofSteps.map { s ->
            buildJsonObject {
                put("label", s.label); put("node_id", s.nodeId)
                put("image_rect", JsonArray(listOf(s.crop.left, s.crop.top, s.crop.right, s.crop.bottom).map(::JsonPrimitive)))
            }
        })
        val res = control.visualKeySequenceAutonomous(
            buildJsonObject {
                put("session_id", session.id); put("observation_id", obsId); put("visual_id", visId)
                put("visual_target_confirmed", false); put("text", "가 나 "); put("reuse_key_map", false)
                put("steps", stepsJson)
            },
            AutonomousKeyboardSequenceProof("nonce-c170-repro", session.id, session.epoch, obsId, visId, proofSteps),
            recoveryBudget = sharedBudget,
        )
        assertTrue("Expected late key-4 recovery to complete 6/6, got ${res.data}", res.success)
        assertEquals(6, res.data["completed_keys"]?.jsonPrimitive?.int)
        assertEquals(false, res.data["outcome_unknown"]?.jsonPrimitive?.boolean)
        assertEquals("가 나 ", editorText)
        assertEquals(sixLabels, dispatchedLabels) // ZERO prefix replay!
        assertEquals(1, sharedBudget.used)
        assertEquals("final_read", res.data["pending_step_state"]?.jsonPrimitive?.content)
        assertNull("Final read must NOT emit pending_key_index (no key 7)", res.data["pending_key_index"])
        val innerDecisions = res.data["inner_recovery_decisions"]!!.jsonArray
        assertEquals(1, innerDecisions.size)
        assertEquals(true, innerDecisions[0].jsonObject["allowed"]?.jsonPrimitive?.boolean)
        assertEquals(4, innerDecisions[0].jsonObject["pending_key_index"]?.jsonPrimitive?.int)
        assertEquals("not_dispatched", innerDecisions[0].jsonObject["pending_step_state"]?.jsonPrimitive?.content)
        assertEquals(0L, innerDecisions[0].jsonObject["budget_elapsed_ms"]?.jsonPrimitive?.long)
        assertEquals(25_174L, innerDecisions[0].jsonObject["run_elapsed_ms"]?.jsonPrimitive?.long)
        session.end()
    }

    @Test
    fun genericControlPendingStepStates_nonAllowlisted_preTouchRefusal_unknownTouch_finalReadNoKey7_andDeadline() = runBlocking {
        val sixLabels = listOf("ㄱ", "ㅏ", "Space", "ㄴ", "ㅏ", "Space")
        val seqLabels = listOf("ㄱ", "ㅏ", "ㄴ", "Space")

        suspend fun runScenario(
            failKey4ObserveReason: String? = null,
            failKey4ActionEffect: ControlEffect? = null,
            corruptFinalRead: Boolean = false,
            expireDeadlineBeforeKey: Int = -1,
            crossKeyWindowExpiry: Boolean = false,
        ): Triple<OperationResult, SharedQaRecoveryBudget, List<String>> {
            val session = ControlSession().apply { assertTrue(start()) }
            var nowMs = 1_000L
            var displayGen = 1L
            var proofSeq = 0
            var editorText = ""
            var finalReads = 0
            val ledger = AutonomousSequenceLedger()
            val dispatched = mutableListOf<String>()
            var deadlineNow = false
            var crossKeyFailCount = 0
            val budget = SharedQaRecoveryBudget(maxAttempts = 3, maxElapsedMs = 15_000L, clockMs = { nowMs })
            val port = object : ControlPort {
                override val validatesAtNativeBoundary: Boolean = true
                override val allowsAutonomousDebugKeyboardProof: Boolean = true
                private var lastFail = "visual_observation_unavailable"
                private var lastFailedGen: Long? = null
                override fun session(): ControlSession = session
                override fun visualFailure(): String = lastFail
                override fun resetDebugCaptureEvidence() { lastFailedGen = null }
                override fun lastFailedDisplayCaptureGeneration(): Long? = lastFailedGen
                override fun beginAutonomousKeyboardSequence(sequenceNonce: String, sessionId: String, epoch: Long, totalSteps: Int): Boolean =
                    ledger.begin(sequenceNonce, sessionId, epoch, totalSteps)
                override fun advanceAutonomousKeyboardStep(sequenceNonce: String, completedStepIndex: Int) =
                    ledger.advance(sequenceNonce, completedStepIndex)
                override fun endAutonomousKeyboardSequence(sequenceNonce: String) =
                    ledger.end(sequenceNonce)
                override suspend fun capture(): ControlFrame {
                    if (corruptFinalRead && editorText == "가 나 ") {
                        finalReads++
                        if (finalReads >= 2) {
                            return frame(hangulNodes(), ed = editor(text = "가 나!"), fp = "fp-drift")
                        }
                    }
                    return frame(hangulNodes(), ed = editor(text = editorText, selStart = editorText.length, selEnd = editorText.length), fp = "fp-$editorText")
                }
                override suspend fun visualKeyboard(frame: ControlFrame): VisualTargetProof? {
                    if (failKey4ObserveReason != null && editorText == "가 ") {
                        nowMs = 26_174L
                        lastFail = failKey4ObserveReason
                        return null
                    }
                    if (crossKeyWindowExpiry) {
                        if (editorText == "가 " && crossKeyFailCount == 0) {
                            crossKeyFailCount++
                            nowMs = 26_000L // 1st claim at t=26s -> starts 15s episode
                            lastFailedGen = displayGen
                            displayGen++
                            lastFail = "display_window_changed_during_capture"
                            return null
                        }
                        if (editorText == "가 ㄴ" && crossKeyFailCount == 1) {
                            crossKeyFailCount++
                            nowMs = 26_000L + 15_000L // exact +15_000ms across key 5 -> ALLOWED
                            lastFailedGen = displayGen
                            displayGen++
                            lastFail = "display_window_changed_during_capture"
                            return null
                        }
                        if (editorText == "가 나" && crossKeyFailCount == 2) {
                            crossKeyFailCount++
                            nowMs = 26_000L + 15_001L // +15_001ms across key 6 -> DENIED ELAPSED_BUDGET!
                            lastFailedGen = displayGen
                            displayGen++
                            lastFail = "display_window_changed_during_capture"
                            return null
                        }
                    }
                    val gen = displayGen
                    return makeProof("vis-s-${++proofSeq}", displayGen = gen, displayValid = { displayGen == gen }, session = session, at = nowMs)
                }
                override suspend fun perform(frame: ControlFrame, input: JsonObject, node: ControlNode?): ControlEffect {
                    val ctx = currentCoroutineContext()[AutonomousKeyboardDispatchContext]
                        ?: return ControlEffect(false, false, "visual_proof_invalid_or_expired")
                    if (failKey4ActionEffect != null && ctx.stepIndex == 3) {
                        return failKey4ActionEffect
                    }
                    assertTrue(ledger.verifyAndConsumeDispatch(ctx))
                    dispatched += ctx.label
                    editorText = if (ctx.label == "Space") "$editorText " else HangulKeyComposer.append(editorText, ctx.label)
                    if (expireDeadlineBeforeKey == dispatched.size + 1) deadlineNow = true
                    return ControlEffect(true, true, "gesture_completed")
                }
                override suspend fun apps(filter: String): JsonArray = buildJsonArray {}
            }
            val control = GenericControl(port, allowed = { true }, now = { nowMs })
            val obs = control.observe(includeImage = true, imageScope = "keyboard", keyboardSequenceLabels = seqLabels)
            val obsId = obs.data["observation_id"]!!.jsonPrimitive.content
            val visId = obs.data["visual"]!!.jsonObject["visual_id"]!!.jsonPrimitive.content
            val cert = control.certifiedKeyboardObservationDetailed(obsId, visId, session.epoch).certified!!
            val nodesByLabel = seqLabels.associateWith { lbl ->
                if (lbl == "Space") cert.frame.nodes.single { it.keyboardImageCandidate }
                else cert.frame.nodes.single { it.keyboardKey == lbl }
            }
            val proofSteps = sixLabels.map { lbl ->
                val n = nodesByLabel.getValue(lbl)
                val crop = KeyboardImageFallbackPolicy.crop(cert.proof, KeyboardImageFallbackPolicy.bounds(n.bounds)!!)!!
                AutonomousCertifiedKeyStep(lbl, n.id, n.keyboardImageCandidate, crop,
                    if (n.keyboardImageCandidate) "space_glyph" else "native_structural_and_live_surface")
            }
            val stepsJson = JsonArray(proofSteps.map { s ->
                buildJsonObject {
                    put("label", s.label); put("node_id", s.nodeId)
                    put("image_rect", JsonArray(listOf(s.crop.left, s.crop.top, s.crop.right, s.crop.bottom).map(::JsonPrimitive)))
                }
            })
            if (expireDeadlineBeforeKey == 1) deadlineNow = true
            val res = control.visualKeySequenceAutonomous(
                buildJsonObject {
                    put("session_id", session.id); put("observation_id", obsId); put("visual_id", visId)
                    put("visual_target_confirmed", false); put("text", "가 나 "); put("reuse_key_map", false)
                    put("steps", stepsJson)
                },
                AutonomousKeyboardSequenceProof("nonce-scen-${System.nanoTime()}", session.id, session.epoch, obsId, visId, proofSteps),
                recoveryBudget = budget,
                deadlineExpired = { deadlineNow },
            )
            session.end()
            ai.closepaw.security.ImageRevocationAuthority.grantConsent()
            return Triple(res, budget, dispatched)
        }

        // 1. Non-allowlisted key-4 observe refusal -> NO budget claim, clock NEVER started, NOT_DISPATCHED, index=4
        val (nonAllowRes, nonAllowBudget, nonAllowDispatched) = runScenario(failKey4ObserveReason = "secure_window_changed")
        assertFalse(nonAllowRes.success)
        assertEquals("keyboard_sequence_new_image_unavailable", nonAllowRes.data["reason_code"]?.jsonPrimitive?.content)
        assertEquals("secure_window_changed", nonAllowRes.data["observation_reason_code"]?.jsonPrimitive?.content)
        assertEquals("not_dispatched", nonAllowRes.data["pending_step_state"]?.jsonPrimitive?.content)
        assertEquals(4, nonAllowRes.data["pending_key_index"]?.jsonPrimitive?.int)
        assertEquals(false, nonAllowRes.data["outcome_unknown"]?.jsonPrimitive?.boolean)
        assertEquals(3, nonAllowRes.data["completed_keys"]?.jsonPrimitive?.int)
        assertEquals(listOf("ㄱ", "ㅏ", "Space"), nonAllowDispatched)
        assertEquals(0, nonAllowBudget.used)
        assertFalse("Rejected non-allowlisted claim must NEVER start recovery episode clock", nonAllowBudget.isEpisodeStarted())
        assertEquals("reason_not_allowlisted",
            nonAllowRes.data["last_inner_recovery_decision"]!!.jsonObject["rejection_reason"]?.jsonPrimitive?.content)

        // 2. Pre-touch actionNative refusal on key 4 (attempted=false, acknowledged=false) -> stays NOT_DISPATCHED (not DISPATCHED_UNCONFIRMED!)
        val (preTouchRes, preTouchBudget, _) = runScenario(
            failKey4ActionEffect = ControlEffect(false, false, "keyboard_visual_bounds_invalid"),
        )
        assertFalse(preTouchRes.success)
        assertEquals("not_dispatched", preTouchRes.data["pending_step_state"]?.jsonPrimitive?.content)
        assertEquals(4, preTouchRes.data["pending_key_index"]?.jsonPrimitive?.int)
        assertEquals(false, preTouchRes.data["outcome_unknown"]?.jsonPrimitive?.boolean)
        assertEquals(0, preTouchBudget.used)
        assertFalse(preTouchBudget.isEpisodeStarted())

        // 3. Unknown touch on key 4 (attempted=true, acknowledged=false) -> DISPATCHED_UNCONFIRMED + outcome_unknown=true, NO duplicate gesture
        val (unkTouchRes, _, unkDispatched) = runScenario(
            failKey4ActionEffect = ControlEffect(true, false, "gesture_cancelled"),
        )
        assertFalse(unkTouchRes.success)
        assertEquals("dispatched_unconfirmed", unkTouchRes.data["pending_step_state"]?.jsonPrimitive?.content)
        assertEquals(4, unkTouchRes.data["pending_key_index"]?.jsonPrimitive?.int)
        assertEquals(true, unkTouchRes.data["outcome_unknown"]?.jsonPrimitive?.boolean)
        assertEquals(3, unkTouchRes.data["completed_keys"]?.jsonPrimitive?.int)
        assertEquals(listOf("ㄱ", "ㅏ", "Space"), unkDispatched)

        // 4. Final-read failure after 6/6 -> FINAL_READ, pending_key_index=null (NEVER key 7!), outcome_unknown=true
        val (finalFailRes, _, finalDispatched) = runScenario(corruptFinalRead = true)
        assertFalse(finalFailRes.success)
        assertEquals("keyboard_final_text_unconfirmed", finalFailRes.data["reason_code"]?.jsonPrimitive?.content)
        assertEquals("final_read", finalFailRes.data["pending_step_state"]?.jsonPrimitive?.content)
        assertNull("Must NEVER emit key 7 after final key", finalFailRes.data["pending_key_index"])
        assertEquals(true, finalFailRes.data["outcome_unknown"]?.jsonPrimitive?.boolean)
        assertEquals(6, finalFailRes.data["completed_keys"]?.jsonPrimitive?.int)
        assertEquals(sixLabels, finalDispatched)

        // 5. Cross-key recovery episode: 1st claim on key 4 at t=26s, 2nd on key 5 at +15_000ms ALLOWED, 3rd on key 6 at +15_001ms DENIED ELAPSED_BUDGET!
        val (crossRes, crossBudget, crossDispatched) = runScenario(crossKeyWindowExpiry = true)
        assertFalse(crossRes.success)
        assertEquals(5, crossRes.data["completed_keys"]?.jsonPrimitive?.int)
        assertEquals(listOf("ㄱ", "ㅏ", "Space", "ㄴ", "ㅏ"), crossDispatched)
        assertEquals(2, crossBudget.used)
        assertEquals("not_dispatched", crossRes.data["pending_step_state"]?.jsonPrimitive?.content)
        assertEquals(6, crossRes.data["pending_key_index"]?.jsonPrimitive?.int)
        assertEquals("elapsed_budget",
            crossRes.data["last_inner_recovery_decision"]!!.jsonObject["rejection_reason"]?.jsonPrimitive?.content)

        // 6. Cooperative deadline expiry before key 1 (0 touches -> outcome_unknown=false) and before key 4 (no key-4 gesture -> outcome_unknown=true)
        val (deadBeforeRes, _, deadBeforeDisp) = runScenario(expireDeadlineBeforeKey = 1)
        assertFalse(deadBeforeRes.success)
        assertEquals("six_key_sequence_deadline_exceeded", deadBeforeRes.data["reason_code"]?.jsonPrimitive?.content)
        assertEquals(false, deadBeforeRes.data["outcome_unknown"]?.jsonPrimitive?.boolean)
        assertTrue(deadBeforeDisp.isEmpty())

        val (deadAfterRes, _, deadAfterDisp) = runScenario(expireDeadlineBeforeKey = 4)
        assertFalse(deadAfterRes.success)
        assertEquals("six_key_sequence_deadline_exceeded", deadAfterRes.data["reason_code"]?.jsonPrimitive?.content)
        assertEquals(true, deadAfterRes.data["outcome_unknown"]?.jsonPrimitive?.boolean)
        assertEquals(listOf("ㄱ", "ㅏ", "Space"), deadAfterDisp) // zero key-4 gesture!
    }

    @Test
    fun monotonicFailedGeneration_missingGenFailsClosed_perAttemptEvidencePreservedOnPass_andInFlightBoundaryVsNormalKeys() = runBlocking {
        val sixLabels = listOf("ㄱ", "ㅏ", "Space", "ㄴ", "ㅏ", "Space")
        val seqLabels = listOf("ㄱ", "ㅏ", "ㄴ", "Space")

        suspend fun runR2Case(
            mode: String,
        ): Triple<OperationResult, SharedQaRecoveryBudget, List<String>> {
            val session = ControlSession().apply { assertTrue(start()) }
            var nowMs = 1_000L
            var displayGen = 5L
            var proofSeq = 0
            var editorText = ""
            var key4ObsAttempts = 0
            val ledger = AutonomousSequenceLedger()
            val dispatched = mutableListOf<String>()
            val budget = SharedQaRecoveryBudget(maxAttempts = 3, maxElapsedMs = 15_000L, clockMs = { nowMs })
            val port = object : ControlPort {
                override val validatesAtNativeBoundary: Boolean = true
                override val allowsAutonomousDebugKeyboardProof: Boolean = true
                private var lastFail = "visual_observation_unavailable"
                private var lastFailedGen: Long? = null
                private var lastWinChanges: JsonObject? = null
                private var lastCursorMismatch: KeyboardContextMismatch? = null
                override fun session(): ControlSession = session
                override fun visualFailure(): String = lastFail
                override fun resetDebugCaptureEvidence() {
                    lastFailedGen = null
                    lastWinChanges = null
                    lastCursorMismatch = null
                }
                override fun lastFailedDisplayCaptureGeneration(): Long? = lastFailedGen
                override fun debugCaptureWindowChangeEvidence(): JsonObject? = lastWinChanges
                override fun visualKeyboardContextMismatch(): KeyboardContextMismatch? = lastCursorMismatch
                override fun beginAutonomousKeyboardSequence(sequenceNonce: String, sessionId: String, epoch: Long, totalSteps: Int): Boolean =
                    ledger.begin(sequenceNonce, sessionId, epoch, totalSteps)
                override fun advanceAutonomousKeyboardStep(sequenceNonce: String, completedStepIndex: Int) =
                    ledger.advance(sequenceNonce, completedStepIndex)
                override fun endAutonomousKeyboardSequence(sequenceNonce: String) =
                    ledger.end(sequenceNonce)
                override suspend fun capture(): ControlFrame =
                    frame(hangulNodes(), ed = editor(text = editorText, selStart = editorText.length, selEnd = editorText.length), fp = "fp-$editorText")
                override suspend fun visualKeyboard(frame: ControlFrame): VisualTargetProof? {
                    if (editorText == "가 ") {
                        key4ObsAttempts++
                        when (mode) {
                            "missing_failed_gen" -> {
                                lastFailedGen = null // Missing failed-capture generation -> MUST fail closed!
                                lastFail = "display_window_changed_during_capture"
                                return null
                            }
                            "monotonic_stale_gen" -> {
                                if (key4ObsAttempts == 1) {
                                    lastFailedGen = 7L // Start gen 7 (above initial 5)
                                    lastFail = "display_window_changed_during_capture"
                                    return null
                                }
                                if (key4ObsAttempts == 2) {
                                    lastFailedGen = 9L // Second failure advances floor to > 9!
                                    lastFail = "display_window_changed_during_capture"
                                    return null
                                }
                                // Attempt 3 returns stale gen 9 (above initial 5 and above first failure 7, but NOT > 9!)
                                return makeProof("vis-stale-9", displayGen = 9L, displayValid = { true }, session = session, at = nowMs)
                            }
                            "multi_attempt_preserved_on_pass" -> {
                                if (key4ObsAttempts == 1) {
                                    nowMs = 26_000L
                                    lastFailedGen = displayGen
                                    displayGen++
                                    lastFail = "display_window_changed_during_capture"
                                    lastWinChanges = buildJsonObject {
                                        put("elapsed_ms", 11L); put("unrecorded_count", 0L)
                                        put("events", buildJsonArray {
                                            add(buildJsonObject {
                                                put("type", "windows_changed"); put("reported_owner", "unknown")
                                                put("event_window_match", "other"); put("window_change_mask", 8)
                                            })
                                        })
                                    }
                                    return null
                                }
                                if (key4ObsAttempts == 2) {
                                    nowMs = 28_000L
                                    lastFail = "visual_post_keyboard_context_changed"
                                    lastCursorMismatch = KeyboardContextMismatch(
                                        kind = KeyboardContextMismatchKind.CURSOR_PROOF_CHANGED,
                                        location = CursorRaceLocation.AFTER,
                                        beforeFailure = null,
                                        afterFailure = CursorProofFailure.SCREEN_CHANGE_RACE,
                                        recoverableReadOnlyCursorRace = true,
                                    )
                                    return null
                                }
                                nowMs = 30_000L
                                displayGen++
                            }
                            "in_flight_native_boundary_timeout" -> {
                                if (key4ObsAttempts == 1) {
                                    nowMs = 25_000L // 1st claim starts 15s recovery episode at 25_000
                                    lastFailedGen = displayGen
                                    displayGen++
                                    lastFail = "display_window_changed_during_capture"
                                    return null
                                }
                                // Retry observe finishes at +14_999ms (still within 15s when entering actionNative!)
                                nowMs = 25_000L + 14_999L
                                displayGen++
                            }
                            "normal_key5_after_expired_recovery_episode" -> {
                                if (key4ObsAttempts == 1) {
                                    nowMs = 25_000L // 1st claim on key 4 starts 15s episode
                                    lastFailedGen = displayGen
                                    displayGen++
                                    lastFail = "display_window_changed_during_capture"
                                    return null
                                }
                                nowMs = 26_000L // Key 4 recovers cleanly within 1s
                                displayGen++
                            }
                        }
                    }
                    if (mode == "normal_key5_after_expired_recovery_episode" && editorText == "가 ㄴ") {
                        // Key 5 runs normally at +17_000ms (>15s after key 4's first claim!) with zero recovery needed
                        nowMs = 25_000L + 17_000L
                    }
                    val gen = displayGen
                    return makeProof("vis-r2-${++proofSeq}", displayGen = gen, displayValid = { displayGen == gen }, session = session, at = nowMs)
                }
                override suspend fun perform(frame: ControlFrame, input: JsonObject, node: ControlNode?): ControlEffect {
                    val ctx = currentCoroutineContext()[AutonomousKeyboardDispatchContext]
                        ?: return ControlEffect(false, false, "visual_proof_invalid_or_expired")
                    if (mode == "in_flight_native_boundary_timeout" && ctx.stepIndex == 3) {
                        // Exercise production GestureDispatchGate.guardAndDispatch across simulated Binder IPC crossing +15_001ms!
                        var refused: String? = null
                        var dispatchedHere = false
                        val admitted = GestureDispatchGate.guardAndDispatch(
                            session = { session },
                            expectedEpoch = session.epoch,
                            active = { true },
                            boundaryRefusal = ctx.preTouchBoundaryRefusal,
                            policyRefusal = {
                                nowMs = 25_000L + 15_001L
                                null
                            },
                            onRefused = { refused = it },
                            onMarkDispatch = { dispatchedHere = true },
                            onDispatch = { dispatchedHere = true },
                        )
                        assertFalse(admitted)
                        assertFalse(dispatchedHere)
                        return ControlEffect(false, false, checkNotNull(refused))
                    }
                    assertTrue(ledger.verifyAndConsumeDispatch(ctx))
                    dispatched += ctx.label
                    editorText = if (ctx.label == "Space") "$editorText " else HangulKeyComposer.append(editorText, ctx.label)
                    return ControlEffect(true, true, "gesture_completed")
                }
                override suspend fun apps(filter: String): JsonArray = buildJsonArray {}
            }
            val control = GenericControl(port, allowed = { true }, now = { nowMs })
            val obs = control.observe(includeImage = true, imageScope = "keyboard", keyboardSequenceLabels = seqLabels)
            val obsId = obs.data["observation_id"]!!.jsonPrimitive.content
            val visId = obs.data["visual"]!!.jsonObject["visual_id"]!!.jsonPrimitive.content
            val cert = control.certifiedKeyboardObservationDetailed(obsId, visId, session.epoch).certified!!
            val nodesByLabel = seqLabels.associateWith { lbl ->
                if (lbl == "Space") cert.frame.nodes.single { it.keyboardImageCandidate }
                else cert.frame.nodes.single { it.keyboardKey == lbl }
            }
            val proofSteps = sixLabels.map { lbl ->
                val n = nodesByLabel.getValue(lbl)
                val crop = KeyboardImageFallbackPolicy.crop(cert.proof, KeyboardImageFallbackPolicy.bounds(n.bounds)!!)!!
                AutonomousCertifiedKeyStep(lbl, n.id, n.keyboardImageCandidate, crop,
                    if (n.keyboardImageCandidate) "space_glyph" else "native_structural_and_live_surface")
            }
            val stepsJson = JsonArray(proofSteps.map { s ->
                buildJsonObject {
                    put("label", s.label); put("node_id", s.nodeId)
                    put("image_rect", JsonArray(listOf(s.crop.left, s.crop.top, s.crop.right, s.crop.bottom).map(::JsonPrimitive)))
                }
            })
            val res = control.visualKeySequenceAutonomous(
                buildJsonObject {
                    put("session_id", session.id); put("observation_id", obsId); put("visual_id", visId)
                    put("visual_target_confirmed", false); put("text", "가 나 "); put("reuse_key_map", false)
                    put("steps", stepsJson)
                },
                AutonomousKeyboardSequenceProof("nonce-r2-$mode", session.id, session.epoch, obsId, visId, proofSteps),
                recoveryBudget = budget,
            )
            session.end()
            ai.closepaw.security.ImageRevocationAuthority.grantConsent()
            return Triple(res, budget, dispatched)
        }

        // 1. Missing failed-capture generation evidence -> FAIL CLOSED (0 claims, episode never started, UNKNOWN, both reasons preserved!)
        val (missRes, missBudget, missDisp) = runR2Case("missing_failed_gen")
        assertFalse(missRes.success)
        assertEquals("failed_capture_generation_missing", missRes.data["reason_code"]?.jsonPrimitive?.content)
        assertEquals("display_window_changed_during_capture", missRes.data["observation_reason_code"]?.jsonPrimitive?.content)
        assertEquals(true, missRes.data["outcome_unknown"]?.jsonPrimitive?.boolean)
        assertEquals(0, missBudget.used)
        assertFalse(missBudget.isEpisodeStarted())
        assertEquals("not_dispatched", missRes.data["pending_step_state"]?.jsonPrimitive?.content)
        assertEquals(listOf("ㄱ", "ㅏ", "Space"), missDisp)
        assertEquals("failed_capture_generation_missing",
            missRes.data["last_inner_recovery_decision"]!!.jsonObject["refusal_reason"]?.jsonPrimitive?.content)

        // 2. Repeated failures advance monotonic generation floor (7 -> 9); stale gen 9 is REJECTED!
        val (staleRes, staleBudget, staleDisp) = runR2Case("monotonic_stale_gen")
        assertFalse(staleRes.success)
        assertEquals("keyboard_sequence_window_recheck_stale", staleRes.data["reason_code"]?.jsonPrimitive?.content)
        assertEquals(2, staleBudget.used)
        assertEquals("not_dispatched", staleRes.data["pending_step_state"]?.jsonPrimitive?.content)
        assertEquals(listOf("ㄱ", "ㅏ", "Space"), staleDisp)

        // 3. Per-attempt immutable evidence preserved across resetDebugCaptureEvidence EVEN ON RECOVERED 6/6 PASS!
        val (passRes, passBudget, passDisp) = runR2Case("multi_attempt_preserved_on_pass")
        assertTrue("Expected recovered 6/6 PASS, got ${passRes.data}", passRes.success)
        assertEquals(2, passBudget.used)
        assertEquals(sixLabels, passDisp)
        val attemptsEv = passRes.data["attempt_failure_evidence"]!!.jsonArray
        assertEquals(2, attemptsEv.size)
        assertEquals("display_window_changed_during_capture", attemptsEv[0].jsonObject["reason_code"]?.jsonPrimitive?.content)
        assertNotNull("Attempt 1 window changes must NOT be wiped by attempt 2 reset", attemptsEv[0].jsonObject["capture_window_changes"])
        assertEquals("visual_post_keyboard_context_changed", attemptsEv[1].jsonObject["reason_code"]?.jsonPrimitive?.content)
        assertNotNull("Attempt 2 cursor mismatch must be preserved", attemptsEv[1].jsonObject["cursor_proof_mismatch"])

        // 4. In-flight retry crossing +15_001ms at native pre-touch boundary -> REFUSED without gesture!
        val (inFlightRes, inFlightBudget, inFlightDisp) = runR2Case("in_flight_native_boundary_timeout")
        assertFalse(inFlightRes.success)
        assertEquals("keyboard_sequence_recovery_budget_exhausted", inFlightRes.data["reason_code"]?.jsonPrimitive?.content)
        assertEquals("elapsed_budget", inFlightRes.data["observation_reason_code"]?.jsonPrimitive?.content)
        assertEquals("not_dispatched", inFlightRes.data["pending_step_state"]?.jsonPrimitive?.content)
        assertEquals(false, inFlightRes.data["outcome_unknown"]?.jsonPrimitive?.boolean)
        assertEquals(1, inFlightBudget.used)
        assertEquals(listOf("ㄱ", "ㅏ", "Space"), inFlightDisp) // ZERO key-4 gesture dispatched!

        // 5. Normal non-recovery key 5/6 after expired 15s recovery episode -> NOT blocked (completes 6/6)!
        val (normRes, normBudget, normDisp) = runR2Case("normal_key5_after_expired_recovery_episode")
        assertTrue("Normal non-recovery keys after expired 15s recovery episode must NOT be blocked, got ${normRes.data}", normRes.success)
        assertEquals(1, normBudget.used)
        assertEquals(sixLabels, normDisp)
    }

    @Test
    fun r3Integrity_simultaneousAuthorityAndElapsedPrecedence_andClaimInternalDeadlineConsistency() = runBlocking {
        val sixLabels = listOf("ㄱ", "ㅏ", "Space", "ㄴ", "ㅏ", "Space")
        val seqLabels = listOf("ㄱ", "ㅏ", "ㄴ", "Space")

        suspend fun runR3Case(mode: String): Triple<OperationResult, SharedQaRecoveryBudget, List<String>> {
            ai.closepaw.security.ImageRevocationAuthority.grantConsent()
            val session = ControlSession().apply { assertTrue(start()) }
            var nowMs = 1_000L
            var displayGen = 5L
            var proofSeq = 0
            var editorText = ""
            var key4ObsAttempts = 0
            var deadlineChecks = 0
            var armDeadlineOnClaim = false
            val ledger = AutonomousSequenceLedger()
            val dispatched = mutableListOf<String>()
            val budget = SharedQaRecoveryBudget(maxAttempts = 3, maxElapsedMs = 15_000L, clockMs = { nowMs })
            val port = object : ControlPort {
                override val validatesAtNativeBoundary: Boolean = true
                override val allowsAutonomousDebugKeyboardProof: Boolean = true
                private var lastFail = "visual_observation_unavailable"
                private var lastFailedGen: Long? = null
                override fun session(): ControlSession = session
                override fun visualFailure(): String = lastFail
                override fun resetDebugCaptureEvidence() { lastFailedGen = null }
                override fun lastFailedDisplayCaptureGeneration(): Long? = lastFailedGen
                override fun beginAutonomousKeyboardSequence(sequenceNonce: String, sessionId: String, epoch: Long, totalSteps: Int): Boolean =
                    ledger.begin(sequenceNonce, sessionId, epoch, totalSteps)
                override fun advanceAutonomousKeyboardStep(sequenceNonce: String, completedStepIndex: Int) =
                    ledger.advance(sequenceNonce, completedStepIndex)
                override fun endAutonomousKeyboardSequence(sequenceNonce: String) =
                    ledger.end(sequenceNonce)
                override suspend fun capture(): ControlFrame =
                    frame(hangulNodes(), ed = editor(text = editorText, selStart = editorText.length, selEnd = editorText.length), fp = "fp-$editorText")
                override suspend fun visualKeyboard(frame: ControlFrame): VisualTargetProof? {
                    if (editorText == "가 ") {
                        key4ObsAttempts++
                        when (mode) {
                            "consent_revoked_and_elapsed_recheck" -> {
                                if (key4ObsAttempts == 1) {
                                    nowMs = 25_000L
                                    lastFailedGen = displayGen
                                    displayGen++
                                    lastFail = "display_window_changed_during_capture"
                                    return null
                                }
                                // Retry observe finishes AFTER +15_001ms AND consent revoked simultaneously (with recheckOf active)!
                                nowMs = 25_000L + 15_001L
                                ai.closepaw.security.ImageRevocationAuthority.revokeConsent()
                                displayGen++
                            }
                            "consent_revoked_and_elapsed_pre_dispatch" -> {
                                if (key4ObsAttempts == 1) {
                                    nowMs = 25_000L
                                    lastFail = "visual_post_screen_changed"
                                    return null
                                }
                                // Retry observe finishes AFTER +15_001ms AND consent revoked simultaneously (recheckOf == null)!
                                nowMs = 25_000L + 15_001L
                                ai.closepaw.security.ImageRevocationAuthority.revokeConsent()
                            }
                            "session_revoked_and_elapsed_native" -> {
                                if (key4ObsAttempts == 1) {
                                    nowMs = 25_000L
                                    lastFailedGen = displayGen
                                    displayGen++
                                    lastFail = "display_window_changed_during_capture"
                                    return null
                                }
                                nowMs = 25_000L + 14_999L
                                displayGen++
                            }
                            "claim_deadline_on_follow_up" -> {
                                nowMs = 25_000L
                                lastFailedGen = displayGen
                                displayGen++
                                lastFail = "display_window_changed_during_capture"
                                armDeadlineOnClaim = true
                                deadlineChecks = 0
                                return null
                            }
                        }
                    }
                    val gen = displayGen
                    return makeProof("vis-r3-${++proofSeq}", displayGen = gen, displayValid = { displayGen == gen }, session = session, at = nowMs)
                }
                override suspend fun perform(frame: ControlFrame, input: JsonObject, node: ControlNode?): ControlEffect {
                    val ctx = currentCoroutineContext()[AutonomousKeyboardDispatchContext]
                        ?: return ControlEffect(false, false, "visual_proof_invalid_or_expired")
                    if (mode == "session_revoked_and_elapsed_native" && ctx.stepIndex == 3) {
                        // Simultaneously expire 15s recovery episode AND end control session during Binder inside production GestureDispatchGate!
                        var refused: String? = null
                        var dispatchedHere = false
                        val admitted = GestureDispatchGate.guardAndDispatch(
                            session = { session },
                            expectedEpoch = session.epoch,
                            active = { true },
                            boundaryRefusal = ctx.preTouchBoundaryRefusal,
                            policyRefusal = {
                                nowMs = 25_000L + 15_001L
                                session.end()
                                null
                            },
                            onRefused = { refused = it },
                            onMarkDispatch = { dispatchedHere = true },
                            onDispatch = { dispatchedHere = true },
                        )
                        assertFalse(admitted)
                        assertFalse(dispatchedHere)
                        return ControlEffect(false, false, checkNotNull(refused))
                    }
                    if (mode == "claim_deadline_on_native_retry" && ctx.stepIndex == 3) {
                        armDeadlineOnClaim = true
                        deadlineChecks = 0
                        return ControlEffect(false, false, "display_window_changed_since_observation")
                    }
                    assertTrue(ledger.verifyAndConsumeDispatch(ctx))
                    dispatched += ctx.label
                    editorText = if (ctx.label == "Space") "$editorText " else HangulKeyComposer.append(editorText, ctx.label)
                    return ControlEffect(true, true, "gesture_completed")
                }
                override suspend fun apps(filter: String): JsonArray = buildJsonArray {}
            }
            val control = GenericControl(port, allowed = { true }, now = { nowMs })
            val obs = control.observe(includeImage = true, imageScope = "keyboard", keyboardSequenceLabels = seqLabels)
            val obsId = obs.data["observation_id"]!!.jsonPrimitive.content
            val visId = obs.data["visual"]!!.jsonObject["visual_id"]!!.jsonPrimitive.content
            val cert = control.certifiedKeyboardObservationDetailed(obsId, visId, session.epoch).certified!!
            val nodesByLabel = seqLabels.associateWith { lbl ->
                if (lbl == "Space") cert.frame.nodes.single { it.keyboardImageCandidate }
                else cert.frame.nodes.single { it.keyboardKey == lbl }
            }
            val proofSteps = sixLabels.map { lbl ->
                val n = nodesByLabel.getValue(lbl)
                val crop = KeyboardImageFallbackPolicy.crop(cert.proof, KeyboardImageFallbackPolicy.bounds(n.bounds)!!)!!
                AutonomousCertifiedKeyStep(lbl, n.id, n.keyboardImageCandidate, crop,
                    if (n.keyboardImageCandidate) "space_glyph" else "native_structural_and_live_surface")
            }
            val stepsJson = JsonArray(proofSteps.map { s ->
                buildJsonObject {
                    put("label", s.label); put("node_id", s.nodeId)
                    put("image_rect", JsonArray(listOf(s.crop.left, s.crop.top, s.crop.right, s.crop.bottom).map(::JsonPrimitive)))
                }
            })
            val res = control.visualKeySequenceAutonomous(
                buildJsonObject {
                    put("session_id", session.id); put("observation_id", obsId); put("visual_id", visId)
                    put("visual_target_confirmed", false); put("text", "가 나 "); put("reuse_key_map", false)
                    put("steps", stepsJson)
                },
                AutonomousKeyboardSequenceProof("nonce-r3-$mode", session.id, session.epoch, obsId, visId, proofSteps),
                recoveryBudget = budget,
                deadlineExpired = {
                    if (!armDeadlineOnClaim) {
                        false
                    } else {
                        // First check right before claimPreTouchRetry returns false;
                        // second check INSIDE claimPreTouchRetry transitions to true!
                        deadlineChecks++
                        deadlineChecks >= 2
                    }
                },
            )
            session.end()
            ai.closepaw.security.ImageRevocationAuthority.grantConsent()
            return Triple(res, budget, dispatched)
        }

        // 1a. Simultaneous consent revocation + recovery elapsed (with recheckOf active) -> keyboard_sequence_window_recheck_consent_changed, UNKNOWN!
        val (consentRecheckRes, _, consentRecheckDisp) = runR3Case("consent_revoked_and_elapsed_recheck")
        assertFalse(consentRecheckRes.success)
        assertEquals("keyboard_sequence_window_recheck_consent_changed", consentRecheckRes.data["reason_code"]?.jsonPrimitive?.content)
        assertEquals(true, consentRecheckRes.data["outcome_unknown"]?.jsonPrimitive?.boolean)
        assertEquals(listOf("ㄱ", "ㅏ", "Space"), consentRecheckDisp)
        assertEquals("authority_revoked",
            consentRecheckRes.data["last_inner_recovery_decision"]!!.jsonObject["rejection_reason"]?.jsonPrimitive?.content)

        // 1b. Simultaneous consent revocation + recovery elapsed at in-flight pre-dispatch (recheckOf == null) -> screen_share_revoked, UNKNOWN!
        val (consentPreDispRes, _, consentPreDisp) = runR3Case("consent_revoked_and_elapsed_pre_dispatch")
        assertFalse(consentPreDispRes.success)
        assertEquals("screen_share_revoked", consentPreDispRes.data["reason_code"]?.jsonPrimitive?.content)
        assertEquals(true, consentPreDispRes.data["outcome_unknown"]?.jsonPrimitive?.boolean)
        assertEquals(listOf("ㄱ", "ㅏ", "Space"), consentPreDisp)
        assertEquals("authority_revoked",
            consentPreDispRes.data["last_inner_recovery_decision"]!!.jsonObject["rejection_reason"]?.jsonPrimitive?.content)

        // 2. Simultaneous session revocation + recovery elapsed at native boundary -> control_session_changed_observe_again, UNKNOWN!
        val (sessRes, _, sessDisp) = runR3Case("session_revoked_and_elapsed_native")
        assertFalse(sessRes.success)
        assertEquals("control_session_changed_observe_again", sessRes.data["reason_code"]?.jsonPrimitive?.content)
        assertEquals(true, sessRes.data["outcome_unknown"]?.jsonPrimitive?.boolean)
        assertEquals(listOf("ㄱ", "ㅏ", "Space"), sessDisp)
        assertEquals("authority_revoked",
            sessRes.data["last_inner_recovery_decision"]!!.jsonObject["rejection_reason"]?.jsonPrimitive?.content)

        // 3. claimPreTouchRetry internal deadline transition on follow_up_observe -> six_key_sequence_deadline_exceeded + action_attempted/unknown preserved!
        val (deadObsRes, deadObsBudget, deadObsDisp) = runR3Case("claim_deadline_on_follow_up")
        assertFalse(deadObsRes.success)
        assertEquals("six_key_sequence_deadline_exceeded", deadObsRes.data["reason_code"]?.jsonPrimitive?.content)
        assertEquals("display_window_changed_during_capture", deadObsRes.data["observation_reason_code"]?.jsonPrimitive?.content)
        assertEquals(true, deadObsRes.data["action_attempted"]?.jsonPrimitive?.boolean)
        assertEquals(true, deadObsRes.data["outcome_unknown"]?.jsonPrimitive?.boolean)
        assertEquals(3, deadObsRes.data["completed_keys"]?.jsonPrimitive?.int)
        assertEquals("not_dispatched", deadObsRes.data["pending_step_state"]?.jsonPrimitive?.content)
        assertEquals(4, deadObsRes.data["pending_key_index"]?.jsonPrimitive?.int)
        assertEquals(0, deadObsBudget.used)
        assertEquals(listOf("ㄱ", "ㅏ", "Space"), deadObsDisp)
        assertEquals("deadline_exceeded",
            deadObsRes.data["last_inner_recovery_decision"]!!.jsonObject["rejection_reason"]?.jsonPrimitive?.content)

        // 4. claimPreTouchRetry internal deadline transition on native_pre_touch_display_change -> six_key_sequence_deadline_exceeded!
        val (deadNatRes, deadNatBudget, deadNatDisp) = runR3Case("claim_deadline_on_native_retry")
        assertFalse(deadNatRes.success)
        assertEquals("six_key_sequence_deadline_exceeded", deadNatRes.data["reason_code"]?.jsonPrimitive?.content)
        assertEquals(true, deadNatRes.data["action_attempted"]?.jsonPrimitive?.boolean)
        assertEquals(true, deadNatRes.data["outcome_unknown"]?.jsonPrimitive?.boolean)
        assertEquals(3, deadNatRes.data["completed_keys"]?.jsonPrimitive?.int)
        assertEquals(0, deadNatBudget.used)
        assertEquals(listOf("ㄱ", "ㅏ", "Space"), deadNatDisp)
        assertEquals("deadline_exceeded",
            deadNatRes.data["last_inner_recovery_decision"]!!.jsonObject["rejection_reason"]?.jsonPrimitive?.content)
    }

    @Test
    fun externalQaRecovery_propagatesToFirstKeyBoundary_15000Allow_15001Refuse_normalKey2NotBlocked_sharedBudgetNotReset() = runBlocking {
        val seqLabels = listOf("ㄱ", "ㅏ", "ㄴ", "Space")
        val sixLabels = listOf("ㄱ", "ㅏ", "Space", "ㄴ", "ㅏ", "Space")

        suspend fun runExternalRecoveryFirstKey(crossAtBinderToMs: Long): Triple<OperationResult, SharedQaRecoveryBudget, List<String>> {
            ai.closepaw.security.ImageRevocationAuthority.grantConsent()
            val session = ControlSession().apply { assertTrue(start()) }
            var nowMs = 10_000L
            val sharedBudget = SharedQaRecoveryBudget(maxAttempts = 3, maxElapsedMs = 15_000L, clockMs = { nowMs })
            // External QA phase (e.g. sequence_observe) consumed 1 claim at t=10_000ms.
            assertTrue(sharedBudget.tryClaim())
            assertEquals(1, sharedBudget.used)
            assertTrue(sharedBudget.isEpisodeStarted())

            var editorText = ""
            val dispatched = mutableListOf<String>()
            val ledger = AutonomousSequenceLedger()
            var proofSeq = 0

            val port = object : ControlPort {
                override val validatesAtNativeBoundary: Boolean = true
                override val allowsAutonomousDebugKeyboardProof: Boolean = true
                override fun session(): ControlSession = session
                override fun beginAutonomousKeyboardSequence(sequenceNonce: String, sessionId: String, epoch: Long, totalSteps: Int) =
                    ledger.begin(sequenceNonce, sessionId, epoch, totalSteps)
                override fun advanceAutonomousKeyboardStep(sequenceNonce: String, completedStepIndex: Int) =
                    ledger.advance(sequenceNonce, completedStepIndex)
                override fun endAutonomousKeyboardSequence(sequenceNonce: String) =
                    ledger.end(sequenceNonce)
                override suspend fun capture(): ControlFrame = frame(hangulNodes(), ed = editor(text = editorText))
                override suspend fun visualKeyboard(frame: ControlFrame): VisualTargetProof =
                    makeProof(id = "vis-ext-${++proofSeq}", displayGen = 5L, displayValid = { true }, session = session, at = nowMs)
                override suspend fun visualKeyboardSequenceFollowUp(frame: ControlFrame, onPostCheckRefusal: (JsonObject) -> Unit): CertifiedKeyboardFrame {
                    // Advance past 15s window AFTER Key 1 confirms to prove normal Key 2 is NOT blocked!
                    if (dispatched.size == 1) nowMs = 10_000L + 30_000L
                    return CertifiedKeyboardFrame(frame, visualKeyboard(frame))
                }
                override suspend fun perform(frame: ControlFrame, input: JsonObject, node: ControlNode?): ControlEffect {
                    val ctx = currentCoroutineContext()[AutonomousKeyboardDispatchContext]
                        ?: return ControlEffect(false, false, "visual_proof_invalid_or_expired")
                    var refused: String? = null
                    var submittedHere = false
                    val admitted = GestureDispatchGate.guardAndDispatch(
                        session = { session },
                        expectedEpoch = session.epoch,
                        active = { true },
                        boundaryRefusal = ctx.preTouchBoundaryRefusal,
                        policyRefusal = {
                            if (ctx.stepIndex == 0) {
                                // During Binder IPC on Key 1, clock advances to exact boundary under test.
                                nowMs = 10_000L + crossAtBinderToMs
                            }
                            null
                        },
                        onRefused = { refused = it },
                        onMarkDispatch = {},
                        onDispatch = { submittedHere = true },
                    )
                    if (!admitted) {
                        assertFalse(submittedHere)
                        return ControlEffect(false, false, checkNotNull(refused))
                    }
                    assertTrue(ledger.verifyAndConsumeDispatch(ctx))
                    dispatched += ctx.label
                    editorText = if (ctx.label == "Space") "$editorText " else HangulKeyComposer.append(editorText, ctx.label)
                    return ControlEffect(true, true, "gesture_completed")
                }
                override suspend fun apps(filter: String): JsonArray = buildJsonArray {}
            }

            val control = GenericControl(port, allowed = { true }, now = { nowMs })
            nowMs = 10_000L + 14_999L
            val obs = control.observe(includeImage = true, imageScope = "keyboard", keyboardSequenceLabels = seqLabels)
            val obsId = obs.data["observation_id"]!!.jsonPrimitive.content
            val visId = obs.data["visual"]!!.jsonObject["visual_id"]!!.jsonPrimitive.content
            val cert = control.certifiedKeyboardObservationDetailed(obsId, visId, session.epoch).certified!!
            val nodesByLabel = seqLabels.associateWith { lbl ->
                if (lbl == "Space") cert.frame.nodes.single { it.keyboardImageCandidate }
                else cert.frame.nodes.single { it.keyboardKey == lbl }
            }
            val proofSteps = sixLabels.map { lbl ->
                val n = nodesByLabel.getValue(lbl)
                val crop = KeyboardImageFallbackPolicy.crop(cert.proof, KeyboardImageFallbackPolicy.bounds(n.bounds)!!)!!
                AutonomousCertifiedKeyStep(lbl, n.id, n.keyboardImageCandidate, crop,
                    if (n.keyboardImageCandidate) "space_glyph" else "native_structural_and_live_surface")
            }
            val stepsJson = JsonArray(proofSteps.map { s ->
                buildJsonObject {
                    put("label", s.label); put("node_id", s.nodeId)
                    put("image_rect", JsonArray(listOf(s.crop.left, s.crop.top, s.crop.right, s.crop.bottom).map(::JsonPrimitive)))
                }
            })
            val res = control.visualKeySequenceAutonomous(
                buildJsonObject {
                    put("session_id", session.id); put("observation_id", obsId); put("visual_id", visId)
                    put("visual_target_confirmed", false); put("text", "가 나 "); put("reuse_key_map", false)
                    put("steps", stepsJson)
                },
                AutonomousKeyboardSequenceProof("nonce-ext-$crossAtBinderToMs", session.id, session.epoch, obsId, visId, proofSteps),
                recoveryBudget = sharedBudget,
                initialKeyInRecovery = sharedBudget.isEpisodeStarted(),
            )
            session.end()
            return Triple(res, sharedBudget, dispatched)
        }

        // 1. Exact 15_000ms at Key 1 Stage 2 -> ALLOWS Key 1, clears pendingKeyInRecovery for normal Key 2..6 even at 30_000ms, never resets shared budget!
        val (allowRes, allowBudget, allowDisp) = runExternalRecoveryFirstKey(15_000L)
        assertTrue("Exact 15_000ms on Key 1 + normal Key 2..6 must succeed: ${allowRes.data}", allowRes.success)
        assertEquals(sixLabels, allowDisp)
        assertEquals("Shared recovery budget must never be reset", 1, allowBudget.used)

        // 2. 14_999ms -> 15_001ms during Key 1 Binder check -> Stage 2 REFUSES, ZERO submissions, shared budget preserved!
        val (refuseRes, refuseBudget, refuseDisp) = runExternalRecoveryFirstKey(15_001L)
        assertFalse(refuseRes.success)
        assertEquals("keyboard_sequence_recovery_budget_exhausted", refuseRes.data["reason_code"]?.jsonPrimitive?.content)
        assertEquals("elapsed_budget", refuseRes.data["observation_reason_code"]?.jsonPrimitive?.content)
        assertEquals(false, refuseRes.data["action_attempted"]?.jsonPrimitive?.boolean)
        assertEquals(emptyList<String>(), refuseDisp)
        assertEquals("Shared recovery budget must never be reset", 1, refuseBudget.used)
    }

    @Test
    fun koreanLayoutSwitch_bothVisualAndRealReachableSemanticRoutes_enforcePreAndPostBinderGuards() = runBlocking {
        // Build genuine Latin physical keyboard rows + target switch keys verified by REAL
        // NativeKeyboardStructuralCertification.findUniqueKoreanLayoutSwitchCandidate (never fake fixtures!).
        fun latinPhysicalRows(): List<ControlNode> {
            val row1 = listOf("q", "w", "e", "r", "t", "y", "u", "i")
            val row2 = listOf("a", "s", "d", "f", "g", "h", "j", "k")
            val keys1 = row1.mapIndexed { i, label ->
                val left = 20 + i * 120
                ControlNode(
                    id = 201 + i, className = "android.view.ViewGroup", text = "", description = label,
                    resourceId = "", bounds = "$left 1600 ${left + 100} 1720", parent = 500,
                    enabled = true, keyboardKey = label, visualKeyCandidate = true, visualKeyChildCount = 1,
                    sourceWindowId = 20, sourcePackage = ime.packageName,
                )
            }
            val keys2 = row2.mapIndexed { i, label ->
                val left = 20 + i * 120
                ControlNode(
                    id = 221 + i, className = "android.view.ViewGroup", text = "", description = label,
                    resourceId = "", bounds = "$left 1750 ${left + 100} 1870", parent = 501,
                    enabled = true, keyboardKey = label, visualKeyCandidate = true, visualKeyChildCount = 1,
                    sourceWindowId = 20, sourcePackage = ime.packageName,
                )
            }
            return keys1 + keys2
        }

        val samsungVisualSwitchNode = ControlNode(
            id = 250, className = "android.view.ViewGroup", text = "", description = "한국어로 변경",
            resourceId = "", bounds = "50 2000 170 2120", parent = 502, clickable = false, enabled = true,
            keyboardKey = "한/영", visualKeyCandidate = true, visualKeyChildCount = 1,
            sourceWindowId = 20, sourcePackage = ime.packageName,
        )
        val semanticHanYeongNode = ControlNode(
            id = 251, className = "android.widget.Button", text = "한영", description = "",
            resourceId = "", bounds = "50 2000 170 2120", parent = 502, clickable = true, enabled = true,
            textEntryKey = true, keyboardKey = "한영", visualKeyCandidate = false, visualKeyChildCount = 0,
            sourceWindowId = 20, sourcePackage = ime.packageName,
        )
        val semanticMultiChildHanSlashYeongNode = ControlNode(
            id = 252, className = "android.view.ViewGroup", text = "한/영", description = "",
            resourceId = "", bounds = "50 2000 170 2120", parent = 502, clickable = true, enabled = true,
            textEntryKey = true, keyboardKey = "한/영", visualKeyCandidate = false, visualKeyChildCount = 2,
            sourceWindowId = 20, sourcePackage = ime.packageName,
        )

        // Verify ALL 3 routes are genuinely reachable through production findUniqueKoreanLayoutSwitchCandidate!
        val samsungFrame = frame(latinPhysicalRows() + samsungVisualSwitchNode, ed = editor(text = ""))
        val semanticHanYeongFrame = frame(latinPhysicalRows() + semanticHanYeongNode, ed = editor(text = ""))
        val semanticMultiChildFrame = frame(latinPhysicalRows() + semanticMultiChildHanSlashYeongNode, ed = editor(text = ""))
        assertEquals(KoreanLayoutSwitchRoute.SAMSUNG_VISUAL_KEY,
            NativeKeyboardStructuralCertification.findUniqueKoreanLayoutSwitchCandidate(samsungFrame)!!.route)
        assertEquals(KoreanLayoutSwitchRoute.SEMANTIC_KEY,
            NativeKeyboardStructuralCertification.findUniqueKoreanLayoutSwitchCandidate(semanticHanYeongFrame)!!.route)
        assertEquals(KoreanLayoutSwitchRoute.SEMANTIC_KEY,
            NativeKeyboardStructuralCertification.findUniqueKoreanLayoutSwitchCandidate(semanticMultiChildFrame)!!.route)

        data class RouteCase(val name: String, val route: KoreanLayoutSwitchRoute, val latinFrame: ControlFrame, val switchNode: ControlNode)
        val routes = listOf(
            RouteCase("samsung_visual", KoreanLayoutSwitchRoute.SAMSUNG_VISUAL_KEY, samsungFrame, samsungVisualSwitchNode),
            RouteCase("semantic_hanyeong", KoreanLayoutSwitchRoute.SEMANTIC_KEY, semanticHanYeongFrame, semanticHanYeongNode),
            RouteCase("semantic_multichild_han_slash_yeong", KoreanLayoutSwitchRoute.SEMANTIC_KEY, semanticMultiChildFrame, semanticMultiChildHanSlashYeongNode),
        )

        for (rc in routes) {
            for (scenario in listOf("exact_15000_allow", "binder_crosses_15001", "binder_crosses_120s_deadline", "binder_consent_revoked", "binder_session_ended", "binder_cancelled")) {
                ai.closepaw.security.ImageRevocationAuthority.grantConsent()
                val session = ControlSession().apply { assertTrue(start()) }
                var nowMs = 20_000L
                val budget = SharedQaRecoveryBudget(maxAttempts = 3, maxElapsedMs = 15_000L, clockMs = { nowMs })
                assertTrue(budget.tryClaim())
                nowMs = 20_000L + 14_999L
                var deadlineNow = false
                var continuationActive = true
                var switched = false
                var submissions = 0
                val ledger = AutonomousSequenceLedger()

                val port = object : ControlPort {
                    override val validatesAtNativeBoundary: Boolean = true
                    override val allowsAutonomousDebugKeyboardProof: Boolean = true
                    override fun session(): ControlSession = session
                    override fun beginAutonomousKeyboardSequence(sequenceNonce: String, sessionId: String, epoch: Long, totalSteps: Int) =
                        ledger.begin(sequenceNonce, sessionId, epoch, totalSteps)
                    override fun advanceAutonomousKeyboardStep(sequenceNonce: String, completedStepIndex: Int) =
                        ledger.advance(sequenceNonce, completedStepIndex)
                    override fun endAutonomousKeyboardSequence(sequenceNonce: String) =
                        ledger.end(sequenceNonce)
                    override suspend fun capture(): ControlFrame =
                        if (switched) frame(hangulNodes(), ed = editor(text = ""), fp = "fp-hangul-after-switch")
                        else rc.latinFrame
                    override suspend fun visualKeyboard(frame: ControlFrame): VisualTargetProof =
                        makeProof(id = "vis-sw-${rc.name}-$scenario", displayGen = 9L, displayValid = { true }, session = session, at = nowMs)
                    override suspend fun perform(frame: ControlFrame, input: JsonObject, node: ControlNode?): ControlEffect {
                        val boundary = GestureDispatchGate.resolveBoundaryRefusal(currentCoroutineContext())
                        assertNotNull("Boundary guard must be attached for ${rc.name}", boundary)
                        var refused: String? = null
                        val admitted = GestureDispatchGate.guardAndDispatch(
                            session = { session },
                            expectedEpoch = session.epoch,
                            active = { continuationActive },
                            boundaryRefusal = boundary,
                            policyRefusal = {
                                when (scenario) {
                                    "exact_15000_allow" -> nowMs = 20_000L + 15_000L
                                    "binder_crosses_15001" -> nowMs = 20_000L + 15_001L
                                    "binder_crosses_120s_deadline" -> deadlineNow = true
                                    "binder_consent_revoked" -> ai.closepaw.security.ImageRevocationAuthority.revokeConsent()
                                    "binder_session_ended" -> session.end()
                                    "binder_cancelled" -> continuationActive = false
                                }
                                null
                            },
                            onRefused = { refused = it },
                            onMarkDispatch = {},
                            onDispatch = {
                                submissions++
                                switched = true
                            },
                        )
                        if (!admitted) {
                            return ControlEffect(false, false, refused ?: "gesture_cancelled_before_dispatch")
                        }
                        if (rc.route == KoreanLayoutSwitchRoute.SAMSUNG_VISUAL_KEY) {
                            val ctx = currentCoroutineContext()[AutonomousKeyboardDispatchContext]!!
                            assertTrue(ledger.verifyAndConsumeDispatch(ctx))
                        }
                        return ControlEffect(true, true, "gesture_completed")
                    }
                    override suspend fun apps(filter: String): JsonArray = buildJsonArray {}
                }

                val control = GenericControl(port, allowed = { true }, now = { nowMs })
                val res = if (rc.route == KoreanLayoutSwitchRoute.SAMSUNG_VISUAL_KEY) {
                    val obs = control.observe(includeImage = true, imageScope = "keyboard", keyboardKeyExact = "한/영")
                    assertTrue(obs.success)
                    val obsId = obs.data["observation_id"]!!.jsonPrimitive.content
                    val visId = obs.data["visual"]!!.jsonObject["visual_id"]!!.jsonPrimitive.content
                    val cert = control.certifiedKeyboardObservationDetailed(obsId, visId, session.epoch).certified!!
                    val swNode = cert.frame.nodes.single { it.id == rc.switchNode.id }
                    val crop = NativeKeyboardStructuralCertification.verifyKoreanLayoutSwitch(cert.frame, cert.proof, swNode, nowMs = nowMs).crop!!
                    val proof = AutonomousKeyboardSequenceProof(
                        nonce = "sw-nonce-$scenario", sessionId = session.id, sessionEpoch = session.epoch,
                        observationId = obsId, visualId = visId,
                        steps = listOf(AutonomousCertifiedKeyStep("한/영", swNode.id, false, crop, "native_layout_switch_and_live_surface")),
                    )
                    control.visualKoreanLayoutSwitchAutonomous(
                        buildJsonObject {
                            put("session_id", session.id); put("observation_id", obsId); put("visual_id", visId)
                            put("visual_target_confirmed", false); put("node_id", swNode.id)
                        },
                        proof,
                        expectedEpoch = session.epoch,
                        recoveryBudget = budget,
                        deadlineExpired = { deadlineNow },
                        inRecovery = true,
                    )
                } else {
                    val obs = control.observe(keyboardKeyExact = rc.switchNode.keyboardKey)
                    assertTrue(obs.success)
                    val obsId = obs.data["observation_id"]!!.jsonPrimitive.content
                    control.semanticKoreanLayoutSwitchAutonomous(
                        buildJsonObject {
                            put("action", "key"); put("session_id", session.id)
                            put("observation_id", obsId); put("node_id", rc.switchNode.id)
                        },
                        expectedEpoch = session.epoch,
                        recoveryBudget = budget,
                        deadlineExpired = { deadlineNow },
                        inRecovery = true,
                    )
                }

                when (scenario) {
                    "exact_15000_allow" -> {
                        assertTrue("${rc.name} exact 15_000ms must succeed: ${res.data}", res.success)
                        assertEquals(1, submissions)
                    }
                    "binder_crosses_15001" -> {
                        assertFalse(res.success)
                        assertEquals("recovery_episode_elapsed_budget", res.data["reason_code"]?.jsonPrimitive?.content)
                        assertEquals(0, submissions)
                    }
                    "binder_crosses_120s_deadline" -> {
                        assertFalse(res.success)
                        assertEquals("six_key_sequence_deadline_exceeded", res.data["reason_code"]?.jsonPrimitive?.content)
                        assertEquals(0, submissions)
                    }
                    "binder_consent_revoked" -> {
                        assertFalse(res.success)
                        assertEquals("screen_share_revoked", res.data["reason_code"]?.jsonPrimitive?.content)
                        assertEquals(0, submissions)
                    }
                    "binder_session_ended" -> {
                        assertFalse(res.success)
                        assertEquals("control_session_changed_observe_again", res.data["reason_code"]?.jsonPrimitive?.content)
                        assertEquals(0, submissions)
                    }
                    "binder_cancelled" -> {
                        assertFalse(res.success)
                        assertEquals(0, submissions)
                    }
                }
                session.end()
                ai.closepaw.security.ImageRevocationAuthority.grantConsent()
            }
        }
    }

    @Test
    fun key4IsolatedScreenshotTimeoutAndThrottled_recoversOnlyKey4_enforcesFreshIdAndGenerationFloor_rejectsSecurityAndStale() = runBlocking {
        // 1. Policy allowlist check: ONLY display_isolated_screenshot_timeout and display_isolated_screenshot_throttled!
        assertTrue(DisplayObservationRecoveryPolicy.isRecoverableReadOnlyObservationRefusal("display_isolated_screenshot_timeout"))
        assertTrue(DisplayObservationRecoveryPolicy.isRecoverableReadOnlyObservationRefusal("display_isolated_screenshot_throttled"))
        assertTrue(DisplayObservationRecoveryPolicy.isRecoverablePreDispatchRefusal("display_isolated_screenshot_timeout"))
        assertTrue(DisplayObservationRecoveryPolicy.isRecoverablePreDispatchRefusal("display_isolated_screenshot_throttled"))
        for (denied in listOf(
            "display_isolated_screenshot_permission_denied",
            "display_isolated_screenshot_buffer_geometry_mismatch",
            "display_isolated_keyboard_window_timestamp_unverified",
            "display_isolated_sources_required",
            "display_pixel_verification_fragmented",
            "display_owned_pixels_unavailable",
            "display_surface_unverified",
            "secure_window",
            "screenshot_secure_window",
            "visual_revalidation_failed",
        )) {
            assertFalse("Must stay non-recoverable: $denied",
                DisplayObservationRecoveryPolicy.isRecoverableReadOnlyObservationRefusal(denied))
            assertFalse("Must stay non-recoverable pre-dispatch: $denied",
                DisplayObservationRecoveryPolicy.isRecoverablePreDispatchRefusal(denied))
        }

        val seqLabels = listOf("ㄱ", "ㅏ", "ㄴ", "Space")
        val sixLabels = listOf("ㄱ", "ㅏ", "Space", "ㄴ", "ㅏ", "Space")

        suspend fun runKey4IsolatedCase(mode: String): Triple<OperationResult, SharedQaRecoveryBudget, List<String>> {
            ai.closepaw.security.ImageRevocationAuthority.grantConsent()
            val session = ControlSession().apply { assertTrue(start()) }
            var nowMs = 30_000L
            val budget = SharedQaRecoveryBudget(maxAttempts = 3, maxElapsedMs = 15_000L, clockMs = { nowMs })
            var editorText = ""
            val dispatched = mutableListOf<String>()
            val ledger = AutonomousSequenceLedger()
            var proofSeq = 0
            var lastIssuedProofId = ""
            var key4FollowUpCount = 0
            var key4NativeCount = 0
            var failedStartGen: Long? = null

            var visualFailure = ""

            val port = object : ControlPort {
                override val validatesAtNativeBoundary: Boolean = true
                override val allowsAutonomousDebugKeyboardProof: Boolean = true
                override fun session(): ControlSession = session
                override fun visualFailure(): String = visualFailure
                override fun lastFailedDisplayCaptureGeneration(): Long? = failedStartGen
                override fun beginAutonomousKeyboardSequence(sequenceNonce: String, sessionId: String, epoch: Long, totalSteps: Int) =
                    ledger.begin(sequenceNonce, sessionId, epoch, totalSteps)
                override fun advanceAutonomousKeyboardStep(sequenceNonce: String, completedStepIndex: Int) =
                    ledger.advance(sequenceNonce, completedStepIndex)
                override fun endAutonomousKeyboardSequence(sequenceNonce: String) =
                    ledger.end(sequenceNonce)
                override suspend fun capture(): ControlFrame = frame(hangulNodes(), ed = editor(text = editorText))
                override suspend fun visualKeyboard(frame: ControlFrame): VisualTargetProof {
                    val id = "vis-iso-${++proofSeq}"
                    lastIssuedProofId = id
                    return makeProof(id = id, displayGen = 10L, displayValid = { true }, session = session, at = nowMs)
                }
                override suspend fun visualKeyboardSequenceFollowUp(frame: ControlFrame, onPostCheckRefusal: (JsonObject) -> Unit): CertifiedKeyboardFrame? {
                    if (dispatched.size == 3) {
                        key4FollowUpCount++
                        when (mode) {
                            "follow_up_timeout_recover" -> if (key4FollowUpCount == 1) {
                                visualFailure = "display_isolated_screenshot_timeout"
                                return null
                            }
                            "follow_up_throttled_recover" -> if (key4FollowUpCount == 1) {
                                visualFailure = "display_isolated_screenshot_throttled"
                                return null
                            }
                            "follow_up_timeout_exhaust_budget" -> {
                                visualFailure = "display_isolated_screenshot_timeout"
                                return null
                            }
                            "follow_up_timeout_reused_id_rejected" -> {
                                if (key4FollowUpCount == 1) {
                                    visualFailure = "display_isolated_screenshot_timeout"
                                    return null
                                }
                                // Maliciously reuse key 3's proof ID!
                                return CertifiedKeyboardFrame(frame, makeProof(
                                    id = lastIssuedProofId, displayGen = 10L, displayValid = { true }, session = session, at = nowMs,
                                ))
                            }
                            "invalidation_then_timeout_then_same_gen_new_id_rejected" -> {
                                if (key4FollowUpCount == 1) {
                                    failedStartGen = 10L
                                    visualFailure = "display_window_changed_during_capture"
                                    return null
                                }
                                if (key4FollowUpCount == 2) {
                                    visualFailure = "display_isolated_screenshot_timeout"
                                    return null
                                }
                                // New proof ID but SAME generation 10L after display invalidation floor 10L -> MUST REJECT!
                                return CertifiedKeyboardFrame(frame, makeProof(
                                    id = "vis-forged-same-gen-${++proofSeq}", displayGen = 10L, displayValid = { true }, session = session, at = nowMs,
                                ))
                            }
                            "permission_denied_never_recovered" -> {
                                visualFailure = "display_isolated_screenshot_permission_denied"
                                return null
                            }
                        }
                    }
                    val p = makeProof(id = "vis-iso-${++proofSeq}", displayGen = 10L, displayValid = { true }, session = session, at = nowMs)
                    lastIssuedProofId = p.id
                    return CertifiedKeyboardFrame(frame, p)
                }
                override suspend fun perform(frame: ControlFrame, input: JsonObject, node: ControlNode?): ControlEffect {
                    val ctx = currentCoroutineContext()[AutonomousKeyboardDispatchContext]
                        ?: return ControlEffect(false, false, "visual_proof_invalid_or_expired")
                    if (ctx.stepIndex == 3) {
                        key4NativeCount++
                        if (mode == "native_timeout_recover" && key4NativeCount == 1) {
                            return ControlEffect(false, false, "display_isolated_screenshot_timeout")
                        }
                        if (mode == "native_throttled_recover" && key4NativeCount == 1) {
                            return ControlEffect(false, false, "display_isolated_screenshot_throttled")
                        }
                    }
                    assertTrue(ledger.verifyAndConsumeDispatch(ctx))
                    dispatched += ctx.label
                    editorText = if (ctx.label == "Space") "$editorText " else HangulKeyComposer.append(editorText, ctx.label)
                    return ControlEffect(true, true, "gesture_completed")
                }
                override suspend fun apps(filter: String): JsonArray = buildJsonArray {}
            }

            val control = GenericControl(port, allowed = { true }, now = { nowMs })
            val obs = control.observe(includeImage = true, imageScope = "keyboard", keyboardSequenceLabels = seqLabels)
            val obsId = obs.data["observation_id"]!!.jsonPrimitive.content
            val visId = obs.data["visual"]!!.jsonObject["visual_id"]!!.jsonPrimitive.content
            val cert = control.certifiedKeyboardObservationDetailed(obsId, visId, session.epoch).certified!!
            val nodesByLabel = seqLabels.associateWith { lbl ->
                if (lbl == "Space") cert.frame.nodes.single { it.keyboardImageCandidate }
                else cert.frame.nodes.single { it.keyboardKey == lbl }
            }
            val proofSteps = sixLabels.map { lbl ->
                val n = nodesByLabel.getValue(lbl)
                val crop = KeyboardImageFallbackPolicy.crop(cert.proof, KeyboardImageFallbackPolicy.bounds(n.bounds)!!)!!
                AutonomousCertifiedKeyStep(lbl, n.id, n.keyboardImageCandidate, crop,
                    if (n.keyboardImageCandidate) "space_glyph" else "native_structural_and_live_surface")
            }
            val stepsJson = JsonArray(proofSteps.map { s ->
                buildJsonObject {
                    put("label", s.label); put("node_id", s.nodeId)
                    put("image_rect", JsonArray(listOf(s.crop.left, s.crop.top, s.crop.right, s.crop.bottom).map(::JsonPrimitive)))
                }
            })
            val res = control.visualKeySequenceAutonomous(
                buildJsonObject {
                    put("session_id", session.id); put("observation_id", obsId); put("visual_id", visId)
                    put("visual_target_confirmed", false); put("text", "가 나 "); put("reuse_key_map", false)
                    put("steps", stepsJson)
                },
                AutonomousKeyboardSequenceProof("nonce-iso-$mode", session.id, session.epoch, obsId, visId, proofSteps),
                recoveryBudget = budget,
            )
            session.end()
            return Triple(res, budget, dispatched)
        }

        // 2. Follow-up & native recovery for BOTH timeout and throttled -> recovers ONLY key 4, ZERO prefix replay!
        for (m in listOf("follow_up_timeout_recover", "follow_up_throttled_recover", "native_timeout_recover", "native_throttled_recover")) {
            val (res, budget, disp) = runKey4IsolatedCase(m)
            assertTrue("$m must recover only key 4 and succeed: ${res.data}", res.success)
            assertEquals("Must dispatch exact 6 keys with ZERO replay of keys 1..3 ($m)", sixLabels, disp)
            assertEquals(1, budget.used)
        }

        // 3. Budget exhaustion on key 4 -> stops at 3 claims, preserves exact reason, ZERO replay of keys 1..3!
        val (exhRes, exhBudget, exhDisp) = runKey4IsolatedCase("follow_up_timeout_exhaust_budget")
        assertFalse(exhRes.success)
        assertEquals("display_isolated_screenshot_timeout", exhRes.data["observation_reason_code"]?.jsonPrimitive?.content)
        assertEquals(3, exhBudget.used)
        assertEquals(listOf("ㄱ", "ㅏ", "Space"), exhDisp)

        // 4. Reusing key 3's proof ID after timeout -> REJECTED stale!
        val (reuseRes, _, reuseDisp) = runKey4IsolatedCase("follow_up_timeout_reused_id_rejected")
        assertFalse(reuseRes.success)
        assertEquals("keyboard_sequence_window_recheck_stale", reuseRes.data["reason_code"]?.jsonPrimitive?.content)
        assertEquals(listOf("ㄱ", "ㅏ", "Space"), reuseDisp)

        // 5. Display invalidation floor + subsequent timeout + NEW proof ID with SAME generation -> REJECTED!
        val (sameGenRes, _, sameGenDisp) = runKey4IsolatedCase("invalidation_then_timeout_then_same_gen_new_id_rejected")
        assertFalse(sameGenRes.success)
        assertEquals("keyboard_sequence_window_recheck_stale", sameGenRes.data["reason_code"]?.jsonPrimitive?.content)
        assertEquals(listOf("ㄱ", "ㅏ", "Space"), sameGenDisp)

        // 6. Security/permission refusal -> ZERO recovery claims!
        val (secRes, secBudget, secDisp) = runKey4IsolatedCase("permission_denied_never_recovered")
        assertFalse(secRes.success)
        assertEquals("display_isolated_screenshot_permission_denied", secRes.data["observation_reason_code"]?.jsonPrimitive?.content)
        assertEquals(0, secBudget.used)
        assertEquals(listOf("ㄱ", "ㅏ", "Space"), secDisp)
    }

    @Test
    fun perKeyRedactedEngineCheckpoint_tracksKey4DispatchBoundaryCrashAsUnknown_zeroSensitiveData_compositionMismatchNoReplay() = runBlocking {
        ai.closepaw.security.ImageRevocationAuthority.grantConsent()
        val seqLabels = listOf("ㄱ", "ㅏ", "ㄴ", "Space")
        val sixLabels = listOf("ㄱ", "ㅏ", "Space", "ㄴ", "ㅏ", "Space")

        // Case 1: Process crash / runtime fault mid-Key-4 dispatch -> durable checkpoint ALREADY records
        // DISPATCHED_UNCONFIRMED + outcome_unknown=true + last_confirmed_key=3 + pending_key_index=4!
        val session = ControlSession().apply { assertTrue(start()) }
        val checkpoints = mutableListOf<JsonObject>()
        var editorText = ""
        val dispatched = mutableListOf<String>()
        val ledger = AutonomousSequenceLedger()
        var proofSeq = 0

        val crashPort = object : ControlPort {
            override val validatesAtNativeBoundary: Boolean = true
            override val allowsAutonomousDebugKeyboardProof: Boolean = true
            override fun session(): ControlSession = session
            override fun beginAutonomousKeyboardSequence(sequenceNonce: String, sessionId: String, epoch: Long, totalSteps: Int) =
                ledger.begin(sequenceNonce, sessionId, epoch, totalSteps)
            override fun advanceAutonomousKeyboardStep(sequenceNonce: String, completedStepIndex: Int) =
                ledger.advance(sequenceNonce, completedStepIndex)
            override fun endAutonomousKeyboardSequence(sequenceNonce: String) =
                ledger.end(sequenceNonce)
            override suspend fun capture(): ControlFrame = frame(hangulNodes(), ed = editor(text = editorText))
            override suspend fun visualKeyboard(frame: ControlFrame): VisualTargetProof =
                makeProof(id = "SECRET-PROOF-ID-${++proofSeq}", displayGen = 20L + proofSeq, displayValid = { true }, session = session)
            override suspend fun visualKeyboardSequenceFollowUp(frame: ControlFrame, onPostCheckRefusal: (JsonObject) -> Unit): CertifiedKeyboardFrame =
                CertifiedKeyboardFrame(frame, visualKeyboard(frame))
            override suspend fun perform(frame: ControlFrame, input: JsonObject, node: ControlNode?): ControlEffect {
                val ctx = currentCoroutineContext()[AutonomousKeyboardDispatchContext]!!
                if (ctx.stepIndex == 3) {
                    throw IllegalStateException("simulated_process_death_during_key4_dispatch")
                }
                assertTrue(ledger.verifyAndConsumeDispatch(ctx))
                dispatched += ctx.label
                editorText = if (ctx.label == "Space") "$editorText " else HangulKeyComposer.append(editorText, ctx.label)
                return ControlEffect(true, true, "gesture_completed")
            }
            override suspend fun apps(filter: String): JsonArray = buildJsonArray {}
        }

        val control = GenericControl(crashPort, allowed = { true })
        val obs = control.observe(includeImage = true, imageScope = "keyboard", keyboardSequenceLabels = seqLabels)
        val obsId = obs.data["observation_id"]!!.jsonPrimitive.content
        val visId = obs.data["visual"]!!.jsonObject["visual_id"]!!.jsonPrimitive.content
        val cert = control.certifiedKeyboardObservationDetailed(obsId, visId, session.epoch).certified!!
        val nodesByLabel = seqLabels.associateWith { lbl ->
            if (lbl == "Space") cert.frame.nodes.single { it.keyboardImageCandidate }
            else cert.frame.nodes.single { it.keyboardKey == lbl }
        }
        val proofSteps = sixLabels.map { lbl ->
            val n = nodesByLabel.getValue(lbl)
            val crop = KeyboardImageFallbackPolicy.crop(cert.proof, KeyboardImageFallbackPolicy.bounds(n.bounds)!!)!!
            AutonomousCertifiedKeyStep(lbl, n.id, n.keyboardImageCandidate, crop,
                if (n.keyboardImageCandidate) "space_glyph" else "native_structural_and_live_surface")
        }
        val stepsJson = JsonArray(proofSteps.map { s ->
            buildJsonObject {
                put("label", s.label); put("node_id", s.nodeId)
                put("image_rect", JsonArray(listOf(s.crop.left, s.crop.top, s.crop.right, s.crop.bottom).map(::JsonPrimitive)))
            }
        })
        var crashed = false
        try {
            control.visualKeySequenceAutonomous(
                buildJsonObject {
                    put("session_id", session.id); put("observation_id", obsId); put("visual_id", visId)
                    put("visual_target_confirmed", false); put("text", "가 나 "); put("reuse_key_map", false)
                    put("steps", stepsJson)
                },
                AutonomousKeyboardSequenceProof("nonce-crash-k4", session.id, session.epoch, obsId, visId, proofSteps),
                onKeyCheckpoint = { checkpoints += it; true },
            )
        } catch (_: IllegalStateException) {
            crashed = true
        }
        assertTrue(crashed)
        assertEquals(listOf("ㄱ", "ㅏ", "Space"), dispatched)
        assertTrue("Expected per-key checkpoints before crash", checkpoints.size >= 7)
        val lastBeforeCrash = checkpoints.last()
        assertEquals("pre_dispatch_boundary", lastBeforeCrash["event"]?.jsonPrimitive?.content)
        assertEquals(3, lastBeforeCrash["last_confirmed_key"]?.jsonPrimitive?.int)
        assertEquals(4, lastBeforeCrash["pending_key_index"]?.jsonPrimitive?.int)
        assertEquals("dispatched_unconfirmed", lastBeforeCrash["pending_step_state"]?.jsonPrimitive?.content)
        assertEquals(true, lastBeforeCrash["outcome_unknown"]?.jsonPrimitive?.boolean)
        assertEquals(true, lastBeforeCrash["proof_fresh"]?.jsonPrimitive?.boolean)
        assertEquals(true, lastBeforeCrash["proof_new_id"]?.jsonPrimitive?.boolean)
        assertNotNull(lastBeforeCrash["proof_generation_delta"]?.jsonPrimitive?.longOrNull)
        assertNotNull(lastBeforeCrash["stage_timings_ms"]?.jsonObject?.get("sequence_elapsed_ms"))
        // Verify ZERO raw proof IDs or screen text leak into any checkpoint!
        val allSerialized = checkpoints.joinToString("\n") { it.toString() }
        assertFalse(allSerialized.contains("SECRET-PROOF-ID"))
        assertFalse(allSerialized.contains("가 "))
        session.end()

        // Case 2: Composition/caret mismatch on Key 4 -> UNKNOWN, ZERO replay!
        val session2 = ControlSession().apply { assertTrue(start()) }
        var editorText2 = ""
        val dispatched2 = mutableListOf<String>()
        val ledger2 = AutonomousSequenceLedger()
        val mismatchPort = object : ControlPort {
            override val validatesAtNativeBoundary: Boolean = true
            override val allowsAutonomousDebugKeyboardProof: Boolean = true
            override fun session(): ControlSession = session2
            override fun beginAutonomousKeyboardSequence(sequenceNonce: String, sessionId: String, epoch: Long, totalSteps: Int) =
                ledger2.begin(sequenceNonce, sessionId, epoch, totalSteps)
            override fun advanceAutonomousKeyboardStep(sequenceNonce: String, completedStepIndex: Int) =
                ledger2.advance(sequenceNonce, completedStepIndex)
            override fun endAutonomousKeyboardSequence(sequenceNonce: String) =
                ledger2.end(sequenceNonce)
            override suspend fun capture(): ControlFrame =
                if (dispatched2.size == 4) frame(hangulNodes(), ed = editor(text = "가 ㄴ", selStart = 1, selEnd = 1)) // caret mismatch!
                else frame(hangulNodes(), ed = editor(text = editorText2))
            override suspend fun visualKeyboard(frame: ControlFrame): VisualTargetProof =
                makeProof(id = "vis-mm-${System.nanoTime()}", displayGen = 30L, displayValid = { true }, session = session2)
            override suspend fun visualKeyboardSequenceFollowUp(frame: ControlFrame, onPostCheckRefusal: (JsonObject) -> Unit): CertifiedKeyboardFrame =
                CertifiedKeyboardFrame(frame, visualKeyboard(frame))
            override suspend fun perform(frame: ControlFrame, input: JsonObject, node: ControlNode?): ControlEffect {
                val ctx = currentCoroutineContext()[AutonomousKeyboardDispatchContext]!!
                assertTrue(ledger2.verifyAndConsumeDispatch(ctx))
                dispatched2 += ctx.label
                editorText2 = if (ctx.label == "Space") "$editorText2 " else HangulKeyComposer.append(editorText2, ctx.label)
                return ControlEffect(true, true, "gesture_completed")
            }
            override suspend fun apps(filter: String): JsonArray = buildJsonArray {}
        }
        val control2 = GenericControl(mismatchPort, allowed = { true })
        val obs2 = control2.observe(includeImage = true, imageScope = "keyboard", keyboardSequenceLabels = seqLabels)
        val obsId2 = obs2.data["observation_id"]!!.jsonPrimitive.content
        val visId2 = obs2.data["visual"]!!.jsonObject["visual_id"]!!.jsonPrimitive.content
        val mmRes = control2.visualKeySequenceAutonomous(
            buildJsonObject {
                put("session_id", session2.id); put("observation_id", obsId2); put("visual_id", visId2)
                put("visual_target_confirmed", false); put("text", "가 나 "); put("reuse_key_map", false)
                put("steps", stepsJson)
            },
            AutonomousKeyboardSequenceProof("nonce-mm-k4", session2.id, session2.epoch, obsId2, visId2, proofSteps),
        )
        assertFalse(mmRes.success)
        assertEquals(true, mmRes.data["outcome_unknown"]?.jsonPrimitive?.boolean)
        assertEquals("Must NOT replay key 4 after composition/caret mismatch", listOf("ㄱ", "ㅏ", "Space", "ㄴ"), dispatched2)
        session2.end()
    }

    @Test
    fun r2_recoveredLayoutSwitchConfirmedAt14900_normalKey1At15100Allowed_andNewRecoveryClaimDenied() = runBlocking {
        ai.closepaw.security.ImageRevocationAuthority.grantConsent()
        val seqLabels = listOf("ㄱ", "ㅏ", "ㄴ", "Space")
        val sixLabels = listOf("ㄱ", "ㅏ", "Space", "ㄴ", "ㅏ", "Space")

        suspend fun runPostSwitchKey1(triggerKey1Recovery: Boolean): Triple<OperationResult, SharedQaRecoveryBudget, List<String>> {
            val session = ControlSession().apply { assertTrue(start()) }
            var nowMs = 10_000L
            val sharedBudget = SharedQaRecoveryBudget(maxAttempts = 3, maxElapsedMs = 15_000L, clockMs = { nowMs })
            // Layout switch previously claimed recovery at t=10_000 and CONFIRMED at t=24_900 (+14_900ms).
            assertTrue(sharedBudget.tryClaim())
            assertEquals(1, sharedBudget.used)
            nowMs = 10_000L + 15_100L // Now +15_100ms when normal Key 1 runs!

            var editorText = ""
            val dispatched = mutableListOf<String>()
            val ledger = AutonomousSequenceLedger()
            var proofSeq = 0
            var key1NativeRefusals = 0

            val port = object : ControlPort {
                override val validatesAtNativeBoundary: Boolean = true
                override val allowsAutonomousDebugKeyboardProof: Boolean = true
                override fun session(): ControlSession = session
                override fun beginAutonomousKeyboardSequence(sequenceNonce: String, sessionId: String, epoch: Long, totalSteps: Int) =
                    ledger.begin(sequenceNonce, sessionId, epoch, totalSteps)
                override fun advanceAutonomousKeyboardStep(sequenceNonce: String, completedStepIndex: Int) =
                    ledger.advance(sequenceNonce, completedStepIndex)
                override fun endAutonomousKeyboardSequence(sequenceNonce: String) =
                    ledger.end(sequenceNonce)
                override suspend fun capture(): ControlFrame = frame(hangulNodes(), ed = editor(text = editorText))
                override suspend fun visualKeyboard(frame: ControlFrame): VisualTargetProof =
                    makeProof(id = "vis-r2a-${++proofSeq}", displayGen = 5L, displayValid = { true }, session = session, at = nowMs)
                override suspend fun visualKeyboardSequenceFollowUp(frame: ControlFrame, onPostCheckRefusal: (JsonObject) -> Unit): CertifiedKeyboardFrame =
                    CertifiedKeyboardFrame(frame, visualKeyboard(frame))
                override suspend fun perform(frame: ControlFrame, input: JsonObject, node: ControlNode?): ControlEffect {
                    val ctx = currentCoroutineContext()[AutonomousKeyboardDispatchContext]!!
                    val boundary = GestureDispatchGate.resolveBoundaryRefusal(currentCoroutineContext())
                    var refused: String? = null
                    val admitted = GestureDispatchGate.guardAndDispatch(
                        session = { session },
                        expectedEpoch = session.epoch,
                        active = { true },
                        boundaryRefusal = boundary,
                        policyRefusal = { null },
                        onRefused = { refused = it },
                        onMarkDispatch = {},
                        onDispatch = {},
                    )
                    if (!admitted) return ControlEffect(false, false, checkNotNull(refused))
                    if (triggerKey1Recovery && ctx.stepIndex == 0 && key1NativeRefusals++ == 0) {
                        return ControlEffect(false, false, "display_isolated_screenshot_timeout")
                    }
                    assertTrue(ledger.verifyAndConsumeDispatch(ctx))
                    dispatched += ctx.label
                    editorText = if (ctx.label == "Space") "$editorText " else HangulKeyComposer.append(editorText, ctx.label)
                    return ControlEffect(true, true, "gesture_completed")
                }
                override suspend fun apps(filter: String): JsonArray = buildJsonArray {}
            }

            val control = GenericControl(port, allowed = { true }, now = { nowMs })
            val obs = control.observe(includeImage = true, imageScope = "keyboard", keyboardSequenceLabels = seqLabels)
            val obsId = obs.data["observation_id"]!!.jsonPrimitive.content
            val visId = obs.data["visual"]!!.jsonObject["visual_id"]!!.jsonPrimitive.content
            val cert = control.certifiedKeyboardObservationDetailed(obsId, visId, session.epoch).certified!!
            val nodesByLabel = seqLabels.associateWith { lbl ->
                if (lbl == "Space") cert.frame.nodes.single { it.keyboardImageCandidate }
                else cert.frame.nodes.single { it.keyboardKey == lbl }
            }
            val proofSteps = sixLabels.map { lbl ->
                val n = nodesByLabel.getValue(lbl)
                val crop = KeyboardImageFallbackPolicy.crop(cert.proof, KeyboardImageFallbackPolicy.bounds(n.bounds)!!)!!
                AutonomousCertifiedKeyStep(lbl, n.id, n.keyboardImageCandidate, crop,
                    if (n.keyboardImageCandidate) "space_glyph" else "native_structural_and_live_surface")
            }
            val stepsJson = JsonArray(proofSteps.map { s ->
                buildJsonObject {
                    put("label", s.label); put("node_id", s.nodeId)
                    put("image_rect", JsonArray(listOf(s.crop.left, s.crop.top, s.crop.right, s.crop.bottom).map(::JsonPrimitive)))
                }
            })
            val res = control.visualKeySequenceAutonomous(
                buildJsonObject {
                    put("session_id", session.id); put("observation_id", obsId); put("visual_id", visId)
                    put("visual_target_confirmed", false); put("text", "가 나 "); put("reuse_key_map", false)
                    put("steps", stepsJson)
                },
                AutonomousKeyboardSequenceProof("nonce-r2a-$triggerKey1Recovery", session.id, session.epoch, obsId, visId, proofSteps),
                recoveryBudget = sharedBudget,
                // Layout switch already confirmed -> per-action flag cleared (false), cumulative budget NOT reset!
                initialKeyInRecovery = false,
            )
            session.end()
            return Triple(res, sharedBudget, dispatched)
        }

        // 1. Normal Key 1 at +15_100ms after confirmed recovered layout switch -> ALLOWED & completes all 6 keys!
        val (okRes, okBudget, okDisp) = runPostSwitchKey1(triggerKey1Recovery = false)
        assertTrue("Normal Key 1 after confirmed layout switch must NOT be blocked: ${okRes.data}", okRes.success)
        assertEquals(sixLabels, okDisp)
        assertEquals("Cumulative shared budget must stay used=1 (never reset)", 1, okBudget.used)

        // 2. If Key 1 DOES need a new recovery claim at +15_100ms -> cumulative 15s budget DENIES claim!
        val (denyRes, denyBudget, denyDisp) = runPostSwitchKey1(triggerKey1Recovery = true)
        assertFalse(denyRes.success)
        assertEquals("display_isolated_screenshot_timeout", denyRes.data["reason_code"]?.jsonPrimitive?.content)
        assertEquals("elapsed_budget",
            denyRes.data["last_inner_recovery_decision"]!!.jsonObject["rejection_reason"]?.jsonPrimitive?.content)
        assertEquals(emptyList<String>(), denyDisp)
        assertEquals("Cumulative shared budget must remain used=1", 1, denyBudget.used)
    }

    @Test
    fun r2_mandatoryPreDispatchCheckpointPersistenceFailure_failsClosedBeforeOsSubmission_key1AndKey4_andKnownSubmittedUnknown() = runBlocking {
        ai.closepaw.security.ImageRevocationAuthority.grantConsent()
        val seqLabels = listOf("ㄱ", "ㅏ", "ㄴ", "Space")
        val sixLabels = listOf("ㄱ", "ㅏ", "Space", "ㄴ", "ㅏ", "Space")
        val tempDir = java.nio.file.Files.createTempDirectory("closepaw-r2-checkpoint").toFile()

        try {
            suspend fun runRealDiskCheckpointCase(failPreDispatchAtKey: Int?, nativeSubmittedUnknownAtKey: Int? = null): Triple<OperationResult, List<String>, java.io.File> {
                val diskFile = java.io.File(tempDir, "checkpoint-${failPreDispatchAtKey}-${nativeSubmittedUnknownAtKey}.json")
                val session = ControlSession().apply { assertTrue(start()) }
                var editorText = ""
                val dispatched = mutableListOf<String>()
                val ledger = AutonomousSequenceLedger()
                var proofSeq = 0
                val emittedEvents = mutableListOf<JsonObject>()

                val port = object : ControlPort {
                    override val validatesAtNativeBoundary: Boolean = true
                    override val allowsAutonomousDebugKeyboardProof: Boolean = true
                    override fun session(): ControlSession = session
                    override fun beginAutonomousKeyboardSequence(sequenceNonce: String, sessionId: String, epoch: Long, totalSteps: Int) =
                        ledger.begin(sequenceNonce, sessionId, epoch, totalSteps)
                    override fun advanceAutonomousKeyboardStep(sequenceNonce: String, completedStepIndex: Int) =
                        ledger.advance(sequenceNonce, completedStepIndex)
                    override fun endAutonomousKeyboardSequence(sequenceNonce: String) =
                        ledger.end(sequenceNonce)
                    override suspend fun capture(): ControlFrame = frame(hangulNodes(), ed = editor(text = editorText))
                    override suspend fun visualKeyboard(frame: ControlFrame): VisualTargetProof =
                        makeProof(id = "vis-chk-${++proofSeq}", displayGen = 40L, displayValid = { true }, session = session)
                    override suspend fun visualKeyboardSequenceFollowUp(frame: ControlFrame, onPostCheckRefusal: (JsonObject) -> Unit): CertifiedKeyboardFrame =
                        CertifiedKeyboardFrame(frame, visualKeyboard(frame))
                    override suspend fun perform(frame: ControlFrame, input: JsonObject, node: ControlNode?): ControlEffect {
                        val ctx = currentCoroutineContext()[AutonomousKeyboardDispatchContext]!!
                        assertTrue(ledger.verifyAndConsumeDispatch(ctx))
                        dispatched += ctx.label
                        if (nativeSubmittedUnknownAtKey != null && ctx.stepIndex + 1 == nativeSubmittedUnknownAtKey) {
                            return ControlEffect(true, false, "gesture_unconfirmed")
                        }
                        editorText = if (ctx.label == "Space") "$editorText " else HangulKeyComposer.append(editorText, ctx.label)
                        return ControlEffect(true, true, "gesture_completed")
                    }
                    override suspend fun apps(filter: String): JsonArray = buildJsonArray {}
                }

                val control = GenericControl(port, allowed = { true })
                val obs = control.observe(includeImage = true, imageScope = "keyboard", keyboardSequenceLabels = seqLabels)
                val obsId = obs.data["observation_id"]!!.jsonPrimitive.content
                val visId = obs.data["visual"]!!.jsonObject["visual_id"]!!.jsonPrimitive.content
                val cert = control.certifiedKeyboardObservationDetailed(obsId, visId, session.epoch).certified!!
                val nodesByLabel = seqLabels.associateWith { lbl ->
                    if (lbl == "Space") cert.frame.nodes.single { it.keyboardImageCandidate }
                    else cert.frame.nodes.single { it.keyboardKey == lbl }
                }
                val proofSteps = sixLabels.map { lbl ->
                    val n = nodesByLabel.getValue(lbl)
                    val crop = KeyboardImageFallbackPolicy.crop(cert.proof, KeyboardImageFallbackPolicy.bounds(n.bounds)!!)!!
                    AutonomousCertifiedKeyStep(lbl, n.id, n.keyboardImageCandidate, crop,
                        if (n.keyboardImageCandidate) "space_glyph" else "native_structural_and_live_surface")
                }
                val stepsJson = JsonArray(proofSteps.map { s ->
                    buildJsonObject {
                        put("label", s.label); put("node_id", s.nodeId)
                        put("image_rect", JsonArray(listOf(s.crop.left, s.crop.top, s.crop.right, s.crop.bottom).map(::JsonPrimitive)))
                    }
                })
                val res = control.visualKeySequenceAutonomous(
                    buildJsonObject {
                        put("session_id", session.id); put("observation_id", obsId); put("visual_id", visId)
                        put("visual_target_confirmed", false); put("text", "가 나 "); put("reuse_key_map", false)
                        put("steps", stepsJson)
                    },
                    AutonomousKeyboardSequenceProof("nonce-disk-$failPreDispatchAtKey-$nativeSubmittedUnknownAtKey", session.id, session.epoch, obsId, visId, proofSteps),
                    onKeyCheckpoint = { snap ->
                        emittedEvents += snap
                        val event = snap["event"]?.jsonPrimitive?.contentOrNull
                        val keyIdx = snap["pending_key_index"]?.jsonPrimitive?.intOrNull
                        if (event == "pre_dispatch_boundary" && keyIdx == failPreDispatchAtKey) {
                            // Simulate real disk persistence failure before OS submission!
                            false
                        } else {
                            // Real disk write + readback verification
                            runCatching {
                                diskFile.writeText(snap.toString())
                                val parsed = Json.parseToJsonElement(diskFile.readText()).jsonObject
                                parsed["event"]?.jsonPrimitive?.contentOrNull == event
                            }.getOrDefault(false)
                        }
                    },
                )
                session.end()
                if (nativeSubmittedUnknownAtKey != null) {
                    val unknownEvt = emittedEvents.first { it["event"]?.jsonPrimitive?.contentOrNull == "dispatched_outcome_unknown" }
                    assertEquals(true, unknownEvt["known_submitted"]?.jsonPrimitive?.boolean)
                    assertEquals(true, unknownEvt["outcome_unknown"]?.jsonPrimitive?.boolean)
                    assertEquals(nativeSubmittedUnknownAtKey, unknownEvt["pending_key_index"]?.jsonPrimitive?.int)
                }
                return Triple(res, dispatched, diskFile)
            }

            // 1. Key 1 mandatory pre-dispatch disk write fails -> ZERO OS submissions!
            val (k1Res, k1Disp, _) = runRealDiskCheckpointCase(failPreDispatchAtKey = 1)
            assertFalse(k1Res.success)
            assertEquals("pre_dispatch_checkpoint_write_failed", k1Res.data["reason_code"]?.jsonPrimitive?.content)
            assertEquals(false, k1Res.data["action_attempted"]?.jsonPrimitive?.boolean)
            assertEquals(false, k1Res.data["outcome_unknown"]?.jsonPrimitive?.boolean)
            assertEquals("not_dispatched", k1Res.data["pending_step_state"]?.jsonPrimitive?.content)
            assertEquals(emptyList<String>(), k1Disp)

            // 2. Keys 1..3 durably persisted on disk; Key 4 mandatory pre-dispatch disk write fails -> ZERO Key 4 submission!
            val (k4Res, k4Disp, k4File) = runRealDiskCheckpointCase(failPreDispatchAtKey = 4)
            assertFalse(k4Res.success)
            assertEquals("pre_dispatch_checkpoint_write_failed", k4Res.data["reason_code"]?.jsonPrimitive?.content)
            assertEquals(3, k4Res.data["completed_keys"]?.jsonPrimitive?.int)
            assertEquals(false, k4Res.data["outcome_unknown"]?.jsonPrimitive?.boolean)
            assertEquals("not_dispatched", k4Res.data["pending_step_state"]?.jsonPrimitive?.content)
            assertEquals(4, k4Res.data["pending_key_index"]?.jsonPrimitive?.int)
            assertEquals("ZERO OS submission for Key 4 when durable pre-dispatch checkpoint fails", listOf("ㄱ", "ㅏ", "Space"), k4Disp)
            val diskAfterK4 = Json.parseToJsonElement(k4File.readText()).jsonObject
            assertEquals(3, diskAfterK4["last_confirmed_key"]?.jsonPrimitive?.int)
            assertEquals("not_dispatched", diskAfterK4["pending_step_state"]?.jsonPrimitive?.content)

            // 3. Key 4 native confirms submission (attempted=true) with unknown outcome -> known_submitted=true, ZERO replay!
            val (unkRes, unkDisp, _) = runRealDiskCheckpointCase(failPreDispatchAtKey = null, nativeSubmittedUnknownAtKey = 4)
            assertFalse(unkRes.success)
            assertEquals(true, unkRes.data["action_attempted"]?.jsonPrimitive?.boolean)
            assertEquals(true, unkRes.data["outcome_unknown"]?.jsonPrimitive?.boolean)
            assertEquals(listOf("ㄱ", "ㅏ", "Space", "ㄴ"), unkDisp)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun r3_keyboardProofTtl10000msInclusiveAtActionNative_delayedCheckpoint10000Allowed_10001RefusedNoRefresh() = runBlocking {
        ai.closepaw.security.ImageRevocationAuthority.grantConsent()
        val seqLabels = listOf("ㄱ", "ㅏ", "ㄴ", "Space")
        val sixLabels = listOf("ㄱ", "ㅏ", "Space", "ㄴ", "ㅏ", "Space")

        suspend fun runDelayedCheckpointCase(delayInsideKey1CheckpointMs: Long): Triple<OperationResult, List<String>, Int> {
            val session = ControlSession().apply { assertTrue(start()) }
            var nowMs = 50_000L
            var editorText = ""
            val dispatched = mutableListOf<String>()
            val ledger = AutonomousSequenceLedger()
            var proofSeq = 0
            var visualCaptures = 0

            val port = object : ControlPort {
                override val validatesAtNativeBoundary: Boolean = true
                override val allowsAutonomousDebugKeyboardProof: Boolean = true
                override fun session(): ControlSession = session
                override fun beginAutonomousKeyboardSequence(sequenceNonce: String, sessionId: String, epoch: Long, totalSteps: Int) =
                    ledger.begin(sequenceNonce, sessionId, epoch, totalSteps)
                override fun advanceAutonomousKeyboardStep(sequenceNonce: String, completedStepIndex: Int) =
                    ledger.advance(sequenceNonce, completedStepIndex)
                override fun endAutonomousKeyboardSequence(sequenceNonce: String) =
                    ledger.end(sequenceNonce)
                override suspend fun capture(): ControlFrame = frame(hangulNodes(), ed = editor(text = editorText))
                override suspend fun visualKeyboard(frame: ControlFrame): VisualTargetProof {
                    visualCaptures++
                    return makeProof(id = "vis-ttl-${++proofSeq}", displayGen = 70L, displayValid = { true }, session = session, at = nowMs)
                }
                override suspend fun visualKeyboardSequenceFollowUp(frame: ControlFrame, onPostCheckRefusal: (JsonObject) -> Unit): CertifiedKeyboardFrame =
                    CertifiedKeyboardFrame(frame, visualKeyboard(frame))
                override suspend fun perform(frame: ControlFrame, input: JsonObject, node: ControlNode?): ControlEffect {
                    val ctx = currentCoroutineContext()[AutonomousKeyboardDispatchContext]!!
                    assertTrue(ledger.verifyAndConsumeDispatch(ctx))
                    dispatched += ctx.label
                    editorText = if (ctx.label == "Space") "$editorText " else HangulKeyComposer.append(editorText, ctx.label)
                    return ControlEffect(true, true, "gesture_completed")
                }
                override suspend fun apps(filter: String): JsonArray = buildJsonArray {}
            }

            val control = GenericControl(port, allowed = { true }, now = { nowMs })
            val obs = control.observe(includeImage = true, imageScope = "keyboard", keyboardSequenceLabels = seqLabels)
            val obsId = obs.data["observation_id"]!!.jsonPrimitive.content
            val visId = obs.data["visual"]!!.jsonObject["visual_id"]!!.jsonPrimitive.content
            val cert = control.certifiedKeyboardObservationDetailed(obsId, visId, session.epoch).certified!!
            assertEquals(10_000L, VisualActionPolicy.maxProofAgeMs(cert.proof))
            assertEquals(10_000L, VisualActionPolicy.maxProofAgeMs(cert.proof.copy(scope = "app", image = cert.proof.image.copy(source = ai.closepaw.model.ScreenImageSource.MEDIA_PROJECTION))))
            assertEquals(60_000L, VisualActionPolicy.maxProofAgeMs(cert.proof.copy(scope = "app", image = cert.proof.image.copy(source = ai.closepaw.model.ScreenImageSource.ACCESSIBILITY_SCREENSHOT))))
            val nodesByLabel = seqLabels.associateWith { lbl ->
                if (lbl == "Space") cert.frame.nodes.single { it.keyboardImageCandidate }
                else cert.frame.nodes.single { it.keyboardKey == lbl }
            }
            val proofSteps = sixLabels.map { lbl ->
                val n = nodesByLabel.getValue(lbl)
                val crop = KeyboardImageFallbackPolicy.crop(cert.proof, KeyboardImageFallbackPolicy.bounds(n.bounds)!!)!!
                AutonomousCertifiedKeyStep(lbl, n.id, n.keyboardImageCandidate, crop,
                    if (n.keyboardImageCandidate) "space_glyph" else "native_structural_and_live_surface")
            }
            val stepsJson = JsonArray(proofSteps.map { s ->
                buildJsonObject {
                    put("label", s.label); put("node_id", s.nodeId)
                    put("image_rect", JsonArray(listOf(s.crop.left, s.crop.top, s.crop.right, s.crop.bottom).map(::JsonPrimitive)))
                }
            })
            val res = control.visualKeySequenceAutonomous(
                buildJsonObject {
                    put("session_id", session.id); put("observation_id", obsId); put("visual_id", visId)
                    put("visual_target_confirmed", false); put("text", "가 나 "); put("reuse_key_map", false)
                    put("steps", stepsJson)
                },
                AutonomousKeyboardSequenceProof("nonce-ttl-$delayInsideKey1CheckpointMs", session.id, session.epoch, obsId, visId, proofSteps),
                onKeyCheckpoint = { snap ->
                    if (snap["event"]?.jsonPrimitive?.contentOrNull == "pre_dispatch_boundary" &&
                        snap["pending_key_index"]?.jsonPrimitive?.intOrNull == 1) {
                        // Simulate synchronous durable checkpoint write stalling across keyboard proof TTL!
                        nowMs += delayInsideKey1CheckpointMs
                    }
                    true
                },
            )
            session.end()
            return Triple(res, dispatched, visualCaptures)
        }

        // 1. Exact 10_000ms inclusive boundary -> ALLOWED and completes cleanly!
        val (okRes, okDisp, _) = runDelayedCheckpointCase(delayInsideKey1CheckpointMs = 10_000L)
        assertTrue("10_000ms inclusive proof age must succeed: ${okRes.data}", okRes.success)
        assertEquals(sixLabels, okDisp)

        // 2. 10_001ms after synchronous checkpoint write -> REFUSED at actionNative, ZERO OS submission, ZERO silent proof refresh!
        val (expRes, expDisp, expCaptures) = runDelayedCheckpointCase(delayInsideKey1CheckpointMs = 10_001L)
        assertFalse(expRes.success)
        assertEquals("visual_proof_invalid_or_expired", expRes.data["reason_code"]?.jsonPrimitive?.content)
        assertEquals(false, expRes.data["action_attempted"]?.jsonPrimitive?.boolean)
        assertEquals(false, expRes.data["outcome_unknown"]?.jsonPrimitive?.boolean)
        assertEquals("ZERO OS submission when keyboard proof expires during sync checkpoint", emptyList<String>(), expDisp)
        assertEquals("ZERO silent proof refresh on expired proof", 1, expCaptures)
    }
}
