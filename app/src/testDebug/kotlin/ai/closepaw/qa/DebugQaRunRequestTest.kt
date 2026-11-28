package ai.closepaw.qa

import ai.closepaw.chatgpt.control.ControlSession
import ai.closepaw.platform.virtualdisplay.MediaProjectionConsentGate
import ai.closepaw.platform.virtualdisplay.ProjectionConsentState
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Test

class DebugQaRunRequestTest {
    @Test fun confirmedModeBindsConsentActionAndRepetitionLimit() {
        val actions = mapOf(
            DebugQaMode.STRUCTURE to "ai.closepaw.qa.DIAG_USER_ARMED",
            DebugQaMode.SIX_KEY to "ai.closepaw.qa.RUN_USER_ARMED",
        )
        for ((mode, action) in actions) {
            val request = DebugQaRunRequest(mode)
            val gate = MediaProjectionConsentGate()
            val admission = DebugQaRunAdmission()
            assertEquals(DebugQaAdmissionOutcome.ACCEPTED, admission.reserve(request, captureBusy = false))
            assertTrue(gate.onRequestStarted(screenObservation = true))
            admission.waitForConsent(request, gate.generation)

            // A recreated screen has only the saved IDs and generation, and must rejoin the live reservation.
            val generation = gate.generation
            val otherMode = DebugQaMode.entries.single { it != mode }
            assertNull(admission.pendingConsent(request.id, otherMode.code, generation))
            assertNull(admission.pendingConsent(request.id, mode.code, generation + 1))
            assertNull(DebugQaRunAdmission().pendingConsent(request.id, mode.code, generation))
            val restored = checkNotNull(admission.pendingConsent(request.id, mode.code, generation))
            assertSame(request, restored)
            assertTrue(gate.onDecision(true, "android-consent") is ProjectionConsentState.Granted)
            assertFalse(admission.queue(DebugQaApprovedRun(restored, DebugQaConsent.NEW_OS_APPROVAL, generation + 1)))
            val approved = DebugQaApprovedRun(restored, DebugQaConsent.NEW_OS_APPROVAL, generation)
            assertTrue(admission.queue(approved))
            assertNull(admission.pendingConsent(request.id, mode.code, generation))
            assertEquals(DebugQaAdmissionOutcome.DENIED, admission.admit(request.id, actions.getValue(otherMode)).first)
            assertEquals(DebugQaAdmissionOutcome.ACCEPTED to approved, admission.admit(request.id, action))
            assertEquals(if (mode == DebugQaMode.STRUCTURE) 1 else 3, approved.request.mode.repetitions)
        }
    }

    @Test fun competingStartsCannotReplacePendingQueuedOrRunningRequest() {
        val admission = DebugQaRunAdmission()
        val first = DebugQaRunRequest(DebugQaMode.SIX_KEY)
        val second = DebugQaRunRequest(DebugQaMode.STRUCTURE)
        assertEquals(DebugQaAdmissionOutcome.BUSY, admission.reserve(first, captureBusy = true))
        assertEquals(DebugQaAdmissionOutcome.ACCEPTED, admission.reserve(first, captureBusy = false))
        assertEquals(DebugQaAdmissionOutcome.BUSY, admission.reserve(second, captureBusy = false))
        assertEquals(DebugQaAdmissionOutcome.DUPLICATE, admission.reserve(first, captureBusy = false))
        assertTrue(admission.queue(DebugQaApprovedRun(first, DebugQaConsent.EXISTING_OS_APPROVAL, 1)))
        assertEquals(DebugQaAdmissionOutcome.BUSY, admission.admit(second.id, second.mode.action).first)
        assertEquals(DebugQaAdmissionOutcome.ACCEPTED, admission.admit(first.id, first.mode.action).first)
        assertEquals(DebugQaAdmissionOutcome.DUPLICATE, admission.admit(first.id, first.mode.action).first)
        assertEquals(DebugQaAdmissionOutcome.BUSY, admission.reserve(second, captureBusy = false))
        assertFalse(admission.finish(second))
        assertTrue(admission.finish(first))
        assertEquals(DebugQaAdmissionOutcome.DUPLICATE, admission.admit(first.id, first.mode.action).first)
        assertEquals(DebugQaAdmissionOutcome.ACCEPTED, admission.reserve(second, captureBusy = false))
    }

    @Test fun deniedOrInterruptedApprovalCannotBecomeServiceAdmission() {
        val request = DebugQaRunRequest(DebugQaMode.SIX_KEY)
        val gate = MediaProjectionConsentGate()
        val admission = DebugQaRunAdmission()
        admission.reserve(request, captureBusy = false)
        gate.onRequestStarted(screenObservation = true)
        admission.waitForConsent(request, gate.generation)
        assertEquals(ProjectionConsentState.Denied, gate.onDecision(false, null))
        assertTrue(admission.finish(request))
        assertFalse(admission.queue(DebugQaApprovedRun(request, DebugQaConsent.NEW_OS_APPROVAL, gate.generation)))
        assertNull(admission.pendingConsent(request.id, request.mode.code, gate.generation))
        assertEquals(DebugQaAdmissionOutcome.DENIED,
            DebugQaRunAdmission().admit(request.id, request.mode.action).first)
    }

    @Test fun exportFailureIsVisibleWithoutChangingTerminalQaOutcome() {
        val request = DebugQaRunRequest(DebugQaMode.STRUCTURE, "local-grant")
        val outcome = exportDebugQaResult(request.exportGrant, { "local-grant" }) { error("storage fault") }
        assertEquals(DebugQaExportOutcome.FAILED, outcome)
        val status = DebugQaStatus(request, "DIAGNOSTIC_COMPLETE", "structural_key_evidence_captured_without_input", outcome)
        assertTrue(status.description().startsWith("DIAGNOSTIC_COMPLETE"))
        assertTrue(status.description().contains("Downloads JSON export failed"))
        assertEquals(DebugQaExportOutcome.SAVED, exportDebugQaResult("grant", { "grant" }) { true })
        assertEquals(DebugQaExportOutcome.REVOKED, exportDebugQaResult("grant", { "grant" }) { false })
        assertEquals(DebugQaExportOutcome.REVOKED, exportDebugQaResult("old-grant", { "new-grant" }) {
            fail("A new grant cannot authorize an already confirmed run")
            true
        })
        assertEquals(DebugQaExportOutcome.NOT_ENABLED, exportDebugQaResult(null, { "new-grant" }) {
            fail("Enabling export cannot change a previously confirmed run")
            true
        })
    }

    @Test fun unknownEffectStopsTheBatchAndStructuralSuccessCannotAuthorizeTyping() {
        val unknown = buildJsonObject { put("outcome", "UNKNOWN"); put("outcome_unknown", true) }
        val structural = buildJsonObject { put("outcome", "DIAGNOSTIC_COMPLETE") }
        assertEquals("UNKNOWN", DebugQaBatchPolicy.terminalState(DebugQaMode.SIX_KEY, unknown))
        assertFalse(DebugQaBatchPolicy.mayProceedAfter(unknown))
        assertEquals("DIAGNOSTIC_COMPLETE", DebugQaBatchPolicy.terminalState(DebugQaMode.STRUCTURE, structural))
        assertEquals("BLOCKED", DebugQaBatchPolicy.terminalState(DebugQaMode.SIX_KEY, structural))
    }

