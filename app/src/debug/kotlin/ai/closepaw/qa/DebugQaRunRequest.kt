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
) {
    fun json(): JsonObject = buildJsonObject {
        projectionLeaseElapsedMs?.let { put("projection_lease_elapsed_ms", it.coerceAtLeast(0L)) }
        awaitChromeElapsedMs?.let { put("await_chrome_elapsed_ms", it.coerceAtLeast(0L)) }
        chromePrepareElapsedMs?.let { put("chrome_prepare_elapsed_ms", it.coerceAtLeast(0L)) }
        sixKeySequenceElapsedMs?.let { put("six_key_sequence_elapsed_ms", it.coerceAtLeast(0L)) }
        recoveryElapsedMs?.let { put("recovery_elapsed_ms", it.coerceAtLeast(0L)) }
        totalRunElapsedMs?.let { put("total_run_elapsed_ms", it.coerceAtLeast(0L)) }
        batchElapsedMs?.let { put("batch_elapsed_ms", it.coerceAtLeast(0L)) }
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

    fun isValidCanonicalBatch(
        candidate: JsonObject?,
        expectedBatchId: String,
        expectedSourceCommit: String,
    ): Boolean {
        if (candidate == null) return false
        if (candidate["batch_id"]?.jsonPrimitive?.contentOrNull != expectedBatchId) return false
        if (candidate["source_commit"]?.jsonPrimitive?.contentOrNull != expectedSourceCommit) return false
        return DebugQaLifecyclePolicy.isExportableTerminalState(candidate["state"]?.jsonPrimitive?.contentOrNull)
    }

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
