package ai.closepaw.qa

import ai.closepaw.chatgpt.control.ControlSession
import ai.closepaw.chatgpt.control.DisplayObservationRecoveryPolicy
import ai.closepaw.chatgpt.control.SharedQaRecoveryBudget
import java.io.File
import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

internal enum class DebugQaMode(val code: String, val label: String, val action: String) {
    STRUCTURE("structure_diagnostic", "Structure diagnosis · no key input", "ai.closepaw.qa.DIAG_USER_ARMED"),
    SIX_KEY("six_key_first_pass", "Guarded six-key first-pass", "ai.closepaw.qa.RUN_USER_ARMED");

    val diagnosticOnly get() = this == STRUCTURE
    val repetitions get() = if (diagnosticOnly) 1 else DebugQaBatchPolicy.REPETITIONS
}

internal data class DebugQaRunRequest(
    val mode: DebugQaMode,
    val exportGrant: String? = null,
    val id: String = UUID.randomUUID().toString(),
    val confirmedAtEpochMs: Long = System.currentTimeMillis(),
    val confirmedAtElapsedMs: Long? = null,
)

internal enum class DebugQaConsent { EXISTING_OS_APPROVAL, NEW_OS_APPROVAL }
internal enum class DebugQaAdmissionOutcome { ACCEPTED, BUSY, DUPLICATE, DENIED }

internal data class DebugQaApprovedRun(
    val request: DebugQaRunRequest,
    val consent: DebugQaConsent,
    val projectionGeneration: Long,
    val approvedAtEpochMs: Long = System.currentTimeMillis(),
    val approvedAtElapsedMs: Long? = null,
)

/**
 * Pure-JVM deterministic lifecycle, correlation, and atomic-export policy for
 * Debug QA batches — including pre-run denials, busy/duplicate rejections, and
 * process-restarted consent drops. Contains no raw screen content, URLs, or PII.
 */
internal object DebugQaLifecyclePolicy {
    const val MAX_BATCH_FILE_BYTES = 256_000L
    const val MAX_EXPORT_BYTES = 256_000
    private val UUID_REGEX = Regex("[a-f0-9-]{36}")
    private val SAFE_CODE_REGEX = Regex("[a-z0-9_]+")

    val EXPORTABLE_TERMINAL_STATES = setOf(
        "PASS", "BLOCKED", "DIAGNOSTIC_COMPLETE", "FAILED", "CANCELLED",
        "UNKNOWN", "DENIED", "BUSY", "DUPLICATE", "INTERRUPTED",
    )

    fun isExportableTerminalState(state: String?): Boolean = state in EXPORTABLE_TERMINAL_STATES

    fun safeCode(value: String?): String =
        value?.takeIf { it.length in 1..80 && it.matches(SAFE_CODE_REGEX) } ?: "unavailable"

    fun safeUuidOrFresh(value: String?, fresh: () -> String = { UUID.randomUUID().toString() }): String =
        value?.takeIf { it.matches(UUID_REGEX) } ?: fresh()

    fun buildPreRunBatchSnapshot(
        batchId: String,
        requestId: String?,
        sourceCommit: String,
        versionName: String,
        versionCode: Int,
        mode: DebugQaMode?,
        state: String,
        stage: String,
        reason: String,
        admissionOutcome: DebugQaAdmissionOutcome? = null,
        consent: DebugQaConsent? = null,
        candidateControlSessionState: ControlSession.State? = null,
        nowEpochMs: Long = System.currentTimeMillis(),
    ): JsonObject {
        val safeBatchId = safeUuidOrFresh(batchId)
        val safeRequestId = safeUuidOrFresh(requestId)
        val safeState = state.takeIf { it in EXPORTABLE_TERMINAL_STATES } ?: "FAILED"
        return buildJsonObject {
            put("schema_version", 3)
            put("batch_id", safeBatchId)
            put("source_commit", sourceCommit)
            put("version_name", versionName)
            put("version_code", versionCode)
            put("state", safeState)
            put("stage", safeCode(stage))
            put("reason", safeCode(reason))
            put("request_id", safeRequestId)
            put("mode", mode?.code ?: "unknown")
            put("projection_consent", consent?.name ?: "NONE")
            put("service_action", mode?.action ?: "none")
            put("service_admission", admissionOutcome?.name ?: "NOT_REACHED")
            put("candidate_control_session_state", candidateControlSessionState?.name ?: "unavailable")
            // Candidate in-process state cannot prove a separate Release package session ended.
            put("release_session_ended_externally_verified", false)
            put("pre_run_terminal", true)
            put("outcome_unknown", false)
            put("repetitions_requested", mode?.repetitions ?: 0)
            put("repetitions_completed", 0)
            put("runs", JsonArray(emptyList()))
            put("timeout_budgets", DebugQaTimeoutBudgets.json())
            put("last_updated_epoch_ms", nowEpochMs)
        }
    }
}

/**
 * Explicit recording of every existing QA timeout/recovery budget without extending
 * any timeout or introducing a new batch-level deadline.
 */
internal object DebugQaTimeoutBudgets {
    const val PROJECTION_LEASE_MS = 12_000L
    const val CHROME_FOREGROUND_MS = 60_000L
    const val SIX_KEY_ROUND_MS = DebugSixKeyExecution.DEFAULT_TOTAL_SEQUENCE_DEADLINE_MS
    const val RECOVERY_MAX_ATTEMPTS = DisplayObservationRecoveryPolicy.MAX_READ_ONLY_RECOVERIES
    const val RECOVERY_WINDOW_MS = SharedQaRecoveryBudget.DEFAULT_RECOVERY_WINDOW_MS

    fun json(): JsonObject = buildJsonObject {
        put("projection_lease_ms", PROJECTION_LEASE_MS)
        put("chrome_foreground_ms", CHROME_FOREGROUND_MS)
        put("six_key_round_ms", SIX_KEY_ROUND_MS)
        put("recovery_max_attempts", RECOVERY_MAX_ATTEMPTS)
        put("recovery_window_ms", RECOVERY_WINDOW_MS)
        put("batch_deadline_ms", JsonNull)
    }
}

/**
 * Content-free monotonic timing breakdown for Chrome editor preparation.
 * Never stores URLs, text, node bounds, or untrusted strings.
 */
internal data class DebugQaPrepTimings(
    val prepSettlePauseMs: Long = 0L,
    val prepCaptureMs: Long = 0L,
    val prepClickActionMs: Long = 0L,
    val prepTotalMs: Long = 0L,
) {
    fun json(): JsonObject = buildJsonObject {
        put("prep_settle_pause_ms", prepSettlePauseMs.coerceAtLeast(0L))
        put("prep_capture_ms", prepCaptureMs.coerceAtLeast(0L))
        put("prep_click_action_ms", prepClickActionMs.coerceAtLeast(0L))
        put("prep_total_ms", prepTotalMs.coerceAtLeast(0L))
    }
}