    @Test fun activeControlSessionBlocksLocalQaConfirmationAndLaunch() {
        assertFalse(DebugQaRunAdmission.blocksForActiveControlSession(null))
        assertFalse(DebugQaRunAdmission.blocksForActiveControlSession(ControlSession.State.IDLE))
        assertFalse(DebugQaRunAdmission.blocksForActiveControlSession(ControlSession.State.ENDED))
        assertTrue(DebugQaRunAdmission.blocksForActiveControlSession(ControlSession.State.ACTIVE))
        assertTrue(DebugQaRunAdmission.blocksForActiveControlSession(ControlSession.State.WAITING))
        assertTrue(DebugQaRunAdmission.blocksForActiveControlSession(ControlSession.State.PAUSED))
        assertTrue(DebugQaRunAdmission.blocksForActiveControlSession(ControlSession.State.REOBSERVING))
    }

    @Test fun preRunDenialFailureAndProcessRestartBuildRedactedExportableBatchSnapshot() {
        for (state in listOf("PASS", "BLOCKED", "DIAGNOSTIC_COMPLETE", "FAILED", "CANCELLED",
            "UNKNOWN", "DENIED", "BUSY", "DUPLICATE", "INTERRUPTED")) {
            assertTrue("Expected $state to be exportable", DebugQaLifecyclePolicy.isExportableTerminalState(state))
        }
        for (nonTerminal in listOf(null, "", "IN_PROGRESS", "WAITING", "RUNNING", "ARBITRARY")) {
            assertFalse("Expected $nonTerminal to be non-exportable", DebugQaLifecyclePolicy.isExportableTerminalState(nonTerminal))
        }
        assertTrue(DebugQaLifecyclePolicy.MAX_BATCH_FILE_BYTES >= 256_000L)
        assertTrue(DebugQaLifecyclePolicy.MAX_EXPORT_BYTES >= 256_000)

        val batchId = "11111111-2222-3333-4444-555555555555"
        val reqId = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"
        val snapshot = DebugQaLifecyclePolicy.buildPreRunBatchSnapshot(
            batchId = batchId,
            requestId = reqId,
            sourceCommit = "0a3e213251bae1af67a0f2f7bbbe31ee2663804d",
            versionName = "0.1.165-capturecandidate",
            versionCode = 166,
            mode = DebugQaMode.SIX_KEY,
            state = "INTERRUPTED",
            stage = "android_observation_approval",
            reason = "stale_android_consent_process_restarted",
            admissionOutcome = DebugQaAdmissionOutcome.DENIED,
            consent = null,
            candidateControlSessionState = ControlSession.State.ENDED,
            nowEpochMs = 1_795_671_263_396L,
        )
        assertEquals(3, snapshot["schema_version"]?.jsonPrimitive?.intOrNull)
        assertEquals(batchId, snapshot["batch_id"]?.jsonPrimitive?.content)
        assertEquals(reqId, snapshot["request_id"]?.jsonPrimitive?.content)
        assertEquals("0a3e213251bae1af67a0f2f7bbbe31ee2663804d", snapshot["source_commit"]?.jsonPrimitive?.content)
        assertEquals("INTERRUPTED", snapshot["state"]?.jsonPrimitive?.content)
        assertEquals("android_observation_approval", snapshot["stage"]?.jsonPrimitive?.content)
        assertEquals("stale_android_consent_process_restarted", snapshot["reason"]?.jsonPrimitive?.content)
        assertEquals("six_key_first_pass", snapshot["mode"]?.jsonPrimitive?.content)
        assertEquals("NONE", snapshot["projection_consent"]?.jsonPrimitive?.content)
        assertEquals("DENIED", snapshot["service_admission"]?.jsonPrimitive?.content)
        assertEquals("ENDED", snapshot["candidate_control_session_state"]?.jsonPrimitive?.content)
        assertEquals(false, snapshot["release_session_ended_externally_verified"]?.jsonPrimitive?.booleanOrNull)
        assertEquals(true, snapshot["pre_run_terminal"]?.jsonPrimitive?.booleanOrNull)
        assertEquals(false, snapshot["outcome_unknown"]?.jsonPrimitive?.booleanOrNull)
        assertEquals(3, snapshot["repetitions_requested"]?.jsonPrimitive?.intOrNull)
        assertEquals(0, snapshot["repetitions_completed"]?.jsonPrimitive?.intOrNull)
        assertEquals(0, snapshot["runs"]?.jsonArray?.size)

        // Unsafe strings / malformed IDs / unknown state must sanitize fail-closed without leaking raw text
        val sanitized = DebugQaLifecyclePolicy.buildPreRunBatchSnapshot(
            batchId = "not-a-uuid",
            requestId = "https://secret.invalid/token",
            sourceCommit = "0a3e213251bae1af67a0f2f7bbbe31ee2663804d",
            versionName = "0.1.165-capturecandidate",
            versionCode = 166,
            mode = null,
            state = "ARBITRARY_SECRET",
            stage = "https://private.invalid/stage",
            reason = "SECRET TOKEN!",
        )
        assertEquals("FAILED", sanitized["state"]?.jsonPrimitive?.content)
        assertEquals("unavailable", sanitized["stage"]?.jsonPrimitive?.content)
        assertEquals("unavailable", sanitized["reason"]?.jsonPrimitive?.content)
        assertEquals("unknown", sanitized["mode"]?.jsonPrimitive?.content)
        assertTrue(sanitized["batch_id"]!!.jsonPrimitive.content.matches(Regex("[a-f0-9-]{36}")))
        assertTrue(sanitized["request_id"]!!.jsonPrimitive.content.matches(Regex("[a-f0-9-]{36}")))
        val serialized = sanitized.toString()
        assertFalse(serialized.contains("secret.invalid"))
        assertFalse(serialized.contains("private.invalid"))
        assertFalse(serialized.contains("SECRET TOKEN"))

        // Verify admission.current stays non-null (isBusy == true) across reserve -> waitForConsent -> queue -> admit -> finish
        val admission = DebugQaRunAdmission()
        val req = DebugQaRunRequest(DebugQaMode.SIX_KEY)
        assertNull(admission.current)
        assertEquals(DebugQaAdmissionOutcome.ACCEPTED, admission.reserve(req, captureBusy = false))
        assertNotNull(admission.current)
        admission.waitForConsent(req, 42L)
        assertNotNull(admission.current)
        assertTrue(admission.queue(DebugQaApprovedRun(req, DebugQaConsent.NEW_OS_APPROVAL, 42L)))
        assertNotNull(admission.current)
        assertEquals(DebugQaAdmissionOutcome.ACCEPTED, admission.admit(req.id, req.mode.action).first)
        assertNotNull(admission.current)
        assertTrue(admission.finish(req))
        assertNull(admission.current)
    }

