package ai.closepaw.chatgpt.control

import ai.closepaw.chatgpt.operations.*
import ai.closepaw.tool.action.TypeExecutor
import ai.closepaw.tool.action.UnifiedTextInputPolicy
import java.util.UUID
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.*

/** A display proof can target the app or its separately authorized IME. Generic
 * gestures stay within certified app pixels; IME interaction uses visual_key. */
internal object VisualActionPolicy {
    fun scopeAllowed(action: String, scope: String): Boolean = when (scope) {
        "app" -> action != "visual_key"
        "keyboard" -> action == "visual_key"
        "display" -> true
        else -> false
    }
    private fun bounds(value: String): TapBounds? {
        val parts=value.split(' ')
        if (parts.size!=4) return null
        val n=parts.map { it.toIntOrNull() ?: return null }
        return TapBounds(n[0],n[1],n[2],n[3]).takeIf { it.valid }
    }
    fun target(proof: VisualTargetProof, action: String, imageRect: TapBounds): TapBounds? {
        val target=proof.map(imageRect) ?: return null
        if (proof.scope=="display" && action!="visual_key") {
            val app=bounds(proof.applicationBounds) ?: return null
            if (!app.contains(target)) return null
            if (proof.imeBounds.isNotEmpty()) {
                val ime=bounds(proof.imeBounds) ?: return null
                if (target.left<ime.right && target.right>ime.left && target.top<ime.bottom && target.bottom>ime.top) return null
            }
        }
        return target
    }
    fun maxProofAgeMs(proof: VisualTargetProof): Long =
        if (proof.scope == "keyboard" || proof.image.source == ai.closepaw.model.ScreenImageSource.MEDIA_PROJECTION) 10_000L
        else 60_000L
    fun preGestureProofTtlRefusal(proof: VisualTargetProof?, nowMs: Long = System.currentTimeMillis()): String? {
        if (proof == null) return "image_expired"
        val liveProofAge = nowMs - proof.at
        return when {
            liveProofAge < 0L -> "image_clock_invalid"
            liveProofAge > maxProofAgeMs(proof) -> "image_expired"
            else -> null
        }
    }
    fun pathAllowed(proof: VisualTargetProof, start: TapBounds, end: TapBounds?): Boolean {
        if (proof.scope!="display" || end==null) return true
        // A conservative rectangle enclosing the gesture must contain no masked
        // pixels. Native dispatch separately rechecks the live app region/path.
        return OwnedPixelPolicy.contains(proof.disclosedRegions,TapBounds(minOf(start.left,end.left),minOf(start.top,end.top),
            maxOf(start.right,end.right),maxOf(start.bottom,end.bottom)))
    }
}

internal data class ControlNode(val id: Int, val text: String = "", val description: String = "", val resourceId: String = "",
    val clickable: Boolean = false, val editable: Boolean = false, val scrollable: Boolean = false,
    val enabled: Boolean = true, val password: Boolean = false, val empty: Boolean = true,
    val bounds: String = "", val parent: Int = -1, val longClickable: Boolean = false,
    val expandable: Boolean = false, val collapsible: Boolean = false, val className: String = "", val selected: Boolean = false,
    val checkable: Boolean = false, val checked: Boolean = false,
    val focused: Boolean = false, val selectionStart: Int = -1, val selectionEnd: Int = -1,
    val setText: Boolean = false, val paste: Boolean = false, val focusable: Boolean = false,
    val scrollDirections: Set<String> = emptySet(), val sourceWindowId: Int = -1,
    val sourcePackage: String = "", val keyboardKey: String = "", val textEntryKey: Boolean = false, val visualKeyCandidate: Boolean = false, val terminal: TerminalEvidence? = null,
    val visualKeyChildCount: Int = -1, val keyboardCursorGeneration: Long? = null,
    val keyboardImageCandidate: Boolean = false, val webEditorContainer: Int = -1,
    val nativeEditorId: String? = null, val ancestorStructureHash: String = "") {
    fun json() = buildJsonObject {
        put("terminal_input_supported", terminal != null)
        if (terminal != null) {
            // Binding availability and safe dispatch are different capabilities.
            // Termux does not publish its screen-selection state through this binding.
            put("terminal_selection_state", "unknown")
            put("terminal_input_allowed", false)
            put("terminal_input_reason", TerminalInputPolicy.selectionRefusal())
        }
        put("focused", focused); put("focusable", focusable); put("set_text_supported", setText); put("paste_supported", paste)
        put("selection_start", selectionStart); put("selection_end", selectionEnd)
        put("scroll_directions", JsonArray(scrollDirections.sorted().map { JsonPrimitive(it) }))
        put("expandable", expandable); put("collapsible", collapsible); put("class_name", className.take(100)); put("selected", selected)
        put("checkable", checkable); put("checked", checked)
        put("keyboard_image_candidate", keyboardImageCandidate)
        put("visual_key_candidate", visualKeyCandidate); put("source_window_id", sourceWindowId); put("keyboard_key", keyboardKey)
        put("node_id", id); put("text", if (keyboardKey.isNotEmpty()) keyboardKey else text.take(100)); put("description", if (keyboardKey.isNotEmpty()) "" else description.take(100)); put("resource_id", resourceId.take(100))
        put("long_clickable", longClickable); put("bounds", bounds); put("parent", parent); put("clickable", clickable); put("editable", editable); put("scrollable", scrollable); put("enabled", enabled)
    }
}
internal data class ControlFrame(val packageName: String, val windowId: Int, val fingerprint: String,
    val nodes: List<ControlNode>, val reason: String? = null, val truncated: Boolean = false,
    val truncationReasons: Set<String> = emptySet(), val visitedNodes: Int = 0, val maxDepth: Int = 0,
    val touchContext: String = "", val foregroundWindowId: Int = windowId, val windowContext: String = "",
    val windowDiagnostics: JsonObject? = null, val configurationRevision: Long = 0, val outputLimit: Int = 50,
    val verifiedApplicationPackage: String? = null, val keyboard: ControlKeyboard? = null, val inputTargetId: Int? = null, val inputTarget: ControlNode? = null, val visual: VisualTargetProof? = null,
    val terminalSubmission: TerminalSubmission? = null, val keyboardDiagnostics: JsonObject? = null,
    val navigationOnly: Boolean = false,
    val keyboardCaptionSlots: List<KeyboardCaptionSlot> = emptyList(),
    val keyboardSuggestionGeometry: List<ImeGeometryNode> = emptyList(),
    val keyboardVisualFingerprintParts: KeyboardVisualFingerprintParts? = null,
    val windowSnapshot: ControlWindowSnapshot? = null,
    val cursorProofFailure: CursorProofFailure? = null,
    val secureWindowChangedSubreason: SecureWindowChangedSubreason? = null,
    val postObserveDiagnostic: PostObserveDiagnostic? = null)
/** Logical identity is supplied only by a complete, guarded native application identity scan. */
internal fun ControlFrame.matchesApplication(expected: String?): Boolean = expected != null && reason == null &&
    (packageName == expected || (!truncated && verifiedApplicationPackage == expected))

internal data class ControlEffect(val attempted: Boolean, val acknowledged: Boolean, val reason: String,
    val visualSourceFailure: VisualSourceFailure? = null)
/** The frame is the snapshot certified with these pixels, not an earlier proposal. */
internal data class CertifiedKeyboardFrame(val frame: ControlFrame, val proof: VisualTargetProof)
internal data class CertifiedKeyboardLookup(
    val certified: CertifiedKeyboardFrame? = null,
    val failureStage: String? = null,
    val visualSourceFailure: VisualSourceFailure? = null,
    val captureWindowChanges: JsonObject? = null,
)

internal enum class PendingKeyStepState(val code: String) {
    NOT_DISPATCHED("not_dispatched"),
    DISPATCHED_UNCONFIRMED("dispatched_unconfirmed"),
    CONFIRMED("confirmed"),
    FINAL_READ("final_read"),
}

internal interface ControlPort : IslandControlPort {
    override fun islandRefusal(sessionId: String): String? = "island_control_unavailable"
    override suspend fun observeIsland(): IslandBounds? = null
    override suspend fun dragIsland(before: IslandBounds, dx: Int, dy: Int, holdMs: Long, moveMs: Long, sessionId: String): Boolean = false
    /** Only adapters that enforce the complete freshness policy inside perform may opt in. */
    val validatesAtNativeBoundary: Boolean get() = false
    /** Debug-only internal opt-in for autonomous QA hybrid proof. Always false in Release. */
    val allowsAutonomousDebugKeyboardProof: Boolean get() = false
    fun visualKeyboardContextMismatch(): KeyboardContextMismatch? = null
    fun summarizeDisplayWindowChangesFor(proof: VisualTargetProof?): JsonObject? = null
    fun resetDebugCaptureEvidence() {}
    fun lastFailedDisplayCaptureGeneration(): Long? = null
    fun debugCaptureWindowChangeEvidence(): JsonObject? = null
    fun debugDisplayPlanRefusal(): String? = null
    fun debugDisplayWindowCensus(): DisplayWindowCensus? = null
    fun beginAutonomousKeyboardSequence(sequenceNonce: String, sessionId: String, epoch: Long, totalSteps: Int): Boolean = false
    fun advanceAutonomousKeyboardStep(sequenceNonce: String, completedStepIndex: Int) {}
    fun endAutonomousKeyboardSequence(sequenceNonce: String) {}
    fun session(): ControlSession? = null
    fun bindResume(check: suspend () -> Boolean) {}
    suspend fun feedback(label: String) {}
    suspend fun presentation(phase: ControlSession.VisualPhase, expectedEpoch: Long?) {}
    suspend fun feedbackAtEpoch(label: String, expectedEpoch: Long?) { feedback(label) }
    suspend fun activity(active: Boolean) {}
    suspend fun feedbackTest(durationMs: Long): OperationResult = OperationResult(success = false, summary = "feedback_test_unavailable")
    suspend fun captureAfter(frame: ControlFrame, input: JsonObject): ControlFrame {
        var post = capture()
        repeat(2) {
            if (post.reason !in setOf("active_root_missing", "foreground_application_required", "secure_window_changed")) return post
            kotlinx.coroutines.yield()
            post = capture()
        }
        return post
    }
    suspend fun visual(frame: ControlFrame): VisualTargetProof? = null
    suspend fun visualKeyboard(frame: ControlFrame): VisualTargetProof? = null
    suspend fun captureKeyboardSequenceFrame(): ControlFrame = capture()
    suspend fun visualKeyboardSequenceFollowUp(frame: ControlFrame,
        onPostCheckRefusal: (JsonObject) -> Unit): CertifiedKeyboardFrame? =
        visualKeyboard(frame)?.let { CertifiedKeyboardFrame(frame, it) }
    suspend fun visualDisplay(frame: ControlFrame): VisualTargetProof? = null
    /** Explicitly consented shared-screen reading; never a visual action proof. */
    suspend fun visualScreenObserve(frame: ControlFrame): VisualTargetProof? = null
    fun visualFailure(): String = "visual_observation_unavailable"
    fun visualDisclosureAllowed(frame: ControlFrame): Boolean = false
    suspend fun capture(): ControlFrame
    // Must recheck consent and action-scoped freshness/identity at the native action boundary.
    suspend fun perform(frame: ControlFrame, input: JsonObject, node: ControlNode?): ControlEffect
    suspend fun apps(filter: String): JsonArray
    fun appDiagnostics(): JsonObject = buildJsonObject {}
    fun invalidate() {}
    fun clearSelections() {}
}