/**
 * Content-free monotonic timing breakdown for six-key sequence execution.
 * Numeric durations only; never stores screen text, coordinates, or proof IDs.
 */
internal data class DebugQaSequenceTimings(
    val observeTotalMs: Long = 0L,
    val dispatchAndPostTotalMs: Long = 0L,
    val finalReadCommitMs: Long = 0L,
    val checkpointIoMs: Long = 0L,
) {
    fun json(): JsonObject = buildJsonObject {
        put("observe_total_ms", observeTotalMs.coerceAtLeast(0L))
        put("dispatch_and_post_total_ms", dispatchAndPostTotalMs.coerceAtLeast(0L))
        put("final_read_commit_ms", finalReadCommitMs.coerceAtLeast(0L))
        put("checkpoint_io_ms", checkpointIoMs.coerceAtLeast(0L))
    }
}

/**
 * Actual monotonic per-stage elapsed durations recorded for diagnostics alongside
 * fixed [DebugQaTimeoutBudgets] limits. Never extends any timeout or adds a batch deadline.
 */
internal data class DebugQaStageTimings(
    val projectionLeaseElapsedMs: Long? = null,
    val awaitChromeElapsedMs: Long? = null,
    val chromePrepareElapsedMs: Long? = null,
    val sixKeySequenceElapsedMs: Long? = null,
    val recoveryElapsedMs: Long? = null,
    val totalRunElapsedMs: Long? = null,
    val batchElapsedMs: Long? = null,
    val actualRecoveryElapsedMs: Long? = null,
    val recoveryClaimOffsetMs: Long? = null,
    val layoutSwitchElapsedMs: Long? = null,
) {
    fun json(): JsonObject = buildJsonObject {
        projectionLeaseElapsedMs?.let { put("projection_lease_elapsed_ms", it.coerceAtLeast(0L)) }
        awaitChromeElapsedMs?.let { put("await_chrome_elapsed_ms", it.coerceAtLeast(0L)) }
        chromePrepareElapsedMs?.let { put("chrome_prepare_elapsed_ms", it.coerceAtLeast(0L)) }
        sixKeySequenceElapsedMs?.let { put("six_key_sequence_elapsed_ms", it.coerceAtLeast(0L)) }
        recoveryElapsedMs?.let { put("recovery_elapsed_ms", it.coerceAtLeast(0L)) }
        actualRecoveryElapsedMs?.let { put("actual_recovery_elapsed_ms", it.coerceAtLeast(0L)) }
        recoveryClaimOffsetMs?.let { put("recovery_claim_offset_ms", it.coerceAtLeast(0L)) }
        layoutSwitchElapsedMs?.let { put("layout_switch_elapsed_ms", it.coerceAtLeast(0L)) }
        totalRunElapsedMs?.let { put("total_run_elapsed_ms", it.coerceAtLeast(0L)) }
        batchElapsedMs?.let { put("batch_elapsed_ms", it.coerceAtLeast(0L)) }
    }
}

/**
 * Strict allowlist & numeric redaction policy for Debug QA `live-state.json`.
 * Never admits URLs, screen/editor text, node bounds, or arbitrary untrusted strings.
 */
internal object DebugQaLiveStatePolicy {
    private val KEY_STAGE_REGEX = Regex("key_[1-6]_(preflight|dispatch|confirmed)")

    private val ALLOWED_STATES = setOf(
        "SESSION_ACTIVE",
        "STEP_FAILED_CONTINUING",
        "PERMISSION_REVOKED",
        "DIAGNOSTICS_COMPLETE",
        "SESSION_STOPPED",
    )

    private val ALLOWED_STAGES = setOf(
        "android_observation_approval",
        "await_chrome",
        "chrome_editor_focus_dispatch",
        "chrome_foreground_read_only_retry",
        "chrome_launch",
        "chrome_menu_dispatch",
        "chrome_new_tab_dispatch",
        "chrome_omnibox_back_1_dispatch",
        "chrome_omnibox_back_2_dispatch",
        "chrome_toolbar_read_only_retry",
        "chrome_tree",
        "chrome_window",
        "editor_preflight",
        "foreground_service_start",
        "keyboard_candidates",
        "layout_readiness_recovery",
        "layout_readiness_switch_dispatch",
        "local_confirmation",
        "new_blank_tab_preflight",
        "post_failure_complete",
        "post_failure_read_only",
        "preflight",
        "projection_control",
        "samsung_ime",
        "six_key_final",
        "starting",
        "structure_diagnostic",
        "structure_diagnostic_saved",
    )

    private val ALLOWED_ERROR_CODES = setOf(
        "none",
        "unavailable",
        "accessibility_permission_missing",
        "active_root_missing",
        "android_observation_approval_required",
        "another_control_session_active",
        "authority_changed_during_preflight",
        "autonomous_keyboard_certification_unverified",
        "blank_chrome_deadline",
        "certified_observation_unavailable",
        "chrome_editor_context_changed_after_focus",
        "chrome_editor_focus_unconfirmed",
        "chrome_menu_unconfirmed",
        "chrome_new_tab_unconfirmed",
        "chrome_omnibox_back_context_changed",
        "chrome_omnibox_back_unconfirmed",
        "chrome_popup_configuration_changed",
        "chrome_preparation_refused",
        "chrome_toolbar_context_changed",
        "control_authority_revoked",
        "control_session_changed_observe_again",
        "debug_connection_not_enabled",
        "debug_qa_setup_required",
        "device_locked",
        "display_isolated_screenshot_throttled",
        "display_isolated_screenshot_timeout",
        "display_surface_unverified",
        "display_window_changed_during_capture",
        "display_window_changed_since_observation",
        "editor_checkpoint_changed",
        "editor_identity_changed",
        "editor_value_or_caret_changed",
        "explicit_session_start_refused",
        "failed_capture_generation_missing",
        "final_editor_identity_unverified",
        "foreground_application_required",
        "fresh_chrome_tab_address_editor_unverified",
        "generic_control_disabled",
        "guarded_qa_failed",
        "keyboard_changed_or_unauthorized",
        "keyboard_observation_refused",
        "keyboard_sequence_new_image_unavailable",
        "keyboard_sequence_recovery_budget_exhausted",
        "keyboard_sequence_window_recheck_consent_changed",
        "korean_layout_changed_before_sequence",
        "korean_layout_changed_before_switch",
        "korean_layout_post_switch_unverified",
        "korean_layout_switch_certification_unverified",
        "korean_layout_switch_observation_unverified",
        "korean_layout_switch_unavailable",
        "korean_layout_switch_unconfirmed",
        "korean_layout_switch_unsupported_page",
        "korean_layout_unverified",
        "layout_changed_unexpectedly_before_switch",
        "new_blank_chrome_tab_unverified",
        "new_tab_chrome_context_changed",
        "new_tab_incomplete_frame",
        "new_tab_native_security_refusal",
        "observation_id_missing",
        "pre_dispatch_checkpoint_write_failed",
        "preflight_chrome_not_foreground",
        "preflight_editor_missing",
        "preflight_editor_not_editable",
        "preflight_editor_not_empty",
        "preflight_editor_not_focused",
        "preflight_editor_owner_mismatch",
        "preflight_frame_truncated",
        "preflight_frame_unavailable",
        "preflight_keyboard_interact_denied",
        "preflight_keyboard_missing",
        "preflight_keyboard_read_denied",
        "preflight_navigation_only",
        "preflight_password_editor",
        "preflight_samsung_ime_missing",
        "preflight_selection_not_origin",
        "recovery_episode_elapsed_budget",
        "run_cancelled",
        "screen_changed",
        "screen_share_revoked",
        "secure_window",
        "secure_window_changed",
        "session_changed_during_preflight",
        "six_key_final_read_unconfirmed",
        "six_key_sequence_deadline_exceeded",
        "structure_observation_refused",
        "structure_retry_target_changed",
        "target_package_changed",
        "ui_busy",
        "unique_blank_chrome_omnibox_unavailable",
        "unique_chrome_menu_unavailable",
        "unique_physical_key_not_proven",
        "verified_new_tab_menu_unavailable",
        "visual_key_sequence_unconfirmed",
        "visual_post_keyboard_context_changed",
        "visual_post_screen_changed",
        "visual_source_refused",
    )

