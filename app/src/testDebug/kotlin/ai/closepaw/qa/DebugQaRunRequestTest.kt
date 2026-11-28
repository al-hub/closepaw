package ai.closepaw.qa

import ai.closepaw.chatgpt.control.ControlSession
import ai.closepaw.platform.virtualdisplay.MediaProjectionConsentGate
import ai.closepaw.platform.virtualdisplay.ProjectionConsentState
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

        fun makeBatch(id: String, state: String, reason: String = "six_physical_keys_editor_and_caret_confirmed") = buildJsonObject {
            put("batch_id", id)
            put("source_commit", sha)
            put("state", state)
            put("reason", reason)
            put("repetitions_completed", if (state == "PASS") 3 else 0)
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
}