    @Test fun canonicalPersistence_faultInjectionPreservesPass_recoversStorageOnlyWithZeroReplay_andRecordsExplicitTimeoutBudgets() {
        // 1. Explicit unchanged timeout budgets recorded (no extensions, no new batch deadline)
        val budgets = DebugQaTimeoutBudgets.json()
        assertEquals(12_000L, budgets["projection_lease_ms"]?.jsonPrimitive?.content?.toLong())
        assertEquals(60_000L, budgets["chrome_foreground_ms"]?.jsonPrimitive?.content?.toLong())
        assertEquals(120_000L, budgets["six_key_round_ms"]?.jsonPrimitive?.content?.toLong())
        assertEquals(3, budgets["recovery_max_attempts"]?.jsonPrimitive?.intOrNull)
        assertEquals(15_000L, budgets["recovery_window_ms"]?.jsonPrimitive?.content?.toLong())
        assertEquals("null", budgets["batch_deadline_ms"].toString())

        val preRun = DebugQaLifecyclePolicy.buildPreRunBatchSnapshot(
            batchId = "11111111-2222-3333-4444-555555555555",
            requestId = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee",
            sourceCommit = "deadbeef",
            versionName = "0.1.170-capturecandidate",
            versionCode = 171,
            mode = DebugQaMode.SIX_KEY,
            state = "DENIED",
            stage = "preflight",
            reason = "test_denial",
        )
        assertEquals(budgets, preRun["timeout_budgets"])

        // 2. Run-level canonical PASS survives latest/history/live write faults without downgrade!
        val canonicalRunPass = buildJsonObject {
            put("outcome", "PASS")
            put("goal_verified", true)
            put("completed_keys", 6)
            put("touch_attempts", 6)
            put("outcome_unknown", false)
            put("final_text", "가 나 ")
            put("final_caret_start", 4)
            put("final_caret_end", 4)
            put("reason", "six_physical_keys_editor_and_caret_confirmed")
        }
        val runLatestFault = DebugQaCanonicalPersistence.persistRun(
            canonical = canonicalRunPass,
            writeHistory = { /* saved */ },
            writeLatest = { throw java.io.IOException("latest_disk_full") },
            publishLive = { throw java.io.IOException("live_disk_full") },
        )
        assertEquals("PASS", runLatestFault.resultWithPersistence["outcome"]?.jsonPrimitive?.content)
        assertTrue("Canonical PASS must still pass DebugQaBatchPolicy.mayProceedAfter even if latest failed",
            DebugQaBatchPolicy.mayProceedAfter(runLatestFault.resultWithPersistence))
        assertEquals(DebugQaStorageStatus.SAVED, runLatestFault.historyStatus)
        assertEquals(DebugQaStorageStatus.FAILED, runLatestFault.latestStatus)
        assertEquals(DebugQaStorageStatus.FAILED, runLatestFault.liveStatus)

        val runHistoryFault = DebugQaCanonicalPersistence.persistRun(
            canonical = canonicalRunPass,
            writeHistory = { throw java.io.IOException("history_disk_full") },
            writeLatest = { /* saved */ },
            publishLive = { /* saved */ },
        )
        assertEquals("PASS", runHistoryFault.resultWithPersistence["outcome"]?.jsonPrimitive?.content)
        assertEquals(DebugQaStorageStatus.FAILED, runHistoryFault.historyStatus)
        assertEquals(DebugQaStorageStatus.SAVED, runHistoryFault.latestStatus)

        // 3. Batch-level canonical PASS survives latest fault, history fault, and export fault separately!
        val canonicalBatchPass = buildJsonObject {
            put("batch_id", "22222222-3333-4444-5555-666666666666")
            put("state", "PASS")
            put("reason", "six_physical_keys_editor_and_caret_confirmed")
            put("timeout_budgets", budgets)
        }
        var inputReplays = 0
        val batchLatestFailExportOk = DebugQaCanonicalPersistence.persistBatchAndExport(
            canonicalBatch = canonicalBatchPass,
            writeHistory = { /* saved */ },
            writeLatest = { throw java.io.IOException("latest_write_fail") },
            exportEnabled = true,
            exportBatch = { batch ->
                assertEquals("PASS", batch["state"]?.jsonPrimitive?.content)
                "SAVED"
            },
        )
        assertEquals("PASS", batchLatestFailExportOk.batchWithPersistence["state"]?.jsonPrimitive?.content)
        assertEquals(DebugQaStorageStatus.SAVED, batchLatestFailExportOk.historyStatus)
        assertEquals(DebugQaStorageStatus.FAILED, batchLatestFailExportOk.latestStatus)
        assertEquals("SAVED", batchLatestFailExportOk.exportStatus)

        val batchExportFail = DebugQaCanonicalPersistence.persistBatchAndExport(
            canonicalBatch = canonicalBatchPass,
            writeHistory = { /* saved */ },
            writeLatest = { /* saved */ },
            exportEnabled = true,
            exportBatch = { throw java.io.IOException("mediastore_unavailable") },
        )
        assertEquals("PASS", batchExportFail.batchWithPersistence["state"]?.jsonPrimitive?.content)
        assertEquals(DebugQaStorageStatus.SAVED, batchExportFail.historyStatus)
        assertEquals(DebugQaStorageStatus.SAVED, batchExportFail.latestStatus)
        assertEquals("FAILED", batchExportFail.exportStatus)

        // 4. Storage-only recovery repairs missing latest & failed export from canonical PASS with ZERO input replay!
        var repairedLatest = false
        var repairedExport = false
        val recovered = DebugQaCanonicalPersistence.recoverBatchStorageAndExport(
            canonicalBatch = canonicalBatchPass,
            recoverHistory = false,
            recoverLatest = true,
            recoverExport = true,
            writeHistory = { fail("History already saved; must skip") },
            writeLatest = { snapshot ->
                assertEquals("PASS", snapshot["state"]?.jsonPrimitive?.content)
                repairedLatest = true
            },
            exportBatch = { snapshot ->
                assertEquals("PASS", snapshot["state"]?.jsonPrimitive?.content)
                repairedExport = true
                "SAVED"
            },
        )
        assertTrue(repairedLatest)
        assertTrue(repairedExport)
        assertEquals(0, inputReplays)
        assertEquals("PASS", recovered.batchWithPersistence["state"]?.jsonPrimitive?.content)
        assertEquals(DebugQaStorageStatus.SKIPPED, recovered.historyStatus)
        assertEquals(DebugQaStorageStatus.SAVED, recovered.latestStatus)
        assertEquals("SAVED", recovered.exportStatus)
    }