    fun safeState(value: String?): String =
        value?.takeIf { it in ALLOWED_STATES } ?: "SESSION_STOPPED"

    fun safeStage(value: String?): String = when {
        value == null -> "unavailable"
        value in ALLOWED_STAGES || value.matches(KEY_STAGE_REGEX) -> value
        else -> "unavailable"
    }

    fun safeErrorCode(value: String?): String = when {
        value == null -> "none"
        value in ALLOWED_ERROR_CODES -> value
        else -> "unavailable"
    }

    fun build(
        runId: String,
        state: String,
        stage: String,
        errorCount: Int,
        errorCode: String?,
        updatedAtEpochMs: Long,
        repetitionIndex: Int = 1,
        repetitionsRequested: Int = 1,
        completedKeys: Int = 0,
        layoutSwitchAttempts: Int = 0,
        layoutSwitchConfirmed: Boolean = false,
        layoutSwitchElapsedMs: Long = 0L,
        recoveryAttempts: Int = 0,
        actualRecoveryElapsedMs: Long = 0L,
        prepTotalMs: Long = 0L,
        sequenceElapsedMs: Long = 0L,
    ): JsonObject = buildJsonObject {
        put("schema_version", 1)
        put("run_id", DebugQaLifecyclePolicy.safeUuidOrFresh(runId) { "unavailable" })
        put("state", safeState(state))
        put("stage", safeStage(stage))
        put("error_count", errorCount.coerceAtLeast(0))
        put("error_code", safeErrorCode(errorCode))
        put("repetition_index", repetitionIndex.coerceAtLeast(0))
        put("repetitions_requested", repetitionsRequested.coerceAtLeast(0))
        put("completed_keys", completedKeys.coerceIn(0, 6))
        put("layout_switch_attempts", layoutSwitchAttempts.coerceAtLeast(0))
        put("layout_switch_confirmed", layoutSwitchConfirmed)
        put("layout_switch_elapsed_ms", layoutSwitchElapsedMs.coerceAtLeast(0L))
        put("recovery_attempts", recoveryAttempts.coerceAtLeast(0))
        put("actual_recovery_elapsed_ms", actualRecoveryElapsedMs.coerceAtLeast(0L))
        put("prep_total_ms", prepTotalMs.coerceAtLeast(0L))
        put("sequence_elapsed_ms", sequenceElapsedMs.coerceAtLeast(0L))
        put("updated_at_epoch_ms", updatedAtEpochMs)
    }
}

/**
 * Strict redaction contract for per-key engine checkpoints persisted during
 * six-key sequence execution. Never admits raw screen text, proof IDs, pixels,
 * coordinates, URLs, or arbitrary error messages.
 */
internal object DebugQaEngineCheckpointPolicy {
    fun sanitize(raw: JsonObject): JsonObject = buildJsonObject {
        put("event", DebugQaLifecyclePolicy.safeCode(raw["event"]?.jsonPrimitive?.contentOrNull))
        raw["last_confirmed_key"]?.jsonPrimitive?.intOrNull
            ?.coerceIn(0, 6)
            ?.let { put("last_confirmed_key", it) }
        raw["pending_key_index"]?.jsonPrimitive?.intOrNull
            ?.takeIf { it in 1..6 }
            ?.let { put("pending_key_index", it) }
        raw["pending_step_state"]?.jsonPrimitive?.contentOrNull?.let {
            put("pending_step_state", DebugQaLifecyclePolicy.safeCode(it))
        }
        raw["outcome_unknown"]?.jsonPrimitive?.booleanOrNull?.let { put("outcome_unknown", it) }
        raw["known_submitted"]?.jsonPrimitive?.booleanOrNull?.let { put("known_submitted", it) }
        raw["recovery_attempts"]?.jsonPrimitive?.intOrNull?.takeIf { it >= 0 }?.let {
            put("recovery_attempts", it)
        }
        raw["recovery_elapsed_ms"]?.jsonPrimitive?.longOrNull?.takeIf { it >= 0L }?.let {
            put("recovery_elapsed_ms", it)
        }
        raw["first_error_code"]?.jsonPrimitive?.contentOrNull?.let {
            put("first_error_code", DebugQaLifecyclePolicy.safeCode(it))
        }
        raw["last_error_code"]?.jsonPrimitive?.contentOrNull?.let {
            put("last_error_code", DebugQaLifecyclePolicy.safeCode(it))
        }
        raw["proof_fresh"]?.jsonPrimitive?.booleanOrNull?.let { put("proof_fresh", it) }
        raw["proof_new_id"]?.jsonPrimitive?.booleanOrNull?.let { put("proof_new_id", it) }
        raw["proof_generation_delta"]?.jsonPrimitive?.longOrNull?.let { put("proof_generation_delta", it) }
        raw["native_recheck"]?.jsonPrimitive?.booleanOrNull?.let { put("native_recheck", it) }
        (raw["stage_timings_ms"] as? JsonObject)?.let { timings ->
            put("stage_timings_ms", buildJsonObject {
                for (field in listOf("sequence_elapsed_ms", "step_elapsed_ms", "last_observe_ms", "last_dispatch_ms")) {
                    timings[field]?.jsonPrimitive?.longOrNull?.takeIf { it >= 0L }?.let { put(field, it) }
                }
            })
        }
    }
}

