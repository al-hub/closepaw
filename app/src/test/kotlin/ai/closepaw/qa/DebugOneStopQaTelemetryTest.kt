package ai.closepaw.qa

import ai.closepaw.chatgpt.control.ControlFrame
import ai.closepaw.chatgpt.control.ControlKeyboard
import ai.closepaw.chatgpt.control.ControlNode
import ai.closepaw.chatgpt.control.PixelCertificationOutcome
import ai.closepaw.chatgpt.control.SharedQaRecoveryBudget
import ai.closepaw.chatgpt.control.TapBounds
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DebugOneStopQaTelemetryTest {
    private val chrome = "com.android.chrome"
    private val samsungIme = "com.samsung.android.honeyboard"
    private val ime = ControlKeyboard(20, samsungIme, "$samsungIme/.service.HoneyBoardService", true, true)

    private fun chromeWindowFacts() = DebugOneStopQa.ChromeWindowFacts(
        chromeRoot = true,
        rootWindowFound = true,
        applicationWindow = true,
        active = true,
        focused = true,
        chromeOwned = true,
        rootPresent = true,
        pictureInPicture = false,
    )

    private fun editor(text: String = "", sel: Int = text.length) = ControlNode(
        id = 1,
        text = text,
        resourceId = "$chrome:id/url_bar",
        clickable = true,
        editable = true,
        enabled = true,
        empty = text.isEmpty(),
        bounds = "0 100 1080 220",
        className = "android.widget.EditText",
        focused = true,
        focusable = true,
        selectionStart = sel,
        selectionEnd = sel,
        sourceWindowId = 10,
        sourcePackage = chrome,
        nativeEditorId = "chrome-url-1",
        keyboardCursorGeneration = 10L,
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
        val space = ControlNode(
            id = 150, bounds = "300 2000 780 2120", parent = 502,
            className = "android.view.View", enabled = true, clickable = true,
            sourceWindowId = 20, sourcePackage = samsungIme,
            keyboardImageCandidate = true, visualKeyChildCount = 0,
        )
        return keys1 + keys2 + space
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

    private fun hangulFrame(fp: String = "fp-ko-1", text: String = "", sel: Int = text.length): ControlFrame {
        val ed = editor(text = text, sel = sel)
        return ControlFrame(
            packageName = chrome, windowId = 10, foregroundWindowId = 10,
            fingerprint = fp, nodes = listOf(ed) + hangulNodes(),
            touchContext = "rot0-w10-w20", windowContext = "wctx-1",
            configurationRevision = 1L, keyboard = ime, inputTargetId = ed.id, inputTarget = ed,
        )
    }

    private fun latinFrame(fp: String = "fp-en-1"): ControlFrame {
        val ed = editor()
        return ControlFrame(
            packageName = chrome, windowId = 10, foregroundWindowId = 10,
            fingerprint = fp, nodes = listOf(ed) + latinNodes(),
            touchContext = "rot0-w10-w20", windowContext = "wctx-1",
            configurationRevision = 1L, keyboard = ime, inputTargetId = ed.id, inputTarget = ed,
        )
    }

    private fun obsData(obsId: String, visId: String): JsonObject = buildJsonObject {
        put("observation_id", obsId)
        put("security_scan_complete", true)
        put("output_truncated", false)
        put("visual", buildJsonObject { put("scope", "keyboard"); put("visual_id", visId) })
        put("keyboard_preflight", buildJsonObject {
            put("status", "REVIEW_READY")
            put("reason_code", "image_rect_review_required")
            put("effective_empty_caret_zero_verified", true)
        })
        put("nodes", buildJsonArray {
            for (n in hangulNodes().filter { it.keyboardKey in setOf("ㄱ", "ㅏ", "ㄴ") || it.keyboardImageCandidate }) {
                add(buildJsonObject {
                    put("node_id", n.id); put("enabled", true); put("bounds", n.bounds)
                    put("keyboard_key", n.keyboardKey)
                    put("visual_key_candidate", n.visualKeyCandidate)
                    put("keyboard_image_candidate", n.keyboardImageCandidate)
                })
            }
        })
    }

    private fun validCertOutcome(candidate: DebugSixKeyExecution.PhysicalCandidate): PixelCertificationOutcome =
        PixelCertificationOutcome(
            crop = TapBounds(100, 1600, 200, 1720),
            method = if (candidate.imageOnly) "space_glyph" else "native_structural_and_live_surface",
            proofAgeMs = 15L,
            cropWidth = 100,
            cropHeight = 120,
            ocrAttempted = false,
            ocrConfidenceBucket = "not_applicable",
            elapsedMs = 10L,
        )

    private fun passSequenceData(initialProofRenewals: Int? = null): JsonObject = buildJsonObject {
        put("action_attempted", true)
        put("outcome_unknown", false)
        put("app_result_verified", true)
        put("completed_keys", 6)
        put("confirmed_image_fallback_spaces", 2)
        put("pending_step_state", "confirmed")
        put("pending_key_index", 6)
        initialProofRenewals?.let { put("initial_proof_renewals", it) }
    }

    @Test
    fun chromePrepTimingMeasuresPauseCaptureClickAndTotalWithFakeMonotonicClock() = runBlocking {
        var now = 1_000L
        val menu = ControlNode(
            id = 10, resourceId = "$chrome:id/menu_button",
            sourcePackage = chrome, sourceWindowId = 42, clickable = true, enabled = true,
        )
        val tabsBefore = ControlNode(
            id = 11, resourceId = "$chrome:id/tab_switcher_button",
            sourcePackage = chrome, sourceWindowId = 42, clickable = true, enabled = true,
            description = "3개 탭 보기",
        )
        val newTabItem = ControlNode(
            id = 16, resourceId = "$chrome:id/new_tab_menu_id",
            sourcePackage = chrome, sourceWindowId = 42, clickable = true, enabled = true,
        )
        val newTabLabel = ControlNode(
            id = 18, parent = 16, resourceId = "$chrome:id/menu_item_text",
            sourcePackage = chrome, sourceWindowId = 42, text = "새 탭",
        )
        val tabsAfter = tabsBefore.copy(description = "4개 탭 보기")
        val ntpSearchBox = ControlNode(
            id = 24, resourceId = "$chrome:id/search_box_text", className = "android.widget.EditText",
            bounds = "[252,701][1006,953]", sourcePackage = chrome, sourceWindowId = 42,
            editable = false, clickable = true, enabled = true, text = "", empty = true,
        )
        val focusedUrlBar = ControlNode(
            id = 30, resourceId = "$chrome:id/url_bar", className = "android.widget.EditText",
            sourcePackage = chrome, sourceWindowId = 42, editable = true, clickable = true,
            enabled = true, focused = true, focusable = true, text = "", empty = true,
            selectionStart = 0, selectionEnd = 0,
        )
        val frames = ArrayDeque(
            listOf(
                // 1) Initial transient refusal -> triggers inspectWindow (+25) + pause (+350) + capture (+60)
                ControlFrame(chrome, 42, "fp-r0", emptyList(), reason = "active_root_missing", configurationRevision = 7L),
                // 2) Settled toolbar frame
                ControlFrame(chrome, 42, "fp-0", listOf(menu, tabsBefore), configurationRevision = 7L),
                // 3) Popup frame after menu click
                ControlFrame(chrome, 42, "fp-1", listOf(newTabItem, newTabLabel), configurationRevision = 7L),
                // 4) New blank NTP after new tab click + pause(350)
                ControlFrame(chrome, 42, "fp-2", listOf(tabsAfter, ntpSearchBox), configurationRevision = 7L),
                // 5) Focused editor + Samsung IME after focus click + pause(350)
                ControlFrame(
                    chrome, 42, "fp-3", listOf(focusedUrlBar),
                    configurationRevision = 7L, keyboard = ime,
                    inputTargetId = focusedUrlBar.id, inputTarget = focusedUrlBar,
                ),
            ),
        )
        val ready = DebugOneStopQa.prepareChromeEditorWithSeam(
            capture = {
                now += 60L // 5 captures => 300ms
                frames.removeFirst()
            },
            inspectWindow = {
                now += 25L // 1 inspect => 25ms (counted in prep_capture_ms)
                chromeWindowFacts()
            },
            clickNode = { _, _, phase ->
                now += when (phase) {
                    "chrome_menu_dispatch" -> 90L
                    "chrome_new_tab_dispatch" -> 110L
                    "chrome_editor_focus_dispatch" -> 130L
                    else -> 50L
                }
                DebugOneStopQa.ChromeActionOutcome(confirmed = true, attempted = true, unknown = false)
            },
            dispatchBack = { _, _ -> DebugOneStopQa.ChromeActionOutcome(false, false, false) },
            allowed = { true },
            diagnosticOnly = false,
            onPhase = {},
            pause = { ms -> now += ms }, // 3 pauses of 350ms => 1050ms
            monotonicMs = { now },
        )

        assertNull(ready.failure)
        assertEquals(1_050L, ready.prepTiming.prepSettlePauseMs)
        assertEquals(325L, ready.prepTiming.prepCaptureMs)
        assertEquals(330L, ready.prepTiming.prepClickActionMs)
        assertEquals(1_705L, ready.prepTiming.prepTotalMs)

        val json = ready.prepTiming.json()
        assertEquals(1_050L, json["prep_settle_pause_ms"]?.jsonPrimitive?.long)
        assertEquals(325L, json["prep_capture_ms"]?.jsonPrimitive?.long)
        assertEquals(330L, json["prep_click_action_ms"]?.jsonPrimitive?.long)
        assertEquals(1_705L, json["prep_total_ms"]?.jsonPrimitive?.long)
    }

    @Test
    fun chromePrepTimingClampsNegativeClockDeltasToZero() = runBlocking {
        var now = 5_000L
        val focusedUrlBar = ControlNode(
            id = 30, resourceId = "$chrome:id/url_bar", className = "android.widget.EditText",
            sourcePackage = chrome, sourceWindowId = 42, editable = true, clickable = true,
            enabled = true, focused = true, focusable = true, text = "", empty = true,
            selectionStart = 0, selectionEnd = 0,
        )
        val ready = DebugOneStopQa.prepareChromeEditorWithSeam(
            capture = {
                now -= 200L // simulate backward clock jump
                ControlFrame(
                    chrome, 42, "fp-diag", listOf(focusedUrlBar),
                    configurationRevision = 7L, keyboard = ime,
                    inputTargetId = focusedUrlBar.id, inputTarget = focusedUrlBar,
                )
            },
            inspectWindow = { chromeWindowFacts() },
            clickNode = { _, _, _ -> DebugOneStopQa.ChromeActionOutcome(false, false, false) },
            dispatchBack = { _, _ -> DebugOneStopQa.ChromeActionOutcome(false, false, false) },
            allowed = { true },
            diagnosticOnly = true,
            onPhase = {},
            pause = { now -= 100L },
            monotonicMs = { now },
        )

        assertNull(ready.failure)
        assertEquals(0L, ready.prepTiming.prepSettlePauseMs)
        assertEquals(0L, ready.prepTiming.prepCaptureMs)
        assertEquals(0L, ready.prepTiming.prepClickActionMs)
        assertEquals(0L, ready.prepTiming.prepTotalMs)

        val clamped = DebugQaPrepTimings(-10L, -20L, -30L, -40L).json()
        assertEquals(0L, clamped["prep_settle_pause_ms"]?.jsonPrimitive?.long)
        assertEquals(0L, clamped["prep_capture_ms"]?.jsonPrimitive?.long)
        assertEquals(0L, clamped["prep_click_action_ms"]?.jsonPrimitive?.long)
        assertEquals(0L, clamped["prep_total_ms"]?.jsonPrimitive?.long)
    }

    @Test
    fun actualRecoveryElapsedMeasuresOnlyRecoveryEpisodeAndExcludesNormalKeysAndFinalCommit() = runBlocking {
        var now = 10_000L
        val budget = SharedQaRecoveryBudget(clockMs = { now })
        var captureCount = 0
        var observeCount = 0

        val outcome = DebugSixKeyExecution.runWithSeam(
            captureFrame = {
                captureCount++
                when (captureCount) {
                    1 -> {
                        now += 100L // initial capture at t=10_000..10_100
                        hangulFrame("fp-1")
                    }
                    2 -> {
                        now += 180L // recovery recapture
                        hangulFrame("fp-2")
                    }
                    else -> {
                        now += 400L // final postcondition read
                        hangulFrame("fp-final", text = "가 나 ", sel = 4)
                    }
                }
            },
            observeSequence = {
                observeCount++
                if (observeCount == 1) {
                    now += 150L // t=10_100..10_250 (fails pre-dispatch -> recovery claimed at offset 250ms!)
                    DebugSixKeyExecution.ObservePacket(
                        success = false,
                        data = buildJsonObject {
                            put("reason_code", "display_window_changed_during_capture")
                            put("action_attempted", false)
                            put("outcome_unknown", false)
                        },
                    )
                } else {
                    now += 200L // re-observation inside recovery episode
                    val f = hangulFrame("fp-obs-2")
                    DebugSixKeyExecution.ObservePacket(
                        success = true,
                        data = obsData("obs-2", "vis-2"),
                        certifiedFrame = f,
                    )
                }
            },
            certifyCandidate = { _, _, candidate, _ ->
                now += 50L // 4 keys * 50ms = 200ms re-certification inside recovery episode
                validCertOutcome(candidate)
            },
            dispatchSequence = { _, _ -> error("must use dispatchSequenceWithCheckpoint") },
            dispatchSequenceWithCheckpoint = { _, _, _, onCheckpoint ->
                // Normal 6-key execution takes 25_000ms total; MUST NOT grow actual_recovery_elapsed_ms!
                now += 12_000L
                assertTrue(
                    onCheckpoint(
                        buildJsonObject {
                            put("event", "pre_dispatch_boundary")
                            put("last_confirmed_key", 0)
                            put("pending_key_index", 1)
                            put("pending_step_state", "dispatched_unconfirmed")
                            put("outcome_unknown", true)
                            put("known_submitted", false)
                            put("recovery_attempts", budget.used)
                        },
                    ),
                )
                now += 12_990L // +10ms checkpoint IO inside onCheckpoint => total 25_000ms in dispatch
                DebugSixKeyExecution.SequencePacket(
                    success = true,
                    data = passSequenceData(initialProofRenewals = 2),
                )
            },
            sessionId = "sess-p1-1",
            sessionEpoch = 1L,
            first = hangulFrame("fp-first"),
            allowed = { true },
            checkpoint = { _, _ -> },
            durableCheckpoint = { _, _ ->
                now += 10L // 4 checkpoints (init, recovery, pre-seq, engine cp) => 40ms
                true
            },
            clockMs = { now },
            recoveryBudget = budget,
            commitPass = {
                now += 100L // commitPass inside final_read_commit_ms
                true
            },
        )

        assertNull(outcome.failure)
        assertEquals(1, outcome.recoveryAttempts)
        // Sequence started at 10_000; initial checkpoint (+10) + capture (+100) + observe#1 (+150) => claim at offset 260ms
        assertEquals(260L, outcome.recoveryClaimOffsetMs)
        // Recovery episode: recovery checkpoint (+10) + recapture (+180) + observe#2 (+200) + 4x certify (+200) = 590ms
        assertEquals(590L, outcome.actualRecoveryElapsedMs)
        // Shared recovery window continues through normal keys (+25_000) + pre-seq cp (+10) + final read/commit (+500)
        assertEquals(26_100L, outcome.recoveryElapsedMs)
        assertTrue(outcome.actualRecoveryElapsedMs < outcome.recoveryElapsedMs)
        assertEquals(0L, outcome.layoutSwitchElapsedMs)
        assertEquals(2, outcome.initialProofRenewals)
        assertEquals(350L, outcome.sequenceTiming.observeTotalMs)
        assertEquals(25_000L, outcome.sequenceTiming.dispatchAndPostTotalMs)
        assertEquals(500L, outcome.sequenceTiming.finalReadCommitMs)
        assertEquals(40L, outcome.sequenceTiming.checkpointIoMs)
    }

    @Test
    fun actualRecoveryElapsedTracksInnerEngineRecoveryWithoutGrowingOnLaterKeys() = runBlocking {
        var now = 20_000L
        val budget = SharedQaRecoveryBudget(clockMs = { now })
        var captureCount = 0

        val outcome = DebugSixKeyExecution.runWithSeam(
            captureFrame = {
                captureCount++
                now += 100L
                if (captureCount == 1) hangulFrame("fp-1")
                else hangulFrame("fp-final", text = "가 나 ", sel = 4)
            },
            observeSequence = {
                now += 200L
                DebugSixKeyExecution.ObservePacket(
                    success = true,
                    data = obsData("obs-inner", "vis-inner"),
                    certifiedFrame = hangulFrame("fp-obs"),
                )
            },
            certifyCandidate = { _, _, candidate, _ ->
                now += 25L
                validCertOutcome(candidate)
            },
            dispatchSequence = { _, _ -> error("must use dispatchSequenceWithCheckpoint") },
            dispatchSequenceWithCheckpoint = { _, _, _, onCheckpoint ->
                // Key 1 normal work: +1000ms
                now += 1_000L
                // Inner recovery claimed at t = 20_000 + 100 + 200 + 100 + 1000 = 21_400 (offset 1_400ms)
                assertTrue(budget.claimDetailed(authorityActive = true).allowed)
                assertTrue(
                    onCheckpoint(
                        buildJsonObject {
                            put("event", "native_display_recovery")
                            put("last_confirmed_key", 1)
                            put("pending_key_index", 2)
                            put("pending_step_state", "not_dispatched")
                            put("outcome_unknown", false)
                            put("recovery_attempts", budget.used)
                        },
                    ),
                )
                // Inner recovery re-observe + re-certify takes 450ms
                now += 450L
                assertTrue(
                    onCheckpoint(
                        buildJsonObject {
                            put("event", "pre_dispatch_boundary")
                            put("last_confirmed_key", 1)
                            put("pending_key_index", 2)
                            put("pending_step_state", "dispatched_unconfirmed")
                            put("outcome_unknown", true)
                            put("known_submitted", false)
                            put("recovery_attempts", budget.used)
                        },
                    ),
                )
                // Keys 2..6 run normally for 20_000ms
                now += 20_000L
                DebugSixKeyExecution.SequencePacket(
                    success = true,
                    data = passSequenceData(initialProofRenewals = 1),
                )
            },
            sessionId = "sess-inner",
            sessionEpoch = 1L,
            first = hangulFrame("fp-first"),
            allowed = { true },
            checkpoint = { _, _ -> },
            durableCheckpoint = { _, _ -> true },
            clockMs = { now },
            recoveryBudget = budget,
            commitPass = {
                now += 50L
                true
            },
        )

        assertNull(outcome.failure)
        assertEquals(1, outcome.recoveryAttempts)
        assertEquals(1_400L, outcome.recoveryClaimOffsetMs)
        assertEquals(450L, outcome.actualRecoveryElapsedMs)
        assertEquals(20_600L, outcome.recoveryElapsedMs) // 450 + 20_000 + 100 + 50
        assertEquals(1, outcome.initialProofRenewals)
    }

    @Test
    fun layoutSwitchElapsedAndInitialProofRenewalsSeparateSwitchVsNoSwitchRuns() = runBlocking {
        // Case A: Already HANGUL, no recovery, initial_proof_renewals omitted -> all zero / null offset
        run {
            var now = 1_000L
            var captureCount = 0
            val noSwitch = DebugSixKeyExecution.runWithSeam(
                captureFrame = {
                    captureCount++
                    now += 40L
                    if (captureCount == 1) hangulFrame("fp-ko")
                    else hangulFrame("fp-ko-final", text = "가 나 ", sel = 4)
                },
                observeSequence = {
                    now += 90L
                    DebugSixKeyExecution.ObservePacket(
                        success = true,
                        data = obsData("obs-a", "vis-a"),
                        certifiedFrame = hangulFrame("fp-ko-obs"),
                    )
                },
                certifyCandidate = { _, _, candidate, _ -> validCertOutcome(candidate) },
                dispatchSequence = { _, _ ->
                    now += 600L
                    DebugSixKeyExecution.SequencePacket(success = true, data = passSequenceData(initialProofRenewals = null))
                },
                sessionId = "sess-a",
                first = hangulFrame("fp-ko-0"),
                allowed = { true },
                checkpoint = { _, _ -> },
                clockMs = { now },
            )
            assertNull(noSwitch.failure)
            assertEquals(0, noSwitch.layoutSwitchAttempts)
            assertFalse(noSwitch.layoutSwitchConfirmed)
            assertEquals(0L, noSwitch.layoutSwitchElapsedMs)
            assertEquals(0, noSwitch.initialProofRenewals)
            assertEquals(0L, noSwitch.actualRecoveryElapsedMs)
            assertNull(noSwitch.recoveryClaimOffsetMs)
        }

        // Case B: Starts LATIN -> switches to HANGUL + verifies post-switch frame
        run {
            var now = 5_000L
            var captureCount = 0
            val progressSnapshots = mutableListOf<DebugSixKeyExecution.Progress>()
            val switched = DebugSixKeyExecution.runWithSeam(
                captureFrame = {
                    captureCount++
                    when (captureCount) {
                        1 -> {
                            now += 50L
                            latinFrame("fp-en-before")
                        }
                        2 -> {
                            now += 180L // post-switch read inside layout_switch_elapsed_ms
                            hangulFrame("fp-ko-after-switch")
                        }
                        else -> {
                            now += 70L
                            hangulFrame("fp-ko-final", text = "가 나 ", sel = 4)
                        }
                    }
                },
                observeSequence = {
                    now += 120L
                    DebugSixKeyExecution.ObservePacket(
                        success = true,
                        data = obsData("obs-b", "vis-b"),
                        certifiedFrame = hangulFrame("fp-ko-obs"),
                    )
                },
                certifyCandidate = { _, _, candidate, _ -> validCertOutcome(candidate) },
                dispatchSequence = { _, _ ->
                    now += 800L
                    DebugSixKeyExecution.SequencePacket(success = true, data = passSequenceData(initialProofRenewals = 1))
                },
                switchToKoreanLayoutWithRecovery = { _, _, _, _ ->
                    now += 320L // layout switch action inside layout_switch_elapsed_ms
                    DebugSixKeyExecution.LayoutSwitchPacket(
                        success = true,
                        attempted = true,
                        unknown = false,
                        initialProofRenewals = 1,
                    )
                },
                sessionId = "sess-b",
                first = latinFrame("fp-en-0"),
                allowed = { true },
                checkpoint = { p, _ -> progressSnapshots += p },
                clockMs = { now },
            )
            assertNull(switched.failure)
            assertEquals(1, switched.layoutSwitchAttempts)
            assertTrue(switched.layoutSwitchConfirmed)
            assertEquals(500L, switched.layoutSwitchElapsedMs) // 320 + 180
            assertEquals(2, switched.initialProofRenewals) // 1 from switch + 1 from sequence
            assertTrue(progressSnapshots.any { it.layoutSwitchConfirmed && it.layoutSwitchElapsedMs == 500L })
        }
    }

    @Test
    fun liveStateAndCanonicalBatchRedactUntrustedDataAndPreservePersistenceContract() {
        // 1. Untrusted strings in live-state.json MUST be redacted (no URL, bounds, arbitrary text, or private_draft_123)
        val redactedLive = DebugQaLiveStatePolicy.build(
            runId = "https://private.invalid/run-token",
            state = "private_draft_123",
            stage = "private_draft_123",
            errorCount = -3,
            errorCode = "[252,701][1006,953] private_draft_123",
            updatedAtEpochMs = 1_800_000_000_000L,
            repetitionIndex = -1,
            repetitionsRequested = -2,
            completedKeys = 99,
            layoutSwitchAttempts = -4,
            layoutSwitchConfirmed = false,
            layoutSwitchElapsedMs = -50L,
            recoveryAttempts = -1,
            actualRecoveryElapsedMs = -99L,
            prepTotalMs = -15L,
            sequenceElapsedMs = -25L,
        )
        val redactedStr = redactedLive.toString()
        assertEquals("unavailable", redactedLive["run_id"]?.jsonPrimitive?.content)
        assertEquals("SESSION_STOPPED", redactedLive["state"]?.jsonPrimitive?.content)
        assertEquals("unavailable", redactedLive["stage"]?.jsonPrimitive?.content)
        assertEquals("unavailable", redactedLive["error_code"]?.jsonPrimitive?.content)
        assertEquals(0, redactedLive["error_count"]?.jsonPrimitive?.int)
        assertEquals(0, redactedLive["repetition_index"]?.jsonPrimitive?.int)
        assertEquals(0, redactedLive["repetitions_requested"]?.jsonPrimitive?.int)
        assertEquals(6, redactedLive["completed_keys"]?.jsonPrimitive?.int)
        assertEquals(0, redactedLive["layout_switch_attempts"]?.jsonPrimitive?.int)
        assertEquals(0L, redactedLive["layout_switch_elapsed_ms"]?.jsonPrimitive?.long)
        assertEquals(0, redactedLive["recovery_attempts"]?.jsonPrimitive?.int)
        assertEquals(0L, redactedLive["actual_recovery_elapsed_ms"]?.jsonPrimitive?.long)
        assertEquals(0L, redactedLive["prep_total_ms"]?.jsonPrimitive?.long)
        assertEquals(0L, redactedLive["sequence_elapsed_ms"]?.jsonPrimitive?.long)
        assertFalse(redactedStr.contains("private.invalid"))
        assertFalse(redactedStr.contains("252,701"))
        assertFalse(redactedStr.contains("private_draft_123"))

        // Also check snake_case untrusted errorCode matching [a-z0-9_]+ is rejected by allowlist
        val snakeUntrusted = DebugQaLiveStatePolicy.build(
            runId = "11111111-2222-3333-4444-555555555555",
            state = "SESSION_ACTIVE",
            stage = "key_3_confirmed",
            errorCount = 1,
            errorCode = "private_draft_123",
            updatedAtEpochMs = 1_800_000_000_000L,
            repetitionIndex = 2,
            repetitionsRequested = 3,
            completedKeys = 3,
            layoutSwitchAttempts = 1,
            layoutSwitchConfirmed = true,
            layoutSwitchElapsedMs = 510L,
            recoveryAttempts = 1,
            actualRecoveryElapsedMs = 420L,
            prepTotalMs = 1_640L,
            sequenceElapsedMs = 9_850L,
        )
        assertEquals("key_3_confirmed", snakeUntrusted["stage"]?.jsonPrimitive?.content)
        assertEquals("unavailable", snakeUntrusted["error_code"]?.jsonPrimitive?.content)
        assertEquals(2, snakeUntrusted["repetition_index"]?.jsonPrimitive?.int)
        assertEquals(3, snakeUntrusted["repetitions_requested"]?.jsonPrimitive?.int)
        assertEquals(3, snakeUntrusted["completed_keys"]?.jsonPrimitive?.int)
        assertEquals(1, snakeUntrusted["layout_switch_attempts"]?.jsonPrimitive?.int)
        assertTrue(snakeUntrusted["layout_switch_confirmed"]?.jsonPrimitive?.boolean == true)
        assertEquals(510L, snakeUntrusted["layout_switch_elapsed_ms"]?.jsonPrimitive?.long)
        assertEquals(1, snakeUntrusted["recovery_attempts"]?.jsonPrimitive?.int)
        assertEquals(420L, snakeUntrusted["actual_recovery_elapsed_ms"]?.jsonPrimitive?.long)
        assertEquals(1_640L, snakeUntrusted["prep_total_ms"]?.jsonPrimitive?.long)
        assertEquals(9_850L, snakeUntrusted["sequence_elapsed_ms"]?.jsonPrimitive?.long)
        assertFalse(snakeUntrusted.toString().contains("private_draft_123"))
        assertTrue(snakeUntrusted.toString().toByteArray(Charsets.UTF_8).size < DebugQaLifecyclePolicy.MAX_EXPORT_BYTES)

        // 2. Canonical 3/3 PASS batch carrying all new P1-1 telemetry passes DebugQaCanonicalPersistence contract
        val batchId = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"
        val sourceCommit = "8e84745815c82bc19728976e31c731e3a6cd7d9c"
        val runIds = listOf(
            "11111111-1111-1111-1111-111111111111",
            "22222222-2222-2222-2222-222222222222",
            "33333333-3333-3333-3333-333333333333",
        )
        val runs = runIds.mapIndexed { idx, runId ->
            val hasRecovery = idx == 1
            buildJsonObject {
                put("schema_version", 3)
                put("run_id", runId)
                put("batch_id", batchId)
                put("source_commit", sourceCommit)
                put("outcome", "PASS")
                put("reason", "six_physical_keys_editor_and_caret_confirmed")
                put("stage", "six_key_final")
                put("suite", DebugQaMode.SIX_KEY.code)
                put("diagnostic_only", false)
                put("fixture_package", chrome)
                put("input_method_package", samsungIme)
                put("goal_verified", true)
                put("completed_keys", 6)
                put("touch_attempts", 6)
                put("actual_keys_dispatched", 6)
                put("possible_dispatch_in_flight", false)
                put("possible_dispatch_key", JsonNull)
                put("known_unconfirmed_submission_key", JsonNull)
                put("dispatch_boundary_state", "confirmed_or_not_dispatched")
                put("outcome_unknown", false)
                put("confirmed_text", "가 나 ")
                put("confirmed_caret", 4)
                put("final_text", "가 나 ")
                put("final_caret_start", 4)
                put("final_caret_end", 4)
                put("repetitions_completed", 1)
                put("repetition_index", idx + 1)
                put("failure_count", 0)
                put("layout_switch_attempts", if (idx == 0) 1 else 0)
                put("layout_switch_confirmed", idx == 0)
                put("layout_switch_elapsed_ms", if (idx == 0) 480L else 0L)
                put("initial_proof_renewals", if (hasRecovery) 1 else 0)
                put("actual_recovery_elapsed_ms", if (hasRecovery) 610L else 0L)
                if (hasRecovery) put("recovery_claim_offset_ms", 240L)
                put("prep_timing_ms", DebugQaPrepTimings(1_050L, 280L, 310L, 1_640L).json())
                put("sequence_timing_ms", DebugQaSequenceTimings(340L, 18_200L, 290L, 35L).json())
                put(
                    "stage_timings_ms",
                    DebugQaStageTimings(
                        projectionLeaseElapsedMs = 200L,
                        awaitChromeElapsedMs = 700L,
                        chromePrepareElapsedMs = 1_640L,
                        sixKeySequenceElapsedMs = 19_500L,
                        recoveryElapsedMs = if (hasRecovery) 19_260L else 0L,
                        totalRunElapsedMs = 22_040L,
                        actualRecoveryElapsedMs = if (hasRecovery) 610L else 0L,
                        recoveryClaimOffsetMs = if (hasRecovery) 240L else null,
                        layoutSwitchElapsedMs = if (idx == 0) 480L else 0L,
                    ).json(),
                )
            }
        }
        val batch = buildJsonObject {
            put("schema_version", 3)
            put("batch_id", batchId)
            put("source_commit", sourceCommit)
            put("state", "PASS")
            put("reason", "six_physical_keys_editor_and_caret_confirmed")
            put("mode", DebugQaMode.SIX_KEY.code)
            put("pre_run_terminal", false)
            put("repetitions_requested", 3)
            put("repetitions_completed", 3)
            put("runs", JsonArray(runs))
        }

        assertTrue(DebugQaCanonicalPersistence.isValidCanonicalBatch(batch, batchId, sourceCommit))
        runs.forEach { assertTrue(DebugQaCanonicalPersistence.isValidCanonicalPassRun(it, batchId, sourceCommit)) }

        val tempDir = Files.createTempDirectory("closepaw-p1-1-telemetry").toFile()
        try {
            val batchFile = File(tempDir, "batch.json")
            val serialized = batch.toString()
            assertTrue(serialized.toByteArray(Charsets.UTF_8).size.toLong() <= DebugQaLifecyclePolicy.MAX_BATCH_FILE_BYTES)
            assertTrue(serialized.toByteArray(Charsets.UTF_8).size <= DebugQaLifecyclePolicy.MAX_EXPORT_BYTES)
            batchFile.writeText(serialized, Charsets.UTF_8)
            assertTrue(DebugQaCanonicalPersistence.verifyBatchSnapshotFile(batchFile, batch))
            val run2 = batch["runs"]!!.let { it as JsonArray }[1].jsonObject
            assertEquals(610L, run2["actual_recovery_elapsed_ms"]?.jsonPrimitive?.long)
            assertEquals(240L, run2["recovery_claim_offset_ms"]?.jsonPrimitive?.long)
            assertEquals(19_260L, run2["stage_timings_ms"]!!.jsonObject["recovery_elapsed_ms"]?.jsonPrimitive?.long)
            assertFalse(serialized.contains("private_draft_123"))
            assertFalse(serialized.contains("https://"))
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