    @Test fun r2_canonicalBatchIdConflictDetection_readbackVerification_postCrashDurability_allFaults_andRealStageTimings() {
        val batchA = "22222222-3333-4444-5555-666666666666"
        val batchOther = "99999999-3333-4444-5555-666666666666"
        val sha = "abc123commit"

        fun makePassRun(batchId: String, runId: String) = buildJsonObject {
            put("schema_version", 3)
            put("run_id", runId)
            put("batch_id", batchId)
            put("source_commit", sha)
            put("suite", DebugQaMode.SIX_KEY.code)
            put("diagnostic_only", false)
            put("fixture_package", "com.android.chrome")
            put("input_method_package", "com.samsung.android.honeyboard")
            put("outcome", "PASS")
            put("reason", "six_physical_keys_editor_and_caret_confirmed")
            put("goal_verified", true)
            put("completed_keys", 6)
            put("touch_attempts", 6)
            put("actual_keys_dispatched", 6)
            put("possible_dispatch_in_flight", false)
            put("outcome_unknown", false)
            put("confirmed_text", "가 나 ")
            put("confirmed_caret", 4)
            put("final_text", "가 나 ")
            put("final_caret_start", 4)
            put("final_caret_end", 4)
            put("repetitions_completed", 1)
            put("dispatch_boundary_state", "confirmed_or_not_dispatched")
            put("failure_count", 0)
        }

        fun makeBatch(id: String, state: String, reason: String = "six_physical_keys_editor_and_caret_confirmed") = buildJsonObject {
            put("schema_version", 3)
            put("batch_id", id)
            put("source_commit", sha)
            put("state", state)
            put("reason", reason)
            put("mode", DebugQaMode.SIX_KEY.code)
            put("pre_run_terminal", false)
            put("repetitions_requested", DebugQaBatchPolicy.REPETITIONS)
            put("repetitions_completed", if (state == "PASS") 3 else 0)
            put("runs", kotlinx.serialization.json.buildJsonArray {
                if (state == "PASS") {
                    add(makePassRun(id, "aaaaaaaa-1111-2222-3333-444444444441"))
                    add(makePassRun(id, "aaaaaaaa-1111-2222-3333-444444444442"))
                    add(makePassRun(id, "aaaaaaaa-1111-2222-3333-444444444443"))
                }
            })
        }

        val passA = makeBatch(batchA, "PASS")
        val blockedA = makeBatch(batchA, "BLOCKED", "some_failure")
        val passOther = makeBatch(batchOther, "PASS")

        // 1. History-only recovery when latest is missing or belongs to another/stale batch (NO cross-batch promotion!)
        val histOnly = DebugQaCanonicalPersistence.resolveCanonicalBatchById(batchA, sha, historyCopy = passA, latestCopy = passOther)
        assertTrue(histOnly is DebugQaCanonicalPersistence.CanonicalBatchLookup.Found)
        val histFound = histOnly as DebugQaCanonicalPersistence.CanonicalBatchLookup.Found
        assertEquals("history", histFound.source)
        assertTrue(histFound.historyValid)
        assertFalse(histFound.latestValid)
        assertEquals(batchA, histFound.batch["batch_id"]?.jsonPrimitive?.content)

        // 2. Latest-only recovery when history is missing
        val latestOnly = DebugQaCanonicalPersistence.resolveCanonicalBatchById(batchA, sha, historyCopy = null, latestCopy = passA)
        assertTrue(latestOnly is DebugQaCanonicalPersistence.CanonicalBatchLookup.Found)
        assertEquals("latest", (latestOnly as DebugQaCanonicalPersistence.CanonicalBatchLookup.Found).source)

        // 3. Cross-batch / stale latest with missing history -> Missing (NEVER promote another batch!)
        val staleOnly = DebugQaCanonicalPersistence.resolveCanonicalBatchById(batchA, sha, historyCopy = null, latestCopy = passOther)
        assertTrue(staleOnly is DebugQaCanonicalPersistence.CanonicalBatchLookup.Missing)

        // 4. Conflicting same-ID terminal copies (history=PASS vs latest=BLOCKED) -> FAIL CLOSED Conflict!
        val conflict = DebugQaCanonicalPersistence.resolveCanonicalBatchById(batchA, sha, historyCopy = passA, latestCopy = blockedA)
        assertTrue(conflict is DebugQaCanonicalPersistence.CanonicalBatchLookup.Conflict)
        val postCrashConflict = DebugQaCanonicalPersistence.resolvePostCrashStatus("PASS", "six_physical_keys_editor_and_caret_confirmed", batchA, conflict)
        assertEquals("UNKNOWN", postCrashConflict.state)
        assertEquals("conflicting_canonical_batch_copies", postCrashConflict.stage)
        assertFalse(postCrashConflict.durableBatchVerified)

        // 5. Readback verification failure marks write FAILED even if writer did not throw!
        val readbackFail = DebugQaCanonicalPersistence.persistBatchAndExport(
            canonicalBatch = passA,
            writeHistory = { /* silent corruption */ },
            writeLatest = { /* ok */ },
            exportEnabled = false,
            exportBatch = { "NOT_ENABLED" },
            verifyHistory = { false },
            verifyLatest = { true },
        )
        assertEquals(DebugQaStorageStatus.FAILED, readbackFail.historyStatus)
        assertEquals(DebugQaStorageStatus.SAVED, readbackFail.latestStatus)
        assertTrue(readbackFail.durablyPersisted)

        // 6. BOTH history AND latest fail -> durablyPersisted=false, MEMORY_ONLY_UNPERSISTED;
        //    live in-memory storage repair allowed while process alive, ZERO replay;
        //    if process dies (even if runner-status says PASS or RUNNING!) -> post-crash UNKNOWN/INTERRUPTED, NEVER PASS!
        val bothFail = DebugQaCanonicalPersistence.persistBatchAndExport(
            canonicalBatch = passA,
            writeHistory = { throw java.io.IOException("history_io_err") },
            writeLatest = { throw java.io.IOException("latest_io_err") },
            exportEnabled = true,
            exportBatch = { throw java.io.IOException("export_io_err") },
        )
        assertFalse(bothFail.durablyPersisted)
        assertEquals("PASS", bothFail.batchWithPersistence["state"]?.jsonPrimitive?.content)
        val pBlock = bothFail.batchWithPersistence["persistence"]!!.let { it as kotlinx.serialization.json.JsonObject }
        assertEquals(false, pBlock["canonical_durably_persisted"]?.jsonPrimitive?.booleanOrNull)
        assertEquals("MEMORY_ONLY_UNPERSISTED", pBlock["durability_state"]?.jsonPrimitive?.content)
        assertEquals(false, pBlock["disk_recovery_available"]?.jsonPrimitive?.booleanOrNull)

        // Post-crash when both disk writes failed:
        // (a) Crash AFTER runner-status.json wrote PASS -> MUST NOT claim durable PASS from metadata alone!
        val crashAfterStatusPass = DebugQaCanonicalPersistence.resolvePostCrashStatus(
            runnerStatusState = "PASS",
            runnerStatusStage = "canonical_unpersisted_memory_only",
            runnerBatchId = batchA,
            lookup = DebugQaCanonicalPersistence.CanonicalBatchLookup.Missing,
        )
        assertEquals("UNKNOWN", crashAfterStatusPass.state)
        assertEquals("canonical_batch_unpersisted_no_replay", crashAfterStatusPass.stage)
        assertFalse(crashAfterStatusPass.durableBatchVerified)

        // (b) Crash BEFORE runner-status.json wrote terminal state (still RUNNING) -> INTERRUPTED / no_automatic_replay!
        val crashBeforeStatus = DebugQaCanonicalPersistence.resolvePostCrashStatus(
            runnerStatusState = "RUNNING",
            runnerStatusStage = "key_6_confirmed",
            runnerBatchId = batchA,
            lookup = DebugQaCanonicalPersistence.CanonicalBatchLookup.Missing,
        )
        assertEquals("INTERRUPTED", crashBeforeStatus.state)
        assertEquals("no_automatic_replay", crashBeforeStatus.stage)
        assertFalse(crashBeforeStatus.durableBatchVerified)

        // (c) Crash while RUNNING, but history-only canonical PASS succeeded on disk -> recovers canonical PASS!
        val crashWithHistoryPass = DebugQaCanonicalPersistence.resolvePostCrashStatus(
            runnerStatusState = "RUNNING",
            runnerStatusStage = "key_6_confirmed",
            runnerBatchId = batchA,
            lookup = histOnly,
        )
        assertEquals("PASS", crashWithHistoryPass.state)
        assertTrue(crashWithHistoryPass.durableBatchVerified)

        // (d) Live in-memory storage repair before crash transitions MEMORY_ONLY -> DURABLE_ON_DISK with ZERO replay!
        val memRepair = DebugQaCanonicalPersistence.recoverBatchStorageAndExport(
            canonicalBatch = bothFail.canonical,
            recoverHistory = true,
            recoverLatest = true,
            recoverExport = true,
            writeHistory = { /* now succeeds */ },
            writeLatest = { /* now succeeds */ },
            exportBatch = { "SAVED" },
            verifyHistory = { true },
            verifyLatest = { true },
            alreadyDurableOnDisk = false,
        )
        assertTrue(memRepair.durablyPersisted)
        assertEquals(DebugQaStorageStatus.SAVED, memRepair.historyStatus)
        assertEquals(DebugQaStorageStatus.SAVED, memRepair.latestStatus)
        assertEquals("SAVED", memRepair.exportStatus)

        // 7. Real monotonic per-stage timings (including partial/failure stages & negative clamping)
        val fullTimings = DebugQaStageTimings(
            projectionLeaseElapsedMs = 310L,
            awaitChromeElapsedMs = 820L,
            chromePrepareElapsedMs = 1_450L,
            sixKeySequenceElapsedMs = 4_200L,
            recoveryElapsedMs = 550L,
            totalRunElapsedMs = 6_900L,
            batchElapsedMs = 7_500L,
        ).json()
        assertEquals(310L, fullTimings["projection_lease_elapsed_ms"]?.jsonPrimitive?.content?.toLong())
        assertEquals(820L, fullTimings["await_chrome_elapsed_ms"]?.jsonPrimitive?.content?.toLong())
        assertEquals(1_450L, fullTimings["chrome_prepare_elapsed_ms"]?.jsonPrimitive?.content?.toLong())
        assertEquals(4_200L, fullTimings["six_key_sequence_elapsed_ms"]?.jsonPrimitive?.content?.toLong())
        assertEquals(550L, fullTimings["recovery_elapsed_ms"]?.jsonPrimitive?.content?.toLong())
        assertEquals(6_900L, fullTimings["total_run_elapsed_ms"]?.jsonPrimitive?.content?.toLong())
        assertEquals(7_500L, fullTimings["batch_elapsed_ms"]?.jsonPrimitive?.content?.toLong())

        val partialFailureTimings = DebugQaStageTimings(
            projectionLeaseElapsedMs = -5L,
            awaitChromeElapsedMs = 60_000L,
            chromePrepareElapsedMs = null,
            sixKeySequenceElapsedMs = null,
            recoveryElapsedMs = null,
            totalRunElapsedMs = 60_020L,
        ).json()
        assertEquals(0L, partialFailureTimings["projection_lease_elapsed_ms"]?.jsonPrimitive?.content?.toLong())
        assertEquals(60_000L, partialFailureTimings["await_chrome_elapsed_ms"]?.jsonPrimitive?.content?.toLong())
        assertNull(partialFailureTimings["chrome_prepare_elapsed_ms"])
        assertNull(partialFailureTimings["six_key_sequence_elapsed_ms"])
    }