internal enum class DebugQaStorageStatus { SAVED, FAILED, SKIPPED }

/**
 * Pure-JVM persistence/export separation & crash-durability coordinator.
 *
 * Guarantees:
 * - An immutable linearized canonical run/batch outcome (e.g. PASS) is NEVER downgraded
 *   or mutated when history, latest, live-state, or Downloads export storage fails.
 * - History, latest, and export writes are independently fault-isolated, readback-verified,
 *   and reported under a separate `persistence` status object with explicit durability state.
 * - Exact batch-ID lookup detects stale/cross-batch latest copies and fails closed on
 *   conflicting same-ID terminal copies.
 * - Post-crash resolution NEVER claims durable PASS from runner-status metadata alone:
 *   if both canonical disk writes failed and the process died, post-crash state is UNKNOWN
 *   or INTERRUPTED with ZERO automatic replay.
 * - Storage-only recovery replays ONLY missing/failed storage/export writes from an
 *   authoritative canonical record (disk-verified or live in-memory) with ZERO input replay.
 */
internal object DebugQaCanonicalPersistence {
    internal sealed class CanonicalBatchLookup {
        data class Found(
            val batch: JsonObject,
            val source: String,
            val historyValid: Boolean,
            val latestValid: Boolean,
        ) : CanonicalBatchLookup()
        data class Conflict(val reason: String) : CanonicalBatchLookup()
        data object Missing : CanonicalBatchLookup()
    }

    internal data class PostCrashResolution(
        val state: String,
        val stage: String,
        val durableBatchVerified: Boolean,
    )

    internal data class RunResult(
        val canonical: JsonObject,
        val resultWithPersistence: JsonObject,
        val historyStatus: DebugQaStorageStatus,
        val latestStatus: DebugQaStorageStatus,
        val liveStatus: DebugQaStorageStatus,
    ) {
        val durablyPersisted: Boolean
            get() = historyStatus == DebugQaStorageStatus.SAVED || latestStatus == DebugQaStorageStatus.SAVED
    }

    internal data class BatchResult(
        val canonical: JsonObject,
        val batchWithPersistence: JsonObject,
        val historyStatus: DebugQaStorageStatus,
        val latestStatus: DebugQaStorageStatus,
        val exportStatus: String,
    ) {
        val durablyPersisted: Boolean
            get() = historyStatus == DebugQaStorageStatus.SAVED || latestStatus == DebugQaStorageStatus.SAVED
    }

    private fun withPersistenceBlock(base: JsonObject, persistence: JsonObject): JsonObject = buildJsonObject {
        for ((k, v) in base) {
            if (k != "persistence") put(k, v)
        }
        put("persistence", persistence)
    }

    val REQUIRED_RUN_IDENTITY_FIELDS = setOf("run_id", "source_commit", "outcome", "stage")
    val REQUIRED_BATCH_IDENTITY_FIELDS = setOf("batch_id", "source_commit", "state", "reason")