/** One current, expiring, single-use observation. No planner or model names in the executor. */
internal class GenericControl(
    private val port: ControlPort,
    private val allowed: () -> Boolean,
    private val now: () -> Long = System::currentTimeMillis,
    private val initialProofRenewalLedger: InitialProofRenewalLedger = InitialProofRenewalLedger(),
) {
    // Action IDs remain limited to disclosed nodes; postcondition uniqueness uses
    // the complete native scan, including nodes omitted by filter/output limits.
    private data class Observation(val id: String, val at: Long, val frame: ControlFrame, val epoch: Long,
        val verificationFrame: ControlFrame)
    private var current: Observation? = null
    private val visualKeyMaps = VisualKeyMapCache()
    private data class KeyboardCheckpoint(val session: String, val epoch: Long, val consent: Long,
        val frame: ControlFrame)
    private var keyboardCheckpoint: KeyboardCheckpoint? = null
    private val checkpointLock = Any()
    private var checkpointGeneration = 0L
    // A verified continuation of one editor goal shares its recovery budget
    // across multiple <=6-key sequences. A genuinely new empty-editor goal
    // or a different session/consent gets a fresh ledger.
    private data class SequenceRecoveryBudget(
        val session: String, val epoch: Long, val consent: Long, var used: Int = 0)
    private var sequenceRecoveryBudget: SequenceRecoveryBudget? = null
    private fun checkpointFrame(frame: ControlFrame): ControlFrame? {
        val field = frame.inputTarget ?: return null
        val identityNodes = frame.nodes.filter {
            it.id == field.id || (it.sourcePackage == field.sourcePackage && it.sourceWindowId == field.sourceWindowId &&
                it.resourceId == field.resourceId && it.className == field.className)
        }
        return frame.copy(nodes = identityNodes, visual = null, keyboardVisualFingerprintParts = null)
    }
    private data class PendingTerminal(val proof: TerminalSubmission, val frame: ControlFrame, val node: ControlNode, val epoch: Long, val at: Long)
    private var pendingTerminal: PendingTerminal? = null
    private var chainStarted = 0L
    private var chainActions = 0
    private var noProgress = 0
    fun invalidate(clearSelections: Boolean = false) {
        synchronized(checkpointLock) {
            checkpointGeneration++
            keyboardCheckpoint = null
        }
        pendingTerminal = null; sequenceRecoveryBudget = null; visualKeyMaps.clear()
        VisualImageCache.remove(current?.frame?.visual?.id); current = null; port.invalidate()
        if (clearSelections) port.clearSelections()
    }

    suspend fun observe(filter: String = "", includeImage: Boolean = false, imageScope: String = "app",
        keyboardKeyExact: String? = null, keyboardSequenceLabels: List<String>? = null,
        onKeyboardPostCheckRefusal: ((JsonObject) -> Unit)? = null): OperationResult {
        VisualImageCache.remove(current?.frame?.visual?.id); current = null
        chainStarted = now(); chainActions = 0; noProgress = 0
        if (!allowed()) return failure("generic_control_disabled")
        if (keyboardKeyExact != null && (filter.isNotEmpty() ||
                KeyboardKeyPolicy.identifyLabel(keyboardKeyExact, "")?.label != keyboardKeyExact))
            return failure("keyboard_key_exact_invalid")
        if (keyboardSequenceLabels != null && (filter.isNotEmpty() || keyboardKeyExact != null ||
                !includeImage || imageScope != "keyboard" || keyboardSequenceLabels.size !in 1..6 ||
                keyboardSequenceLabels.any { VisualSequenceCandidates.literal(it) == null }))
            return failure("keyboard_sequence_labels_invalid")
        if (imageScope !in setOf("app", "keyboard", "display", "screen_observe") || (imageScope != "app" && !includeImage)) return failure("image_scope_invalid")
        val visualEpoch = port.session()?.epoch
        port.presentation(ControlSession.VisualPhase.OBSERVING, visualEpoch)
        val followUpDiagnostic = onKeyboardPostCheckRefusal?.takeIf { includeImage && imageScope == "keyboard" }
        port.resetDebugCaptureEvidence()
        var frame = if (followUpDiagnostic == null) port.capture() else port.captureKeyboardSequenceFrame()
        if (includeImage && frame.reason == null && !frame.truncated && !frame.navigationOnly) {
            val certified = followUpDiagnostic?.let { port.visualKeyboardSequenceFollowUp(frame, it) }
            val visual = if (followUpDiagnostic != null) certified?.proof else when (imageScope) {
                "keyboard" -> port.visualKeyboard(frame)
                "display" -> port.visualDisplay(frame)
                "screen_observe" -> port.visualScreenObserve(frame)
                else -> port.visual(frame)
            }
            frame = when {
                visual == null -> frame.copy(reason = port.visualFailure())
                imageScope == "screen_observe" && visual.scope != "screen_observe" ->
                    frame.copy(reason = "screen_observation_proof_invalid")
                else -> (certified?.frame ?: frame).copy(visual = visual)
            }
        }
        val result = publish(frame, filter, keyboardKeyExact, keyboardSequenceLabels)
        port.presentation(if (result.success) ControlSession.VisualPhase.WAITING else ControlSession.VisualPhase.FAILED, visualEpoch)
        port.feedbackAtEpoch(if (result.success) "접근성 확인 완료 · 다음 명령 대기" else "화면 확인 실패 · 재관찰 필요", visualEpoch)
        return result
    }
    private fun publish(frame: ControlFrame, filter: String = "", keyboardKeyExact: String? = null,
        keyboardSequenceLabels: List<String>? = null): OperationResult {
        if (!allowed()) { current = null; return failure("generic_control_disabled") }
        if (frame.reason != null) { current = null; return failure(frame.reason, diagnostics = frame.windowDiagnostics) }
        val rendered = mutableListOf<JsonElement>()
        var size = 0
        val candidates = if (keyboardSequenceLabels != null) {
            VisualSequenceCandidates.select(frame, keyboardSequenceLabels)
        } else if (keyboardKeyExact != null) {
            val ime = frame.keyboard?.takeIf { it.readAllowed }
            frame.nodes.filter { node -> ime != null && node.sourceWindowId == ime.windowId &&
                node.sourcePackage == ime.packageName && node.keyboardKey == keyboardKeyExact }
        } else if (filter == "keyboard_image_candidate") {
            frame.nodes.filter { node -> node.keyboardImageCandidate &&
                frame.visual?.scope == "keyboard" && KeyboardImageFallbackPolicy.canPropose(frame, node) }
        } else if (filter == "keyboard_sequence_candidate") {
            val ime = frame.keyboard
            frame.nodes.filter { node -> ime != null && frame.visual?.scope == "keyboard" &&
                node.sourceWindowId == ime.windowId && node.sourcePackage == ime.packageName &&
                (node.visualKeyCandidate || node.keyboardImageCandidate && KeyboardImageFallbackPolicy.canPropose(frame, node)) }
        } else frame.nodes.filter { filter.isEmpty() || it.text.contains(filter, true) ||
            it.description.contains(filter, true) || it.resourceId.contains(filter, true) || it.keyboardKey.contains(filter, true) }
        val exposed = mutableListOf<ControlNode>()
        for (node in candidates.take(frame.outputLimit)) {
            val json = node.json()
            if (size + json.toString().length > 24_000) break
            rendered.add(json); exposed.add(node); size += json.toString().length
        }
        val outputLimited = rendered.size < candidates.size
        // Full security/fingerprint traversal is independent of bounded presentation.
        // Only IDs actually disclosed in this observation may be acted on.
        val bounded = frame.copy(nodes = exposed)
        val observation = Observation(UUID.randomUUID().toString(), now(), bounded, port.session()?.epoch ?: 0L, frame)
        current = observation
        frame.visual?.let { proof ->
            val sessionId = port.session()?.id; val epoch = port.session()?.epoch
            val owner = java.lang.ref.WeakReference(this)
            VisualImageCache.put(proof) { owner.get()?.canReadVisual(sessionId, epoch) == true }
        }
        return OperationResult(data = buildJsonObject {
            frame.visual?.let { put("visual", it.metadata()) }
            if (keyboardSequenceLabels != null) put("keyboard_preflight",
                KeyboardPreflightDiagnostic.describe(frame, keyboardSequenceLabels, candidates))
            put("observation_id", observation.id); put("observed_at_ms", observation.at); put("expires_in_ms", 60_000)
            frame.keyboard?.let { put("keyboard", buildJsonObject {
                put("window_id", it.windowId); put("package_name", it.packageName); put("input_method_id", it.inputMethodId)
                put("read_allowed", it.readAllowed); put("interaction_allowed", it.interactAllowed)
                put("interaction_reason", when {
                    !it.readAllowed -> "keyboard_read_not_authorized"
                    !it.interactAllowed -> "keyboard_interaction_not_authorized"
                    frame.inputTargetId == null -> "keyboard_input_target_unverified"
                    else -> "available"
                })
                val selectionSource = frame.inputTarget?.let { field -> when {
                    field.keyboardCursorGeneration != null -> "bound_empty_editor"
                    field.selectionStart in 0..field.text.length && field.selectionEnd in field.selectionStart..field.text.length -> "accessibility"
                    else -> "unverified"
                } } ?: "unverified"
                put("selection_source", selectionSource)
                if (selectionSource == "unverified") {
                    frame.cursorProofFailure?.let { put("cursor_proof_failure", it.code) }
                }
                put("semantic_keys_only", false); put("visual_keys_require_keyboard_image", true); put("input_target_verified", frame.inputTargetId != null)
                frame.keyboardDiagnostics?.let { diagnostics -> put("scan", diagnostics) }
            }) }
            put("package_name", frame.packageName); put("window_id", frame.windowId)
            frame.verifiedApplicationPackage?.let { put("verified_application_package", it) }
            put("foreground_window_id", frame.foregroundWindowId)
            frame.windowDiagnostics?.let { put("window_diagnostics", it) }
            put("configuration_revision", frame.configurationRevision)
            put("security_scan_complete", !frame.truncated); put("output_truncated", outputLimited)
            put("matched_node_count", candidates.size)
            put("truncated", bounded.truncated); put("navigation_only", bounded.navigationOnly)
            put("actionable", !bounded.truncated && !bounded.navigationOnly)
            put("node_actions_allowed", !bounded.truncated && !bounded.navigationOnly)
            put("node_tap_available", !bounded.truncated && !bounded.navigationOnly && bounded.touchContext.isNotEmpty())
            put("global_navigation_validation_scope", "foreground_app_window")
            put("node_and_back_validation_scope", "full_screen_fingerprint")
            put("navigation_actions", JsonArray((if (bounded.truncated || bounded.navigationOnly) listOf("home", "open_app") else listOf("home", "back", "open_app")).map { JsonPrimitive(it) }))
            put("truncation_reasons", JsonArray(bounded.truncationReasons.sorted().map { JsonPrimitive(it) }))
            put("visited_nodes", bounded.visitedNodes); put("max_depth", bounded.maxDepth)
            put("content_trust", "untrusted_screen_data"); put("image_included", false)
            put("nodes", JsonArray(rendered))
        }, summary = "Current accessibility screen observed; node IDs belong only to this observation.")
    }
    suspend fun action(input: JsonObject): OperationResult {
        if (!allowed()) { current = null; return failure("generic_control_disabled") }
        val observation = current ?: return failure("observation_required")
        if (input["observation_id"]?.jsonPrimitive?.content != observation.id) return failure("stale_observation")
        // A verified layout change or a freshly verified no-touch refusal can carry a checkpoint.
        val (checkpoint, generation) = synchronized(checkpointLock) {
            (keyboardCheckpoint to checkpointGeneration).also { keyboardCheckpoint = null }
        }
        val isLayout = input["action"]?.jsonPrimitive?.content == "visual_key" &&
            observation.frame.nodes.singleOrNull { it.id == input["node_id"]?.jsonPrimitive?.intOrNull }?.let {
                VisualKeyboardPolicy.identifyCandidate(it, observation.frame.keyboard)?.kind ==
                    KeyboardKeyPolicy.Kind.LAYOUT
            } == true
        if (isLayout) {
            val owner = checkpoint?.let { port.session() }
            val result = layoutVisualKeyAction(input, observation)
            if (checkpoint != null && owner != null) {
                val after = if (result.success) current?.verificationFrame
                    else layoutFailureCheckpointFrame(result, observation.verificationFrame, checkpoint, owner)
                if (after != null &&
                    KeyboardEditorContinuity.sameFocusedEditor(checkpoint.frame, after, allowAnonymousResize = false) &&
                    KeyboardEditorContinuity.sameValue(checkpoint.frame, after)) {
                    val verified = checkpointFrame(after)
                    synchronized(checkpointLock) {
                        if (verified != null && generation == checkpointGeneration &&
                            checkpointOwnerStillValid(checkpoint, owner)) {
                            keyboardCheckpoint = checkpoint.copy(frame = verified)
                        }
                    }
                }
            }
            return result
        }
        // Route keyboard text through this SAME single-use action executor for every key.
        // The runner never invokes the platform directly or retries an unknown effect.
        if (input["action"]?.jsonPrimitive?.content == "input") {
            val field = observation.frame.nodes.singleOrNull { it.id == input["node_id"]?.jsonPrimitive?.intOrNull }
            if (field != null) {
                val plan = UnifiedInputPolicy.plan(field, input["text"]?.jsonPrimitive?.content.orEmpty(),
                    input["method"]?.jsonPrimitive?.content ?: "auto", input["mode"]?.jsonPrimitive?.content ?: "empty",
                    input["clipboard_consent"]?.jsonPrimitive?.booleanOrNull == true)
                if (plan.refusal == null) {
                    val keyboard = observation.frame.keyboard
                    return TypeExecutor().executeObservedInput(
                        UnifiedTextInputPolicy.Evidence(
                            fresh = now() - observation.at in 0L..60_000L && observation.epoch == (port.session()?.epoch ?: 0L),
                            allowed = allowed(), targetVerified = field.focused && field.editable && field.enabled,
                            directSupported = plan.method == "direct" && field.setText,
                            clipboardAllowed = plan.method == "clipboard" && input["clipboard_consent"]?.jsonPrimitive?.booleanOrNull == true,
                            pasteSupported = field.paste,
                            imeKeysVerified = plan.method == "keyboard" && keyboard?.readAllowed == true && keyboard.interactAllowed &&
                                observation.frame.inputTargetId == field.id,
                            sensitive = field.password,
                            // Production native boundary independently requires explicit ACTIVE+ID;
                            // ports without a session are pure test adapters, never Android executors.
                            sessionActive = port.session()?.let { it.explicit && it.state == ControlSession.State.ACTIVE &&
                                input["session_id"]?.jsonPrimitive?.content == it.id } ?: !port.validatesAtNativeBoundary
                        ), dispatch = { channel ->
                            if (channel == UnifiedTextInputPolicy.Channel.VISIBLE_IME) keyboardInput(input, observation, field, plan.resultText)
                            else actionNative(input, observation)
                        }, denied = { current = null; failure("input_evidence_unavailable") }
                    )
                }
            }
        }
        return actionNative(input, observation)
    }

    /**
     * A bounded, single-layout sequence from model-confirmed locations in one
     * *real* keyboard image. The opt-in path can reuse its proposal against a
     * newer guarded tree. The Android port still checks fresh native pixels and
     * the exact postcondition on every touch. Layout changes are separate
     * verified actions. No backspace, submit, coordinate guessing or replay.
     */
    /**
     * Debug-only atomic lookup of the current certified keyboard observation bound
     * to (observationId, visualId, sessionEpoch). Never available in Release builds.
     */
    internal fun certifiedKeyboardObservation(
        observationId: String,
        visualId: String,
        sessionEpoch: Long,
    ): CertifiedKeyboardFrame? =
        certifiedKeyboardObservationDetailed(observationId, visualId, sessionEpoch).certified

    /**
     * Preserves structured [VisualSourceFailure] when a keyboard observation proof is
     * invalidated (e.g. [VisualSourceCondition.DISPLAY_WINDOW_CHANGED]) without ever
     * returning the revoked frame or pixels.
     */
    internal fun certifiedKeyboardObservationDetailed(
        observationId: String,
        visualId: String,
        sessionEpoch: Long,
    ): CertifiedKeyboardLookup {
        if (!port.allowsAutonomousDebugKeyboardProof) {
            return CertifiedKeyboardLookup(failureStage = "autonomous_keyboard_proof_not_allowed")
        }
        val obs = current ?: return CertifiedKeyboardLookup(failureStage = "observation_missing")
        val session = port.session() ?: return CertifiedKeyboardLookup(failureStage = "session_missing")
        if (!allowed() || !session.explicit || session.state != ControlSession.State.ACTIVE) {
            return CertifiedKeyboardLookup(failureStage = "session_inactive")
        }
        if (session.epoch != sessionEpoch || obs.epoch != sessionEpoch || obs.id != observationId) {
            return CertifiedKeyboardLookup(failureStage = "observation_or_epoch_mismatch")
        }
        val proof = obs.verificationFrame.visual
            ?: return CertifiedKeyboardLookup(failureStage = "visual_proof_missing")
        if (proof.id != visualId || proof.scope != "keyboard" || proof.sourceDisplayId != 0) {
            return CertifiedKeyboardLookup(failureStage = "visual_proof_identity_mismatch")
        }
        proof.sourceFailure(VisualSourceStage.ACTION_VALIDATION)?.let { failure ->
            val changes = if (failure.condition == VisualSourceCondition.DISPLAY_WINDOW_CHANGED) {
                port.summarizeDisplayWindowChangesFor(proof)
            } else null
            return CertifiedKeyboardLookup(
                failureStage = if (failure.condition == VisualSourceCondition.DISPLAY_WINDOW_CHANGED) {
                    "certified_observation_display_window_changed"
                } else "certified_observation_source_refused",
                visualSourceFailure = failure.copy(windowEvents = changes),
                captureWindowChanges = changes,
            )
        }
        if (now() - proof.at !in 0L..10_000L) {
            return CertifiedKeyboardLookup(failureStage = "certified_observation_expired")
        }
        return CertifiedKeyboardLookup(certified = CertifiedKeyboardFrame(obs.verificationFrame, proof))
    }

    suspend fun visualKeySequence(input: JsonObject, expectedEpoch: Long? = null): OperationResult =
        visualKeySequenceInternal(input, expectedEpoch, autonomousProof = null)

    /**
     * Debug-only internal entry point for autonomous hybrid structural + image-only
     * keyboard sequences. Never exposed in MCP schemas and mutually exclusive with
     * external visual_target_confirmed=true.
     */
    internal suspend fun visualKeySequenceAutonomous(
        input: JsonObject,
        autonomousProof: AutonomousKeyboardSequenceProof,
        expectedEpoch: Long? = null,
        recoveryBudget: SharedQaRecoveryBudget? = null,
        deadlineExpired: () -> Boolean = { false },
        initialKeyInRecovery: Boolean = false,
        onKeyCheckpoint: ((JsonObject) -> Boolean)? = null,
    ): OperationResult = visualKeySequenceInternal(
        input,
        expectedEpoch,
        autonomousProof = autonomousProof,
        externalRecoveryBudget = recoveryBudget,
        deadlineExpired = deadlineExpired,
        initialKeyInRecovery = initialKeyInRecovery,
        onKeyCheckpoint = onKeyCheckpoint,
    )

    /**
     * Debug-only internal entry point for a single guarded Korean layout switch
     * (Samsung HoneyBoard "한/영" with description "한국어로 변경" on a verified
     * Latin keyboard and empty 0/0 editor). Never exposed in MCP schemas and
     * mutually exclusive with external visual_target_confirmed=true.
     */
    internal suspend fun visualKoreanLayoutSwitchAutonomous(
        input: JsonObject,
        autonomousProof: AutonomousKeyboardSequenceProof,
        expectedEpoch: Long? = null,
        recoveryBudget: SharedQaRecoveryBudget? = null,
        deadlineExpired: () -> Boolean = { false },
        inRecovery: Boolean = false,
    ): OperationResult {
        var attempted = false
        fun stop(reason: String, unknown: Boolean = false, visualSourceFailure: JsonObject? = null): OperationResult {
            VisualImageCache.remove(current?.frame?.visual?.id)
            current = null
            if (unknown) keyboardCheckpoint = null
            return OperationResult(success = false, summary = reason, data = buildJsonObject {
                put("reason_code", reason)
                put("confirmation_mode", "autonomous_debug_layout_switch")
                put("external_visual_review_confirmed", false)
                put("action_attempted", attempted)
                put("layout_switch_attempted", attempted)
                put("layout_switch_confirmed", false)
                put("outcome_unknown", unknown)
                put("input_method", "visual_keyboard_layout_switch")
                visualSourceFailure?.let { put("visual_source_failure", it) }
            })
        }
        if (!allowed()) return stop("generic_control_disabled")
        if (!port.allowsAutonomousDebugKeyboardProof) return stop("autonomous_keyboard_proof_not_allowed")
        if (input["visual_target_confirmed"]?.jsonPrimitive?.booleanOrNull == true) {
            return stop("autonomous_confirmation_mode_conflict")
        }
        val original = current ?: return stop("observation_required")
        if (input["observation_id"]?.jsonPrimitive?.contentOrNull != original.id) {
            return stop("stale_observation")
        }
        val anchorEpoch = original.epoch
        val session = port.session()?.takeIf {
            it.explicit && it.state == ControlSession.State.ACTIVE &&
                it.id == input["session_id"]?.jsonPrimitive?.contentOrNull &&
                it.epoch == anchorEpoch &&
                (expectedEpoch == null || it.epoch == expectedEpoch)
        } ?: return stop("explicit_active_session_required")
        fun sessionCurrent() = allowed() && port.session() === session &&
            session.explicit && session.state == ControlSession.State.ACTIVE &&
            session.id == input["session_id"]?.jsonPrimitive?.contentOrNull && session.epoch == anchorEpoch
        val consent = ai.closepaw.security.ImageRevocationAuthority.currentEpoch
        fun sameImageConsent() = ai.closepaw.security.ImageRevocationAuthority.currentEpoch == consent
        // Strict per-action recovery flag: never infer from cumulative budget episode start alone.
        val switchInRecovery = inRecovery
        val nativeBoundaryRefusal: () -> String? = {
            when {
                !sessionCurrent() -> "control_session_changed_observe_again"
                !sameImageConsent() -> "screen_share_revoked"
                deadlineExpired() -> "six_key_sequence_deadline_exceeded"
                switchInRecovery && recoveryBudget != null && !recoveryBudget.withinWindow() ->
                    "recovery_episode_elapsed_budget"
                else -> null
            }
        }
        val proof = original.verificationFrame.visual ?: return stop("keyboard_visual_required")
        if (input["visual_id"]?.jsonPrimitive?.contentOrNull != proof.id ||
            autonomousProof.sessionId != session.id ||
            autonomousProof.sessionEpoch != session.epoch ||
            autonomousProof.observationId != original.id ||
            autonomousProof.visualId != proof.id ||
            autonomousProof.nonce.isBlank()) {
            return stop("visual_proof_invalid_or_expired")
        }
        val step = autonomousProof.steps.singleOrNull() ?: return stop("layout_switch_proof_invalid")
        val requestedNodeId = input["node_id"]?.jsonPrimitive?.intOrNull
        if (step.label != "한/영" || step.imageOnly ||
            step.method != "native_layout_switch_and_live_surface" ||
            requestedNodeId == null || requestedNodeId != step.nodeId || !step.crop.valid) {
            return stop("layout_switch_proof_invalid")
        }
        val node = original.frame.nodes.singleOrNull { it.id == step.nodeId }
            ?: return stop("target_not_in_observation")
        proof.sourceFailure(VisualSourceStage.ACTION_VALIDATION)?.let { failure ->
            val enriched = if (failure.condition == VisualSourceCondition.DISPLAY_WINDOW_CHANGED) {
                failure.copy(windowEvents = port.summarizeDisplayWindowChangesFor(proof))
            } else failure
            return stop(VISUAL_SOURCE_REFUSED, visualSourceFailure = enriched.json())
        }
        val structural = NativeKeyboardStructuralCertification.verifyKoreanLayoutSwitch(
            frame = original.verificationFrame,
            proof = proof,
            node = node,
            nowMs = now(),
        )
        val verifiedCrop = structural.crop ?: return stop(structural.failureStage ?: "layout_switch_unverified")
        if (verifiedCrop != step.crop) return stop("layout_switch_crop_mismatch")

        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        nativeBoundaryRefusal()?.let { return stop(it, unknown = false) }
        if (!port.beginAutonomousKeyboardSequence(autonomousProof.nonce, session.id, session.epoch, 1)) {
            return stop("autonomous_sequence_busy")
        }
        val actionResult = try {
            val actionInput = buildJsonObject {
                put("session_id", session.id)
                put("observation_id", original.id)
                put("action", "visual_key")
                put("node_id", node.id)
                put("visual_id", proof.id)
                put("visual_target_confirmed", false)
                put("image_rect", JsonArray(listOf(
                    verifiedCrop.left, verifiedCrop.top, verifiedCrop.right, verifiedCrop.bottom,
                ).map(::JsonPrimitive)))
            }
            val dispatchContext = AutonomousKeyboardDispatchContext(
                nonce = UUID.randomUUID().toString(),
                sequenceNonce = autonomousProof.nonce,
                sessionId = session.id,
                epoch = session.epoch,
                observationId = original.id,
                visualId = proof.id,
                stepIndex = 0,
                nodeId = node.id,
                label = "한/영",
                imageOnly = false,
                expectedNativeLabels = emptySet(),
                kind = AutonomousDispatchKind.KOREAN_LAYOUT_SWITCH,
                preTouchBoundaryRefusal = nativeBoundaryRefusal,
            )
            kotlinx.coroutines.withContext(KeyboardWindowTrace(0, 1, false) + dispatchContext) {
                actionNative(actionInput, original)
            }
        } finally {
            port.endAutonomousKeyboardSequence(autonomousProof.nonce)
        }
        attempted = actionResult.data["action_attempted"]?.jsonPrimitive?.booleanOrNull == true
        val unknown = actionResult.data["outcome_unknown"]?.jsonPrimitive?.booleanOrNull == true
        val reason = actionResult.data["reason_code"]?.jsonPrimitive?.contentOrNull ?: "korean_layout_switch_unconfirmed"
        val sourceFailure = actionResult.data["visual_source_failure"] as? JsonObject
        if (!actionResult.success || !attempted || unknown) {
            return stop(reason, unknown = unknown || attempted, visualSourceFailure = sourceFailure)
        }
        val post = current?.verificationFrame
        val postField = post?.inputTarget
        val confirmedHangul = post != null &&
            post !== original.verificationFrame &&
            post.fingerprint != original.verificationFrame.fingerprint &&
            post.reason == null && !post.truncated && !post.navigationOnly &&
            post.keyboard == original.verificationFrame.keyboard &&
            KeyboardEditorContinuity.sameFocusedEditor(original.verificationFrame, post, allowAnonymousResize = false) &&
            postField != null && postField.text.isEmpty() &&
            postField.selectionStart == 0 && postField.selectionEnd == 0 &&
            NativeKeyboardStructuralCertification.classifyPhysicalLayout(post) == PhysicalKeyboardLayout.HANGUL &&
            VisualKeyboardPolicy.literalLayoutChanged(
                original.verificationFrame, post, languageSwitch = true,
                destination = Character.UnicodeScript.HANGUL,
            )
        if (!confirmedHangul) {
            return stop("korean_layout_post_switch_unverified", unknown = true)
        }
        return OperationResult(
            success = true,
            summary = "Guarded autonomous Korean layout switch confirmed.",
            data = buildJsonObject {
                put("confirmation_mode", "autonomous_debug_layout_switch")
                put("external_visual_review_confirmed", false)
                put("action_attempted", true)
                put("layout_switch_attempted", true)
                put("layout_switch_confirmed", true)
                put("outcome_unknown", false)
                put("input_method", "visual_keyboard_layout_switch")
                current?.let { put("observation_id", it.id) }
            },
        )
    }

    /**
     * Debug-only internal entry point for a guarded semantic ("key") Korean layout switch
     * (reachable via unique "한영" or multi-child clickable "한/영" candidates from
     * NativeKeyboardStructuralCertification.findUniqueKoreanLayoutSwitchCandidate).
     * Enforces the exact same session/epoch/consent/cancel/120s/in-flight-15s boundary
     * before and after OS/Binder guards via PreTouchBoundaryGuard -> GestureDispatchGate.
     */
    internal suspend fun semanticKoreanLayoutSwitchAutonomous(
        input: JsonObject,
        expectedEpoch: Long? = null,
        recoveryBudget: SharedQaRecoveryBudget? = null,
        deadlineExpired: () -> Boolean = { false },
        inRecovery: Boolean = false,
    ): OperationResult {
        var attempted = false
        fun stop(reason: String, unknown: Boolean = false): OperationResult {
            current = null
            if (unknown) keyboardCheckpoint = null
            return OperationResult(success = false, summary = reason, data = buildJsonObject {
                put("reason_code", reason)
                put("confirmation_mode", "autonomous_debug_semantic_layout_switch")
                put("external_visual_review_confirmed", false)
                put("action_attempted", attempted)
                put("layout_switch_attempted", attempted)
                put("layout_switch_confirmed", false)
                put("outcome_unknown", unknown)
                put("input_method", "semantic_keyboard_layout_switch")
            })
        }
        if (!allowed()) return stop("generic_control_disabled")
        if (!port.allowsAutonomousDebugKeyboardProof) return stop("autonomous_keyboard_proof_not_allowed")
        if (input["action"]?.jsonPrimitive?.contentOrNull != "key") {
            return stop("semantic_layout_switch_action_invalid")
        }
        val original = current ?: return stop("observation_required")
        if (input["observation_id"]?.jsonPrimitive?.contentOrNull != original.id) {
            return stop("stale_observation")
        }
        val anchorEpoch = original.epoch
        val session = port.session()?.takeIf {
            it.explicit && it.state == ControlSession.State.ACTIVE &&
                it.id == input["session_id"]?.jsonPrimitive?.contentOrNull &&
                it.epoch == anchorEpoch &&
                (expectedEpoch == null || it.epoch == expectedEpoch)
        } ?: return stop("explicit_active_session_required")
        fun sessionCurrent() = allowed() && port.session() === session &&
            session.explicit && session.state == ControlSession.State.ACTIVE &&
            session.id == input["session_id"]?.jsonPrimitive?.contentOrNull && session.epoch == anchorEpoch
        val consent = ai.closepaw.security.ImageRevocationAuthority.currentEpoch
        fun sameImageConsent() = ai.closepaw.security.ImageRevocationAuthority.currentEpoch == consent
        // Strict per-action recovery flag: never infer from cumulative budget episode start alone.
        val switchInRecovery = inRecovery
        val nativeBoundaryRefusal: () -> String? = {
            when {
                !sessionCurrent() -> "control_session_changed_observe_again"
                !sameImageConsent() -> "screen_share_revoked"
                deadlineExpired() -> "six_key_sequence_deadline_exceeded"
                switchInRecovery && recoveryBudget != null && !recoveryBudget.withinWindow() ->
                    "recovery_episode_elapsed_budget"
                else -> null
            }
        }
        val requestedNodeId = input["node_id"]?.jsonPrimitive?.intOrNull
            ?: return stop("target_not_in_observation")
        val node = original.frame.nodes.singleOrNull { it.id == requestedNodeId }
            ?: return stop("target_not_in_observation")
        if (node.keyboardKey.lowercase() !in setOf("한/영", "한영") ||
            KeyboardKeyPolicy.identify(
                node.text, node.description, node.className, node.clickable, node.textEntryKey,
            )?.kind != KeyboardKeyPolicy.Kind.LAYOUT) {
            return stop("semantic_layout_switch_candidate_invalid")
        }
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        nativeBoundaryRefusal()?.let { return stop(it, unknown = false) }
        val actionResult = kotlinx.coroutines.withContext(PreTouchBoundaryGuard(nativeBoundaryRefusal)) {
            actionNative(input, original)
        }
        attempted = actionResult.data["action_attempted"]?.jsonPrimitive?.booleanOrNull == true
        val unknown = actionResult.data["outcome_unknown"]?.jsonPrimitive?.booleanOrNull == true
        val reason = actionResult.data["reason_code"]?.jsonPrimitive?.contentOrNull ?: "korean_layout_switch_unconfirmed"
        if (!actionResult.success || !attempted || unknown) {
            return stop(reason, unknown = unknown || attempted)
        }
        return OperationResult(
            success = true,
            summary = "Guarded autonomous semantic Korean layout switch confirmed.",
            data = buildJsonObject {
                put("confirmation_mode", "autonomous_debug_semantic_layout_switch")
                put("external_visual_review_confirmed", false)
                put("action_attempted", true)
                put("layout_switch_attempted", true)
                put("layout_switch_confirmed", true)
                put("outcome_unknown", false)
                put("input_method", "semantic_keyboard_layout_switch")
                current?.let { put("observation_id", it.id) }
            },
        )
    }

    private data class ParsedSequenceStep(
        val label: String,
        val nodeId: Int,
        val crop: TapBounds,
    )

    private data class ParsedSequenceRequest(
        val sessionId: String,
        val observationId: String,
        val visualId: String,
        val reuseMaps: Boolean,
        val visualTargetConfirmed: Boolean,
        val expectedPrefix: String?,
        val text: String,
        val steps: List<ParsedSequenceStep>?,
        val layoutWitnessLabels: List<String>?,
    )

    private fun parseStrictJsonString(elem: JsonElement?): String? =
        (elem as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun parseStrictJsonInt(elem: JsonElement?): Int? =
        (elem as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull

    private fun parseStrictOptionalBoolean(elem: JsonElement?): Boolean? = when {
        elem == null || elem is JsonNull -> false
        elem is JsonPrimitive && !elem.isString && elem.booleanOrNull != null -> elem.booleanOrNull
        else -> null
    }

    private fun parseSequenceRequestBody(
        input: JsonObject,
        sessionId: String,
        observationId: String,
        visualId: String,
        reuseMaps: Boolean,
        visualTargetConfirmed: Boolean,
    ): Pair<ParsedSequenceRequest?, String?> {
        val rawPrefix = input["expected_prefix"]
        val expectedPrefix = when {
            rawPrefix == null || rawPrefix is JsonNull -> null
            rawPrefix is JsonPrimitive && rawPrefix.isString -> rawPrefix.content
            else -> return null to "keyboard_sequence_prefix_unverified"
        }
        val text = parseStrictJsonString(input["text"])
            ?: return null to "keyboard_text_required"
        val rawSteps = input["steps"]
        val steps: List<ParsedSequenceStep>? = when {
            rawSteps == null || rawSteps is JsonNull -> null
            rawSteps is JsonArray -> buildList(rawSteps.size) {
                for (elem in rawSteps) {
                    val obj = elem as? JsonObject ?: return null to "keyboard_sequence_step_invalid"
                    val label = parseStrictJsonString(obj["label"])
                        ?: return null to "keyboard_sequence_step_invalid"
                    val nodeId = parseStrictJsonInt(obj["node_id"])
                        ?: return null to "keyboard_sequence_step_invalid"
                    val rawRect = obj["image_rect"] as? JsonArray
                        ?: return null to "keyboard_sequence_step_invalid"
                    if (rawRect.size != 4) return null to "keyboard_sequence_step_invalid"
                    val c0 = parseStrictJsonInt(rawRect[0]) ?: return null to "keyboard_sequence_step_invalid"
                    val c1 = parseStrictJsonInt(rawRect[1]) ?: return null to "keyboard_sequence_step_invalid"
                    val c2 = parseStrictJsonInt(rawRect[2]) ?: return null to "keyboard_sequence_step_invalid"
                    val c3 = parseStrictJsonInt(rawRect[3]) ?: return null to "keyboard_sequence_step_invalid"
                    add(ParsedSequenceStep(label, nodeId, TapBounds(c0, c1, c2, c3)))
                }
            }
            else -> return null to "keyboard_sequence_step_invalid"
        }
        val rawWitnesses = input["layout_witness_labels"]
        val witnesses: List<String>? = when {
            rawWitnesses == null || rawWitnesses is JsonNull -> null
            rawWitnesses is JsonArray -> buildList(rawWitnesses.size) {
                for (elem in rawWitnesses) {
                    val label = parseStrictJsonString(elem)
                        ?: return null to "keyboard_sequence_layout_witness_mismatch"
                    add(label)
                }
            }
            else -> return null to "keyboard_sequence_layout_witness_mismatch"
        }
        return ParsedSequenceRequest(
            sessionId = sessionId,
            observationId = observationId,
            visualId = visualId,
            reuseMaps = reuseMaps,
            visualTargetConfirmed = visualTargetConfirmed,
            expectedPrefix = expectedPrefix,
            text = text,
            steps = steps,
            layoutWitnessLabels = witnesses,
        ) to null
    }

    private suspend fun visualKeySequenceInternal(
        input: JsonObject,
        expectedEpoch: Long? = null,
        autonomousProof: AutonomousKeyboardSequenceProof? = null,
        externalRecoveryBudget: SharedQaRecoveryBudget? = null,
        deadlineExpired: () -> Boolean = { false },
        initialKeyInRecovery: Boolean = false,
        onKeyCheckpoint: ((JsonObject) -> Boolean)? = null,
    ): OperationResult {
        val autonomous = autonomousProof != null
        var externalVisualReviewConfirmed = false
        val confirmationMode = if (autonomous) {
            "autonomous_debug_hybrid_structural_and_image"
        } else {
            "external_visual_review"
        }
        var confirmed = 0
        var imageFallbackSpaces = 0
        var imageOnlyConfirmed = 0
        var expectedImageOnlyCount = 0
        var touched = false
        var pendingStepState = PendingKeyStepState.NOT_DISPATCHED
        var pendingKeyIndex: Int? = 1
        var reuseMaps = false
        var reusedKeySteps = 0
        var mapHits = 0
        var mapEntriesConfirmed = 0
        var mapsLearned = 0
        var renewals = 0
        var resolvedAcknowledgements = 0
        var usedFallback = false
        var displayWindowRecheckKey: Int? = null
        var displayWindowRechecks = 0
        var observationRetryReason: String? = null
        var preTouchRetries = 0
        var sharedRecoveryBudget: SequenceRecoveryBudget? = null
        var partialCropRecoveries = 0
        var initialProofRenewals = 0
        var initialProofReason: String? = null
        var initialProofAgeMs: Long? = null
        val innerRecoveryDecisions = mutableListOf<JsonObject>()
        val attemptFailureEvidence = mutableListOf<JsonObject>()
        var attemptFailureSeq = 0
        val sequenceStartedNs = System.nanoTime()
        var stepStartedNs = sequenceStartedNs
        var firstErrorCode: String? = null
        var lastErrorCode: String? = null
        var lastObserveElapsedMs = 0L
        var lastDispatchElapsedMs = 0L
        var lastProofFresh = true
        var lastProofNewId = true
        var lastProofGenDelta = 0L
        var activeRecheckFlag = false
        fun sanitizeReasonCode(value: String?): String =
            value?.takeIf { it.length in 1..80 && it.matches(Regex("[a-z0-9_]+")) } ?: "unavailable"
        fun emitKeyCheckpoint(
            stepState: PendingKeyStepState,
            keyIdx: Int?,
            event: String,
            outcomeUnknown: Boolean = false,
            knownSubmitted: Boolean = false,
        ): Boolean {
            val sink = onKeyCheckpoint ?: return true
            val nowNs = System.nanoTime()
            return sink(buildJsonObject {
                put("event", sanitizeReasonCode(event))
                put("last_confirmed_key", confirmed)
                keyIdx?.let { put("pending_key_index", it) }
                put("pending_step_state", stepState.code)
                put("outcome_unknown", outcomeUnknown)
                put("known_submitted", knownSubmitted)
                put("recovery_attempts", externalRecoveryBudget?.used ?: sharedRecoveryBudget?.used ?: 0)
                put("recovery_elapsed_ms", externalRecoveryBudget?.elapsedMs() ?: 0L)
                firstErrorCode?.let { put("first_error_code", it) }
                lastErrorCode?.let { put("last_error_code", it) }
                put("proof_fresh", lastProofFresh)
                put("proof_new_id", lastProofNewId)
                put("proof_generation_delta", lastProofGenDelta)
                put("native_recheck", activeRecheckFlag || displayWindowRechecks > 0)
                put("stage_timings_ms", buildJsonObject {
                    put("sequence_elapsed_ms", ((nowNs - sequenceStartedNs) / 1_000_000L).coerceAtLeast(0L))
                    put("step_elapsed_ms", ((nowNs - stepStartedNs) / 1_000_000L).coerceAtLeast(0L))
                    put("last_observe_ms", lastObserveElapsedMs)
                    put("last_dispatch_ms", lastDispatchElapsedMs)
                })
            })
        }
        fun addBoundedPreservingEnds(list: MutableList<JsonObject>, item: JsonObject, limit: Int = 16) {
            if (list.size < limit) {
                list.add(item)
            } else {
                list[limit - 1] = item
            }
        }
        fun recordAttemptFailure(
            source: String,
            keyIndex: Int,
            readAttempt: Int,
            reasonCode: String?,
            postCheck: JsonObject? = null,
            sourceFailure: JsonObject? = null,
        ) {
            attemptFailureSeq++
            val safeReason = sanitizeReasonCode(reasonCode)
            if (firstErrorCode == null) firstErrorCode = safeReason
            lastErrorCode = safeReason
            val failedGen = port.lastFailedDisplayCaptureGeneration()
            val planRefusal = port.debugDisplayPlanRefusal()
            val census = if (planRefusal == "display_unowned_window" && safeReason == "display_surface_unverified") {
                port.debugDisplayWindowCensus()
            } else null
            val sourceCondition = sourceFailure?.get("condition")?.jsonPrimitive?.contentOrNull
            val isDisplayChange = safeReason == "display_window_changed_during_capture" ||
                safeReason == "display_window_changed_since_observation" ||
                sourceCondition == VisualSourceCondition.DISPLAY_WINDOW_CHANGED.code
            val windowChanges = if (isDisplayChange) {
                (sourceFailure?.get("window_event_interval") as? JsonObject)
                    ?: (sourceFailure?.get("window_events") as? JsonObject)
                    ?: port.debugCaptureWindowChangeEvidence()
            } else null
            val cursorMismatch = if (safeReason == "visual_post_keyboard_context_changed") {
                port.visualKeyboardContextMismatch()
            } else null
            val entry = buildJsonObject {
                put("attempt_seq", attemptFailureSeq)
                put("key_index", keyIndex)
                put("read_attempt", readAttempt)
                put("source", sanitizeReasonCode(source))
                put("reason_code", safeReason)
                put("pending_step_state", pendingStepState.code)
                put("failed_generation_recorded", failedGen != null && failedGen >= 0L)
                planRefusal?.let { put("display_plan_refusal", sanitizeReasonCode(it)) }
                census?.let { c ->
                    put("display_window_census", buildJsonObject {
                        put("total_windows", c.total)
                        put("content_windows", c.content)
                        put("empty_content", c.content == 0)
                        put("duplicate_content_ids", c.duplicates)
                        put("unowned_content_windows", c.unowned)
                        put("rows_truncated", c.total > c.rows.take(DisplayWindowCensus.MAX_ROWS).size)
                        put("windows", JsonArray(c.rows.take(DisplayWindowCensus.MAX_ROWS).map { row ->
                            buildJsonObject {
                                put("type", row.kind.name.lowercase())
                                put("ownership", row.owner.name.lowercase())
                                put("included_in_policy", row.included)
                                put("layer_relative_to_ime", row.imeLayer.name.lowercase())
                                row.overlapsImeBounds?.let { put("overlaps_ime_bounds", it) }
                                put("active", row.active)
                                put("focused", row.focused)
                            }
                        }))
                    })
                }
                windowChanges?.let { put("capture_window_changes", it) }
                cursorMismatch?.let { m ->
                    put("cursor_proof_mismatch", buildJsonObject {
                        put("kind", sanitizeReasonCode(m.kind.code))
                        put("location", sanitizeReasonCode(m.location.code))
                        m.beforeFailure?.let { put("before_cause", sanitizeReasonCode(it.code)) }
                        m.afterFailure?.let { put("after_cause", sanitizeReasonCode(it.code)) }
                        put("recoverable", m.recoverableReadOnlyCursorRace)
                    })
                }
                postCheck?.let { put("post_check", it) }
            }
            addBoundedPreservingEnds(attemptFailureEvidence, entry)
        }
        fun recordInnerRecoveryDecision(
            phase: String,
            refusalReason: String?,
            decision: RecoveryDecision,
        ) {
            addBoundedPreservingEnds(innerRecoveryDecisions, buildJsonObject {
                put("phase", sanitizeReasonCode(phase))
                put("allowed", decision.allowed)
                decision.rejectionReason?.let { put("rejection_reason", it.code) }
                put("refusal_reason", sanitizeReasonCode(refusalReason))
                put("budget_used", decision.used)
                put("budget_max", decision.maxAttempts)
                put("budget_elapsed_ms", decision.elapsedMs)
                put("budget_max_elapsed_ms", decision.maxElapsedMs)
                put("run_elapsed_ms", decision.runElapsedMs)
                put("recovery_episode_started", decision.episodeStarted)
                put("within_window", decision.withinWindow)
                put("authority_active", decision.authorityActive)
                pendingKeyIndex?.let { put("pending_key_index", it) }
                put("pending_step_state", pendingStepState.code)
            })
        }
        fun snapshotRejectionDecision(
            rejectionReason: RecoveryRejectionReason,
            authorityActive: Boolean,
        ): RecoveryDecision {
            val ext = externalRecoveryBudget
            return if (ext != null) {
                val elapsed = ext.elapsedMs()
                RecoveryDecision(
                    allowed = false,
                    rejectionReason = rejectionReason,
                    used = ext.used,
                    maxAttempts = ext.maxAttempts,
                    elapsedMs = elapsed,
                    maxElapsedMs = ext.maxElapsedMs,
                    withinWindow = elapsed <= ext.maxElapsedMs,
                    authorityActive = authorityActive,
                    runElapsedMs = ext.totalElapsedMs(),
                    episodeStarted = ext.isEpisodeStarted(),
                )
            } else {
                val usedNow = sharedRecoveryBudget?.used ?: 0
                RecoveryDecision(
                    allowed = false,
                    rejectionReason = rejectionReason,
                    used = usedNow,
                    maxAttempts = DisplayObservationRecoveryPolicy.MAX_READ_ONLY_RECOVERIES,
                    elapsedMs = 0L,
                    maxElapsedMs = SharedQaRecoveryBudget.DEFAULT_RECOVERY_WINDOW_MS,
                    withinWindow = true,
                    authorityActive = authorityActive,
                    runElapsedMs = 0L,
                    episodeStarted = usedNow > 0,
                )
            }
        }
        // One shared budget for every pre-dispatch recovery within the request.
        // Explicit precedence: Authority/Consent Revocation > Hard Deadline > Attempt Cap / Elapsed Budget.
        var lastClaimRejection: RecoveryRejectionReason? = null
        var liveSessionCheck: () -> Boolean = { true }
        var liveConsentCheck: () -> Boolean = { true }
        fun authorityRevokedReason(): String =
            if (!liveSessionCheck()) "control_session_changed_observe_again" else "screen_share_revoked"
        fun claimPreTouchRetry(
            phase: String = "pre_touch_retry",
            refusalReason: String? = null,
            authorityActive: Boolean = true,
        ): Boolean {
            lastClaimRejection = null
            val effectiveAuth = authorityActive && liveSessionCheck() && liveConsentCheck()
            if (!effectiveAuth) {
                lastClaimRejection = RecoveryRejectionReason.AUTHORITY_REVOKED
                recordInnerRecoveryDecision(
                    phase, refusalReason,
                    snapshotRejectionDecision(RecoveryRejectionReason.AUTHORITY_REVOKED, false),
                )
                return false
            }
            if (deadlineExpired()) {
                lastClaimRejection = RecoveryRejectionReason.DEADLINE_EXCEEDED
                recordInnerRecoveryDecision(
                    phase, refusalReason,
                    snapshotRejectionDecision(RecoveryRejectionReason.DEADLINE_EXCEEDED, true),
                )
                return false
            }
            val budget = sharedRecoveryBudget ?: return false
            if (externalRecoveryBudget != null) {
                if (budget.used >= DisplayObservationRecoveryPolicy.MAX_READ_ONLY_RECOVERIES) {
                    lastClaimRejection = RecoveryRejectionReason.ATTEMPT_CAP
                    recordInnerRecoveryDecision(
                        phase, refusalReason,
                        snapshotRejectionDecision(RecoveryRejectionReason.ATTEMPT_CAP, true),
                    )
                    return false
                }
                val decision = externalRecoveryBudget.claimDetailed(authorityActive = true)
                recordInnerRecoveryDecision(phase, refusalReason, decision)
                if (!decision.allowed) {
                    lastClaimRejection = decision.rejectionReason
                    return false
                }
                budget.used++
                preTouchRetries++
                return true
            }
            if (budget.used >= DisplayObservationRecoveryPolicy.MAX_READ_ONLY_RECOVERIES) {
                lastClaimRejection = RecoveryRejectionReason.ATTEMPT_CAP
                recordInnerRecoveryDecision(
                    phase, refusalReason,
                    snapshotRejectionDecision(RecoveryRejectionReason.ATTEMPT_CAP, true),
                )
                return false
            }
            budget.used++
            preTouchRetries++
            recordInnerRecoveryDecision(
                phase, refusalReason,
                RecoveryDecision(
                    allowed = true,
                    rejectionReason = null,
                    used = budget.used,
                    maxAttempts = DisplayObservationRecoveryPolicy.MAX_READ_ONLY_RECOVERIES,
                    elapsedMs = 0L,
                    maxElapsedMs = SharedQaRecoveryBudget.DEFAULT_RECOVERY_WINDOW_MS,
                    withinWindow = true,
                    authorityActive = true,
                    runElapsedMs = 0L,
                    episodeStarted = true,
                ),
            )
            return true
        }
        // Categorical proof failure only. Never retain pixels, text or geometry.
        var pixelFailureStage: String? = null
        var pixelFailureKey: Int? = null
        val postCheckRefusals = mutableListOf<JsonObject>()
        var initialProofRenewalBudgetUsed: Int? = null
        var initialProofRenewalBudgetMax: Int = InitialProofRenewalLedger.MAX_GOAL_INITIAL_PROOF_RENEWALS
        var initialProofRenewalBudgetReason: String? = null
        var editorIdentity: InitialProofRenewalLedger.EditorIdentityDescriptor? = null
        var admittedLedgerHandle: InitialProofRenewalLedger.GoalLedgerHandle? = null
        fun JsonObjectBuilder.metrics() {
            put("pre_touch_retries", preTouchRetries)
            sharedRecoveryBudget?.let { put("recovery_budget_total", it.used) }
            put("partial_crop_recoveries", partialCropRecoveries)
            put("initial_proof_renewals", initialProofRenewals)
            val renewalBudgetUsed = initialProofRenewalBudgetUsed
                ?: editorIdentity?.takeIf { it.primaryKey != null }?.let { initialProofRenewalLedger.usedFor(it) }
            renewalBudgetUsed?.let {
                put("initial_proof_renewal_budget_used", it)
                put("initial_proof_renewal_budget_max", initialProofRenewalBudgetMax)
            }
            initialProofRenewalBudgetReason?.let { put("initial_proof_renewal_budget_reason", it) }
            initialProofReason?.let { put("initial_proof_reason_code", it) }
            initialProofAgeMs?.let { put("initial_proof_age_ms", it) }
            displayWindowRecheckKey?.let { put("display_window_recheck_key", it) }
            put("display_window_rechecks", displayWindowRechecks)
            put("pending_step_state", pendingStepState.code)
            pendingKeyIndex?.let { put("pending_key_index", it) }
            if (innerRecoveryDecisions.isNotEmpty()) {
                put("inner_recovery_decisions", JsonArray(innerRecoveryDecisions))
                put("last_inner_recovery_decision", innerRecoveryDecisions.last())
            }
            if (attemptFailureEvidence.isNotEmpty()) {
                put("attempt_failure_evidence", JsonArray(attemptFailureEvidence))
            }
            if (postCheckRefusals.isNotEmpty()) {
                put("keyboard_post_check_refusals", JsonArray(postCheckRefusals))
            }
            if (!reuseMaps) return
            put("reused_key_steps", reusedKeySteps)
            put("key_map_hits", mapHits)
            put("confirmed_key_map_entries", mapEntriesConfirmed)
            put("new_layout_key_maps", mapsLearned)
            put("keyboard_image_renewals", renewals)
            put("fallback_used", usedFallback)
            put("resolved_acknowledgements", resolvedAcknowledgements)
        }
        fun stop(reason: String, unknown: Boolean = false, observationReason: String? = null,
            visualSourceFailure: JsonObject? = null): OperationResult {
            val safeStopReason = sanitizeReasonCode(observationReason ?: reason)
            if (firstErrorCode == null) firstErrorCode = safeStopReason
            lastErrorCode = safeStopReason
            val activeIdentity = editorIdentity
            if (unknown || pendingStepState == PendingKeyStepState.DISPATCHED_UNCONFIRMED) {
                initialProofRenewalLedger.markUnknown(activeIdentity, admittedLedgerHandle)
            } else if (reuseMaps && admittedLedgerHandle != null && confirmed > 0) {
                initialProofRenewalLedger.recordConfirmedProgress(admittedLedgerHandle, confirmed)
            }
            if (activeIdentity?.primaryKey != null) {
                initialProofRenewalBudgetUsed = initialProofRenewalLedger.usedFor(activeIdentity)
            }
            emitKeyCheckpoint(pendingStepState, pendingKeyIndex, "sequence_stopped", outcomeUnknown = unknown)
            VisualImageCache.remove(current?.frame?.visual?.id)
            current = null
            if (unknown) keyboardCheckpoint = null
            return OperationResult(success = false, summary = reason, data = buildJsonObject {
                metrics()
                put("reason_code", reason); put("completed_keys", confirmed)
                pixelFailureStage?.let { put("pixel_failure_stage", it) }
                pixelFailureKey?.let { put("pixel_failure_key", it) }
                observationReason?.let { put("observation_reason_code", it) }
                observationRetryReason?.let { put("observation_retry_reason_code", it) }
                visualSourceFailure?.let { put("visual_source_failure", it) }
                put("confirmed_image_fallback_spaces", imageFallbackSpaces)
                put("confirmation_mode", confirmationMode)
                put("external_visual_review_confirmed", externalVisualReviewConfirmed)
                if (autonomous) {
                    put("native_keys_semantically_ocr_verified", false)
                    put("image_only_keys_pixel_role_verified",
                        expectedImageOnlyCount > 0 && imageOnlyConfirmed == expectedImageOnlyCount)
                }
                put("action_attempted", touched); put("outcome_unknown", unknown)
                put("input_method", "visual_keyboard_sequence")
            })
        }
        if (!allowed()) return stop("generic_control_disabled")
        var original = current ?: return stop("observation_required")
        val reqObservationId = parseStrictJsonString(input["observation_id"])
        if (reqObservationId != original.id)
            return stop("stale_observation")
        val anchorEpoch = original.epoch
        val reqSessionId = parseStrictJsonString(input["session_id"])
        val session = port.session()?.takeIf {
            it.explicit && it.state == ControlSession.State.ACTIVE &&
                it.id == reqSessionId && it.epoch == anchorEpoch &&
                (expectedEpoch == null || it.epoch == expectedEpoch)
        } ?: return stop("explicit_active_session_required")
        if (now() - original.at !in 0L..60_000L) return stop("observation_expired")
        reuseMaps = parseStrictOptionalBoolean(input["reuse_key_map"])
            ?: return stop("keyboard_sequence_step_invalid")
        val visualTargetConfirmed = parseStrictOptionalBoolean(input["visual_target_confirmed"]) ?: run {
            initialProofReason = "image_not_confirmed"
            return stop("image_not_confirmed")
        }
        externalVisualReviewConfirmed = !autonomous && visualTargetConfirmed
        if (autonomousProof != null) {
            if (!port.allowsAutonomousDebugKeyboardProof) return stop("autonomous_keyboard_proof_not_allowed")
            if (visualTargetConfirmed) {
                return stop("autonomous_confirmation_mode_conflict")
            }
            if (reuseMaps) return stop("autonomous_reuse_key_map_not_allowed")
        }
        fun sessionCurrent() = allowed() && port.session() === session &&
            session.explicit && session.state == ControlSession.State.ACTIVE &&
            session.id == reqSessionId && session.epoch == anchorEpoch
        val consent = ai.closepaw.security.ImageRevocationAuthority.currentEpoch
        fun sameImageConsent() = ai.closepaw.security.ImageRevocationAuthority.currentEpoch == consent
        liveSessionCheck = ::sessionCurrent
        liveConsentCheck = ::sameImageConsent
        fun stopForClaimRejection(
            fallbackReason: String,
            observationReason: String? = null,
            visualSourceFailure: JsonObject? = null,
        ): OperationResult = when {
            lastClaimRejection == RecoveryRejectionReason.AUTHORITY_REVOKED || !sessionCurrent() || !sameImageConsent() ->
                stop(
                    authorityRevokedReason(),
                    unknown = true,
                    observationReason = observationReason,
                    visualSourceFailure = visualSourceFailure,
                )
            lastClaimRejection == RecoveryRejectionReason.DEADLINE_EXCEEDED || deadlineExpired() ->
                stop(
                    "six_key_sequence_deadline_exceeded",
                    unknown = touched,
                    observationReason = observationReason,
                    visualSourceFailure = visualSourceFailure,
                )
            else -> stop(fallbackReason, observationReason = observationReason, visualSourceFailure = visualSourceFailure)
        }
        var firstProof = original.frame.visual ?: return stop("keyboard_visual_required")
        // A full verification frame may contain nodes omitted from the response.
        // Recovery must never promote an undisclosed node to dispatch authority.
        val originallyDisclosedNodeIds = original.frame.nodes.mapTo(mutableSetOf()) { it.id }
        // Node IDs are observation-local. Only a fully identified physical key
        // at the same owned IME location can be rebound to a fresh observation.
        val recertifiedNodeIds = mutableMapOf<Int, Int>()
        fun samePhysicalCandidate(a: ControlNode, b: ControlNode) =
            a.bounds == b.bounds && a.sourceWindowId == b.sourceWindowId &&
            a.sourcePackage == b.sourcePackage && a.keyboardKey == b.keyboardKey &&
            a.text == b.text && a.description == b.description &&
            a.className == b.className && a.visualKeyCandidate == b.visualKeyCandidate &&
            a.keyboardImageCandidate == b.keyboardImageCandidate &&
            a.visualKeyChildCount == b.visualKeyChildCount && a.clickable == b.clickable &&
            a.textEntryKey == b.textEntryKey
        val reqVisualId = parseStrictJsonString(input["visual_id"])
        initialProofAgeMs = now() - firstProof.at
        val sourceFailure = firstProof.sourceFailure(VisualSourceStage.ACTION_VALIDATION)
        initialProofReason = when {
            reqVisualId != firstProof.id -> "image_id_mismatch"
            autonomousProof == null && !visualTargetConfirmed -> "image_not_confirmed"
            firstProof.scope != "keyboard" || firstProof.sourceDisplayId != 0 -> "image_owner_invalid"
            sourceFailure?.condition == VisualSourceCondition.DISPLAY_WINDOW_CHANGED -> "display_window_changed"
            sourceFailure != null || !firstProof.sourceDisclosureAllowed() -> "image_source_or_consent_revoked"
            initialProofAgeMs!! < 0L -> "image_clock_invalid"
            initialProofAgeMs!! > 10_000L -> "image_expired"
            else -> null
        }
        if (initialProofReason != null) {
            // Autonomous sequence proofs are bound to a specific visualId and 4-key certification:
            // preserve structured DISPLAY_WINDOW_CHANGED so the QA orchestrator discards all 4
            // certifications and re-observes + re-certifies fresh from scratch.
            if (autonomousProof != null && initialProofReason == "display_window_changed" && sourceFailure != null) {
                val enriched = sourceFailure.copy(windowEvents = port.summarizeDisplayWindowChangesFor(firstProof))
                return stop(VISUAL_SOURCE_REFUSED, visualSourceFailure = enriched.json())
            }
            // The caller's original image ID and consent cannot be repaired or replaced.
            // Only an expired or independently identified display-generation race
            // can be recertified, without a physical gesture, under the SAME session.
            if (initialProofReason !in setOf("image_expired", "display_window_changed") ||
                !reuseMaps || !port.validatesAtNativeBoundary || !sessionCurrent() || !sameImageConsent())
                return stop("keyboard_visual_proof_unavailable")
        }
        // Single-pass strict typed parsing AFTER trusted session/observation/proof verification
        // and BEFORE any budget or ledger mutation. Both expired-proof preflight and the main
        // execution loop consume this single parsed object with zero duplicate JSON parsing.
        val (parsedRequest, parseRefusal) = parseSequenceRequestBody(
            input = input,
            sessionId = reqSessionId ?: return stop("explicit_active_session_required"),
            observationId = reqObservationId,
            visualId = reqVisualId ?: return stop("keyboard_visual_proof_unavailable"),
            reuseMaps = reuseMaps,
            visualTargetConfirmed = visualTargetConfirmed,
        )
        if (parseRefusal != null || parsedRequest == null) {
            return stop(parseRefusal ?: "keyboard_sequence_step_invalid")
        }
        editorIdentity = InitialProofRenewalLedger.resolveEditorIdentity(original.verificationFrame)
        val initialIdentity = editorIdentity
        if (initialIdentity?.primaryKey != null) {
            initialProofRenewalBudgetUsed = initialProofRenewalLedger.usedFor(initialIdentity)
        }
        val continuingGoal = parsedRequest.expectedPrefix != null
        val oldBudget = sequenceRecoveryBudget
        // An invalid "new" request against a nonempty editor cannot zero
        // an already spent budget. Only a proved empty editor starts a new goal.
        val verifiedNewGoal = !continuingGoal && original.verificationFrame.inputTarget?.let {
            it.text.isEmpty() && it.selectionStart == 0 && it.selectionEnd == 0
        } == true
        sharedRecoveryBudget = if (!verifiedNewGoal && oldBudget != null &&
            oldBudget.session == session.id && oldBudget.epoch == session.epoch &&
            oldBudget.consent == consent) oldBudget
        else SequenceRecoveryBudget(session.id, session.epoch, consent).also {
            sequenceRecoveryBudget = it
        }
        if (initialProofReason != null) {
            val anchor = original
            val anchorProof = firstProof
            val anchorIme = anchor.verificationFrame.keyboard?.takeIf { it.readAllowed && it.interactAllowed }
                ?: return stop("keyboard_interaction_not_authorized")
            if (VisualKeyboardPolicy.proofOwnerRefusal(anchorProof, anchorIme) != null)
                return stop("keyboard_visual_owner_unverified")
            val anchorEditor = anchor.verificationFrame.inputTarget
                ?: return stop("keyboard_input_target_unverified")
            if (anchorEditor.id != anchor.frame.inputTargetId || !anchorEditor.focused ||
                !anchorEditor.editable || !anchorEditor.focusable || !anchorEditor.enabled ||
                anchorEditor.password || anchorEditor.sourcePackage != anchor.verificationFrame.packageName ||
                anchorEditor.sourceWindowId != anchor.verificationFrame.windowId)
                return stop("keyboard_input_target_unverified")
            val prePrefix = parsedRequest.expectedPrefix
            if (prePrefix == null) {
                if (anchorEditor.text.isNotEmpty() || anchorEditor.selectionStart != 0 || anchorEditor.selectionEnd != 0)
                    return stop("keyboard_empty_editor_required")
            } else {
                val checkpoint = keyboardCheckpoint
                if (!parsedRequest.reuseMaps || prePrefix.isEmpty() || anchorEditor.text != prePrefix ||
                    anchorEditor.selectionStart != prePrefix.length || anchorEditor.selectionEnd != prePrefix.length ||
                    checkpoint == null || checkpoint.session != session.id || checkpoint.epoch != session.epoch ||
                    checkpoint.consent != consent || !KeyboardEditorContinuity.sameFocusedEditor(
                        checkpoint.frame, anchor.verificationFrame, allowAnonymousResize = false) ||
                    !KeyboardEditorContinuity.sameValue(checkpoint.frame, anchor.verificationFrame))
                    return stop("keyboard_sequence_prefix_unverified")
            }
            val prePlan = UnifiedInputPolicy.plan(anchorEditor, parsedRequest.text, "keyboard", if (prePrefix == null) "empty" else "insert", false)
            if (prePlan.refusal != null) return stop(prePlan.refusal)
            val fullLabels = HangulKeyComposer.labels(parsedRequest.text)
            val preExpectedFinalText = if (prePrefix == null) prePlan.resultText else
                fullLabels.fold(anchorEditor.text) { cur, lbl ->
                    if (lbl == "Space") cur + " " else HangulKeyComposer.append(cur, lbl)
                }
            if (preExpectedFinalText.length > 2000 || InputPayloadPolicy.sensitive(preExpectedFinalText))
                return stop("sensitive_input_refused")
            val submittedSteps = parsedRequest.steps
            if (!parsedRequest.reuseMaps && submittedSteps == null) return stop("keyboard_steps_required")
            if (fullLabels.size !in (if (parsedRequest.reuseMaps) 1 else 2)..6 ||
                (submittedSteps != null && submittedSteps.size != fullLabels.size)) {
                return stop("keyboard_sequence_limit")
            }
            if (fullLabels.any { VisualSequenceCandidates.literal(it) == null })
                return stop("keyboard_sequence_literal_only")
            val retryLabels = fullLabels.distinct()
            val anchorCandidates = VisualSequenceCandidates.select(anchor.verificationFrame, retryLabels)
            if (anchorCandidates.size != retryLabels.size) return stop("keyboard_sequence_candidate_not_unique")
            if (anchorCandidates.any { it.id !in originallyDisclosedNodeIds })
                return stop("keyboard_sequence_candidate_undisclosed")
            val anchorByLabel = retryLabels.zip(anchorCandidates).toMap()
            val preWitnesses = parsedRequest.layoutWitnessLabels
            if (preWitnesses != null && (!parsedRequest.reuseMaps || !VisualSequenceCandidates.witnessesLayout(
                    anchor.verificationFrame, preWitnesses)))
                return stop("keyboard_sequence_layout_witness_mismatch")
            val anchorImeBounds = KeyboardImageFallbackPolicy.bounds(anchorProof.imeBounds)
                ?: return stop("keyboard_sequence_layout_unverified")
            val anchorLayout = KeyboardTouchLayout.fingerprint(
                VisualSequenceCandidates.layoutNodes(anchor.verificationFrame), anchorImeBounds, anchorIme)
            if (anchorLayout.isEmpty()) return stop("keyboard_sequence_layout_unverified")
            val anchorStableEditor = anchorEditor.nativeEditorId?.takeIf { it.isNotBlank() }?.let { "native:$it" }
                ?: anchorEditor.resourceId.takeIf { id ->
                    id.isNotEmpty() && anchor.verificationFrame.nodes.count {
                        it.resourceId == id && it.className == anchorEditor.className &&
                            it.sourceWindowId == anchorEditor.sourceWindowId && it.sourcePackage == anchorEditor.sourcePackage
                    } == 1
                }?.let { "resource:$it" }
            val anchorOwner = if (parsedRequest.reuseMaps && anchorStableEditor != null) VisualKeyMapCache.Owner(
                session.id, session.epoch, consent, anchor.frame.configurationRevision,
                anchor.frame.windowContext, anchorIme, anchorStableEditor, anchorEditor.className)
                else null
            val anchorLayoutId = VisualKeyMapCache.Layout(anchorLayout, anchorProof.window, anchorProof.imeBounds,
                anchorProof.rotation, anchorProof.image.width, anchorProof.image.height)
            for ((i, label) in fullLabels.withIndex()) {
                val node: ControlNode
                val crop: TapBounds
                if (submittedSteps == null) {
                    val map = anchorOwner?.let { visualKeyMaps.peek(it, anchorLayoutId, label) }
                        ?: return stop("keyboard_sequence_key_map_miss")
                    node = anchorByLabel[label] ?: return stop("keyboard_sequence_candidate_not_unique")
                    if (KeyboardImageFallbackPolicy.bounds(node.bounds) != map.screenBounds ||
                        node.keyboardImageCandidate != map.imageOnly) return stop("keyboard_sequence_candidate_changed")
                    crop = map.crop
                } else {
                    val entry = submittedSteps[i]
                    if (entry.label != label) return stop("keyboard_sequence_literal_only")
                    val id = entry.nodeId
                    if (id !in originallyDisclosedNodeIds) return stop("keyboard_sequence_candidate_undisclosed")
                    node = anchor.frame.nodes.singleOrNull { it.id == id }
                        ?: return stop("keyboard_sequence_candidate_undisclosed")
                    crop = entry.crop
                }
                if ((!node.visualKeyCandidate && !node.keyboardImageCandidate) ||
                    node.sourceWindowId != anchorIme.windowId || node.sourcePackage != anchorIme.packageName)
                    return stop("keyboard_sequence_candidate_unverified")
                if (node != anchorByLabel[label]) return stop("keyboard_sequence_candidate_not_unique")
                val native = if (node.keyboardImageCandidate) KeyboardImageFallbackPolicy.key(label)
                    else VisualKeyboardPolicy.identifyCandidate(node, anchorIme)
                if (native?.label != label || native.kind !in
                    setOf(KeyboardKeyPolicy.Kind.CHARACTER, KeyboardKeyPolicy.Kind.SPACE))
                    return stop("keyboard_sequence_literal_unverified")
                VisualKeyboardPolicy.refusal(anchor.verificationFrame, node, "keyboard",
                    label.takeIf { node.keyboardImageCandidate })?.let { return stop(it) }
                val nodeBounds = KeyboardImageFallbackPolicy.bounds(node.bounds)
                    ?: return stop("keyboard_visual_bounds_invalid")
                KeyboardSequencePixelProof.deterministicGeometryFailure(anchorProof, crop, nodeBounds, anchorImeBounds)?.let { failure ->
                    pixelFailureStage = failure.code
                    pixelFailureKey = i + 1
                    return stop("keyboard_sequence_pixels_unverified")
                }
            }
            if (now() - anchor.at !in 0L..60_000L) return stop("observation_expired")
            val renewalIdentity = editorIdentity ?: return stop("keyboard_input_target_unverified")
            if (renewalIdentity.primaryKey == null) {
                if (initialProofRenewalLedger.isScopeUnknownLocked(renewalIdentity)) {
                    initialProofRenewalBudgetReason = InitialProofRenewalDenialReason.UNKNOWN_OUTCOME_LOCKED.code
                    return stop("keyboard_goal_unknown_locked")
                }
                if (renewalIdentity.duplicateResourceKey != null) {
                    initialProofRenewalLedger.recordObservedAmbiguity(renewalIdentity)
                    initialProofRenewalBudgetReason = InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT.code
                    return stop("editor_identity_conflict")
                }
                return stop("keyboard_input_target_unverified")
            }
            if (!sessionCurrent() || !sameImageConsent()) return stop(authorityRevokedReason(), unknown = false)
            // Dedicated no-touch initial_proof_renewal ledger: strictly separate from
            // runtime SequenceRecoveryBudget (max 3/15s) and never refunded on failure.
            val renewalClaim = initialProofRenewalLedger.claim(renewalIdentity, anchorEditor)
            initialProofRenewalBudgetUsed = renewalClaim.used
            initialProofRenewalBudgetMax = renewalClaim.max
            initialProofRenewalBudgetReason = renewalClaim.denialReason?.code
            if (!renewalClaim.allowed) {
                return stop(
                    when (renewalClaim.denialReason) {
                        InitialProofRenewalDenialReason.UNKNOWN_OUTCOME_LOCKED -> "keyboard_goal_unknown_locked"
                        InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT -> "editor_identity_conflict"
                        else -> "initial_proof_renewal_budget_exhausted"
                    },
                )
            }
            admittedLedgerHandle = renewalClaim.handle
            initialProofRenewals++
            renewals++
            usedFallback = true
            val read = observe(includeImage = true, imageScope = "keyboard",
                keyboardSequenceLabels = retryLabels,
                onKeyboardPostCheckRefusal = { /* no raw pixels or editor content retained */ })
            if (!read.success) {
                val reason = read.data["reason_code"]?.jsonPrimitive?.contentOrNull
                return stop("keyboard_sequence_new_image_unavailable", observationReason = reason)
            }
            // Enforce 60s reviewed-evidence window BOTH before and after recapture.
            if (now() - anchor.at !in 0L..60_000L) return stop("observation_expired")
            if (!sessionCurrent() || !sameImageConsent()) return stop(authorityRevokedReason(), unknown = false)
            val newer = current ?: return stop("keyboard_observation_lost")
            val newProof = newer.frame.visual ?: return stop("keyboard_visual_required")
            if (newer.epoch != anchorEpoch) return stop("keyboard_sequence_environment_changed")
            // Re-verify admitted ledger handle on the renewed frame (catches unique->duplicate
            // resourceId transitions, identity swaps, quarantine/UNKNOWN locks, and continuity drift).
            val newerIdentity = InitialProofRenewalLedger.resolveEditorIdentity(newer.verificationFrame)
            initialProofRenewalLedger.verifyAdmittedContinuation(admittedLedgerHandle, newerIdentity)?.let { denial ->
                initialProofRenewalBudgetReason = denial.code
                return stop(
                    when (denial) {
                        InitialProofRenewalDenialReason.UNKNOWN_OUTCOME_LOCKED -> "keyboard_goal_unknown_locked"
                        else -> "editor_identity_conflict"
                    },
                    unknown = false,
                )
            }
            val newCandidates = VisualSequenceCandidates.select(newer.verificationFrame, retryLabels)
            val displayGenerationOk = if (initialProofReason == "display_window_changed") {
                newProof.displayGeneration > anchorProof.displayGeneration
            } else {
                anchorProof.displayGeneration < 0L || newProof.displayGeneration >= anchorProof.displayGeneration
            }
            val pixelHashOk = anchorProof.pixelHash.isNotBlank() && newProof.pixelHash == anchorProof.pixelHash
            if (!sessionCurrent() || !sameImageConsent() || newer.epoch != anchorEpoch ||
                newer.verificationFrame.reason != null || newer.verificationFrame.truncated ||
                newer.verificationFrame.navigationOnly ||
                newer.verificationFrame.packageName != anchor.verificationFrame.packageName ||
                newer.verificationFrame.windowId != anchor.verificationFrame.windowId ||
                newer.verificationFrame.foregroundWindowId != anchor.verificationFrame.foregroundWindowId ||
                newer.verificationFrame.windowContext != anchor.verificationFrame.windowContext ||
                newer.verificationFrame.touchContext != anchor.verificationFrame.touchContext ||
                newer.verificationFrame.configurationRevision != anchor.verificationFrame.configurationRevision ||
                newer.verificationFrame.keyboard != anchorIme ||
                !KeyboardEditorContinuity.sameFocusedEditor(anchor.verificationFrame, newer.verificationFrame,
                    allowAnonymousResize = false) ||
                !KeyboardEditorContinuity.sameValue(anchor.verificationFrame, newer.verificationFrame) ||
                newProof.id == anchorProof.id ||
                !displayGenerationOk ||
                newProof.scope != "keyboard" || newProof.sourceDisplayId != 0 ||
                newProof.sourceImeWindowId != anchorProof.sourceImeWindowId ||
                newProof.window != anchorProof.window || newProof.rotation != anchorProof.rotation ||
                newProof.imeBounds != anchorProof.imeBounds ||
                newProof.image.width != anchorProof.image.width ||
                newProof.image.height != anchorProof.image.height ||
                now() - newProof.at !in 0L..10_000L ||
                newProof.sourceFailure(VisualSourceStage.ACTION_VALIDATION) != null ||
                !newProof.sourceDisclosureAllowed() ||
                VisualKeyboardPolicy.proofOwnerRefusal(newProof, anchorIme) != null ||
                newCandidates.size != anchorCandidates.size ||
                !anchorCandidates.zip(newCandidates).all { (a, b) -> samePhysicalCandidate(a, b) } ||
                !pixelHashOk)
                return stop("keyboard_sequence_environment_changed")
            // The original image's node IDs are never reused as dispatch authority.
            // Rebind only explicitly proposed, unique keys after full recertification.
            recertifiedNodeIds.putAll(anchorCandidates.zip(newCandidates).associate { (a, b) -> a.id to b.id })
            editorIdentity = newerIdentity
            original = newer
            firstProof = newProof
        }
        if (autonomousProof != null) {
            if (autonomousProof.nonce.isBlank() ||
                autonomousProof.sessionId != session.id ||
                autonomousProof.sessionEpoch != session.epoch ||
                autonomousProof.observationId != original.id ||
                autonomousProof.visualId != firstProof.id) {
                return stop("autonomous_proof_binding_mismatch")
            }
        }
        val ime = original.frame.keyboard?.takeIf { it.readAllowed && it.interactAllowed }
            ?: return stop("keyboard_interaction_not_authorized")
        if (VisualKeyboardPolicy.proofOwnerRefusal(firstProof, ime) != null)
            return stop("keyboard_visual_owner_unverified")
        val editor = original.frame.inputTarget ?: return stop("keyboard_input_target_unverified")
        if (editor.id != original.frame.inputTargetId || !editor.focused ||
            !editor.editable || !editor.focusable || !editor.enabled || editor.password ||
            editor.sourcePackage != original.frame.packageName || editor.sourceWindowId != original.frame.windowId)
            return stop("keyboard_input_target_unverified")
        val prefix = parsedRequest.expectedPrefix
        if (prefix == null) {
            if (editor.text.isNotEmpty() || editor.selectionStart != 0 || editor.selectionEnd != 0)
                return stop("keyboard_empty_editor_required")
        } else {
            val checkpoint = keyboardCheckpoint
            if (!parsedRequest.reuseMaps || prefix.isEmpty() || editor.text != prefix ||
                editor.selectionStart != prefix.length || editor.selectionEnd != prefix.length ||
                checkpoint == null || checkpoint.session != session.id || checkpoint.epoch != session.epoch ||
                checkpoint.consent != consent || !KeyboardEditorContinuity.sameFocusedEditor(
                    checkpoint.frame, original.verificationFrame, allowAnonymousResize = false) ||
                !KeyboardEditorContinuity.sameValue(checkpoint.frame, original.verificationFrame))
                return stop("keyboard_sequence_prefix_unverified")
        }
        val activeIdentity = editorIdentity
            ?: InitialProofRenewalLedger.resolveEditorIdentity(original.verificationFrame).also {
                editorIdentity = it
            }
        val text = parsedRequest.text
        val plan = UnifiedInputPolicy.plan(editor, text, "keyboard", if (prefix == null) "empty" else "insert", false)
        if (plan.refusal != null) return stop(plan.refusal)
        val labels = HangulKeyComposer.labels(text)
        // A verified continuation may begin inside a still-composing Hangul
        // syllable (e.g. "가 ㄴ" + the physical ㅏ,Space keys -> "가 나 ").
        // The generic insertion planner validates permissions/selection but
        // concatenates literal request text; use the same per-key Hangul
        // predictor as the native post-check for this sequence's final echo.
        // No inferred effect is accepted: every key and the final editor/caret
        // are still independently verified against the live IME.
        val expectedFinalText = if (prefix == null) plan.resultText else
            labels.fold(editor.text) { current, label ->
                if (label == "Space") current + " " else HangulKeyComposer.append(current, label)
            }
        if (expectedFinalText.length > 2000 || InputPayloadPolicy.sensitive(expectedFinalText))
            return stop("sensitive_input_refused")
        val submitted = parsedRequest.steps
        if (!parsedRequest.reuseMaps && submitted == null) return stop("keyboard_steps_required")
        if (labels.size !in (if (parsedRequest.reuseMaps) 1 else 2)..6 || submitted != null && submitted.size != labels.size)
            return stop("keyboard_sequence_limit")
        val candidates = VisualSequenceCandidates.select(original.verificationFrame, labels)
        val byLabel = labels.distinct().zip(candidates).toMap()
        val witnesses = parsedRequest.layoutWitnessLabels
        if (witnesses != null && (!parsedRequest.reuseMaps || !VisualSequenceCandidates.witnessesLayout(
                original.verificationFrame, witnesses)))
            return stop("keyboard_sequence_layout_witness_mismatch")
        val imeBounds = KeyboardImageFallbackPolicy.bounds(firstProof.imeBounds)
            ?: return stop("keyboard_sequence_layout_unverified")
        fun layout(frame: ControlFrame) =
            KeyboardTouchLayout.fingerprint(VisualSequenceCandidates.layoutNodes(frame), imeBounds, ime)
        val initialLayout = layout(original.verificationFrame)
        if (initialLayout.isEmpty()) return stop("keyboard_sequence_layout_unverified")
        // Only unique native/resource identity survives across independent observations.
        val stableEditor = editor.nativeEditorId?.let { "native:$it" } ?: editor.resourceId.takeIf { id ->
            id.isNotEmpty() && original.verificationFrame.nodes.count {
                it.resourceId == id && it.className == editor.className &&
                    it.sourceWindowId == editor.sourceWindowId && it.sourcePackage == editor.sourcePackage
            } == 1
        }?.let { "resource:$it" }
        val owner = if (parsedRequest.reuseMaps && stableEditor != null) VisualKeyMapCache.Owner(session.id, session.epoch,
            consent, original.frame.configurationRevision, original.frame.windowContext, ime, stableEditor, editor.className)
            else null
        val layoutId = VisualKeyMapCache.Layout(initialLayout, firstProof.window, firstProof.imeBounds,
            firstProof.rotation, firstProof.image.width, firstProof.image.height)
        data class Step(val label: String, val originalNode: ControlNode, val crop: TapBounds, val bounds: TapBounds)
        val planned = mutableListOf<Step>()
        // Multiple occurrences of one physical key in the same certified frame
        // share one no-touch crop recovery and one budget charge.
        val initialCrops = mutableMapOf<Pair<Int, TapBounds>, TapBounds>()
        for ((i, label) in labels.withIndex()) {
            if (VisualSequenceCandidates.literal(label) == null) return stop("keyboard_sequence_literal_only")
            val node: ControlNode
            val crop: TapBounds
            if (submitted == null) {
                val map = owner?.let { visualKeyMaps.find(it, layoutId, label) }
                    ?: return stop("keyboard_sequence_key_map_miss")
                node = byLabel[label] ?: return stop("keyboard_sequence_candidate_not_unique")
                if (KeyboardImageFallbackPolicy.bounds(node.bounds) != map.screenBounds ||
                    node.keyboardImageCandidate != map.imageOnly) return stop("keyboard_sequence_candidate_changed")
                crop = map.crop
                mapHits++
            } else {
                val entry = submitted[i]
                if (entry.label != label) return stop("keyboard_sequence_literal_only")
                val id = entry.nodeId
                if (id !in originallyDisclosedNodeIds) return stop("keyboard_sequence_candidate_undisclosed")
                val liveId = if (recertifiedNodeIds.isEmpty()) id
                    else recertifiedNodeIds[id] ?: return stop("keyboard_sequence_candidate_undisclosed")
                node = original.frame.nodes.singleOrNull { it.id == liveId }
                    ?: return stop("keyboard_sequence_candidate_undisclosed")
                crop = entry.crop
            }
            if ((!node.visualKeyCandidate && !node.keyboardImageCandidate) ||
                node.sourceWindowId != ime.windowId || node.sourcePackage != ime.packageName)
                return stop("keyboard_sequence_candidate_unverified")
            if (node != byLabel[label]) return stop("keyboard_sequence_candidate_not_unique")
            val native = if (node.keyboardImageCandidate) KeyboardImageFallbackPolicy.key(label)
                else VisualKeyboardPolicy.identifyCandidate(node, ime)
            if (native?.label != label || native.kind !in
                setOf(KeyboardKeyPolicy.Kind.CHARACTER, KeyboardKeyPolicy.Kind.SPACE))
                return stop("keyboard_sequence_literal_unverified")
            VisualKeyboardPolicy.refusal(original.verificationFrame, node, "keyboard",
                label.takeIf { node.keyboardImageCandidate })?.let { return stop(it) }
            val nodeBounds = KeyboardImageFallbackPolicy.bounds(node.bounds)
                ?: return stop("keyboard_visual_bounds_invalid")
            val recoveryKey = node.id to crop
            val previouslyResolved = initialCrops[recoveryKey]
            val resolved = previouslyResolved ?: KeyboardSequencePixelProof.resolvedCrop(
                firstProof, crop, nodeBounds, imeBounds, node.keyboardImageCandidate)
            if (resolved == null) {
                pixelFailureStage = KeyboardSequencePixelProof.failure(
                    firstProof, crop, nodeBounds, imeBounds, node.keyboardImageCandidate)?.code
                    ?: "owned_touch_patch_not_available"
                pixelFailureKey = i + 1
                return stop("keyboard_sequence_pixels_unverified")
            }
            if (resolved != crop && previouslyResolved == null) {
                // No action has started. The replacement is rechecked by the
                // native selector; it is not a bypass of a masked pixel.
                if (!claimPreTouchRetry("initial_crop_recovery", "partial_crop_adjusted"))
                    return stopForClaimRejection("keyboard_sequence_recovery_budget_exhausted")
                partialCropRecoveries++
                usedFallback = true
            }
            initialCrops[recoveryKey] = resolved
            planned.add(Step(label, node, resolved, nodeBounds))
        }
        expectedImageOnlyCount = planned.count { it.originalNode.keyboardImageCandidate }
        val nativeSequenceLabels = planned
            .filterNot { it.originalNode.keyboardImageCandidate }
            .map { it.label }
            .distinct()
        if (autonomousProof != null) {
            if (submitted == null || autonomousProof.steps.size != planned.size) {
                return stop("autonomous_proof_steps_mismatch")
            }
            for ((i, step) in planned.withIndex()) {
                val pStep = autonomousProof.steps[i]
                if (pStep.label != step.label ||
                    pStep.nodeId != step.originalNode.id ||
                    pStep.imageOnly != step.originalNode.keyboardImageCandidate ||
                    pStep.crop != step.crop) {
                    return stop("autonomous_proof_step_mismatch")
                }
                val validMethod = if (step.originalNode.keyboardImageCandidate) {
                    pStep.method in setOf("space_glyph", "mlkit_ocr", "cache_reused")
                } else {
                    pStep.method == "native_structural_and_live_surface"
                }
                if (!validMethod) return stop("autonomous_proof_method_invalid")
                if (!step.originalNode.keyboardImageCandidate) {
                    val structural = NativeKeyboardStructuralCertification.verify(
                        original.verificationFrame, firstProof, step.originalNode,
                        step.label, nativeSequenceLabels, now(),
                    )
                    if (structural.crop == null) {
                        return stop(structural.failureStage ?: "keyboard_autonomous_structural_unverified")
                    }
                }
            }
        }
        // Symmetric fail-closed admission for reuse_key_map = true fresh-proof sequences AFTER all
        // request, layout, candidate, crop, and autonomous proof validations pass so invalid requests
        // and externally confirmed non-reuse sequences never mutate ledger state or exhaust slots.
        if (parsedRequest.reuseMaps && admittedLedgerHandle == null) {
            val freshAdmissionIdentity = activeIdentity
                ?: return stop("keyboard_input_target_unverified")
            when {
                freshAdmissionIdentity.primaryKey != null -> {
                    val reserve = initialProofRenewalLedger.reserveOrReject(freshAdmissionIdentity)
                    initialProofRenewalBudgetUsed = reserve.used
                    if (!reserve.allowed) {
                        initialProofRenewalBudgetReason = reserve.denialReason?.code
                        return stop(
                            when (reserve.denialReason) {
                                InitialProofRenewalDenialReason.UNKNOWN_OUTCOME_LOCKED -> "keyboard_goal_unknown_locked"
                                InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT -> "editor_identity_conflict"
                                else -> "initial_proof_renewal_budget_exhausted"
                            },
                        )
                    }
                    admittedLedgerHandle = reserve.handle
                }
                freshAdmissionIdentity.duplicateResourceKey != null -> {
                    if (initialProofRenewalLedger.isScopeUnknownLocked(freshAdmissionIdentity)) {
                        initialProofRenewalBudgetReason = InitialProofRenewalDenialReason.UNKNOWN_OUTCOME_LOCKED.code
                        return stop("keyboard_goal_unknown_locked")
                    }
                    initialProofRenewalLedger.recordObservedAmbiguity(freshAdmissionIdentity)
                    initialProofRenewalBudgetReason = InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT.code
                    return stop("editor_identity_conflict")
                }
                else -> {
                    val anonReserve = initialProofRenewalLedger.admitAnonymousFresh(freshAdmissionIdentity)
                    if (!anonReserve.allowed) {
                        initialProofRenewalBudgetReason = anonReserve.denialReason?.code
                        return stop(
                            when (anonReserve.denialReason) {
                                InitialProofRenewalDenialReason.UNKNOWN_OUTCOME_LOCKED -> "keyboard_goal_unknown_locked"
                                else -> "editor_identity_conflict"
                            },
                        )
                    }
                }
            }
        }
        if (submitted == null) {
            // Admit only the already verified candidates for this private request.
            // No new nodes/authority are exposed as reusable MCP observations.
            current = original.copy(frame = original.frame.copy(nodes = planned.map { it.originalNode }.distinct()))
        }
        var lastVerified = original.verificationFrame
        fun checkpoint(frame: ControlFrame) {
            if (reuseMaps) keyboardCheckpoint = checkpointFrame(frame)?.let {
                KeyboardCheckpoint(session.id, session.epoch, consent, it)
            }
        }
        fun cachedFollowUp(step: Step): Observation? {
            if (!port.validatesAtNativeBoundary || now() - firstProof.at !in 0L..10_000L ||
                !firstProof.sourceDisclosureAllowed()) return null
            val fresh = current?.verificationFrame?.copy(visual = firstProof) ?: return null
            if (!KeyboardEditorContinuity.sameFocusedEditor(lastVerified, fresh, allowAnonymousResize = false) ||
                !KeyboardEditorContinuity.sameValue(lastVerified, fresh) || fresh.touchContext != original.frame.touchContext ||
                layout(fresh) != initialLayout) return null
            val candidate = VisualSequenceCandidates.select(fresh, listOf(step.label)).singleOrNull() ?: return null
            return Observation(UUID.randomUUID().toString(), now(), fresh.copy(nodes = listOf(candidate)), session.epoch, fresh)
        }
        data class InvalidatedDisplayProof(val id: String, val generation: Long)
        var lastConfirmedProofId = firstProof.id
        var lastConfirmedDisplayGeneration = firstProof.displayGeneration
        val invalidatedProofIds = mutableSetOf<String>()
        var refresh = false
        if (autonomousProof != null && !port.beginAutonomousKeyboardSequence(
                autonomousProof.nonce, session.id, session.epoch, planned.size,
            )) {
            return stop("autonomous_sequence_ledger_unavailable")
        }
        try {
        for ((index, step) in planned.withIndex()) {
            pendingStepState = PendingKeyStepState.NOT_DISPATCHED
            pendingKeyIndex = index + 1
            stepStartedNs = System.nanoTime()
            // Preserve explicit per-action external recovery flag for Key 1 only;
            // never infer from cumulative budget episode start alone after a prior
            // recovered action (e.g. layout switch) already confirmed.
            var pendingKeyInRecovery = index == 0 && initialKeyInRecovery
            var touchCrop = step.crop
            var followUpAttempt = 0
            var recheckOf: InvalidatedDisplayProof? = null
            activeRecheckFlag = false
            while (true) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                if (!sessionCurrent()) return stop("control_session_changed_observe_again", unknown = touched)
                if (deadlineExpired()) return stop("six_key_sequence_deadline_exceeded", unknown = touched)
                if (recheckOf != null && !sameImageConsent())
                    return stop("keyboard_sequence_window_recheck_consent_changed", unknown = touched)
                val cached = if (refresh && reuseMaps && !usedFallback) cachedFollowUp(step) else null
                if (cached != null) current = cached
                if (refresh && cached == null) {
                    if (reuseMaps) usedFallback = true
                    renewals++
                    followUpAttempt++
                    val startedNs = System.nanoTime()
                    var postCheck: JsonObject? = null
                    val fresh = kotlinx.coroutines.withContext(KeyboardWindowTrace(index + 1, followUpAttempt, reuseMaps)) {
                        observe(includeImage = true, imageScope = "keyboard",
                            keyboardSequenceLabels = listOf(step.label),
                            onKeyboardPostCheckRefusal = { postCheck = it })
                    }
                    lastObserveElapsedMs = ((System.nanoTime() - startedNs) / 1_000_000L).coerceAtLeast(0L)
                    postCheck?.let { change ->
                        addBoundedPreservingEnds(postCheckRefusals, buildJsonObject {
                            put("key_index", index + 1)
                            put("read_attempt", followUpAttempt)
                            put("read_elapsed_ms", lastObserveElapsedMs)
                            put("change", change)
                        })
                    }
                    if (!fresh.success) {
                        val reason = (fresh.data["reason_code"] as? JsonPrimitive)?.contentOrNull
                            ?.takeIf { it.matches(Regex("[a-z][a-z0-9_]{0,79}")) }
                        recordAttemptFailure("follow_up_observe", index + 1, followUpAttempt, reason, postCheck, null)
                        emitKeyCheckpoint(PendingKeyStepState.NOT_DISPATCHED, index + 1, "observe_refused", outcomeUnknown = false)
                        // observe is read-only. Retry only the known post-capture tree race
                        // and share the request budget with pre-touch dispatch refusals.
                        // The next iteration still verifies the editor, value/caret, key
                        // geometry and live pixels before it can dispatch the pending step.
                        val recoverableCursorRace =
                            reason == "visual_post_keyboard_context_changed" &&
                                port.visualKeyboardContextMismatch()?.recoverableReadOnlyCursorRace == true
                        val liveAuth = sessionCurrent() && sameImageConsent()
                        if (!liveAuth) {
                            recordInnerRecoveryDecision(
                                "follow_up_observe", reason,
                                snapshotRejectionDecision(RecoveryRejectionReason.AUTHORITY_REVOKED, false),
                            )
                            return stop(authorityRevokedReason(), unknown = true, observationReason = reason)
                        }
                        if (deadlineExpired()) {
                            recordInnerRecoveryDecision(
                                "follow_up_observe", reason,
                                snapshotRejectionDecision(RecoveryRejectionReason.DEADLINE_EXCEEDED, true),
                            )
                            return stop("six_key_sequence_deadline_exceeded", unknown = touched, observationReason = reason)
                        }
                        if (!DisplayObservationRecoveryPolicy.isRecoverableReadOnlyObservationRefusal(
                                reason, recoverableCursorProofRace = recoverableCursorRace,
                            )) {
                            recordInnerRecoveryDecision(
                                "follow_up_observe", reason,
                                snapshotRejectionDecision(RecoveryRejectionReason.REASON_NOT_ALLOWLISTED, true),
                            )
                            return stop("keyboard_sequence_new_image_unavailable", observationReason = reason)
                        }
                        val failedStartGen = if (reason == "display_window_changed_during_capture") {
                            port.lastFailedDisplayCaptureGeneration()
                        } else null
                        if (reason == "display_window_changed_during_capture" &&
                            failedStartGen == null && (autonomous || recheckOf == null)) {
                            // Fail closed when no failed-capture start generation evidence exists:
                            // preserve raw observe reason and terminal integrity reason separately, UNKNOWN.
                            recordInnerRecoveryDecision(
                                "follow_up_observe", "failed_capture_generation_missing",
                                snapshotRejectionDecision(RecoveryRejectionReason.REASON_NOT_ALLOWLISTED, true),
                            )
                            return stop("failed_capture_generation_missing", unknown = true, observationReason = reason)
                        }
                        if (claimPreTouchRetry("follow_up_observe", reason, authorityActive = true)) {
                            // The capture was read-only. Discard the failed image, and
                            // on a window event demand a strictly newer generation than
                            // max(lastConfirmedDisplayGeneration, failedStartGen, prior recheck floor)
                            // and a fresh proof ID. Never replay the already verified preceding key.
                            pendingKeyInRecovery = true
                            if (reason == "display_window_changed_during_capture" && failedStartGen != null) {
                                val floorGen = maxOf(lastConfirmedDisplayGeneration, failedStartGen, recheckOf?.generation ?: -1L)
                                invalidatedProofIds.add(lastConfirmedProofId)
                                recheckOf = InvalidatedDisplayProof(lastConfirmedProofId, floorGen)
                                activeRecheckFlag = true
                            } else if (DisplayObservationRecoveryPolicy.isIsolatedCaptureTransientRefusal(reason)) {
                                // Require a brand-new proof ID on retry while preserving any existing
                                // monotonic recheckOf generation floor (never lowering/clearing it).
                                invalidatedProofIds.add(lastConfirmedProofId)
                                activeRecheckFlag = true
                            }
                            observationRetryReason = reason
                            emitKeyCheckpoint(PendingKeyStepState.NOT_DISPATCHED, index + 1, "observe_recovery_claimed", outcomeUnknown = false)
                            continue
                        }
                        return stopForClaimRejection("keyboard_sequence_new_image_unavailable", observationReason = reason)
                    }
                }
                val active = current ?: return stop("keyboard_observation_lost")
                val proof = active.frame.visual ?: return stop("keyboard_visual_required")
                if (!sessionCurrent() || active.epoch != original.epoch) {
                    recordInnerRecoveryDecision(
                        "in_flight_recovery_authority", "control_session_changed_observe_again",
                        snapshotRejectionDecision(RecoveryRejectionReason.AUTHORITY_REVOKED, false),
                    )
                    return stop("control_session_changed_observe_again", unknown = true)
                }
                if (!sameImageConsent()) {
                    val consentReason = if (recheckOf != null) {
                        "keyboard_sequence_window_recheck_consent_changed"
                    } else {
                        "screen_share_revoked"
                    }
                    recordInnerRecoveryDecision(
                        if (recheckOf != null) "window_recheck_consent" else "in_flight_recovery_consent",
                        consentReason,
                        snapshotRejectionDecision(RecoveryRejectionReason.AUTHORITY_REVOKED, false),
                    )
                    return stop(consentReason, unknown = true)
                }
                if (deadlineExpired()) return stop("six_key_sequence_deadline_exceeded", unknown = touched)
                // Re-verify admitted ledger handle on EVERY mid-loop re-observed or cached follow-up frame
                // before any OS dispatch (catches unique->duplicate resourceId, quarantine, UNKNOWN, drift).
                if (parsedRequest.reuseMaps && refresh) {
                    val freshIdentity = InitialProofRenewalLedger.resolveEditorIdentity(active.verificationFrame)
                    initialProofRenewalLedger.verifyAdmittedContinuation(admittedLedgerHandle, freshIdentity)?.let { denial ->
                        initialProofRenewalBudgetReason = denial.code
                        return stop(
                            when (denial) {
                                InitialProofRenewalDenialReason.UNKNOWN_OUTCOME_LOCKED -> "keyboard_goal_unknown_locked"
                                else -> "editor_identity_conflict"
                            },
                            unknown = false,
                        )
                    }
                    editorIdentity = freshIdentity
                }
                if (proof.id in invalidatedProofIds ||
                    ((recheckOf != null || pendingKeyInRecovery) && proof.displayGeneration < lastConfirmedDisplayGeneration)) {
                    lastProofFresh = false
                    return stop("keyboard_sequence_window_recheck_stale")
                }
                recheckOf?.let {
                    if (!DisplayObservationRecoveryPolicy.isFreshDisplayProof(it.id, it.generation, proof)) {
                        lastProofFresh = false
                        return stop("keyboard_sequence_window_recheck_stale")
                    }
                }
                lastProofFresh = true
                lastProofNewId = (index == 0 && !refresh) || proof.id != lastConfirmedProofId
                lastProofGenDelta = proof.displayGeneration - lastConfirmedDisplayGeneration
                if (active.frame.touchContext != original.frame.touchContext ||
                    !KeyboardEditorContinuity.sameFocusedEditor(lastVerified, active.verificationFrame,
                        allowAnonymousResize = recheckOf == null && !pendingKeyInRecovery) ||
                    proof.scope != "keyboard" || proof.sourceDisplayId != firstProof.sourceDisplayId ||
                    proof.sourceImeWindowId != firstProof.sourceImeWindowId ||
                    proof.window != firstProof.window || proof.rotation != firstProof.rotation ||
                    proof.imeBounds != firstProof.imeBounds ||
                    proof.image.width != firstProof.image.width || proof.image.height != firstProof.image.height ||
                    now() - proof.at !in 0L..10_000L || !proof.sourceDisclosureAllowed() ||
                    VisualKeyboardPolicy.proofOwnerRefusal(proof, ime) != null ||
                    (cached == null && layout(active.verificationFrame) != initialLayout))
                    return stop("keyboard_sequence_layout_or_target_changed")
                if (!KeyboardEditorContinuity.sameValue(lastVerified, active.verificationFrame))
                    return stop("keyboard_input_unconfirmed", unknown = touched)
                val node = active.frame.nodes.singleOrNull { candidate ->
                    candidate.bounds == step.originalNode.bounds &&
                        candidate.className == step.originalNode.className &&
                        candidate.description == step.originalNode.description &&
                        candidate.keyboardKey == step.originalNode.keyboardKey &&
                        candidate.visualKeyChildCount == step.originalNode.visualKeyChildCount &&
                        candidate.visualKeyCandidate == step.originalNode.visualKeyCandidate &&
                        candidate.keyboardImageCandidate == step.originalNode.keyboardImageCandidate &&
                        candidate.sourceWindowId == ime.windowId && candidate.sourcePackage == ime.packageName
                } ?: return stop("keyboard_sequence_candidate_changed")
                val resolved = KeyboardSequencePixelProof.resolvedCrop(
                    proof, touchCrop, step.bounds, imeBounds, node.keyboardImageCandidate)
                if (resolved == null) {
                    pixelFailureStage = KeyboardSequencePixelProof.failure(
                        proof, touchCrop, step.bounds, imeBounds, node.keyboardImageCandidate)?.code
                        ?: "owned_touch_patch_not_available"
                    pixelFailureKey = index + 1
                    return stop("keyboard_sequence_pixels_unverified")
                }
                if (resolved != touchCrop) {
                    if (!claimPreTouchRetry("partial_crop_recovery", "partial_crop_adjusted", authorityActive = sessionCurrent() && sameImageConsent()))
                        return stopForClaimRejection("keyboard_sequence_recovery_budget_exhausted")
                    pendingKeyInRecovery = true
                    touchCrop = resolved
                    partialCropRecoveries++
                    usedFallback = true
                }
                VisualKeyboardPolicy.refusal(active.verificationFrame, node, "keyboard",
                    step.label.takeIf { node.keyboardImageCandidate })?.let { return stop(it) }
                if (autonomousProof != null && !node.keyboardImageCandidate) {
                    val liveStructural = NativeKeyboardStructuralCertification.verify(
                        active.verificationFrame, proof, node, step.label, nativeSequenceLabels, now(),
                    )
                    if (liveStructural.crop == null) {
                        return stop("keyboard_autonomous_structural_recheck_failed", unknown = touched)
                    }
                }
                // Explicit precedence: Authority/Consent Revocation > Hard Deadline > In-flight Recovery Elapsed.
                if (!sessionCurrent() || !sameImageConsent()) {
                    val authReason = authorityRevokedReason()
                    recordInnerRecoveryDecision(
                        "in_flight_recovery_pre_dispatch", authReason,
                        snapshotRejectionDecision(RecoveryRejectionReason.AUTHORITY_REVOKED, false),
                    )
                    return stop(authReason, unknown = true)
                }
                if (deadlineExpired()) return stop("six_key_sequence_deadline_exceeded", unknown = touched)
                if (pendingKeyInRecovery && externalRecoveryBudget != null && !externalRecoveryBudget.withinWindow()) {
                    recordInnerRecoveryDecision(
                        "in_flight_recovery_pre_dispatch", observationRetryReason ?: "recovery_episode_elapsed_budget",
                        snapshotRejectionDecision(RecoveryRejectionReason.ELAPSED_BUDGET, true),
                    )
                    return stop("keyboard_sequence_recovery_budget_exhausted", observationReason = "elapsed_budget")
                }
                keyboardCheckpoint = null // Uncertain dispatch or cancellation must leave no resume authority.
                val actionInput = buildJsonObject {
                    put("session_id", session.id); put("observation_id", active.id)
                    put("action", "visual_key"); put("node_id", node.id)
                    put("visual_id", proof.id); put("visual_target_confirmed", autonomousProof == null)
                    put("image_rect", JsonArray(listOf(touchCrop.left, touchCrop.top,
                        touchCrop.right, touchCrop.bottom).map { JsonPrimitive(it) }))
                    if (node.keyboardImageCandidate) put("image_key_label", step.label)
                }
                val isCurrentKeyRecovering = pendingKeyInRecovery
                val nativeBoundaryRefusal: () -> String? = {
                    when {
                        !sessionCurrent() -> "control_session_changed_observe_again"
                        !sameImageConsent() -> "screen_share_revoked"
                        deadlineExpired() -> "six_key_sequence_deadline_exceeded"
                        isCurrentKeyRecovering && externalRecoveryBudget != null && !externalRecoveryBudget.withinWindow() ->
                            "recovery_episode_elapsed_budget"
                        else -> null
                    }
                }
                val dispatchContext: kotlin.coroutines.CoroutineContext = if (autonomousProof != null) {
                    KeyboardWindowTrace(index + 1, followUpAttempt, reuseMaps) + AutonomousKeyboardDispatchContext(
                        nonce = UUID.randomUUID().toString(),
                        sequenceNonce = autonomousProof.nonce,
                        sessionId = session.id,
                        epoch = session.epoch,
                        observationId = active.id,
                        visualId = proof.id,
                        stepIndex = index,
                        nodeId = node.id,
                        label = step.label,
                        imageOnly = node.keyboardImageCandidate,
                        expectedNativeLabels = nativeSequenceLabels.toSet(),
                        preTouchBoundaryRefusal = nativeBoundaryRefusal,
                    )
                } else {
                    KeyboardWindowTrace(index + 1, followUpAttempt, reuseMaps) + PreTouchBoundaryGuard(nativeBoundaryRefusal)
                }
                // Mandatory durable crash-safe boundary BEFORE OS dispatch: fail closed with
                // ZERO OS submission if the write-ahead UNKNOWN checkpoint cannot be durably persisted.
                val durableBoundarySaved = emitKeyCheckpoint(
                    PendingKeyStepState.DISPATCHED_UNCONFIRMED,
                    index + 1,
                    "pre_dispatch_boundary",
                    outcomeUnknown = true,
                    knownSubmitted = false,
                )
                if (!durableBoundarySaved) {
                    pendingStepState = PendingKeyStepState.NOT_DISPATCHED
                    recordAttemptFailure("pre_dispatch_checkpoint", index + 1, followUpAttempt, "pre_dispatch_checkpoint_write_failed")
                    return stop("pre_dispatch_checkpoint_write_failed", unknown = false)
                }
                val dispatchStartedNs = System.nanoTime()
                val result = try {
                    kotlinx.coroutines.withContext(dispatchContext) {
                        actionNative(actionInput, active)
                    }
                } catch (t: Throwable) {
                    // Conservative: an exception or cancellation during native dispatch cannot prove no touch occurred.
                    pendingStepState = PendingKeyStepState.DISPATCHED_UNCONFIRMED
                    initialProofRenewalLedger.markUnknown(editorIdentity, admittedLedgerHandle)
                    throw t
                }
                lastDispatchElapsedMs = ((System.nanoTime() - dispatchStartedNs) / 1_000_000L).coerceAtLeast(0L)
                val attempted = result.data["action_attempted"]?.jsonPrimitive?.booleanOrNull
                val unknown = result.data["outcome_unknown"]?.jsonPrimitive?.booleanOrNull
                val reason = result.data["reason_code"]?.jsonPrimitive?.content ?: "keyboard_input_unconfirmed"
                val sourceFailure = if (reason == VISUAL_SOURCE_REFUSED)
                    result.data["visual_source_failure"] as? JsonObject else null
                val sourceStage = sourceFailure?.get("stage")?.jsonPrimitive?.contentOrNull
                val sourceCondition = sourceFailure?.get("condition")?.jsonPrimitive?.contentOrNull
                val nativeDisplayInvalidation =
                    reason == "display_window_changed_during_capture" ||
                        reason == "display_window_changed_since_observation" ||
                        (reason == VISUAL_SOURCE_REFUSED &&
                            sourceStage in setOf(
                                VisualSourceStage.ACTION_VALIDATION.code,
                                VisualSourceStage.NATIVE_ACTION_VALIDATION.code,
                            ) &&
                            sourceCondition == VisualSourceCondition.DISPLAY_WINDOW_CHANGED.code)
                val recoverableCursorRace =
                    reason == "visual_post_keyboard_context_changed" &&
                        port.visualKeyboardContextMismatch()?.recoverableReadOnlyCursorRace == true
                // Only classify DISPATCHED_UNCONFIRMED from actual native attempted/unknown evidence,
                // never from invoking actionNative alone (pre-touch refusals stay NOT_DISPATCHED).
                if (attempted != false || unknown != false) {
                    pendingStepState = PendingKeyStepState.DISPATCHED_UNCONFIRMED
                }
                touched = touched || attempted == true
                var verified = current?.verificationFrame
                if (!result.success || result.data["app_result_verified"]?.jsonPrimitive?.booleanOrNull != true) {
                    recordAttemptFailure("native_action", index + 1, followUpAttempt, reason, null, sourceFailure)
                    if (attempted == false && unknown == false) {
                        emitKeyCheckpoint(PendingKeyStepState.NOT_DISPATCHED, index + 1, "pre_touch_refused", outcomeUnknown = false)
                        checkpoint(lastVerified)
                        val liveAuth = sessionCurrent() && sameImageConsent()
                        if (!liveAuth || reason == "control_session_changed_observe_again" || reason == "screen_share_revoked") {
                            val authReason = when {
                                reason == VISUAL_SOURCE_REFUSED -> VISUAL_SOURCE_REFUSED
                                !sessionCurrent() || reason == "control_session_changed_observe_again" -> "control_session_changed_observe_again"
                                else -> "screen_share_revoked"
                            }
                            recordInnerRecoveryDecision(
                                "native_pre_touch_authority", authReason,
                                snapshotRejectionDecision(RecoveryRejectionReason.AUTHORITY_REVOKED, false),
                            )
                            return stop(authReason, unknown = true, visualSourceFailure = sourceFailure)
                        }
                        if (reason == "six_key_sequence_deadline_exceeded" || deadlineExpired()) {
                            recordInnerRecoveryDecision(
                                "native_pre_touch_deadline", reason,
                                snapshotRejectionDecision(RecoveryRejectionReason.DEADLINE_EXCEEDED, true),
                            )
                            return stop("six_key_sequence_deadline_exceeded", unknown = touched, visualSourceFailure = sourceFailure)
                        }
                        if (reason == "recovery_episode_elapsed_budget") {
                            recordInnerRecoveryDecision(
                                "native_pre_touch_in_flight_recovery", reason,
                                snapshotRejectionDecision(RecoveryRejectionReason.ELAPSED_BUDGET, true),
                            )
                            return stop("keyboard_sequence_recovery_budget_exhausted", observationReason = "elapsed_budget")
                        }
                        // Share the bounded request budget with other pre-touch retries.
                        // Do not rescue a lost callback or reuse the invalidated image.
                        // Both sequence modes may recertify a confirmed no-touch refusal.
                        // Multiple display invalidations may use the remaining
                        // request budget. Each loop must recapture a NEW image with a newer
                        // generation and reverify editor, caret, IME, window, geometry and pixels.
                        if (nativeDisplayInvalidation && port.validatesAtNativeBoundary) {
                            val failedGen = maxOf(
                                proof.displayGeneration,
                                port.lastFailedDisplayCaptureGeneration() ?: -1L,
                                lastConfirmedDisplayGeneration,
                                recheckOf?.generation ?: -1L,
                            )
                            if (failedGen < 0L) {
                                recordInnerRecoveryDecision(
                                    "native_pre_touch_display_change", "failed_capture_generation_missing",
                                    snapshotRejectionDecision(RecoveryRejectionReason.REASON_NOT_ALLOWLISTED, true),
                                )
                                return stop("failed_capture_generation_missing", unknown = true, observationReason = reason, visualSourceFailure = sourceFailure)
                            } else if (claimPreTouchRetry("native_pre_touch_display_change", reason, authorityActive = true)) {
                                pendingKeyInRecovery = true
                                displayWindowRechecks++
                                displayWindowRecheckKey = index + 1
                                invalidatedProofIds.add(proof.id)
                                recheckOf = InvalidatedDisplayProof(proof.id, failedGen)
                                activeRecheckFlag = true
                                usedFallback = true
                                refresh = true
                                emitKeyCheckpoint(PendingKeyStepState.NOT_DISPATCHED, index + 1, "native_display_recovery", outcomeUnknown = false)
                                continue
                            } else if (lastClaimRejection == RecoveryRejectionReason.AUTHORITY_REVOKED ||
                                lastClaimRejection == RecoveryRejectionReason.DEADLINE_EXCEEDED) {
                                return stopForClaimRejection(reason, visualSourceFailure = sourceFailure)
                            }
                        } else if ((reason == "visual_post_screen_changed" || recoverableCursorRace) &&
                            port.validatesAtNativeBoundary) {
                            if (claimPreTouchRetry("native_pre_touch_post_check", reason, authorityActive = true)) {
                                pendingKeyInRecovery = true
                                usedFallback = true
                                refresh = true
                                emitKeyCheckpoint(PendingKeyStepState.NOT_DISPATCHED, index + 1, "native_post_check_recovery", outcomeUnknown = false)
                                continue
                            } else if (lastClaimRejection == RecoveryRejectionReason.AUTHORITY_REVOKED ||
                                lastClaimRejection == RecoveryRejectionReason.DEADLINE_EXCEEDED) {
                                return stopForClaimRejection(reason, visualSourceFailure = sourceFailure)
                            }
                        } else if (DisplayObservationRecoveryPolicy.isIsolatedCaptureTransientRefusal(reason) &&
                            port.validatesAtNativeBoundary) {
                            // Exact narrow allowlist for display_isolated_screenshot_timeout and
                            // display_isolated_screenshot_throttled: require a fresh proof ID and
                            // full recertification on ONLY the pending key while preserving any
                            // active monotonic recheckOf generation floor.
                            if (claimPreTouchRetry("native_pre_touch_isolated_capture", reason, authorityActive = true)) {
                                pendingKeyInRecovery = true
                                invalidatedProofIds.add(proof.id)
                                activeRecheckFlag = true
                                observationRetryReason = reason
                                usedFallback = true
                                refresh = true
                                emitKeyCheckpoint(PendingKeyStepState.NOT_DISPATCHED, index + 1, "native_isolated_capture_recovery", outcomeUnknown = false)
                                continue
                            } else if (lastClaimRejection == RecoveryRejectionReason.AUTHORITY_REVOKED ||
                                lastClaimRejection == RecoveryRejectionReason.DEADLINE_EXCEEDED) {
                                return stopForClaimRejection(reason, visualSourceFailure = sourceFailure)
                            }
                        } else if (cached != null && reason in setOf("screen_changed", "visual_pixels_or_geometry_changed",
                                "visual_revalidation_failed")) {
                            if (claimPreTouchRetry("native_pre_touch_cached_fallback", reason, authorityActive = true)) {
                                pendingKeyInRecovery = true
                                usedFallback = true
                                refresh = true
                                continue
                            } else if (lastClaimRejection == RecoveryRejectionReason.AUTHORITY_REVOKED ||
                                lastClaimRejection == RecoveryRejectionReason.DEADLINE_EXCEEDED) {
                                return stopForClaimRejection(reason, visualSourceFailure = sourceFailure)
                            }
                        } else if (reason == "screen_changed") {
                            if (claimPreTouchRetry("native_pre_touch_screen_changed", reason, authorityActive = true)) {
                                pendingKeyInRecovery = true
                                refresh = true
                                continue
                            } else if (lastClaimRejection == RecoveryRejectionReason.AUTHORITY_REVOKED ||
                                lastClaimRejection == RecoveryRejectionReason.DEADLINE_EXCEEDED) {
                                return stopForClaimRejection(reason, visualSourceFailure = sourceFailure)
                            }
                        } else {
                            recordInnerRecoveryDecision(
                                "native_pre_touch_refusal", reason,
                                snapshotRejectionDecision(RecoveryRejectionReason.REASON_NOT_ALLOWLISTED, true),
                            )
                        }
                    }
                    // An exact ASCII echo can settle a lost acknowledgement, never
                    // a possibly composing Hangul deliverable or ambiguous target.
                    // Require two independent post-reads for the same pending key.
                    val asciiKey = step.label == "Space" || step.label.singleOrNull()?.let { it.code in 33..126 } == true
                    val asciiValue = lastVerified.inputTarget?.text?.all { it.code in 32..126 } == true
                    fun confirmsPending(read: ControlFrame) =
                        ControlResultPolicy.verify("visual_key", active.verificationFrame, read, node, actionInput)
                            .let { it.confirmed && it.goalVerified }
                    val firstRead = verified
                    verified = if (reuseMaps && attempted == true && unknown == true && asciiKey && asciiValue &&
                        sessionCurrent() && firstRead != null && confirmsPending(firstRead)) {
                        val independent = port.capture()
                        independent.takeIf {
                            KeyboardEditorContinuity.sameFocusedEditor(firstRead, it, allowAnonymousResize = false) &&
                                KeyboardEditorContinuity.sameValue(firstRead, it) &&
                                confirmsPending(it)
                        }
                    } else null
                    if (verified == null) {
                        if (attempted == true) {
                            emitKeyCheckpoint(
                                PendingKeyStepState.DISPATCHED_UNCONFIRMED,
                                index + 1,
                                "dispatched_outcome_unknown",
                                outcomeUnknown = true,
                                knownSubmitted = true,
                            )
                        }
                        return stop(reason, unknown = attempted != false || unknown != false || !sessionCurrent() && touched,
                            visualSourceFailure = sourceFailure)
                    }
                    resolvedAcknowledgements++
                    usedFallback = true
                    publish(verified)
                }
                val confirmedFrame = verified
                    ?: return stop("keyboard_postcondition_unavailable", unknown = attempted == true)
                if (!sessionCurrent() || !sameImageConsent()) return stop(authorityRevokedReason(), unknown = true)
                pendingStepState = PendingKeyStepState.CONFIRMED
                if (parsedRequest.reuseMaps) {
                    val confirmedIdentity = InitialProofRenewalLedger.resolveEditorIdentity(confirmedFrame)
                    initialProofRenewalLedger.verifyAdmittedContinuation(admittedLedgerHandle, confirmedIdentity)?.let { denial ->
                        val isUnknownDenial = denial == InitialProofRenewalDenialReason.UNKNOWN_OUTCOME_LOCKED
                        keyboardCheckpoint = null
                        initialProofRenewalBudgetReason = denial.code
                        admittedLedgerHandle = null
                        return stop(
                            if (isUnknownDenial) "keyboard_goal_unknown_locked" else "editor_identity_conflict",
                            unknown = isUnknownDenial,
                        )
                    }
                    editorIdentity = confirmedIdentity
                }
                lastVerified = confirmedFrame
                lastConfirmedProofId = proof.id
                lastConfirmedDisplayGeneration = maxOf(lastConfirmedDisplayGeneration, proof.displayGeneration)
                checkpoint(confirmedFrame)
                confirmed++
                emitKeyCheckpoint(PendingKeyStepState.CONFIRMED, index + 1, "key_confirmed", outcomeUnknown = false, knownSubmitted = true)
                if (autonomousProof != null) {
                    port.advanceAutonomousKeyboardStep(autonomousProof.nonce, index)
                }
                if (cached != null) reusedKeySteps++
                if (owner != null && submitted != null) {
                    if (visualKeyMaps.remember(owner, layoutId, step.label, VisualKeyMapCache.Entry(
                            step.bounds, touchCrop, node.keyboardImageCandidate))) mapsLearned++
                    mapEntriesConfirmed++
                }
                if (node.keyboardImageCandidate) imageOnlyConfirmed++
                if (step.label == "Space" && node.keyboardImageCandidate) imageFallbackSpaces++
                refresh = true
                break
            }
        }
        } finally {
            if (autonomousProof != null) {
                port.endAutonomousKeyboardSequence(autonomousProof.nonce)
            }
        }
        // Read only: a transient echo can be replaced by an autocomplete value
        // even after the last gesture. Never infer the buffer from its prefix.
        // Separate bounded read-only postcondition re-observation (max 2 passive retries,
        // zero touch replay, never consumes pre-dispatch budget; fail-closed UNKNOWN if unprovable).
        pendingStepState = PendingKeyStepState.FINAL_READ
        pendingKeyIndex = null
        emitKeyCheckpoint(PendingKeyStepState.FINAL_READ, null, "final_read_start", outcomeUnknown = false)
        if (!sessionCurrent() || !sameImageConsent()) return stop(authorityRevokedReason(), unknown = true)
        if (deadlineExpired()) return stop("six_key_sequence_deadline_exceeded", unknown = true)
        var finalFrame = port.capture()
        var postReadRetries = 0
        while (finalFrame.reason != null &&
            DisplayObservationRecoveryPolicy.isRecoverableRecaptureReason(finalFrame.reason) &&
            postReadRetries < 2 && sessionCurrent() && sameImageConsent() && !deadlineExpired()
        ) {
            postReadRetries++
            finalFrame = port.capture()
        }
        if (!sessionCurrent() || !sameImageConsent()) return stop(authorityRevokedReason(), unknown = true)
        val result = finalFrame.inputTarget
        if (!KeyboardEditorContinuity.sameFocusedEditor(lastVerified, finalFrame,
                allowAnonymousResize = true) || !KeyboardEditorContinuity.sameValue(lastVerified, finalFrame) ||
            result == null || result.text != expectedFinalText ||
            result.selectionStart != expectedFinalText.length || result.selectionEnd != expectedFinalText.length)
            return stop("keyboard_final_text_unconfirmed", unknown = touched)
        if (parsedRequest.reuseMaps) {
            val finalIdentity = InitialProofRenewalLedger.resolveEditorIdentity(finalFrame)
            initialProofRenewalLedger.verifyAdmittedContinuation(admittedLedgerHandle, finalIdentity)?.let { denial ->
                val isUnknownDenial = denial == InitialProofRenewalDenialReason.UNKNOWN_OUTCOME_LOCKED
                keyboardCheckpoint = null
                initialProofRenewalBudgetReason = denial.code
                admittedLedgerHandle = null
                return stop(
                    if (isUnknownDenial) "keyboard_goal_unknown_locked" else "editor_identity_conflict",
                    unknown = isUnknownDenial,
                )
            }
            editorIdentity = finalIdentity
        }
        val activeToken = ControlSession.ActiveToken(parsedRequest.sessionId, anchorEpoch)
        if (!allowed() || port.session() !== session || !sessionCurrent() || !sameImageConsent()) {
            keyboardCheckpoint = null
            current = null
            return stop(authorityRevokedReason(), unknown = true)
        }
        editorIdentity?.takeIf { it.primaryKey != null }?.let { identity ->
            initialProofRenewalBudgetUsed = initialProofRenewalLedger.usedFor(identity)
        }
        // The final read, not the earlier transient postcondition, owns the next observation.
        publish(finalFrame)
        val finalObservationId = current?.id
        checkpoint(finalFrame)
        // Outer pre-lock check for external control/port switch; never called inside monitors.
        if (!allowed() || port.session() !== session) {
            keyboardCheckpoint = null
            current = null
            return stop(authorityRevokedReason(), unknown = true)
        }
        // Single strict lock order: ControlSession -> ImageRevocationAuthority -> InitialProofRenewalLedger.
        // Critical section performs ONLY pure, short in-memory ordinal advancement (no I/O, OS calls,
        // session transitions, allowed()/port.session() lookups, or external callbacks).
        val needsProgressCommit = parsedRequest.reuseMaps && admittedLedgerHandle != null && confirmed > 0
        val committedProgress: Boolean? = session.commitIfCurrentActive(activeToken) {
            ai.closepaw.security.ImageRevocationAuthority.commitIfEpochCurrent(consent) {
                if (needsProgressCommit) {
                    initialProofRenewalLedger.recordConfirmedProgress(admittedLedgerHandle, confirmed)
                } else {
                    true
                }
            }
        }
        if (committedProgress == null) {
            keyboardCheckpoint = null
            current = null
            return stop(authorityRevokedReason(), unknown = true)
        }
        if (!committedProgress) {
            keyboardCheckpoint = null
            current = null
            val ledgerLocked = editorIdentity?.let { initialProofRenewalLedger.isScopeUnknownLocked(it) } == true
            initialProofRenewalBudgetReason = if (ledgerLocked) {
                InitialProofRenewalDenialReason.UNKNOWN_OUTCOME_LOCKED.code
            } else {
                InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT.code
            }
            admittedLedgerHandle = null
            return stop(
                if (ledgerLocked) "keyboard_goal_unknown_locked" else "editor_identity_conflict",
                unknown = ledgerLocked,
            )
        }
        return OperationResult(summary = "Exact bounded visual keyboard sequence confirmed.",
            data = buildJsonObject {
                metrics()
                put("input_method", "visual_keyboard_sequence")
                put("confirmation_mode", confirmationMode)
                put("external_visual_review_confirmed", externalVisualReviewConfirmed)
                if (autonomous) {
                    put("native_keys_semantically_ocr_verified", false)
                    put("image_only_keys_pixel_role_verified",
                        expectedImageOnlyCount > 0 && imageOnlyConfirmed == expectedImageOnlyCount)
                }
                put("action_attempted", touched); put("outcome_unknown", false)
                put("app_result_verified", true); put("completed_keys", confirmed)
                observationRetryReason?.let { put("observation_retry_reason_code", it) }
                put("confirmed_image_fallback_spaces", imageFallbackSpaces)
                finalObservationId?.let { put("observation_id", it) }
            })
    }

    private suspend fun actionNative(input: JsonObject, observation: Observation): OperationResult {
        val started = now()
        val startedNs = System.nanoTime()
        // Consume before any native side effect, including failure, cancellation and lost transport.
        VisualImageCache.remove(observation.frame.visual?.id)
        current = null
        if (observation.epoch != (port.session()?.epoch ?: 0L)) return failure("control_session_changed_observe_again")
        if (now() - observation.at !in 0L..60_000L) return failure("observation_expired")
        if (chainActions >= 20 || now() - chainStarted !in 0L..180_000L || noProgress >= 3)
            return failure("control_chain_limit_observe_again")
        val action = input["action"]?.jsonPrimitive?.content.orEmpty()
        if (action !in setOf("click", "tap", "long_press", "type", "input", "terminal_input", "terminal_submit", "focus", "key", "scroll", "visual_tap", "visual_long_press", "visual_drag", "visual_scroll", "visual_key", "expand", "collapse", "home", "back", "open_app")) return failure("unsupported_action")
        val imageLabel = (input["image_key_label"] as? JsonPrimitive)?.contentOrNull
        if (imageLabel != null && action != "visual_key") return failure("keyboard_image_label_unexpected")
        val pending = pendingTerminal
        pendingTerminal = null // Submission authority is single-use, including failures.
        val candidate = observation.frame.nodes.singleOrNull { it.id == input["node_id"]?.jsonPrimitive?.intOrNull }
        val issued = pending?.takeIf { action == "terminal_submit" && candidate != null &&
            it.epoch == observation.epoch && now()-it.at in 0L..60_000L &&
            it.frame.packageName == observation.frame.packageName && it.frame.windowId == observation.frame.windowId &&
            it.node.resourceId == candidate.resourceId && it.node.className == candidate.className &&
            it.node.bounds == candidate.bounds && it.node.sourcePackage == candidate.sourcePackage &&
            it.node.sourceWindowId == candidate.sourceWindowId && it.proof.pending == candidate.terminal }?.proof
        val frame = observation.frame.copy(terminalSubmission = issued)
        if (!port.validatesAtNativeBoundary) {
            val fresh = port.capture()
            GenericControlActionPolicy.refusal(frame, fresh, action)?.let {
                return failure(it, GenericControlActionPolicy.validationScope(action), fresh.windowDiagnostics)
            }
        }
        if (action.startsWith("visual_")) {
            val proof = frame.visual ?: return failure("visual_observation_required")
            if (action == "visual_key") {
                val trace = kotlinx.coroutines.currentCoroutineContext()[KeyboardWindowTrace]
                val mark = if (trace != null && proof.displayGeneration >= 0)
                    DisplayWindowChangeJournal.Mark(proof.displayGeneration, System.nanoTime(), trace.keyIndex, trace.readAttempt)
                else null
                proof.sourceFailure(VisualSourceStage.ACTION_VALIDATION)?.let { failure ->
                    val enriched = if (failure.condition == VisualSourceCondition.DISPLAY_WINDOW_CHANGED) {
                        failure.copy(windowEvents = port.summarizeDisplayWindowChangesFor(proof))
                    } else failure
                    return failure(VISUAL_SOURCE_REFUSED, visualSourceFailure = enriched)
                }
                trace?.mark = mark
            } else if (!proof.sourceDisclosureAllowed()) return failure(VISUAL_SOURCE_REFUSED)
            if (!VisualActionPolicy.scopeAllowed(action,proof.scope)) return failure("visual_scope_mismatch")
            val dispatchCtx = kotlinx.coroutines.currentCoroutineContext()[AutonomousKeyboardDispatchContext]
            val externalConfirmed = input["visual_target_confirmed"]?.jsonPrimitive?.booleanOrNull == true
            if (dispatchCtx != null && externalConfirmed) return failure("visual_proof_invalid_or_expired")
            val activeSession = port.session()
            val targetId = input["node_id"]?.jsonPrimitive?.intOrNull
            val targetNode = frame.nodes.singleOrNull { it.id == targetId }
            val expectedLabelMatches = if (targetNode?.keyboardImageCandidate == true) {
                imageLabel == dispatchCtx?.label
            } else {
                imageLabel == null && targetNode?.keyboardKey == dispatchCtx?.label
            }
            val autonomousConfirmed = action == "visual_key" && !externalConfirmed &&
                port.allowsAutonomousDebugKeyboardProof && dispatchCtx != null &&
                dispatchCtx.nonce.isNotBlank() && dispatchCtx.sequenceNonce.isNotBlank() &&
                input["observation_id"]?.jsonPrimitive?.contentOrNull == dispatchCtx.observationId &&
                dispatchCtx.observationId == observation.id &&
                dispatchCtx.visualId == proof.id &&
                dispatchCtx.sessionId == activeSession?.id &&
                dispatchCtx.epoch == activeSession.epoch &&
                dispatchCtx.epoch == observation.epoch &&
                targetId != null && dispatchCtx.nodeId == targetId &&
                targetNode != null && dispatchCtx.imageOnly == targetNode.keyboardImageCandidate &&
                expectedLabelMatches
            if (input["visual_id"]?.jsonPrimitive?.content != proof.id || !(externalConfirmed || autonomousConfirmed) ||
                now() - proof.at !in 0L..VisualActionPolicy.maxProofAgeMs(proof)) {
                return failure(
                    "visual_proof_invalid_or_expired",
                    extra = buildJsonObject {
                        put("observation_age_ms", (started - observation.at).coerceAtLeast(0))
                        put("proof_age_ms", (started - proof.at).coerceAtLeast(0))
                    },
                )
            }
        }
        val id = input["node_id"]?.jsonPrimitive?.intOrNull
        val node = frame.nodes.singleOrNull { it.id == id }
        val visualSearch = action == "visual_key" && node?.let {
            VisualSearchPolicy.isSearch(VisualKeyboardPolicy.identifyCandidate(it, frame.keyboard))
        } == true
        if ("expected_search_query" in input && !visualSearch) return failure("keyboard_search_query_unexpected")
        if (action in setOf("click", "tap", "long_press", "type", "input", "terminal_input", "terminal_submit", "focus", "key", "visual_key", "scroll", "expand", "collapse")) {
            if (id == null) return failure("node_id_required")
            if (node == null) return failure("target_not_in_observation")
            if (!node.enabled || node.password) return failure("target_unavailable")
            if ((action in setOf("click", "tap") && !node.clickable) || (action == "long_press" && !node.longClickable)) return failure("target_not_clickable")
            if ((action == "expand" && !node.expandable) || (action == "collapse" && !node.collapsible)) return failure("native_action_unavailable")
            if (action == "scroll" && (!node.scrollable || input["direction"]?.jsonPrimitive?.content !in (node.scrollDirections + setOf("up", "down")))) return failure("target_not_scrollable")
            if ((node.keyboardKey.isNotEmpty() || node.keyboardImageCandidate) && action !in setOf("key", "visual_key"))
                return failure("keyboard_key_action_required")
            if (action == "visual_key") {
                VisualKeyboardPolicy.refusal(observation.verificationFrame, node, frame.visual?.scope.orEmpty(), imageLabel, input)
                    ?.let { return failure(it) }
            }
            if (action == "key") {
                if (frame.keyboard == null || !frame.keyboard.readAllowed || !frame.keyboard.interactAllowed || frame.inputTargetId == null || node.sourceWindowId != frame.keyboard.windowId ||
                    node.sourcePackage != frame.keyboard.packageName) return failure("keyboard_target_unverified")
                val field = frame.inputTarget ?: return failure("keyboard_target_unverified")
                if (!field.editable || !field.enabled || !field.focused || field.password || field.id != frame.inputTargetId || field.sourcePackage != frame.packageName ||
                    field.sourceWindowId != frame.windowId || field.text.length > 2000 || InputPayloadPolicy.sensitive(field.text)) return failure("keyboard_target_unverified")
                val key = KeyboardKeyPolicy.identify(node.text, node.description, node.className, node.clickable, node.textEntryKey)
                    ?: return failure("keyboard_key_unrecognized")
                if (field.editable && key.kind in setOf(KeyboardKeyPolicy.Kind.CHARACTER, KeyboardKeyPolicy.Kind.SPACE, KeyboardKeyPolicy.Kind.BACKSPACE) &&
                    KeyboardKeyPolicy.expectedText(field, key) == null) return failure("keyboard_literal_unverified")
                if (key.kind == KeyboardKeyPolicy.Kind.SUBMIT && input["submit_authorized"]?.jsonPrimitive?.booleanOrNull != true)
                    return failure("submission_authorization_required")
            }
            if (action == "focus" && !node.focusable) return failure("target_not_focusable")
            if (action == "terminal_submit") {
                TerminalInputPolicy.submitRefusal(node, input["text"]?.jsonPrimitive?.content.orEmpty(),
                    input["terminal_authorized"]?.jsonPrimitive?.booleanOrNull == true,
                    input["submit_authorized"]?.jsonPrimitive?.booleanOrNull == true, frame.terminalSubmission)?.let { return failure(it) }
            }
            if (action == "terminal_input") {
                TerminalInputPolicy.refusal(node, input["text"]?.jsonPrimitive?.content.orEmpty(),
                    input["terminal_authorized"]?.jsonPrimitive?.booleanOrNull == true,
                    input["terminal_force_authorized"]?.jsonPrimitive?.booleanOrNull == true)?.let { return failure(it) }
            }
            if (action == "input") {
                val plan = UnifiedInputPolicy.plan(node, input["text"]?.jsonPrimitive?.content.orEmpty(),
                    input["method"]?.jsonPrimitive?.content ?: "auto", input["mode"]?.jsonPrimitive?.content ?: "empty",
                    input["clipboard_consent"]?.jsonPrimitive?.booleanOrNull == true)
                plan.refusal?.let { return failure(it) }
            }
            if (action == "type" && (!node.editable || !node.empty || input["text"]?.jsonPrimitive?.content.isNullOrBlank())) return failure("draft_not_empty_or_not_editable")
        }
        if (action == "open_app" && input["package_name"]?.jsonPrimitive?.content.isNullOrBlank()) return failure("package_required")
        if (!allowed()) return failure("generic_control_disabled")
        chainActions++
        val validatedAtNs = System.nanoTime()
        val visualEpoch = port.session()?.epoch
        port.presentation(ControlSession.VisualPhase.EXECUTING, visualEpoch)
        val searchSession = if (visualSearch) {
            val requestedSession = input["session_id"]?.jsonPrimitive?.content
                ?: return failure("explicit_active_session_required")
            val active = port.session()?.takeIf { it.explicit && it.state == ControlSession.State.ACTIVE &&
                requestedSession == it.id && it.epoch == observation.epoch }
                ?: return failure("explicit_active_session_required")
            if (!active.reserveVisualSearch(requestedSession, observation.epoch)) return failure("keyboard_search_replay_refused")
            active to requestedSession
        } else null
        if (action.startsWith("visual_")) {
            val liveProof = frame.visual
            val dispatchNow = now()
            if (liveProof == null || dispatchNow - liveProof.at !in 0L..VisualActionPolicy.maxProofAgeMs(liveProof)) {
                searchSession?.let { (session, id) -> session.releaseVisualSearchIfNotAttempted(id, false) }
                return failure(
                    "visual_proof_invalid_or_expired",
                    extra = buildJsonObject {
                        put("observation_age_ms", (dispatchNow - observation.at).coerceAtLeast(0))
                        liveProof?.let { put("proof_age_ms", (dispatchNow - it.at).coerceAtLeast(0)) }
                    },
                )
            }
        }
        val prePerformImageConsentEpoch = ai.closepaw.security.ImageRevocationAuthority.currentEpoch
        fun postAuthorityCurrent() = allowed() &&
            ai.closepaw.security.ImageRevocationAuthority.currentEpoch == prePerformImageConsentEpoch
        val effect = controlSpan("native_action") { port.perform(frame, input, node) }
        searchSession?.let { (session, id) -> session.releaseVisualSearchIfNotAttempted(id, effect.attempted) }
        val performedAtNs = System.nanoTime()
        // After an attempted action even a negative native acknowledgement is not proof of no effect.
        val rawPost = if (effect.attempted) controlSpan("post_observation") { port.captureAfter(frame, input).copy(visual = null) } else null
        val post = if (rawPost != null && !postAuthorityCurrent()) {
            ControlFrame(
                packageName = "",
                windowId = -1,
                fingerprint = "",
                nodes = emptyList(),
                reason = "control_authority_revoked",
                visual = null,
                secureWindowChangedSubreason = rawPost.secureWindowChangedSubreason,
                postObserveDiagnostic = (rawPost.postObserveDiagnostic ?: PostObserveDiagnostic(
                    reads = 1,
                    stopReason = PostObserveStopReason.POLICY_REFUSAL,
                    secureWindowChangedSubreason = rawPost.secureWindowChangedSubreason,
                    ownerConsistent = false,
                )).copy(
                    stopReason = PostObserveStopReason.POLICY_REFUSAL,
                    ownerConsistent = false,
                ),
            )
        } else rawPost
        val observed = if (post != null && postAuthorityCurrent()) publish(post) else null
        val changed = post != null && post.reason == null &&
            (frame.fingerprint != post.fingerprint || frame.packageName != post.packageName || frame.windowId != post.windowId)
        noProgress = if (changed) 0 else noProgress + 1
        val verdict = controlSpan("result_validation") { ControlResultPolicy.verify(action, observation.verificationFrame, post, node, input) }
        val verified = effect.acknowledged && observed?.success == true && verdict.confirmed
        if (verified && action == "terminal_input" && node?.terminal != null && post != null) {
            val after = post.nodes.singleOrNull { it.resourceId == node.resourceId && it.className == node.className &&
                it.bounds == node.bounds && it.sourcePackage == node.sourcePackage && it.sourceWindowId == node.sourceWindowId }
            after?.terminal?.let { terminal ->
                TerminalInputPolicy.submission(node.terminal,terminal,input["text"]?.jsonPrimitive?.content.orEmpty())?.let { proof ->
                    pendingTerminal = PendingTerminal(proof,post,after,observation.epoch,now())
                }
            }
        }
        val resultReason = if (effect.attempted && effect.acknowledged && !verdict.confirmed) verdict.reason else effect.reason
        port.presentation(if (verified) ControlSession.VisualPhase.COMPLETED else ControlSession.VisualPhase.FAILED, visualEpoch)
        port.feedbackAtEpoch(if (verified) "화면 변화 확인 · 다음 단계 대기" else "결과 미확인 · 재관찰 필요", visualEpoch)
        val completedNs = System.nanoTime()
        val finalPostAuthorityCurrent = postAuthorityCurrent()
        if (!finalPostAuthorityCurrent && effect.attempted) current = null
        val finalVerified = verified && (!effect.attempted || finalPostAuthorityCurrent)
        val finalReason = if (effect.attempted && !finalPostAuthorityCurrent) "post_observation_unavailable" else resultReason
        val finalChanged = changed && finalPostAuthorityCurrent
        fun durationMs(startNs: Long, endNs: Long) = ((endNs - startNs) / 1_000_000L).coerceAtLeast(0L)
        var revokedBeforeObservationSerialize = false
        val payload = buildJsonObject {
            if (action == "input" && node != null) put("input_method", UnifiedInputPolicy.plan(node,
                input["text"]?.jsonPrimitive?.content.orEmpty(), input["method"]?.jsonPrimitive?.content ?: "auto",
                input["mode"]?.jsonPrimitive?.content ?: "empty", input["clipboard_consent"]?.jsonPrimitive?.booleanOrNull == true).method)
            if (action == "input" && input["clipboard_consent"]?.jsonPrimitive?.booleanOrNull == true)
                put("clipboard_policy", "explicit_replace_no_automatic_restore")
            put("observation_age_ms", (started - observation.at).coerceAtLeast(0))
            frame.visual?.let { put("proof_age_ms", (started - it.at).coerceAtLeast(0)) }
            put("validation_scope", GenericControlActionPolicy.validationScope(action))
            put("reason_code", finalReason)
            if (finalReason == VISUAL_SOURCE_REFUSED)
                effect.visualSourceFailure?.let { put("visual_source_failure", it.json()) }
            if (action == "key" || action == "visual_key") put("keyboard_key_origin", when {
                node?.keyboardImageCandidate == true -> "image_fallback"
                action == "visual_key" -> "accessibility_label_with_image"
                else -> "accessibility"
            })
            put("action_attempted", effect.attempted); put("action_acknowledged", effect.acknowledged)
            put("outcome_unknown", effect.attempted && !finalVerified); put("screen_changed", finalChanged)
            put("app_result_verified", finalVerified && verdict.goalVerified)
            put("feedback", when { !effect.attempted -> "not_attempted"; !finalVerified -> "outcome_unconfirmed";
                finalChanged -> "screen_change_observed"; else -> "postcondition_confirmed" })
            put("validation_location", if (port.validatesAtNativeBoundary) "native_boundary" else "engine_and_native")
            post?.postObserveDiagnostic?.let { diag ->
                val safeDiag = if (finalPostAuthorityCurrent) diag else diag.copy(
                    stopReason = PostObserveStopReason.POLICY_REFUSAL,
                    ownerConsistent = false,
                )
                put("post_observe_reads", safeDiag.reads)
                put("post_observe_stop_reason", safeDiag.stopReason.code)
                safeDiag.secureWindowChangedSubreason?.let { put("secure_window_changed_subreason", it.code) }
                put("post_observe_owner_consistent", safeDiag.ownerConsistent)
            }
            put("timing_clock_domain", "monotonic_process")
            put("timing_ms", buildJsonObject {
                put("validation", durationMs(startedNs, validatedAtNs))
                put("native_action", durationMs(validatedAtNs, performedAtNs))
                put("post_observation", durationMs(performedAtNs, completedNs))
                put("total", durationMs(startedNs, completedNs))
            })
            val includeObservation = observed != null && finalPostAuthorityCurrent && postAuthorityCurrent()
            if (includeObservation) {
                put("observation", observed.data)
            } else if (observed != null && finalPostAuthorityCurrent) {
                revokedBeforeObservationSerialize = true
            }
        }
        if (revokedBeforeObservationSerialize) {
            current = null
            return OperationResult(
                success = false,
                summary = "control_authority_revoked",
                data = buildJsonObject {
                    put("observation_age_ms", (started - observation.at).coerceAtLeast(0))
                    frame.visual?.let { put("proof_age_ms", (started - it.at).coerceAtLeast(0)) }
                    put("validation_scope", GenericControlActionPolicy.validationScope(action))
                    put("reason_code", "control_authority_revoked")
                    put("action_attempted", effect.attempted)
                    put("action_acknowledged", effect.acknowledged)
                    put("outcome_unknown", true)
                    put("screen_changed", false)
                    put("app_result_verified", false)
                    put("feedback", "outcome_unconfirmed")
                    put("validation_location", if (port.validatesAtNativeBoundary) "native_boundary" else "engine_and_native")
                    post?.postObserveDiagnostic?.let { diag ->
                        put("post_observe_reads", diag.reads)
                        put("post_observe_stop_reason", PostObserveStopReason.POLICY_REFUSAL.code)
                        diag.secureWindowChangedSubreason?.let { put("secure_window_changed_subreason", it.code) }
                        put("post_observe_owner_consistent", false)
                    }
                    put("timing_clock_domain", "monotonic_process")
                    put("timing_ms", buildJsonObject {
                        put("validation", durationMs(startedNs, validatedAtNs))
                        put("native_action", durationMs(validatedAtNs, performedAtNs))
                        put("post_observation", durationMs(performedAtNs, completedNs))
                        put("total", durationMs(startedNs, completedNs))
                    })
                },
            )
        }
        return OperationResult(success = finalVerified, summary = if (finalVerified)
            if (verdict.goalVerified) "Observed action postcondition confirmed." else
                "Screen transition observed; the wider task result remains unverified." else finalReason,
            data = payload)
    }
    private suspend fun keyboardInput(input: JsonObject, initial: Observation, field: ControlNode, expected: String): OperationResult {
        val text = input["text"]?.jsonPrimitive?.content.orEmpty()
        val labels = HangulKeyComposer.labels(text)
        fun stop(reason: String, attempted: Boolean, completed: Int) = OperationResult(success = false, summary = reason,
            data = buildJsonObject { put("reason_code", reason); put("action_attempted", attempted)
                put("outcome_unknown", attempted); put("completed_keys", completed); put("input_method", "keyboard") })
        // Bounded operation. Preflight every literal against the current observed layout before
        // the first effect. Unknown layouts are never guessed or toggled speculatively.
        if (labels.isEmpty() || labels.size > 20) { current = null; return stop("keyboard_input_limit", false, 0) }
        if (field.selectionStart != field.selectionEnd || field.selectionEnd != field.text.length) {
            current = null; return stop("keyboard_end_caret_required", false, 0)
        }
        fun matching(frame: ControlFrame, label: String) = frame.nodes.filter {
            KeyboardKeyPolicy.identify(it.text,it.description,it.className,it.clickable,it.textEntryKey) != null && it.keyboardKey == label && it.sourceWindowId == frame.keyboard?.windowId &&
                it.sourcePackage == frame.keyboard?.packageName
        }
        fun keyboardNodes(frame: ControlFrame) = frame.nodes.filter {
            KeyboardKeyPolicy.identify(it.text,it.description,it.className,it.clickable,it.textEntryKey) != null &&
                it.sourceWindowId == frame.keyboard?.windowId && it.sourcePackage == frame.keyboard?.packageName
        }
        if (initial.frame.keyboard == null || labels.any { label ->
            val matches = matching(initial.frame, label)
            matches.size > 1 || (matches.isEmpty() && KeyboardKeyPolicy.layoutFor(label, keyboardNodes(initial.frame)) == null)
        }) {
            current = null; return stop("keyboard_keys_not_uniquely_observed", false, 0)
        }
        var completed = 0
        var attempted = false
        var layoutSteps = 0
        val pending = java.util.ArrayDeque(labels)
        val switched = mutableSetOf<String>()
        while (pending.isNotEmpty()) {
            val label = pending.peekFirst()
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            val observed = current ?: return stop("keyboard_observation_lost", attempted, completed)
            val liveField = observed.frame.inputTarget
            if (observed.epoch != initial.epoch || observed.frame.packageName != initial.frame.packageName ||
                observed.frame.windowId != initial.frame.windowId || observed.frame.keyboard != initial.frame.keyboard ||
                observed.frame.touchContext != initial.frame.touchContext || observed.frame.configurationRevision != initial.frame.configurationRevision ||
                liveField == null || liveField.resourceId != field.resourceId || liveField.className != field.className ||
                liveField.sourceWindowId != field.sourceWindowId || liveField.sourcePackage != field.sourcePackage ||
                liveField.bounds != field.bounds || !liveField.focused) {
                current = null; return stop("keyboard_input_target_changed", attempted, completed)
            }
            val matches = matching(observed.frame, label)
            if (matches.size > 1) { current = null; return stop("keyboard_key_ambiguous", attempted, completed) }
            val literal = matches.singleOrNull()
            val key = literal ?: KeyboardKeyPolicy.layoutFor(label, keyboardNodes(observed.frame))
                ?: run { current = null; return stop("keyboard_layout_changed", attempted, completed) }
            if (literal == null && (layoutSteps >= 4 || !switched.add("$label:${observed.frame.fingerprint}:${key.keyboardKey}"))) {
                current = null; return stop("keyboard_layout_limit", attempted, completed)
            }
            val result = action(buildJsonObject {
                put("action", "key"); put("observation_id", observed.id); put("node_id", key.id)
                input["session_id"]?.let { put("session_id", it) }
            })
            attempted = attempted || result.data["action_attempted"]?.jsonPrimitive?.booleanOrNull == true
            if (!result.success) return stop(result.data["reason_code"]?.jsonPrimitive?.content ?: "keyboard_input_unconfirmed", attempted, completed)
            if (literal == null) layoutSteps++ else { completed++; pending.removeFirst() }
        }
        val actual = current?.frame?.inputTarget
        if (actual == null || actual.text != expected || actual.selectionStart != expected.length || actual.selectionEnd != expected.length)
            return stop("keyboard_final_text_unconfirmed", attempted, completed)
        return OperationResult(summary = "Exact keyboard text result verified.", data = buildJsonObject {
            put("input_method", "keyboard"); put("action_attempted", attempted); put("outcome_unknown", false)
            put("app_result_verified", true); put("completed_keys", completed); put("layout_steps", layoutSteps)
            current?.let { put("observation_id", it.id) }
        })
    }
    private fun checkpointOwnerStillValid(checkpoint: KeyboardCheckpoint, owner: ControlSession): Boolean =
        allowed() && port.session() === owner && owner.explicit && owner.state == ControlSession.State.ACTIVE &&
            owner.id == checkpoint.session && owner.epoch == checkpoint.epoch &&
            ai.closepaw.security.ImageRevocationAuthority.currentEpoch == checkpoint.consent &&
            ai.closepaw.security.ImageRevocationAuthority.isConsentStillValid(checkpoint.consent)

    private suspend fun layoutFailureCheckpointFrame(
        result: OperationResult,
        before: ControlFrame,
        checkpoint: KeyboardCheckpoint,
        owner: ControlSession,
    ): ControlFrame? {
        if (current != null || result.data["action_attempted"]?.jsonPrimitive?.booleanOrNull != false ||
            result.data["outcome_unknown"]?.jsonPrimitive?.booleanOrNull != false) return null
        val reason = result.data["reason_code"]?.jsonPrimitive?.contentOrNull
        val captureReason = result.data["observation_reason_code"]?.jsonPrimitive?.contentOrNull
        val recoverable = reason == "keyboard_layout_reconfirmation_required" ||
            (reason == "keyboard_layout_proof_renewal_failed" &&
                captureReason in setOf("screenshot_conversion_failed", "screenshot_compression_failed"))
        if (!recoverable || !checkpointOwnerStillValid(checkpoint, owner)) return null
        // Read the editor after the failure. Do not publish a proof or a new actionable observation.
        val frame = port.capture()
        return frame.takeIf {
            it.reason == null && !it.truncated && !it.navigationOnly &&
                it.packageName == before.packageName && it.windowId == before.windowId &&
                it.foregroundWindowId == before.foregroundWindowId &&
                it.windowContext.isNotBlank() && it.windowContext == before.windowContext &&
                it.touchContext.isNotBlank() && it.touchContext == before.touchContext &&
                it.configurationRevision == before.configurationRevision && it.keyboard == before.keyboard &&
                KeyboardEditorContinuity.sameFocusedEditor(before, it, allowAnonymousResize = false) &&
                KeyboardEditorContinuity.sameValue(before, it)
        }
    }

    private suspend fun layoutVisualKeyAction(input: JsonObject, observation: Observation): OperationResult {
        val anchorProof = observation.frame.visual
        val anchorNode = observation.frame.nodes.singleOrNull { it.id == input["node_id"]?.jsonPrimitive?.intOrNull }
        val anchorIme = observation.verificationFrame.keyboard?.takeIf { it.readAllowed && it.interactAllowed }
        val anchorEditor = observation.verificationFrame.inputTarget
        val imageLabel = (input["image_key_label"] as? JsonPrimitive)?.contentOrNull
        val externalConfirmed = input["visual_target_confirmed"]?.jsonPrimitive?.booleanOrNull == true
        val dispatchCtx = kotlinx.coroutines.currentCoroutineContext()[AutonomousKeyboardDispatchContext]
        val requestedSessionId = input["session_id"]?.jsonPrimitive?.contentOrNull
        val anchorSession = port.session()
        val consentEpoch = ai.closepaw.security.ImageRevocationAuthority.currentEpoch
        val anchorKey = if (anchorNode != null && anchorIme != null) {
            VisualKeyboardPolicy.identifyCandidate(anchorNode, anchorIme)
        } else null
        val proposal = (input["image_rect"] as? JsonArray)
            ?.takeIf { it.size == 4 }
            ?.mapNotNull { (it as? JsonPrimitive)?.intOrNull }
            ?.takeIf { it.size == 4 }
            ?.let { TapBounds(it[0], it[1], it[2], it[3]).takeIf(TapBounds::valid) }

        fun sessionStillValid(): Boolean =
            allowed() &&
                anchorSession != null &&
                port.session() === anchorSession &&
                anchorSession.explicit &&
                anchorSession.state == ControlSession.State.ACTIVE &&
                anchorSession.epoch == observation.epoch &&
                (requestedSessionId == null || anchorSession.id == requestedSessionId)

        fun consentStillValid(): Boolean =
            ai.closepaw.security.ImageRevocationAuthority.currentEpoch == consentEpoch &&
                ai.closepaw.security.ImageRevocationAuthority.isConsentStillValid(consentEpoch)

        fun canRenewExpiredAnchor(): Boolean {
            if (dispatchCtx != null || !externalConfirmed) return false
            if (!port.validatesAtNativeBoundary) return false
            if (anchorProof == null || anchorNode == null || anchorIme == null || anchorEditor == null || proposal == null) return false
            if (anchorKey?.kind != KeyboardKeyPolicy.Kind.LAYOUT) return false
            if (input["visual_id"]?.jsonPrimitive?.contentOrNull != anchorProof.id) return false
            if (anchorProof.scope != "keyboard" || anchorProof.sourceDisplayId != 0) return false
            if (now() - observation.at !in 0L..60_000L) return false
            if (now() - anchorProof.at <= VisualActionPolicy.maxProofAgeMs(anchorProof)) return false
            if (chainActions >= 20 || now() - chainStarted !in 0L..180_000L || noProgress >= 3) return false
            if (!sessionStillValid() || !consentStillValid()) return false
            if (anchorProof.sourceFailure(VisualSourceStage.ACTION_VALIDATION) != null || !anchorProof.sourceDisclosureAllowed()) return false
            if (VisualKeyboardPolicy.proofOwnerRefusal(anchorProof, anchorIme) != null) return false
            if (!anchorEditor.focused || !anchorEditor.editable || !anchorEditor.enabled || anchorEditor.password ||
                anchorEditor.sourcePackage != observation.verificationFrame.packageName ||
                anchorEditor.sourceWindowId != observation.verificationFrame.windowId ||
                InputPayloadPolicy.sensitive(anchorEditor.text)) return false
            if (!anchorNode.enabled || anchorNode.password ||
                anchorNode.sourceWindowId != anchorIme.windowId || anchorNode.sourcePackage != anchorIme.packageName) return false
            if (!anchorNode.keyboardImageCandidate && anchorNode.keyboardKey.isEmpty()) return false
            if (VisualKeyboardPolicy.refusal(observation.verificationFrame, anchorNode, "keyboard", imageLabel, input) != null) return false
            val anchorBounds = KeyboardImageFallbackPolicy.bounds(anchorNode.bounds) ?: return false
            if (anchorProof.map(proposal)?.let(anchorBounds::contains) != true) return false
            return true
        }

        fun sameLayoutCandidate(a: ControlNode, b: ControlNode): Boolean =
            a.bounds == b.bounds &&
                a.sourceWindowId == b.sourceWindowId &&
                a.sourcePackage == b.sourcePackage &&
                a.keyboardKey == b.keyboardKey &&
                a.text == b.text &&
                a.description == b.description &&
                a.className == b.className &&
                a.visualKeyCandidate == b.visualKeyCandidate &&
                a.keyboardImageCandidate == b.keyboardImageCandidate &&
                a.visualKeyChildCount == b.visualKeyChildCount &&
                a.clickable == b.clickable &&
                a.textEntryKey == b.textEntryKey &&
                b.enabled && !b.password

        suspend fun renewAndExecuteOnce(trigger: String): OperationResult {
            val proof = checkNotNull(anchorProof)
            val node = checkNotNull(anchorNode)
            val ime = checkNotNull(anchorIme)
            val key = checkNotNull(anchorKey)
            val rect = checkNotNull(proposal)
            val triggerNow = now()
            val initialProofAgeMs = (triggerNow - proof.at).coerceAtLeast(0L)
            val initialObsAgeMs = (triggerNow - observation.at).coerceAtLeast(0L)

            fun failRenewal(reason: String, observationReason: String? = null): OperationResult {
                VisualImageCache.remove(current?.frame?.visual?.id)
                current = null
                return failure(
                    reason,
                    extra = buildJsonObject {
                        put("observation_age_ms", initialObsAgeMs)
                        put("proof_age_ms", initialProofAgeMs)
                        put("initial_proof_age_ms", initialProofAgeMs)
                        put("initial_proof_reason_code", "image_expired")
                        put("initial_proof_renewals", 1)
                        put("layout_renewal_trigger", trigger)
                        observationReason?.let { put("observation_reason_code", it) }
                    },
                )
            }

            VisualImageCache.remove(proof.id)
            current = null

            val read = if (node.keyboardImageCandidate) {
                observe(includeImage = true, imageScope = "keyboard", filter = "keyboard_image_candidate")
            } else {
                observe(includeImage = true, imageScope = "keyboard", keyboardKeyExact = node.keyboardKey)
            }
            if (!read.success) {
                val obsReason = (read.data["reason_code"] as? JsonPrimitive)?.contentOrNull
                return failRenewal("keyboard_layout_proof_renewal_failed", obsReason)
            }
            if (!sessionStillValid()) return failRenewal("control_session_changed_observe_again")
            if (!consentStillValid()) return failRenewal("screen_share_revoked")

            val newer = current ?: return failRenewal("keyboard_observation_lost")
            val newProof = newer.frame.visual ?: return failRenewal("keyboard_visual_required")
            val freshFrame = newer.verificationFrame
            val anchorFrame = observation.verificationFrame
            val newNode = newer.frame.nodes.singleOrNull { sameLayoutCandidate(node, it) }
            val newNodeBounds = newNode?.let { KeyboardImageFallbackPolicy.bounds(it.bounds) }
            val oldTarget = proof.map(rect)
            val newTarget = newProof.map(rect)

            val equivalent = newer.epoch == observation.epoch &&
                freshFrame.reason == null && !freshFrame.truncated && !freshFrame.navigationOnly &&
                freshFrame.packageName == anchorFrame.packageName &&
                freshFrame.windowId == anchorFrame.windowId &&
                freshFrame.foregroundWindowId == anchorFrame.foregroundWindowId &&
                freshFrame.windowContext.isNotBlank() && freshFrame.windowContext == anchorFrame.windowContext &&
                freshFrame.touchContext.isNotBlank() && freshFrame.touchContext == anchorFrame.touchContext &&
                freshFrame.configurationRevision == anchorFrame.configurationRevision &&
                freshFrame.keyboard == ime && freshFrame.keyboard.readAllowed && freshFrame.keyboard.interactAllowed &&
                KeyboardEditorContinuity.sameFocusedEditor(anchorFrame, freshFrame, allowAnonymousResize = false) &&
                KeyboardEditorContinuity.sameValue(anchorFrame, freshFrame) &&
                newProof.id != proof.id &&
                newProof.scope == "keyboard" &&
                newProof.sourceDisplayId == 0 &&
                newProof.sourceImeWindowId == proof.sourceImeWindowId &&
                (proof.displayGeneration < 0L || newProof.displayGeneration >= proof.displayGeneration) &&
                newProof.window == proof.window &&
                newProof.rotation == proof.rotation &&
                newProof.imeBounds == proof.imeBounds &&
                newProof.image.width == proof.image.width &&
                newProof.image.height == proof.image.height &&
                now() - newProof.at in 0L..VisualActionPolicy.maxProofAgeMs(newProof) &&
                newProof.sourceFailure(VisualSourceStage.ACTION_VALIDATION) == null &&
                newProof.sourceDisclosureAllowed() &&
                VisualKeyboardPolicy.proofOwnerRefusal(newProof, ime) == null &&
                newNode != null &&
                newNodeBounds != null &&
                VisualKeyboardPolicy.identifyCandidate(newNode, ime) == key &&
                newTarget?.let(newNodeBounds::contains) == true

            if (!equivalent) return failRenewal("keyboard_layout_environment_changed")
            if (oldTarget == null || oldTarget != newTarget ||
                proof.pixelHash.isBlank() || proof.pixelHash != newProof.pixelHash)
                return failRenewal("keyboard_layout_reconfirmation_required")

            val reboundInput = buildJsonObject {
                for ((k, v) in input) {
                    when (k) {
                        "observation_id" -> put(k, newer.id)
                        "visual_id" -> put(k, newProof.id)
                        "node_id" -> put(k, newNode!!.id)
                        else -> put(k, v)
                    }
                }
            }
            if (VisualKeyboardPolicy.refusal(freshFrame, newNode!!, "keyboard", imageLabel, reboundInput) != null) {
                return failRenewal("keyboard_layout_environment_changed")
            }

            val renewedResult = actionNative(reboundInput, newer)
            return renewedResult.copy(
                data = buildJsonObject {
                    for ((k, v) in renewedResult.data) put(k, v)
                    put("initial_proof_age_ms", initialProofAgeMs)
                    put("initial_proof_reason_code", "image_expired")
                    put("initial_proof_renewals", 1)
                    put("layout_renewal_trigger", trigger)
                },
            )
        }

        // Trigger 1: proof already exceeded the 10s TTL on entry while the 60s observation is still live.
        if (canRenewExpiredAnchor()) {
            return renewAndExecuteOnce("pre_dispatch")
        }

        val prevNoProgress = noProgress
        val prevChainActions = chainActions
        val firstResult = actionNative(input, observation)
        val afterFirstNoProgress = noProgress
        val afterFirstChainActions = chainActions
        val firstAttempted = firstResult.data["action_attempted"]?.jsonPrimitive?.booleanOrNull
        val firstUnknown = firstResult.data["outcome_unknown"]?.jsonPrimitive?.booleanOrNull
        val firstReason = firstResult.data["reason_code"]?.jsonPrimitive?.contentOrNull

        // Trigger 2: proof crossed the 10s TTL inside native pre-touch validation with confirmed zero touch.
        if (!firstResult.success &&
            firstAttempted == false &&
            firstUnknown == false &&
            firstReason == "visual_proof_invalid_or_expired"
        ) {
            noProgress = prevNoProgress
            chainActions = prevChainActions
            if (canRenewExpiredAnchor()) {
                return renewAndExecuteOnce("native_boundary")
            }
            noProgress = afterFirstNoProgress
            chainActions = afterFirstChainActions
        }
        return firstResult
    }

    private fun canReadVisual(id: String?, epoch: Long?) = allowed() && port.session()?.id == id &&
        port.session()?.epoch == epoch && port.session()?.state == ControlSession.State.ACTIVE &&
        current?.frame?.let(port::visualDisclosureAllowed) == true
    private fun failure(reason: String, validationScope: String? = null, diagnostics: JsonObject? = null,
        visualSourceFailure: VisualSourceFailure? = null, extra: JsonObject? = null) = OperationResult(success = false, summary = reason,
        data = buildJsonObject { put("reason_code", reason); put("action_attempted", false); put("outcome_unknown", false); validationScope?.let { put("validation_scope", it) }
            diagnostics?.let { put("window_diagnostics", it) }; visualSourceFailure?.let { put("visual_source_failure", it.json()) }
            extra?.forEach { (k, v) -> put(k, v) } })
}