    @Test fun r3_exactStructuralReadbackVerifier_rejectsEveryStaleCorruptMissingField_layoutSwitchUncertainty_andDiskFaults() {
        val tempDir = java.nio.file.Files.createTempDirectory("closepaw-r3-readback").toFile()
        try {
            val runFile = java.io.File(tempDir, "one-stop-result.json")
            val expectedKey4 = buildJsonObject {
                put("run_id", "11111111-2222-3333-4444-555555555555")
                put("source_commit", "deadbeef")
                put("outcome", "IN_PROGRESS")
                put("stage", "key_4_dispatch")
                put("outcome_unknown", true)
                put("actual_keys_dispatched", 3)
                put("possible_dispatch_in_flight", true)
                put("possible_dispatch_key", 4)
                put("known_unconfirmed_submission_key", kotlinx.serialization.json.JsonNull)
                put("dispatch_boundary_state", "possible_dispatch_write_ahead")
                put("verified_keys", 3)
                put("latest_engine_checkpoint", buildJsonObject {
                    put("event", "pre_dispatch_boundary")
                    put("pending_key_index", 4)
                    put("last_confirmed_key", 3)
                    put("pending_step_state", "dispatched_unconfirmed")
                    put("outcome_unknown", true)
                    put("known_submitted", false)
                })
            }

            // 1. Exact intended snapshot written to disk -> PASS
            runFile.writeText(expectedKey4.toString(), Charsets.UTF_8)
            assertTrue(DebugQaCanonicalPersistence.verifyRunSnapshotFile(runFile, expectedKey4))

            // 2. Every same-stage Key 4 field mutated INDIVIDUALLY (identity + stage + possible_dispatch_in_flight unchanged) -> MUST FAIL
            fun mutateTop(key: String, value: kotlinx.serialization.json.JsonElement): JsonObject =
                JsonObject(expectedKey4.toMutableMap().apply { put(key, value) })

            fun mutateEngine(key: String, value: kotlinx.serialization.json.JsonElement): JsonObject {
                val orig = expectedKey4["latest_engine_checkpoint"]!! as JsonObject
                val mutated = JsonObject(orig.toMutableMap().apply { put(key, value) })
                return mutateTop("latest_engine_checkpoint", mutated)
            }

            val individualCorruptions = listOf(
                "actual_keys_dispatched" to mutateTop("actual_keys_dispatched", kotlinx.serialization.json.JsonPrimitive(2)),
                "possible_dispatch_key" to mutateTop("possible_dispatch_key", kotlinx.serialization.json.JsonPrimitive(1)),
                "known_unconfirmed_submission_key" to mutateTop("known_unconfirmed_submission_key", kotlinx.serialization.json.JsonPrimitive(4)),
                "outcome_unknown" to mutateTop("outcome_unknown", kotlinx.serialization.json.JsonPrimitive(false)),
                "verified_keys" to mutateTop("verified_keys", kotlinx.serialization.json.JsonPrimitive(0)),
                "dispatch_boundary_state" to mutateTop("dispatch_boundary_state", kotlinx.serialization.json.JsonPrimitive("confirmed_or_not_dispatched")),
                "engine.pending_key_index" to mutateEngine("pending_key_index", kotlinx.serialization.json.JsonPrimitive(1)),
                "engine.last_confirmed_key" to mutateEngine("last_confirmed_key", kotlinx.serialization.json.JsonPrimitive(0)),
                "engine.pending_step_state" to mutateEngine("pending_step_state", kotlinx.serialization.json.JsonPrimitive("not_dispatched")),
                "engine.known_submitted" to mutateEngine("known_submitted", kotlinx.serialization.json.JsonPrimitive(true)),
                "engine.event" to mutateEngine("event", kotlinx.serialization.json.JsonPrimitive("pre_touch_refused")),
            )
            for ((label, corrupt) in individualCorruptions) {
                runFile.writeText(corrupt.toString(), Charsets.UTF_8)
                assertFalse("Corrupted $label must fail exact readback", DebugQaCanonicalPersistence.verifyRunSnapshotFile(runFile, expectedKey4))
            }

            // 3. Layout-switch uncertainty mismatch (same stage, possible_dispatch_in_flight=false, outcome_unknown flipped) -> MUST FAIL
            val expectedLayout = buildJsonObject {
                put("run_id", "11111111-2222-3333-4444-555555555555")
                put("source_commit", "deadbeef")
                put("outcome", "IN_PROGRESS")
                put("stage", "layout_readiness_switch_dispatch")
                put("outcome_unknown", true)
                put("possible_dispatch_in_flight", false)
            }
            val staleLayout = JsonObject(expectedLayout.toMutableMap().apply {
                put("outcome_unknown", kotlinx.serialization.json.JsonPrimitive(false))
            })
            runFile.writeText(staleLayout.toString(), Charsets.UTF_8)
            assertFalse("Layout-switch outcome_unknown mismatch must fail", DebugQaCanonicalPersistence.verifyRunSnapshotFile(runFile, expectedLayout))
            runFile.writeText(expectedLayout.toString(), Charsets.UTF_8)
            assertTrue(DebugQaCanonicalPersistence.verifyRunSnapshotFile(runFile, expectedLayout))

            // 4. Missing fields (including explicit JsonNull, nested object, required identity) & extra fields -> MUST FAIL
            for (dropKey in listOf("possible_dispatch_key", "known_unconfirmed_submission_key", "latest_engine_checkpoint", "run_id")) {
                val dropped = JsonObject(expectedKey4.toMutableMap().apply { remove(dropKey) })
                runFile.writeText(dropped.toString(), Charsets.UTF_8)
                assertFalse("Missing $dropKey must fail", DebugQaCanonicalPersistence.verifyRunSnapshotFile(runFile, expectedKey4))
            }
            val extraField = mutateTop("unexpected_extra", kotlinx.serialization.json.JsonPrimitive(true))
            runFile.writeText(extraField.toString(), Charsets.UTF_8)
            assertFalse("Unexpected extra field must fail", DebugQaCanonicalPersistence.verifyRunSnapshotFile(runFile, expectedKey4))

            // Blank required identity fails even if both objects match!
            val blankId = mutateTop("run_id", kotlinx.serialization.json.JsonPrimitive(""))
            runFile.writeText(blankId.toString(), Charsets.UTF_8)
            assertFalse("Blank required identity must fail", DebugQaCanonicalPersistence.verifyRunSnapshotFile(runFile, blankId))

            // 5. Actual disk / parse / size faults -> MUST FAIL
            runFile.writeText("", Charsets.UTF_8)
            assertFalse("Empty file must fail", DebugQaCanonicalPersistence.verifyRunSnapshotFile(runFile, expectedKey4))
            runFile.writeText("{truncated", Charsets.UTF_8)
            assertFalse("Corrupt JSON must fail", DebugQaCanonicalPersistence.verifyRunSnapshotFile(runFile, expectedKey4))
            runFile.writeText("[1,2,3]", Charsets.UTF_8)
            assertFalse("Non-object JSON must fail", DebugQaCanonicalPersistence.verifyRunSnapshotFile(runFile, expectedKey4))
            runFile.writeText(expectedKey4.toString(), Charsets.UTF_8)
            assertFalse("Oversized file must fail",
                DebugQaCanonicalPersistence.verifyJsonFileOnDisk(runFile, expectedKey4, DebugQaCanonicalPersistence.REQUIRED_RUN_IDENTITY_FIELDS, maxBytes = 10L))
            assertFalse("Directory path must fail", DebugQaCanonicalPersistence.verifyRunSnapshotFile(tempDir, expectedKey4))
            assertFalse("Missing file must fail", DebugQaCanonicalPersistence.verifyRunSnapshotFile(java.io.File(tempDir, "missing.json"), expectedKey4))

            // 6. Batch exact readback verifier
            val batchFile = java.io.File(tempDir, "one-stop-batch.json")
            val expectedBatch = buildJsonObject {
                put("batch_id", "22222222-3333-4444-5555-666666666666")
                put("source_commit", "deadbeef")
                put("state", "PASS")
                put("reason", "six_physical_keys_editor_and_caret_confirmed")
                put("runs", kotlinx.serialization.json.buildJsonArray { add(expectedKey4) })
            }
            batchFile.writeText(expectedBatch.toString(), Charsets.UTF_8)
            assertTrue(DebugQaCanonicalPersistence.verifyBatchSnapshotFile(batchFile, expectedBatch))
            val corruptBatch = JsonObject(expectedBatch.toMutableMap().apply {
                put("runs", kotlinx.serialization.json.buildJsonArray {})
            })
            batchFile.writeText(corruptBatch.toString(), Charsets.UTF_8)
            assertFalse("Mutated nested batch runs must fail", DebugQaCanonicalPersistence.verifyBatchSnapshotFile(batchFile, expectedBatch))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test fun r3_1_producerErrorAndColdReadCanonicalBatchValidation_rejectsIncompleteMalformedPass_preservesValid3of3DiagnosticAndNonPass() {
        val batchId = "33333333-4444-5555-6666-777777777777"
        val otherBatchId = "88888888-4444-5555-6666-777777777777"
        val sha = "commitr31p1"
        val run1Id = "11111111-aaaa-bbbb-cccc-000000000001"
        val run2Id = "11111111-aaaa-bbbb-cccc-000000000002"
        val run3Id = "11111111-aaaa-bbbb-cccc-000000000003"
        val diagRunId = "11111111-aaaa-bbbb-cccc-000000000099"

        fun validPassRun(runId: String, repIndex: Int? = null, overrides: Map<String, kotlinx.serialization.json.JsonElement> = emptyMap()): JsonObject {
            val base = linkedMapOf<String, kotlinx.serialization.json.JsonElement>(
                "schema_version" to kotlinx.serialization.json.JsonPrimitive(3),
                "run_id" to kotlinx.serialization.json.JsonPrimitive(runId),
                "batch_id" to kotlinx.serialization.json.JsonPrimitive(batchId),
                "source_commit" to kotlinx.serialization.json.JsonPrimitive(sha),
                "suite" to kotlinx.serialization.json.JsonPrimitive(DebugQaMode.SIX_KEY.code),
                "diagnostic_only" to kotlinx.serialization.json.JsonPrimitive(false),
                "fixture_package" to kotlinx.serialization.json.JsonPrimitive("com.android.chrome"),
                "input_method_package" to kotlinx.serialization.json.JsonPrimitive("com.samsung.android.honeyboard"),
                "outcome" to kotlinx.serialization.json.JsonPrimitive("PASS"),
                "reason" to kotlinx.serialization.json.JsonPrimitive("six_physical_keys_editor_and_caret_confirmed"),
                "goal_verified" to kotlinx.serialization.json.JsonPrimitive(true),
                "completed_keys" to kotlinx.serialization.json.JsonPrimitive(6),
                "touch_attempts" to kotlinx.serialization.json.JsonPrimitive(6),
                "actual_keys_dispatched" to kotlinx.serialization.json.JsonPrimitive(6),
                "possible_dispatch_in_flight" to kotlinx.serialization.json.JsonPrimitive(false),
                "outcome_unknown" to kotlinx.serialization.json.JsonPrimitive(false),
                "confirmed_text" to kotlinx.serialization.json.JsonPrimitive("가 나 "),
                "confirmed_caret" to kotlinx.serialization.json.JsonPrimitive(4),
                "final_text" to kotlinx.serialization.json.JsonPrimitive("가 나 "),
                "final_caret_start" to kotlinx.serialization.json.JsonPrimitive(4),
                "final_caret_end" to kotlinx.serialization.json.JsonPrimitive(4),
                "repetitions_completed" to kotlinx.serialization.json.JsonPrimitive(1),
                "dispatch_boundary_state" to kotlinx.serialization.json.JsonPrimitive("confirmed_or_not_dispatched"),
                "failure_count" to kotlinx.serialization.json.JsonPrimitive(0),
            )
            repIndex?.let { base["repetition_index"] = kotlinx.serialization.json.JsonPrimitive(it) }
            for ((k, v) in overrides) base[k] = v
            return JsonObject(base)
        }

        fun validDiagRun(overrides: Map<String, kotlinx.serialization.json.JsonElement> = emptyMap()): JsonObject {
            val base = linkedMapOf<String, kotlinx.serialization.json.JsonElement>(
                "schema_version" to kotlinx.serialization.json.JsonPrimitive(3),
                "run_id" to kotlinx.serialization.json.JsonPrimitive(diagRunId),
                "batch_id" to kotlinx.serialization.json.JsonPrimitive(batchId),
                "source_commit" to kotlinx.serialization.json.JsonPrimitive(sha),
                "suite" to kotlinx.serialization.json.JsonPrimitive(DebugQaMode.STRUCTURE.code),
                "diagnostic_only" to kotlinx.serialization.json.JsonPrimitive(true),
                "outcome" to kotlinx.serialization.json.JsonPrimitive("DIAGNOSTIC_COMPLETE"),
                "reason" to kotlinx.serialization.json.JsonPrimitive("structural_key_evidence_captured_without_input"),
                "outcome_unknown" to kotlinx.serialization.json.JsonPrimitive(false),
                "completed_keys" to kotlinx.serialization.json.JsonPrimitive(0),
                "touch_attempts" to kotlinx.serialization.json.JsonPrimitive(0),
                "actual_keys_dispatched" to kotlinx.serialization.json.JsonPrimitive(0),
                "possible_dispatch_in_flight" to kotlinx.serialization.json.JsonPrimitive(false),
            )
            for ((k, v) in overrides) base[k] = v
            return JsonObject(base)
        }

        fun buildBatch(
            state: String = "PASS",
            reason: String = "six_physical_keys_editor_and_caret_confirmed",
            mode: String = DebugQaMode.SIX_KEY.code,
            preRun: Boolean = false,
            reqReps: Int = 3,
            compReps: Int = 3,
            runs: List<kotlinx.serialization.json.JsonElement> = listOf(validPassRun(run1Id), validPassRun(run2Id), validPassRun(run3Id)),
            overrides: Map<String, kotlinx.serialization.json.JsonElement> = emptyMap(),
            dropKeys: Set<String> = emptySet(),
        ): JsonObject {
            val base = linkedMapOf<String, kotlinx.serialization.json.JsonElement>(
                "schema_version" to kotlinx.serialization.json.JsonPrimitive(3),
                "batch_id" to kotlinx.serialization.json.JsonPrimitive(batchId),
                "source_commit" to kotlinx.serialization.json.JsonPrimitive(sha),
                "state" to kotlinx.serialization.json.JsonPrimitive(state),
                "reason" to kotlinx.serialization.json.JsonPrimitive(reason),
                "mode" to kotlinx.serialization.json.JsonPrimitive(mode),
                "pre_run_terminal" to kotlinx.serialization.json.JsonPrimitive(preRun),
                "repetitions_requested" to kotlinx.serialization.json.JsonPrimitive(reqReps),
                "repetitions_completed" to kotlinx.serialization.json.JsonPrimitive(compReps),
                "runs" to kotlinx.serialization.json.JsonArray(runs),
            )
            for ((k, v) in overrides) base[k] = v
            for (k in dropKeys) base.remove(k)
            return JsonObject(base)
        }

        // 1. Producer Error/Throwable counterexample: Run 1 of 3 PASSES, Run 2 throws fatal Error (not Exception)!
        //    - resolveBatchStepOutcome MUST keep batchState="IN_PROGRESS" after Run 1 (NEVER "PASS" early).
        //    - Fatal Error MUST NOT be swallowed; finally finalizes to UNKNOWN ("aborted_mid_batch_error"), ZERO run 3!
        val results = mutableListOf<JsonObject>()
        var terminal = "FAILED"
        var reason = "qa_service_failed"
        var executedRuns = 0
        var fatalPropagated = false
        try {
            try {
                for (index in 0 until DebugQaMode.SIX_KEY.repetitions) {
                    executedRuns++
                    val runResult = when (index) {
                        0 -> validPassRun(run1Id)
                        1 -> throw AssertionError("simulated_fatal_error_in_run2")
                        else -> error("run 3 must never execute after fatal Error in run 2")
                    }
                    results += runResult
                    val step = DebugQaCanonicalPersistence.resolveBatchStepOutcome(DebugQaMode.SIX_KEY, index, runResult)
                    terminal = step.batchState
                    reason = runResult["reason"]!!.jsonPrimitive.content
                    assertEquals("Run 1 of 3 must NEVER promote overall batch state to PASS", "IN_PROGRESS", terminal)
                    assertTrue(step.shouldContinue)
                }
            } catch (_: Exception) {
                fail("Fatal Error must not be caught by Exception handler")
            } finally {
                val finalized = DebugQaCanonicalPersistence.finalizeTerminalBatchState(
                    mode = DebugQaMode.SIX_KEY,
                    batchId = batchId,
                    sourceCommit = sha,
                    candidateState = terminal,
                    candidateReason = reason,
                    results = results,
                )
                terminal = finalized.state
                reason = finalized.reason
            }
        } catch (_: AssertionError) {
            fatalPropagated = true
        }
        assertTrue("Fatal Error must propagate (not be swallowed)", fatalPropagated)
        assertEquals(2, executedRuns)
        assertEquals(1, results.size)
        assertEquals("UNKNOWN", terminal)
        assertEquals("aborted_mid_batch_error", reason)

        // Even if a buggy caller passed candidateState="PASS" with only 1/3 runs -> producer & persistence guards downgrade to UNKNOWN!
        val forced1of3 = DebugQaCanonicalPersistence.finalizeTerminalBatchState(
            mode = DebugQaMode.SIX_KEY, batchId = batchId, sourceCommit = sha,
            candidateState = "PASS", candidateReason = "six_physical_keys_editor_and_caret_confirmed",
            results = listOf(validPassRun(run1Id)),
        )
        assertEquals("UNKNOWN", forced1of3.state)
        assertEquals("incomplete_batch_pass_refused", forced1of3.reason)

        val badPassBatch = buildBatch(compReps = 1, runs = listOf(validPassRun(run1Id)))
        val guarded = DebugQaCanonicalPersistence.guardCanonicalBatchForPersistence(badPassBatch, batchId, sha)
        assertEquals("UNKNOWN", guarded["state"]?.jsonPrimitive?.content)
        assertEquals("incomplete_batch_pass_refused", guarded["reason"]?.jsonPrimitive?.content)

        // 2. Valid full 3/3 PASS (with and without ordered repetition_index 0..2 / 1..3) -> ACCEPTED!
        val valid3of3 = buildBatch()
        assertTrue(DebugQaCanonicalPersistence.isValidCanonicalBatch(valid3of3, batchId, sha))
        val valid3of3ZeroIdx = buildBatch(runs = listOf(validPassRun(run1Id, 0), validPassRun(run2Id, 1), validPassRun(run3Id, 2)))
        assertTrue(DebugQaCanonicalPersistence.isValidCanonicalBatch(valid3of3ZeroIdx, batchId, sha))
        val valid3of3OneIdx = buildBatch(runs = listOf(validPassRun(run1Id, 1), validPassRun(run2Id, 2), validPassRun(run3Id, 3)))
        assertTrue(DebugQaCanonicalPersistence.isValidCanonicalBatch(valid3of3OneIdx, batchId, sha))
        val lookupValid = DebugQaCanonicalPersistence.resolveCanonicalBatchById(batchId, sha, historyCopy = valid3of3, latestCopy = null)
        assertTrue(lookupValid is DebugQaCanonicalPersistence.CanonicalBatchLookup.Found)
        val postValid = DebugQaCanonicalPersistence.resolvePostCrashStatus("RUNNING", "key_6_confirmed", batchId, lookupValid)
        assertEquals("PASS", postValid.state)
        assertTrue(postValid.durableBatchVerified)

        // 3. Cold-read / post-crash rejections: missing, partial, repeated, wrong-evidence, wrong-type PASS -> ALL REJECTED!
        val invalidPassBatches = listOf(
            "missing_runs_field" to buildBatch(dropKeys = setOf("runs")),
            "empty_runs" to buildBatch(runs = emptyList()),
            "partial_1_of_3_runs" to buildBatch(compReps = 1, runs = listOf(validPassRun(run1Id))),
            "partial_2_of_3_runs" to buildBatch(compReps = 2, runs = listOf(validPassRun(run1Id), validPassRun(run2Id))),
            "count_mismatch_comp2_with_3runs" to buildBatch(compReps = 2),
            "req_reps_1_for_pass" to buildBatch(reqReps = 1),
            "pre_run_true_pass" to buildBatch(preRun = true),
            "wrong_mode_diagnostic_pass" to buildBatch(mode = DebugQaMode.STRUCTURE.code),
            "blank_reason_pass" to buildBatch(reason = ""),
            "wrong_schema_version" to buildBatch(overrides = mapOf("schema_version" to kotlinx.serialization.json.JsonPrimitive(2))),
            "duplicate_run_id" to buildBatch(runs = listOf(validPassRun(run1Id), validPassRun(run1Id), validPassRun(run3Id))),
            "out_of_order_repetition_index" to buildBatch(runs = listOf(validPassRun(run1Id, 0), validPassRun(run2Id, 2), validPassRun(run3Id, 1))),
            "duplicate_repetition_index" to buildBatch(runs = listOf(validPassRun(run1Id, 0), validPassRun(run2Id, 1), validPassRun(run3Id, 1))),
            "run_wrong_batch_id" to buildBatch(runs = listOf(validPassRun(run1Id), validPassRun(run2Id, overrides = mapOf("batch_id" to kotlinx.serialization.json.JsonPrimitive(otherBatchId))), validPassRun(run3Id))),
            "run_wrong_final_text" to buildBatch(runs = listOf(validPassRun(run1Id), validPassRun(run2Id), validPassRun(run3Id, overrides = mapOf("final_text" to kotlinx.serialization.json.JsonPrimitive("가 나"))))),
            "run_wrong_caret" to buildBatch(runs = listOf(validPassRun(run1Id), validPassRun(run2Id), validPassRun(run3Id, overrides = mapOf("final_caret_end" to kotlinx.serialization.json.JsonPrimitive(3))))),
            "run_outcome_unknown_true" to buildBatch(runs = listOf(validPassRun(run1Id), validPassRun(run2Id), validPassRun(run3Id, overrides = mapOf("outcome_unknown" to kotlinx.serialization.json.JsonPrimitive(true))))),
            "run_duplicate_submission_7" to buildBatch(runs = listOf(validPassRun(run1Id), validPassRun(run2Id), validPassRun(run3Id, overrides = mapOf("actual_keys_dispatched" to kotlinx.serialization.json.JsonPrimitive(7))))),
            "run_possible_dispatch_true" to buildBatch(runs = listOf(validPassRun(run1Id), validPassRun(run2Id), validPassRun(run3Id, overrides = mapOf("possible_dispatch_in_flight" to kotlinx.serialization.json.JsonPrimitive(true))))),
            "run_wrong_fixture_pkg" to buildBatch(runs = listOf(validPassRun(run1Id), validPassRun(run2Id), validPassRun(run3Id, overrides = mapOf("fixture_package" to kotlinx.serialization.json.JsonPrimitive("com.evil.app"))))),
            "run_wrong_ime_pkg" to buildBatch(runs = listOf(validPassRun(run1Id), validPassRun(run2Id), validPassRun(run3Id, overrides = mapOf("input_method_package" to kotlinx.serialization.json.JsonPrimitive("com.other.ime"))))),
            // Wrong JSON types (must fail closed, NEVER throw!)
            "wrong_type_runs_string" to buildBatch(overrides = mapOf("runs" to kotlinx.serialization.json.JsonPrimitive("not_an_array"))),
            "wrong_type_runs_element_int" to buildBatch(runs = listOf(kotlinx.serialization.json.JsonPrimitive(123))),
            "wrong_type_comp_reps_string" to buildBatch(overrides = mapOf("repetitions_completed" to kotlinx.serialization.json.JsonPrimitive("3"))),
            "wrong_type_goal_verified_string" to buildBatch(runs = listOf(validPassRun(run1Id), validPassRun(run2Id), validPassRun(run3Id, overrides = mapOf("goal_verified" to kotlinx.serialization.json.JsonPrimitive("true"))))),
            "wrong_type_pre_run_string" to buildBatch(overrides = mapOf("pre_run_terminal" to kotlinx.serialization.json.JsonPrimitive("false"))),
            "wrong_type_schema_string" to buildBatch(overrides = mapOf("schema_version" to kotlinx.serialization.json.JsonPrimitive("3"))),
        )
        for ((label, bad) in invalidPassBatches) {
            assertFalse("Invalid PASS batch '$label' MUST be rejected", DebugQaCanonicalPersistence.isValidCanonicalBatch(bad, batchId, sha))
            val lookup = DebugQaCanonicalPersistence.resolveCanonicalBatchById(batchId, sha, historyCopy = bad, latestCopy = bad)
            assertTrue("Invalid PASS '$label' must resolve to Missing, got $lookup", lookup is DebugQaCanonicalPersistence.CanonicalBatchLookup.Missing)
            val postCrash = DebugQaCanonicalPersistence.resolvePostCrashStatus("PASS", "six_physical_keys_editor_and_caret_confirmed", batchId, lookup)
            assertEquals("UNKNOWN", postCrash.state)
            assertFalse(postCrash.durableBatchVerified)
        }

        // 4. Genuine DIAGNOSTIC_COMPLETE, pre-run terminal, and non-PASS terminal batches MUST still be accepted!
        val validDiagBatch = buildBatch(
            state = "DIAGNOSTIC_COMPLETE",
            reason = "structural_key_evidence_captured_without_input",
            mode = DebugQaMode.STRUCTURE.code,
            preRun = false,
            reqReps = 1,
            compReps = 0,
            runs = listOf(validDiagRun()),
        )
        assertTrue(DebugQaCanonicalPersistence.isValidCanonicalBatch(validDiagBatch, batchId, sha))
        val invalidDiagNoRuns = buildBatch(
            state = "DIAGNOSTIC_COMPLETE", reason = "structural_key_evidence_captured_without_input",
            mode = DebugQaMode.STRUCTURE.code, preRun = false, reqReps = 1, compReps = 0, runs = emptyList(),
        )
        assertFalse(DebugQaCanonicalPersistence.isValidCanonicalBatch(invalidDiagNoRuns, batchId, sha))

        for (preState in listOf("DENIED", "BUSY", "DUPLICATE", "BLOCKED", "CANCELLED")) {
            val preRunSnap = DebugQaLifecyclePolicy.buildPreRunBatchSnapshot(
                batchId = batchId, requestId = run1Id, sourceCommit = sha,
                versionName = "0.1.170-capturecandidate", versionCode = 171,
                mode = if (preState == "DENIED") null else DebugQaMode.SIX_KEY,
                state = preState, stage = "pre_run", reason = "pre_run_reason",
            )
            assertTrue("Legitimate pre-run $preState must remain valid",
                DebugQaCanonicalPersistence.isValidCanonicalBatch(preRunSnap, batchId, sha))
        }

        val blockedZeroRuns = buildBatch(
            state = "BLOCKED", reason = "android_observation_approval_unavailable",
            mode = DebugQaMode.SIX_KEY.code, preRun = false, reqReps = 3, compReps = 0, runs = emptyList(),
        )
        assertTrue(DebugQaCanonicalPersistence.isValidCanonicalBatch(blockedZeroRuns, batchId, sha))

        val partialPassThenBlocked = buildBatch(
            state = "BLOCKED", reason = "chrome_preparation_refused",
            mode = DebugQaMode.SIX_KEY.code, preRun = false, reqReps = 3, compReps = 1,
            runs = listOf(validPassRun(run1Id), validPassRun(run2Id, overrides = mapOf("outcome" to kotlinx.serialization.json.JsonPrimitive("BLOCKED"), "goal_verified" to kotlinx.serialization.json.JsonPrimitive(false)))),
        )
        assertTrue(DebugQaCanonicalPersistence.isValidCanonicalBatch(partialPassThenBlocked, batchId, sha))

        // Conflict handling preserved: valid 3/3 PASS vs valid BLOCKED with same batchId -> Conflict!
        val conflict = DebugQaCanonicalPersistence.resolveCanonicalBatchById(batchId, sha, historyCopy = valid3of3, latestCopy = blockedZeroRuns)
        assertTrue(conflict is DebugQaCanonicalPersistence.CanonicalBatchLookup.Conflict)
    }
}