    /**
     * Exact structural readback verification against the intended immutable snapshot:
     * - Rejects null/missing/corrupt objects and missing or blank required identity fields.
     * - Requires full parsed [JsonObject] structural equality (exact key set, values including
     *   explicit [JsonNull], and recursive nested objects/arrays such as `latest_engine_checkpoint`,
     *   `outcome_unknown`, `actual_keys_dispatched`, `possible_dispatch_key`, etc.).
     */
    fun verifyParsedSnapshot(
        readBack: JsonObject?,
        expected: JsonObject,
        requiredIdentityFields: Set<String>,
    ): Boolean {
        if (readBack == null) return false
        for (field in requiredIdentityFields) {
            val expectedValue = (expected[field] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            val actualValue = (readBack[field] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            if (expectedValue.isNullOrBlank() || actualValue != expectedValue) return false
        }
        return readBack == expected
    }

    fun verifyJsonFileOnDisk(
        file: File,
        expected: JsonObject,
        requiredIdentityFields: Set<String>,
        maxBytes: Long = DebugQaLifecyclePolicy.MAX_BATCH_FILE_BYTES,
    ): Boolean {
        if (!file.isFile || file.length() !in 1L..maxBytes) return false
        val readBack = runCatching {
            Json.parseToJsonElement(file.readText(Charsets.UTF_8)) as? JsonObject
        }.getOrNull() ?: return false
        return verifyParsedSnapshot(readBack, expected, requiredIdentityFields)
    }

    fun verifyRunSnapshotFile(file: File, expected: JsonObject): Boolean =
        verifyJsonFileOnDisk(file, expected, REQUIRED_RUN_IDENTITY_FIELDS)

    fun verifyBatchSnapshotFile(file: File, expected: JsonObject): Boolean =
        verifyJsonFileOnDisk(file, expected, REQUIRED_BATCH_IDENTITY_FIELDS)

    private fun writeAndVerify(
        snapshot: JsonObject,
        writer: (JsonObject) -> Unit,
        verifier: ((JsonObject) -> Boolean)?,
    ): DebugQaStorageStatus = if (runCatching {
        writer(snapshot)
        verifier == null || verifier(snapshot)
    }.getOrDefault(false)) DebugQaStorageStatus.SAVED else DebugQaStorageStatus.FAILED

    private val UUID_REGEX = Regex("[a-f0-9-]{36}")
    private const val EXPECTED_BENCHMARK_TEXT = "가 나 "
    private const val EXPECTED_FIXTURE_PACKAGE = "com.android.chrome"
    private const val EXPECTED_IME_PACKAGE = "com.samsung.android.honeyboard"
    private const val EXPECTED_SCHEMA_VERSION = 3

    internal data class BatchStepDecision(
        val batchState: String,
        val shouldContinue: Boolean,
    )

    internal data class FinalizedBatchOutcome(
        val state: String,
        val reason: String,
    )

    private fun JsonObject.strictString(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

    private fun JsonObject.strictBoolean(key: String): Boolean? =
        (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull

    private fun JsonObject.strictInt(key: String): Int? =
        (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull

    private fun JsonObject.strictArray(key: String): JsonArray? =
        this[key] as? JsonArray

    /**
     * Single shared pure-JVM predicate for a verified 6-key PASS run's evidence.
     * Used by BOTH `DebugQaBatchPolicy.mayProceedAfter` (producer) and canonical batch
     * cold-read/recovery/export validation (consumer) to prevent drift.
     */
    fun isVerifiedSixKeyPassRunEvidence(run: JsonObject): Boolean = runCatching {
        if (run.strictString("outcome") != "PASS") return@runCatching false
        if (run.strictBoolean("goal_verified") != true) return@runCatching false
        if (run.strictInt("completed_keys") != 6) return@runCatching false
        if (run.strictInt("touch_attempts") != 6) return@runCatching false
        if (run.strictBoolean("outcome_unknown") != false) return@runCatching false
        if (run.strictString("final_text") != EXPECTED_BENCHMARK_TEXT) return@runCatching false
        if (run.strictInt("final_caret_start") != 4) return@runCatching false
        if (run.strictInt("final_caret_end") != 4) return@runCatching false
        // If present, additional producer evidence fields must agree (no duplicate submissions or drift).
        if ("actual_keys_dispatched" in run && run.strictInt("actual_keys_dispatched") != 6) return@runCatching false
        if ("possible_dispatch_in_flight" in run && run.strictBoolean("possible_dispatch_in_flight") != false) return@runCatching false
        if ("possible_dispatch_key" in run && run["possible_dispatch_key"] != JsonNull) return@runCatching false
        if ("known_unconfirmed_submission_key" in run && run["known_unconfirmed_submission_key"] != JsonNull) return@runCatching false
        if ("dispatch_boundary_state" in run && run.strictString("dispatch_boundary_state") != "confirmed_or_not_dispatched") return@runCatching false
        if ("confirmed_text" in run && run.strictString("confirmed_text") != EXPECTED_BENCHMARK_TEXT) return@runCatching false
        if ("confirmed_caret" in run && run.strictInt("confirmed_caret") != 4) return@runCatching false
        if ("diagnostic_only" in run && run.strictBoolean("diagnostic_only") != false) return@runCatching false
        if ("suite" in run && run.strictString("suite") != DebugQaMode.SIX_KEY.code) return@runCatching false
        if ("fixture_package" in run && run.strictString("fixture_package") != EXPECTED_FIXTURE_PACKAGE) return@runCatching false
        if ("input_method_package" in run && run.strictString("input_method_package") != EXPECTED_IME_PACKAGE) return@runCatching false
        if ("repetitions_completed" in run && run.strictInt("repetitions_completed") != 1) return@runCatching false
        if ("failure_count" in run && run.strictInt("failure_count") != 0) return@runCatching false
        true
    }.getOrDefault(false)

    /**
     * Strict per-run validation inside a canonical 6-key PASS batch: requires full identity,
     * schema, editor/IME target binding, zero duplicate/uncertain submissions, and verified
     * 6-key final text ("가 나 ") + caret (4/4).
     */
    fun isValidCanonicalPassRun(
        run: JsonObject,
        expectedBatchId: String,
        expectedSourceCommit: String,
    ): Boolean = runCatching {
        if (!isVerifiedSixKeyPassRunEvidence(run)) return@runCatching false
        if (run.strictInt("schema_version") != EXPECTED_SCHEMA_VERSION) return@runCatching false
        val runId = run.strictString("run_id") ?: return@runCatching false
        if (!runId.matches(UUID_REGEX)) return@runCatching false
        if (run.strictString("batch_id") != expectedBatchId) return@runCatching false
        if (run.strictString("source_commit") != expectedSourceCommit) return@runCatching false
        if (run.strictString("reason").isNullOrBlank()) return@runCatching false
        if (run.strictString("suite") != DebugQaMode.SIX_KEY.code) return@runCatching false
        if (run.strictBoolean("diagnostic_only") != false) return@runCatching false
        if (run.strictString("fixture_package") != EXPECTED_FIXTURE_PACKAGE) return@runCatching false
        if (run.strictString("input_method_package") != EXPECTED_IME_PACKAGE) return@runCatching false
        if (run.strictInt("actual_keys_dispatched") != 6) return@runCatching false
        if (run.strictBoolean("possible_dispatch_in_flight") != false) return@runCatching false
        if (run.strictString("confirmed_text") != EXPECTED_BENCHMARK_TEXT) return@runCatching false
        if (run.strictInt("confirmed_caret") != 4) return@runCatching false
        if (run.strictInt("repetitions_completed") != 1) return@runCatching false
        true
    }.getOrDefault(false)

    fun isValidCanonicalDiagnosticRun(
        run: JsonObject,
        expectedBatchId: String,
        expectedSourceCommit: String,
    ): Boolean = runCatching {
        if (run.strictInt("schema_version") != EXPECTED_SCHEMA_VERSION) return@runCatching false
        val runId = run.strictString("run_id") ?: return@runCatching false
        if (!runId.matches(UUID_REGEX)) return@runCatching false
        if (run.strictString("batch_id") != expectedBatchId) return@runCatching false
        if (run.strictString("source_commit") != expectedSourceCommit) return@runCatching false
        if (run.strictString("outcome") != "DIAGNOSTIC_COMPLETE") return@runCatching false
        if (run.strictString("reason").isNullOrBlank()) return@runCatching false
        if (run.strictString("suite") != DebugQaMode.STRUCTURE.code) return@runCatching false
        if (run.strictBoolean("diagnostic_only") != true) return@runCatching false
        if (run.strictBoolean("outcome_unknown") != false) return@runCatching false
        if (run.strictInt("completed_keys") != 0) return@runCatching false
        if (run.strictInt("touch_attempts") != 0) return@runCatching false
        if ("actual_keys_dispatched" in run && run.strictInt("actual_keys_dispatched") != 0) return@runCatching false
        if ("possible_dispatch_in_flight" in run && run.strictBoolean("possible_dispatch_in_flight") != false) return@runCatching false
        true
    }.getOrDefault(false)

    private fun validateDistinctOrderedRuns(
        runs: List<JsonObject>,
        expectedBatchId: String,
        expectedSourceCommit: String,
    ): Boolean {
        val seenRunIds = mutableSetOf<String>()
        val repetitionIndices = mutableListOf<Int>()
        var anyRepetitionIndex = false
        for (run in runs) {
            val runId = run.strictString("run_id") ?: return false
            if (!runId.matches(UUID_REGEX) || !seenRunIds.add(runId)) return false
            if (run.strictString("batch_id") != expectedBatchId) return false
            if (run.strictString("source_commit") != expectedSourceCommit) return false
            if ("repetition_index" in run) {
                anyRepetitionIndex = true
                val repIdx = run.strictInt("repetition_index") ?: return false
                repetitionIndices += repIdx
            }
        }
        if (anyRepetitionIndex) {
            if (repetitionIndices.size != runs.size) return false
            val zeroBased = (0 until runs.size).toList()
            val oneBased = (1..runs.size).toList()
            if (repetitionIndices != zeroBased && repetitionIndices != oneBased) return false
        }
        return true
    }

    /**
     * Producer step transition: NEVER promotes overall batch state to PASS before the final
     * requested repetition completes.
     */
    fun resolveBatchStepOutcome(
        mode: DebugQaMode,
        stepIndex: Int,
        stepResult: JsonObject,
    ): BatchStepDecision {
        val stepTerminal = DebugQaBatchPolicy.terminalState(mode, stepResult)
        return if (stepTerminal == "PASS" && stepIndex < mode.repetitions - 1) {
            BatchStepDecision(batchState = "IN_PROGRESS", shouldContinue = true)
        } else {
            BatchStepDecision(batchState = stepTerminal, shouldContinue = false)
        }
    }

    /**
     * Shared producer finalization guard executed in `finally` before building/persisting the
     * terminal canonical batch. Downgrades any incomplete or inconsistent PASS (including
     * mid-batch non-Exception Error/Throwable aborts leaving IN_PROGRESS or <3 verified runs)
     * to UNKNOWN with zero replay or re-entry.
     */
    fun finalizeTerminalBatchState(
        mode: DebugQaMode,
        batchId: String,
        sourceCommit: String,
        candidateState: String,
        candidateReason: String,
        results: List<JsonObject>,
    ): FinalizedBatchOutcome {
        val safeReason = candidateReason.takeIf { it.isNotBlank() } ?: "unavailable"
        if (candidateState == "IN_PROGRESS") {
            return FinalizedBatchOutcome("UNKNOWN", "aborted_mid_batch_error")
        }
        if (candidateState == "PASS") {
            val validPass = !mode.diagnosticOnly &&
                mode.repetitions == DebugQaBatchPolicy.REPETITIONS &&
                results.size == DebugQaBatchPolicy.REPETITIONS &&
                validateDistinctOrderedRuns(results, batchId, sourceCommit) &&
                results.all { isValidCanonicalPassRun(it, batchId, sourceCommit) }
            return if (validPass) {
                FinalizedBatchOutcome("PASS", safeReason)
            } else {
                FinalizedBatchOutcome("UNKNOWN", "incomplete_batch_pass_refused")
            }
        }
        if (candidateState == "DIAGNOSTIC_COMPLETE") {
            val validDiag = mode.diagnosticOnly &&
                results.size == 1 &&
                validateDistinctOrderedRuns(results, batchId, sourceCommit) &&
                isValidCanonicalDiagnosticRun(results[0], batchId, sourceCommit)
            return if (validDiag) {
                FinalizedBatchOutcome("DIAGNOSTIC_COMPLETE", safeReason)
            } else {
                FinalizedBatchOutcome("UNKNOWN", "incomplete_diagnostic_refused")
            }
        }
        return if (DebugQaLifecyclePolicy.isExportableTerminalState(candidateState)) {
            FinalizedBatchOutcome(candidateState, safeReason)
        } else {
            FinalizedBatchOutcome("UNKNOWN", "invalid_terminal_batch_state")
        }
    }

    /**
     * Defense-in-depth persistence guard: ensures an invalid or incomplete PASS/DIAGNOSTIC_COMPLETE
     * batch snapshot can never be persisted or exported even by a direct caller.
     */
    fun guardCanonicalBatchForPersistence(
        batch: JsonObject,
        expectedBatchId: String,
        expectedSourceCommit: String,
    ): JsonObject {
        val state = batch.strictString("state")
        if (state !in setOf("PASS", "DIAGNOSTIC_COMPLETE")) return batch
        if (isValidCanonicalBatch(batch, expectedBatchId, expectedSourceCommit)) return batch
        val downgradeReason = if (state == "PASS") "incomplete_batch_pass_refused" else "incomplete_diagnostic_refused"
        return buildJsonObject {
            for ((k, v) in batch) {
                when (k) {
                    "state" -> put("state", "UNKNOWN")
                    "reason" -> put("reason", downgradeReason)
                    else -> put(k, v)
                }
            }
        }
    }

    /**
     * Authoritative cold-read / restore / recovery / export canonical batch validator.
     * Fails closed (false, never throwing) on any missing, malformed, wrong-type, corrupt,
     * duplicate, or evidence-incomplete canonical batch — while preserving all legitimate
     * 3/3 PASS, 1/1 DIAGNOSTIC_COMPLETE, and non-PASS / pre-run terminal batches.
     */
    fun isValidCanonicalBatch(
        candidate: JsonObject?,
        expectedBatchId: String,
        expectedSourceCommit: String,
    ): Boolean = runCatching {
        if (candidate == null) return@runCatching false
        if (!expectedBatchId.matches(UUID_REGEX) || expectedSourceCommit.isBlank()) return@runCatching false
        if (candidate.strictInt("schema_version") != EXPECTED_SCHEMA_VERSION) return@runCatching false
        if (candidate.strictString("batch_id") != expectedBatchId) return@runCatching false
        if (candidate.strictString("source_commit") != expectedSourceCommit) return@runCatching false
        val state = candidate.strictString("state") ?: return@runCatching false
        if (!DebugQaLifecyclePolicy.isExportableTerminalState(state)) return@runCatching false
        if (candidate.strictString("reason").isNullOrBlank()) return@runCatching false
        val mode = candidate.strictString("mode") ?: return@runCatching false
        val preRunTerminal = candidate.strictBoolean("pre_run_terminal") ?: return@runCatching false
        val repetitionsRequested = candidate.strictInt("repetitions_requested") ?: return@runCatching false
        val repetitionsCompleted = candidate.strictInt("repetitions_completed") ?: return@runCatching false
        val runsArray = candidate.strictArray("runs") ?: return@runCatching false
        val runObjects = runsArray.map { (it as? JsonObject) ?: return@runCatching false }

        when (state) {
            "PASS" -> {
                if (preRunTerminal) return@runCatching false
                if (mode != DebugQaMode.SIX_KEY.code) return@runCatching false
                if (repetitionsRequested != DebugQaBatchPolicy.REPETITIONS) return@runCatching false
                if (repetitionsCompleted != DebugQaBatchPolicy.REPETITIONS) return@runCatching false
                if (runObjects.size != DebugQaBatchPolicy.REPETITIONS) return@runCatching false
                if (!validateDistinctOrderedRuns(runObjects, expectedBatchId, expectedSourceCommit)) return@runCatching false
                runObjects.all { isValidCanonicalPassRun(it, expectedBatchId, expectedSourceCommit) }
            }
            "DIAGNOSTIC_COMPLETE" -> {
                if (preRunTerminal) return@runCatching false
                if (mode != DebugQaMode.STRUCTURE.code) return@runCatching false
                if (repetitionsRequested != 1) return@runCatching false
                if (repetitionsCompleted != 0) return@runCatching false
                if (runObjects.size != 1) return@runCatching false
                if (!validateDistinctOrderedRuns(runObjects, expectedBatchId, expectedSourceCommit)) return@runCatching false
                isValidCanonicalDiagnosticRun(runObjects[0], expectedBatchId, expectedSourceCommit)
            }
            else -> {
                val allowedModes = if (preRunTerminal) {
                    setOf(DebugQaMode.SIX_KEY.code, DebugQaMode.STRUCTURE.code, "unknown")
                } else {
                    setOf(DebugQaMode.SIX_KEY.code, DebugQaMode.STRUCTURE.code)
                }
                if (mode !in allowedModes) return@runCatching false
                val expectedReq = when (mode) {
                    DebugQaMode.SIX_KEY.code -> DebugQaBatchPolicy.REPETITIONS
                    DebugQaMode.STRUCTURE.code -> 1
                    else -> 0
                }
                if (repetitionsRequested != expectedReq) return@runCatching false
                if (preRunTerminal) {
                    if (runObjects.isNotEmpty() || repetitionsCompleted != 0) return@runCatching false
                    true
                } else {
                    if (runObjects.size > repetitionsRequested) return@runCatching false
                    if (runObjects.isNotEmpty() && !validateDistinctOrderedRuns(runObjects, expectedBatchId, expectedSourceCommit)) {
                        return@runCatching false
                    }
                    val observedPassCount = runObjects.count { it.strictString("outcome") == "PASS" }
                    repetitionsCompleted == observedPassCount && repetitionsCompleted <= runObjects.size
                }
            }
        }
    }.getOrDefault(false)

    private fun canonicalEquivalenceKey(batch: JsonObject): List<String?> = listOf(
        batch["batch_id"]?.jsonPrimitive?.contentOrNull,
        batch["source_commit"]?.jsonPrimitive?.contentOrNull,
        batch["state"]?.jsonPrimitive?.contentOrNull,
        batch["reason"]?.jsonPrimitive?.contentOrNull,
        batch["repetitions_completed"]?.jsonPrimitive?.contentOrNull,
        batch["runs"]?.toString(),
    )

    /**
     * Exact batch-ID canonical lookup across history and latest copies.
     * - Rejects stale/cross-batch copies (wrong batch_id, wrong source_commit, non-terminal).
     * - Fails closed with [CanonicalBatchLookup.Conflict] if history and latest disagree
     *   for the same batch ID.
     * - Supports history-only recovery when latest is missing/stale/corrupt, and latest-only
     *   recovery when history is missing/corrupt.
     */
    fun resolveCanonicalBatchById(
        expectedBatchId: String,
        expectedSourceCommit: String,
        historyCopy: JsonObject?,
        latestCopy: JsonObject?,
    ): CanonicalBatchLookup {
        if (!expectedBatchId.matches(Regex("[a-f0-9-]{36}"))) return CanonicalBatchLookup.Missing
        val hValid = isValidCanonicalBatch(historyCopy, expectedBatchId, expectedSourceCommit)
        val lValid = isValidCanonicalBatch(latestCopy, expectedBatchId, expectedSourceCommit)
        return when {
            hValid && lValid -> {
                if (canonicalEquivalenceKey(historyCopy!!) != canonicalEquivalenceKey(latestCopy!!)) {
                    CanonicalBatchLookup.Conflict("conflicting_canonical_batch_copies")
                } else {
                    CanonicalBatchLookup.Found(historyCopy, source = "history", historyValid = true, latestValid = true)
                }
            }
            hValid -> CanonicalBatchLookup.Found(historyCopy!!, source = "history", historyValid = true, latestValid = false)
            lValid -> CanonicalBatchLookup.Found(latestCopy!!, source = "latest", historyValid = false, latestValid = true)
            else -> CanonicalBatchLookup.Missing
        }
    }

    /**
     * Crash-restart resolution combining runner-status metadata with disk-verified canonical
     * batch lookup. NEVER promotes runner-status metadata alone to a durable PASS when the
     * canonical batch record is missing or conflicting on disk.
     */
    fun resolvePostCrashStatus(
        runnerStatusState: String,
        runnerStatusStage: String,
        runnerBatchId: String?,
        lookup: CanonicalBatchLookup,
    ): PostCrashResolution {
        if (runnerBatchId == null) {
            return if (runnerStatusState in setOf("PASS", "RUNNING", "WAITING")) {
                PostCrashResolution("INTERRUPTED", "no_automatic_replay", durableBatchVerified = false)
            } else {
                PostCrashResolution(runnerStatusState, runnerStatusStage, durableBatchVerified = false)
            }
        }
        return when (lookup) {
            is CanonicalBatchLookup.Found -> {
                val diskState = lookup.batch["state"]?.jsonPrimitive?.contentOrNull ?: "UNKNOWN"
                val stage = if (runnerStatusState in setOf("RUNNING", "WAITING")) {
                    "export_status_unavailable"
                } else {
                    runnerStatusStage
                }
                PostCrashResolution(diskState, stage, durableBatchVerified = true)
            }
            is CanonicalBatchLookup.Conflict ->
                PostCrashResolution("UNKNOWN", lookup.reason, durableBatchVerified = false)
            CanonicalBatchLookup.Missing ->
                if (runnerStatusState in setOf("RUNNING", "WAITING")) {
                    PostCrashResolution("INTERRUPTED", "no_automatic_replay", durableBatchVerified = false)
                } else {
                    PostCrashResolution("UNKNOWN", "canonical_batch_unpersisted_no_replay", durableBatchVerified = false)
                }
        }
    }

    fun persistRun(
        canonical: JsonObject,
        writeHistory: (JsonObject) -> Unit,
        writeLatest: (JsonObject) -> Unit,
        publishLive: () -> Unit = {},
        verifyHistory: ((JsonObject) -> Boolean)? = null,
        verifyLatest: ((JsonObject) -> Boolean)? = null,
    ): RunResult {
        val canonicalOutcome = canonical["outcome"]?.jsonPrimitive?.contentOrNull ?: "UNKNOWN"
        val historyStatus = writeAndVerify(canonical, writeHistory, verifyHistory)
        val latestStatus = writeAndVerify(canonical, writeLatest, verifyLatest)
        val liveStatus = if (runCatching { publishLive() }.isSuccess) {
            DebugQaStorageStatus.SAVED
        } else DebugQaStorageStatus.FAILED
        val durable = historyStatus == DebugQaStorageStatus.SAVED || latestStatus == DebugQaStorageStatus.SAVED
        val persistence = buildJsonObject {
            put("canonical_outcome", canonicalOutcome)
            put("canonical_durably_persisted", durable)
            put("durability_state", if (durable) "DURABLE_ON_DISK" else "MEMORY_ONLY_UNPERSISTED")
            put("disk_recovery_available", durable)
            put("history_status", historyStatus.name)
            put("latest_status", latestStatus.name)
            put("live_status", liveStatus.name)
        }
        return RunResult(
            canonical = canonical,
            resultWithPersistence = withPersistenceBlock(canonical, persistence),
            historyStatus = historyStatus,
            latestStatus = latestStatus,
            liveStatus = liveStatus,
        )
    }

    fun persistBatchAndExport(
        canonicalBatch: JsonObject,
        writeHistory: (JsonObject) -> Unit,
        writeLatest: (JsonObject) -> Unit,
        exportEnabled: Boolean,
        exportBatch: (JsonObject) -> String,
        verifyHistory: ((JsonObject) -> Boolean)? = null,
        verifyLatest: ((JsonObject) -> Boolean)? = null,
    ): BatchResult {
        val canonicalState = canonicalBatch["state"]?.jsonPrimitive?.contentOrNull ?: "UNKNOWN"
        val historyStatus = writeAndVerify(canonicalBatch, writeHistory, verifyHistory)
        val latestStatus = writeAndVerify(canonicalBatch, writeLatest, verifyLatest)
        val exportStatus = if (!exportEnabled) {
            "NOT_ENABLED"
        } else {
            runCatching { exportBatch(canonicalBatch) }.getOrDefault("FAILED")
        }
        val durable = historyStatus == DebugQaStorageStatus.SAVED || latestStatus == DebugQaStorageStatus.SAVED
        val persistence = buildJsonObject {
            put("canonical_state", canonicalState)
            put("canonical_durably_persisted", durable)
            put("durability_state", if (durable) "DURABLE_ON_DISK" else "MEMORY_ONLY_UNPERSISTED")
            put("disk_recovery_available", durable)
            put("history_status", historyStatus.name)
            put("latest_status", latestStatus.name)
            put("export_status", exportStatus)
        }
        return BatchResult(
            canonical = canonicalBatch,
            batchWithPersistence = withPersistenceBlock(canonicalBatch, persistence),
            historyStatus = historyStatus,
            latestStatus = latestStatus,
            exportStatus = exportStatus,
        )
    }

    /**
     * Storage-only recovery from an already-committed authoritative immutable canonical batch
     * (either verified on disk by exact batch ID, or still held live in memory in the current process).
     * Performs ZERO input execution and ZERO key replay.
     */
    fun recoverBatchStorageAndExport(
        canonicalBatch: JsonObject,
        recoverHistory: Boolean,
        recoverLatest: Boolean,
        recoverExport: Boolean,
        writeHistory: (JsonObject) -> Unit,
        writeLatest: (JsonObject) -> Unit,
        exportBatch: (JsonObject) -> String,
        verifyHistory: ((JsonObject) -> Boolean)? = null,
        verifyLatest: ((JsonObject) -> Boolean)? = null,
        alreadyDurableOnDisk: Boolean = true,
    ): BatchResult {
        val canonicalState = canonicalBatch["state"]?.jsonPrimitive?.contentOrNull ?: "UNKNOWN"
        val historyStatus = if (!recoverHistory) {
            DebugQaStorageStatus.SKIPPED
        } else writeAndVerify(canonicalBatch, writeHistory, verifyHistory)
        val latestStatus = if (!recoverLatest) {
            DebugQaStorageStatus.SKIPPED
        } else writeAndVerify(canonicalBatch, writeLatest, verifyLatest)
        val exportStatus = if (!recoverExport) {
            "SKIPPED"
        } else {
            runCatching { exportBatch(canonicalBatch) }.getOrDefault("FAILED")
        }
        val durableNow = alreadyDurableOnDisk ||
            historyStatus == DebugQaStorageStatus.SAVED ||
            latestStatus == DebugQaStorageStatus.SAVED
        val persistence = buildJsonObject {
            put("canonical_state", canonicalState)
            put("canonical_durably_persisted", durableNow)
            put("durability_state", if (durableNow) "DURABLE_ON_DISK" else "MEMORY_ONLY_UNPERSISTED")
            put("disk_recovery_available", durableNow)
            put("history_status", historyStatus.name)
            put("latest_status", latestStatus.name)
            put("export_status", exportStatus)
            put("storage_only_recovery", true)
        }
        return BatchResult(
            canonical = canonicalBatch,
            batchWithPersistence = withPersistenceBlock(canonicalBatch, persistence),
            historyStatus = historyStatus,
            latestStatus = latestStatus,
            exportStatus = exportStatus,
        )
    }
}

/** Main-thread owner of local confirmation and one-shot service admission. Nothing is rehydrated from disk. */
internal class DebugQaRunAdmission {
    companion object {
        /** Operational admission guard (separate from native guards): do not admit local QA
         * confirmation or start while this app's control session is not IDLE/ENDED. */
        fun blocksForActiveControlSession(state: ControlSession.State?): Boolean =
            state != null && state !in setOf(ControlSession.State.IDLE, ControlSession.State.ENDED)
    }

    private val usedIds = LinkedHashSet<String>()
    @Volatile var current: DebugQaRunRequest? = null
        private set
    private var waitingGeneration: Long? = null
    private var queued: DebugQaApprovedRun? = null
    @Volatile var active: DebugQaApprovedRun? = null
        private set

    @Synchronized
    fun reserve(request: DebugQaRunRequest, captureBusy: Boolean): DebugQaAdmissionOutcome {
        if (request.id in usedIds || current?.id == request.id) return DebugQaAdmissionOutcome.DUPLICATE
        if (current != null || captureBusy) return DebugQaAdmissionOutcome.BUSY
        current = request
        return DebugQaAdmissionOutcome.ACCEPTED
    }

    @Synchronized
    fun waitForConsent(request: DebugQaRunRequest, generation: Long) {
        check(current == request && queued == null && active == null)
        waitingGeneration = generation
    }

    @Synchronized
    fun pendingConsent(id: String?, mode: String?, generation: Long): DebugQaRunRequest? =
        current?.takeIf { it.id == id && it.mode.code == mode && waitingGeneration == generation }

    @Synchronized
    fun queue(run: DebugQaApprovedRun): Boolean {
        if (current != run.request || queued != null || active != null) return false
        val expected = if (run.consent == DebugQaConsent.NEW_OS_APPROVAL) run.projectionGeneration else null
        if (waitingGeneration != expected) return false
        waitingGeneration = null
        queued = run
        return true
    }

    @Synchronized
    fun admit(id: String?, action: String?): Pair<DebugQaAdmissionOutcome, DebugQaApprovedRun?> {
        if (id != null && id in usedIds) return DebugQaAdmissionOutcome.DUPLICATE to null
        val run = queued
        if (run == null || id != run.request.id || action != run.request.mode.action)
            return (if (current != null && id != current?.id) DebugQaAdmissionOutcome.BUSY
                else DebugQaAdmissionOutcome.DENIED) to null
        queued = null
        active = run
        remember(run.request.id)
        return DebugQaAdmissionOutcome.ACCEPTED to run
    }

    @Synchronized
    fun finish(request: DebugQaRunRequest): Boolean {
        if (current != request) return false
        remember(request.id)
        current = null
        waitingGeneration = null
        queued = null
        active = null
        return true
    }

    private fun remember(id: String) {
        usedIds.add(id)
        if (usedIds.size > 64) usedIds.remove(usedIds.first())
    }
}
