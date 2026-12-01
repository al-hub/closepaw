package ai.closepaw.qa

import ai.closepaw.chatgpt.control.ControlFrame
import ai.closepaw.chatgpt.control.ControlNode
import ai.closepaw.chatgpt.operations.OperationResult
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class DebugOneStopQaTest {
    @Test fun debugNativeRefusalPreservesSafeCodeAndRedactsUntrustedDetails() {
        val wanted = listOf("ㄱ", "ㅏ", "ㄴ", "Space")
        val valid = buildJsonObject {
            put("reason_code", "visual_keyboard_policy_denied")
            put("raw_url", "https://private.invalid/token")
        }
        val failure = DebugKeyboardEvidence.fromObservation(valid, false, wanted)
        assertEquals("visual_keyboard_policy_denied",
            failure["native_refusal_reason"]?.jsonPrimitive?.content)
        assertFalse(failure.toString().contains("private.invalid"))
        assertEquals("unavailable", DebugKeyboardEvidence.fromObservation(
            buildJsonObject {}, false, wanted)["native_refusal_reason"]?.jsonPrimitive?.content)
        for (bad in listOf("PRIVATE_TOKEN", "https://secret.example", "contains spaces",
                           "a".repeat(81))) {
            val evidence = DebugKeyboardEvidence.fromObservation(
                buildJsonObject { put("reason_code", bad) }, false, wanted)
            assertEquals("unavailable", evidence["native_refusal_reason"]?.jsonPrimitive?.content)
            assertFalse(evidence.toString().contains(bad))
        }
        val success = DebugKeyboardEvidence.fromObservation(valid, true, wanted)
        assertFalse(success.containsKey("native_refusal_reason"))
        assertEquals("unavailable", DebugKeyboardEvidence.nativeRefusalReason(
            buildJsonObject { put("reason_code", 42) }))
    }

    @Test fun diagnosticOnlyCanObserveExistingVerifiedBlankEditorWithoutChromeMenu() {
        val valid = DebugOneStopQa.EditorPreflightFacts(
            frameReady = true, complete = true, navigationSafe = true,
            chromeForeground = true, keyboardPresent = true, samsungIme = true,
            keyboardReadAllowed = true, keyboardInteractAllowed = true,
            editorPresent = true, chromeEditorOwned = true, editorFocused = true,
            editorEditable = true, nonPassword = true, editorEmpty = true,
            selectionAtOrigin = true)
        assertTrue(DebugOneStopQa.mayUseExistingBlankEditorForReadOnly(valid, true))
        assertFalse(DebugOneStopQa.mayUseExistingBlankEditorForReadOnly(valid, false))
        assertFalse(DebugOneStopQa.mayUseExistingBlankEditorForReadOnly(
            valid.copy(editorEmpty = false), true))
        assertFalse(DebugOneStopQa.mayUseExistingBlankEditorForReadOnly(
            valid.copy(nonPassword = false), true))
        assertFalse(DebugOneStopQa.mayUseExistingBlankEditorForReadOnly(
            valid.copy(chromeForeground = false), true))
        assertFalse(DebugOneStopQa.mayUseExistingBlankEditorForReadOnly(
            valid.copy(selectionAtOrigin = false), true))
        assertFalse(DebugOneStopQa.mayUseExistingBlankEditorForReadOnly(
            valid.copy(complete = false), true))
    }

    @Test fun chromeMenuEvidenceCountsWithoutChangingSafeSelector() {
        val id = "com.android.chrome:id/menu_button"
        val menu = ControlNode(id = 10, resourceId = id, sourcePackage = "com.android.chrome",
            sourceWindowId = 42, clickable = true, enabled = true)
        fun frame(vararg nodes: ControlNode) =
            ControlFrame("com.android.chrome", 42, "f", nodes.toList())
        val absent = DebugOneStopQa.chromeSelectorFacts(frame())
        assertEquals(0, absent.menuIdCount)
        assertEquals(0, absent.menuEligibleCount)
        assertNull(DebugOneStopQa.chromeMenuButton(frame()))
        val foreign = menu.copy(id = 11, sourceWindowId = 43)
        val disabled = menu.copy(id = 12, enabled = false)
        val facts = DebugOneStopQa.chromeSelectorFacts(frame(disabled, foreign))
        assertEquals(1, facts.menuIdCount)
        assertEquals(0, facts.menuEligibleCount)
        assertEquals(1, facts.menuForeignOwnerCount)
        assertNull(DebugOneStopQa.chromeMenuButton(frame(disabled, foreign)))
        assertNotNull(DebugOneStopQa.chromeMenuButton(frame(menu)))
        assertFalse(facts.redactedJson().toString().contains("sourcePackage"))
    }

    @Test fun chromeSemanticMenuFallbackRequiresUniqueOwnedExactControl() {
        val menu = ControlNode(id = 71, resourceId = "", description = "More options",
            sourcePackage = "com.android.chrome", sourceWindowId = 42,
            clickable = true, enabled = true)
        val frame = ControlFrame("com.android.chrome", 42, "fingerprint", listOf(menu))
        assertEquals(71, DebugOneStopQa.chromeMenuButton(frame)?.id)
        assertNull(DebugOneStopQa.chromeMenuButton(frame.copy(nodes = listOf(menu, menu.copy(id = 72)))))
        assertNull(DebugOneStopQa.chromeMenuButton(frame.copy(nodes = listOf(
            menu.copy(description = "New Incognito tab")))))
        assertNull(DebugOneStopQa.chromeMenuButton(frame.copy(nodes = listOf(
            menu.copy(sourceWindowId = 9)))))
        assertNull(DebugOneStopQa.chromeMenuButton(frame.copy(nodes = listOf(
            menu.copy(enabled = false)))))
        val regular = menu.copy(id = 73, description = "New tab")
        assertEquals(73, DebugOneStopQa.chromeNewTabMenuItem(
            frame.copy(nodes = listOf(regular)))?.id)
        assertNull(DebugOneStopQa.chromeNewTabMenuItem(
            frame.copy(nodes = listOf(regular, regular.copy(id = 74)))))
        assertNull(DebugOneStopQa.chromeNewTabMenuItem(
            frame.copy(nodes = listOf(regular.copy(description = "New Incognito tab")))))
    }

    @Test fun debugClockUsesTwoExplicitDeviceDomainsWithoutUserData() {
        val facts = DebugOneStopQa.deviceClockEvidence(1800000123456L, 1234567L)
        assertEquals(1800000123456L, facts["epoch_ms"]?.jsonPrimitive?.long)
        assertEquals(1234567L, facts["elapsed_realtime_ms"]?.jsonPrimitive?.long)
        assertEquals(2, facts.size)
    }

    @Test fun sixKeyCompositionAndIndependentCaretAreExact() {
        val expected = listOf("", "ㄱ", "가", "가 ", "가 ㄴ", "가 나", "가 나 ")
        assertEquals(expected, (0..6).map(DebugOneStopQa.SixKey::expected))
        for (i in expected.indices) {
            assertTrue(DebugOneStopQa.SixKey.matches(expected[i], expected[i].length,
                expected[i].length, i))
            if (i > 0) assertFalse(DebugOneStopQa.SixKey.matches(expected[i], 0, 0, i))
        }
        assertFalse(DebugOneStopQa.SixKey.matches("가 나", 3, 3, 6))
        assertFalse(DebugOneStopQa.SixKey.matches("가 나 ", 3, 3, 6))
        assertFalse(DebugOneStopQa.SixKey.matches("가 나  ", 5, 5, 6))
    }

    @Test fun canonicalMixedBenchmarkCannotDrift() {
        assertEquals("오늘 회의는 zoom으로 3시에 시작, 자료는 2개.", DebugOneStopQa.MIXED_29)
        assertEquals(29, DebugOneStopQa.MIXED_29.length)
    }

    @Test fun blankChromeOmniboxRejectsPasswordContentAndAmbiguity() {
        val safe = ControlNode(id = 7, resourceId = "com.android.chrome:id/url_bar",
            sourcePackage = "com.android.chrome", sourceWindowId = 42, editable = true, clickable = true,
            enabled = true, empty = true, text = "")
        fun frame(nodes: List<ControlNode>, pkg: String = "com.android.chrome") =
            ControlFrame(pkg, 42, "fingerprint", nodes)
        assertEquals(7, DebugOneStopQa.blankOmnibox(frame(listOf(safe)))?.id)
        assertNull(DebugOneStopQa.blankOmnibox(frame(listOf(safe.copy(password = true)))))
        assertNull(DebugOneStopQa.blankOmnibox(frame(listOf(safe.copy(text = "existing")))))
        assertNull(DebugOneStopQa.blankOmnibox(frame(listOf(safe.copy(empty = false)))))
        assertNull(DebugOneStopQa.blankOmnibox(frame(listOf(safe, safe.copy(id = 8)))))
        assertNull(DebugOneStopQa.blankOmnibox(frame(listOf(safe), "other.app")))
        assertNull(DebugOneStopQa.blankOmnibox(frame(listOf(safe.copy(
            resourceId = "com.android.chrome:id/search_suggestion")))))
        assertNull(DebugOneStopQa.blankOmnibox(frame(listOf(safe)).copy(truncated = true)))
        assertNull(DebugOneStopQa.blankOmnibox(frame(listOf(safe)).copy(reason = "permission_revoked")))
    }


    @Test fun chromeNtpPreFocusSelectorIsUniqueBlankOwnedAndSafe() {
        val ntp = ControlNode(id = 24, resourceId = "com.android.chrome:id/search_box_text",
            sourcePackage = "com.android.chrome", sourceWindowId = 42, editable = false,
            clickable = true, enabled = true, text = "", empty = true)
        fun frame(vararg nodes: ControlNode) = ControlFrame("com.android.chrome", 42, "f", nodes.toList())
        assertEquals(24, DebugOneStopQa.blankOmnibox(frame(ntp))?.id)
        assertNull(DebugOneStopQa.blankOmnibox(frame(ntp.copy(text = "old", empty = false))))
        assertNull(DebugOneStopQa.blankOmnibox(frame(ntp.copy(password = true))))
        assertNull(DebugOneStopQa.blankOmnibox(frame(ntp.copy(sourceWindowId = 77))))
        assertNull(DebugOneStopQa.blankOmnibox(frame(ntp.copy(sourcePackage = "other.app"))))
        assertNull(DebugOneStopQa.blankOmnibox(frame(ntp, ntp.copy(id = 25))))
        assertNull(DebugOneStopQa.blankOmnibox(frame(ntp.copy(resourceId = "com.android.chrome:id/search_suggestion"))))
        val facts = DebugOneStopQa.chromeSelectorFacts(frame(ntp))
        assertEquals(1, facts.searchBoxCount)
        assertEquals(0, facts.editableCount)
        assertFalse(facts.redactedJson().toString().contains("old"))
    }

    @Test fun onlyProvenNewTabMenuItemMayBeSelected() {
        val button = ControlNode(id = 10, resourceId = "com.android.chrome:id/menu_button",
            sourcePackage = "com.android.chrome", sourceWindowId = 42, clickable = true)
        val item = ControlNode(id = 16, resourceId = "com.android.chrome:id/new_tab_menu_id",
            sourcePackage = "com.android.chrome", sourceWindowId = 42, clickable = true)
        val label = ControlNode(id = 18, parent = 16, resourceId = "com.android.chrome:id/menu_item_text",
            sourcePackage = "com.android.chrome", sourceWindowId = 42, text = "새 탭")
        fun frame(vararg nodes: ControlNode) = ControlFrame("com.android.chrome", 42, "f", nodes.toList())
        assertEquals(10, DebugOneStopQa.chromeMenuButton(frame(button))?.id)
        assertEquals(16, DebugOneStopQa.chromeNewTabMenuItem(frame(item, label))?.id)
        assertNull(DebugOneStopQa.chromeNewTabMenuItem(frame(item)))
        assertNull(DebugOneStopQa.chromeNewTabMenuItem(frame(item, label.copy(text = "새 시크릿 탭"))))
        assertNull(DebugOneStopQa.chromeNewTabMenuItem(frame(item.copy(password = true), label)))
        assertNull(DebugOneStopQa.chromeNewTabMenuItem(frame(item, label, item.copy(id = 20))))
        assertNull(DebugOneStopQa.chromeMenuButton(frame(button.copy(sourceWindowId = 77))))
    }

    @Test fun tabCounterIncrementAndBlankNtpAreIndependentProof() {
        val tab = ControlNode(id = 1, resourceId = "com.android.chrome:id/tab_switcher_button",
            sourcePackage = "com.android.chrome", sourceWindowId = 42, clickable = true,
            description = "8개 탭 보기")
        val ntp = ControlNode(id = 2, resourceId = "com.android.chrome:id/search_box_text",
            sourcePackage = "com.android.chrome", sourceWindowId = 42, clickable = true, text = "", empty = true)
        fun frame(vararg nodes: ControlNode) = ControlFrame("com.android.chrome", 42, "f", nodes.toList())
        val after = frame(tab, ntp)
        assertEquals(8, DebugOneStopQa.chromeTabCount(after))
        assertTrue(DebugOneStopQa.verifiedBlankNewTab(7, after))
        assertFalse(DebugOneStopQa.verifiedBlankNewTab(8, after))
        assertFalse(DebugOneStopQa.verifiedBlankNewTab(6, after))
        assertFalse(DebugOneStopQa.verifiedBlankNewTab(7, frame(tab, ntp.copy(text = "old", empty = false))))
        assertFalse(DebugOneStopQa.verifiedBlankNewTab(7, frame(tab, ntp, ntp.copy(id = 4))))
        assertFalse(DebugOneStopQa.verifiedBlankNewTab(7, after.copy(reason = "secure_window")))
        assertFalse(DebugOneStopQa.verifiedBlankNewTab(7, after.copy(truncated = true)))
        assertNull(DebugOneStopQa.chromeTabCount(frame(tab.copy(description = "wrong"))))
        assertNull(DebugOneStopQa.chromeTabCount(frame(tab.copy(description = "8 tabs 9"))))
    }

    @Test fun preflightHasIndependentNonSensitiveFailureReasons() {
        val ok = DebugOneStopQa.EditorPreflightFacts(
            true, true, true, true, true, true, true, true,
            true, true, true, true, true, true, true)
        assertNull(DebugOneStopQa.editorPreflightReason(ok))
        val cases = listOf(
            "preflight_frame_unavailable" to ok.copy(frameReady = false),
            "preflight_frame_truncated" to ok.copy(complete = false),
            "preflight_navigation_only" to ok.copy(navigationSafe = false),
            "preflight_chrome_not_foreground" to ok.copy(chromeForeground = false),
            "preflight_keyboard_missing" to ok.copy(keyboardPresent = false),
            "preflight_samsung_ime_missing" to ok.copy(samsungIme = false),
            "preflight_keyboard_read_denied" to ok.copy(keyboardReadAllowed = false),
            "preflight_keyboard_interact_denied" to ok.copy(keyboardInteractAllowed = false),
            "preflight_editor_missing" to ok.copy(editorPresent = false),
            "preflight_editor_owner_mismatch" to ok.copy(chromeEditorOwned = false),
            "preflight_editor_not_focused" to ok.copy(editorFocused = false),
            "preflight_editor_not_editable" to ok.copy(editorEditable = false),
            "preflight_password_editor" to ok.copy(nonPassword = false),
            "preflight_editor_not_empty" to ok.copy(editorEmpty = false),
            "preflight_selection_not_origin" to ok.copy(selectionAtOrigin = false),
        )
        cases.forEach { (reason, facts) ->
            assertEquals(reason, DebugOneStopQa.editorPreflightReason(facts))
        }
        assertEquals(15, cases.size)
        assertFalse(ok.redactedJson().toString().contains("text"))
    }

    @Test fun transientReadOnlyCaptureCanResampleButSecurityRefusalsCannot() {
        val canRetry = DebugOneStopQa::readOnlyResampleReason
        assertTrue(canRetry("active_root_missing"))
        assertTrue(canRetry("secure_window_changed"))
        assertTrue(canRetry("screen_changed")) // Read-only fresh scan, never a touch replay.
        listOf(null, "secure_window", "secure_window_probe_failed",
            "secure_window_probe_throttled", "device_locked",
            "screen_share_revoked", "generic_control_disabled",
            "preflight_frame_truncated").forEach { assertFalse(canRetry(it)) }
    }

    @Test fun deniedUnknownOrUnattemptedKeyIsNeverAdvancedOrReplayed() {
        val p = DebugOneStopQa.SixKey
        assertTrue(p.mayContinue(attempted = true, unknown = false, verified = true))
        assertFalse(p.mayContinue(attempted = false, unknown = false, verified = true))
        assertFalse(p.mayContinue(attempted = true, unknown = true, verified = false))
        assertFalse(p.mayContinue(attempted = true, unknown = true, verified = true))
        assertFalse(p.mayContinue(attempted = true, unknown = false, verified = false))
    }

    private fun ntpFocusTarget() = ControlNode(
        id = 24,
        resourceId = "com.android.chrome:id/search_box_text",
        className = "android.widget.EditText",
        bounds = "[252,701][1006,953]",
        sourcePackage = "com.android.chrome",
        sourceWindowId = 42,
        editable = false,
        clickable = true,
        enabled = true,
        text = "",
        empty = true,
    )

    private fun ntpFocusFrame(target: ControlNode = ntpFocusTarget()) = ControlFrame(
        packageName = "com.android.chrome",
        windowId = 42,
        fingerprint = "fp-ntp",
        nodes = listOf(target),
        configurationRevision = 7L,
    )

    private fun observedNodeJson(
        nodeId: Int? = 91,
        sourceWindowId: Int = 42,
        resourceId: String = "com.android.chrome:id/search_box_text",
        className: String = "android.widget.EditText",
        bounds: String = "[252,701][1006,953]",
        clickable: Boolean = true,
        enabled: Boolean = true,
        textElement: JsonElement? = JsonPrimitive(""),
        includeText: Boolean = true,
        description: String = "",
    ): JsonObject = buildJsonObject {
        nodeId?.let { put("node_id", it) }
        put("source_window_id", sourceWindowId)
        put("resource_id", resourceId)
        put("class_name", className)
        put("bounds", bounds)
        put("clickable", clickable)
        put("enabled", enabled)
        put("description", description)
        if (includeText && textElement != null) put("text", textElement)
    }

    private fun observedResult(
        nodes: List<JsonObject> = listOf(observedNodeJson()),
        success: Boolean = true,
        outputTruncated: JsonElement? = JsonPrimitive(false),
        includeOutputTruncated: Boolean = true,
        packageName: String = "com.android.chrome",
        windowId: Int = 42,
        configurationRevision: Long = 7L,
        nodeActionsAllowed: Boolean = true,
        observationId: String? = "obs-123",
        reasonCode: JsonElement? = null,
    ): OperationResult = OperationResult(
        success = success,
        data = buildJsonObject {
            if (includeOutputTruncated && outputTruncated != null) put("output_truncated", outputTruncated)
            put("package_name", packageName)
            put("window_id", windowId)
            put("configuration_revision", configurationRevision)
            put("node_actions_allowed", nodeActionsAllowed)
            observationId?.let { put("observation_id", it) }
            reasonCode?.let { put("reason_code", it) }
            put("nodes", JsonArray(nodes))
        },
    )

    @Test fun guardedChromeClickSucceedsOnUniqueBlankTargetWithExactPayload() = runBlocking {
        val target = ntpFocusTarget()
        val frame = ntpFocusFrame(target)
        var observeCalls = 0
        var beforeCalls = 0
        val dispatched = mutableListOf<JsonObject>()

        val outcome = DebugOneStopQa.guardedChromeClick(
            frame = frame,
            target = target,
            sessionId = "sess-42",
            observe = { filter ->
                observeCalls++
                assertEquals("com.android.chrome:id/search_box_text", filter)
                observedResult()
            },
            action = { input ->
                dispatched += input
                OperationResult(
                    success = true,
                    data = buildJsonObject {
                        put("action_attempted", true)
                        put("outcome_unknown", false)
                    },
                )
            },
            beforeAction = { beforeCalls++ },
            editorFocus = true,
            allowed = { true },
        )

        assertEquals(1, observeCalls)
        assertEquals(1, beforeCalls)
        assertEquals(1, dispatched.size)
        assertEquals("click", dispatched.single()["action"]?.jsonPrimitive?.content)
        assertEquals("sess-42", dispatched.single()["session_id"]?.jsonPrimitive?.content)
        assertEquals("obs-123", dispatched.single()["observation_id"]?.jsonPrimitive?.content)
        assertEquals(91, dispatched.single()["node_id"]?.jsonPrimitive?.int)
        assertTrue(outcome.confirmed)
        assertTrue(outcome.attempted)
        assertFalse(outcome.unknown)
        assertNull(outcome.diagnostic)
    }

    @Test fun guardedChromeClickRefusesStaleAndMissingFilterWithoutDispatch() = runBlocking {
        val target = ntpFocusTarget()
        val frame = ntpFocusFrame(target)

        // Blank filter fails before observe and before dispatch.
        run {
            var observeCalls = 0
            var beforeCalls = 0
            var actionCalls = 0
            val unnamed = target.copy(resourceId = "", description = "", text = "")
            val outcome = DebugOneStopQa.guardedChromeClick(
                frame = frame,
                target = unnamed,
                sessionId = "sess-1",
                observe = { observeCalls++; observedResult() },
                action = { actionCalls++; OperationResult(success = true) },
                beforeAction = { beforeCalls++ },
                editorFocus = true,
            )
            assertEquals(0, observeCalls)
            assertEquals(0, beforeCalls)
            assertEquals(0, actionCalls)
            assertFalse(outcome.confirmed)
            assertFalse(outcome.attempted)
            assertFalse(outcome.unknown)
            assertEquals("focus_filter_missing", outcome.diagnostic?.reason)
        }

        val staleCases = listOf(
            "focus_observe_refused" to observedResult(
                success = false,
                reasonCode = JsonPrimitive("secure_window_changed"),
            ),
            "focus_observe_output_unverified" to observedResult(outputTruncated = JsonPrimitive(true)),
            "focus_observe_output_unverified" to observedResult(includeOutputTruncated = false),
            "focus_observe_package_mismatch" to observedResult(packageName = "com.other.app"),
            "focus_observe_window_mismatch" to observedResult(windowId = 99),
            "focus_observe_configuration_mismatch" to observedResult(configurationRevision = 8L),
        )
        for ((expectedReason, response) in staleCases) {
            var observeCalls = 0
            var beforeCalls = 0
            var actionCalls = 0
            val outcome = DebugOneStopQa.guardedChromeClick(
                frame = frame,
                target = target,
                sessionId = "sess-1",
                observe = { observeCalls++; response },
                action = { actionCalls++; OperationResult(success = true) },
                beforeAction = { beforeCalls++ },
                editorFocus = true,
            )
            assertEquals(1, observeCalls)
            assertEquals(0, beforeCalls)
            assertEquals(0, actionCalls)
            assertFalse(outcome.confirmed)
            assertFalse(outcome.attempted)
            assertFalse(outcome.unknown)
            assertEquals(expectedReason, outcome.diagnostic?.reason)
            if (expectedReason == "focus_observe_refused") {
                assertEquals("secure_window_changed", outcome.diagnostic?.operationReason)
            }
        }
    }

    @Test fun guardedChromeClickClassifiesMovedMissingAttributeMismatchAndIdMissing() = runBlocking {
        val target = ntpFocusTarget()
        val frame = ntpFocusFrame(target)

        data class Case(
            val expectedReason: String,
            val expectedMatches: Int,
            val expectedObserved: Int,
            val response: OperationResult,
        )

        val cases = listOf(
            Case(
                "focus_candidate_moved",
                0,
                1,
                observedResult(nodes = listOf(observedNodeJson(bounds = "[252,720][1006,972]"))),
            ),
            Case(
                "focus_candidate_missing",
                0,
                1,
                observedResult(nodes = listOf(observedNodeJson(resourceId = "com.android.chrome:id/other"))),
            ),
            Case(
                "focus_candidate_missing",
                0,
                0,
                observedResult(nodes = emptyList()),
            ),
            Case(
                "focus_candidate_attribute_mismatch",
                0,
                1,
                observedResult(nodes = listOf(observedNodeJson(enabled = false))),
            ),
            Case(
                "focus_candidate_attribute_mismatch",
                0,
                1,
                observedResult(nodes = listOf(observedNodeJson(clickable = false))),
            ),
            Case(
                "focus_candidate_attribute_mismatch",
                0,
                1,
                observedResult(nodes = listOf(observedNodeJson(sourceWindowId = 99))),
            ),
            Case(
                "focus_candidate_id_missing",
                1,
                1,
                observedResult(observationId = null),
            ),
            Case(
                "focus_candidate_id_missing",
                1,
                1,
                observedResult(observationId = "   "),
            ),
            Case(
                "focus_candidate_id_missing",
                1,
                1,
                observedResult(nodes = listOf(observedNodeJson(nodeId = null))),
            ),
        )

        for (case in cases) {
            var beforeCalls = 0
            var actionCalls = 0
            val outcome = DebugOneStopQa.guardedChromeClick(
                frame = frame,
                target = target,
                sessionId = "sess-1",
                observe = { case.response },
                action = { actionCalls++; OperationResult(success = true) },
                beforeAction = { beforeCalls++ },
                editorFocus = true,
            )
            assertEquals(0, beforeCalls)
            assertEquals(0, actionCalls)
            assertFalse(outcome.confirmed)
            assertFalse(outcome.attempted)
            assertFalse(outcome.unknown)
            assertEquals(case.expectedReason, outcome.diagnostic?.reason)
            assertEquals(case.expectedMatches, outcome.diagnostic?.matchingCandidates)
            assertEquals(case.expectedObserved, outcome.diagnostic?.observedNodes)
        }
    }

    @Test fun guardedChromeClickFailsClosedOnDuplicateAndNonblankCombinations() = runBlocking {
        val target = ntpFocusTarget()
        val frame = ntpFocusFrame(target)

        // Duplicate identical blank candidates -> focus_candidate_duplicate (2), 0 dispatch.
        val dupCases = listOf(
            listOf(observedNodeJson(nodeId = 91), observedNodeJson(nodeId = 92)),
            // 1 blank + 1 nonblank structural duplicate MUST still fail closed as duplicate.
            listOf(
                observedNodeJson(nodeId = 91, textElement = JsonPrimitive("")),
                observedNodeJson(nodeId = 92, textElement = JsonPrimitive("https://private.invalid/token")),
            ),
            // 2 nonblank structural duplicates MUST also fail closed as duplicate.
            listOf(
                observedNodeJson(nodeId = 91, textElement = JsonPrimitive("a")),
                observedNodeJson(nodeId = 92, textElement = JsonPrimitive("b")),
            ),
        )
        for (nodes in dupCases) {
            var beforeCalls = 0
            var actionCalls = 0
            val outcome = DebugOneStopQa.guardedChromeClick(
                frame = frame,
                target = target,
                sessionId = "sess-1",
                observe = { observedResult(nodes = nodes) },
                action = { actionCalls++; OperationResult(success = true) },
                beforeAction = { beforeCalls++ },
                editorFocus = true,
            )
            assertEquals(0, beforeCalls)
            assertEquals(0, actionCalls)
            assertFalse(outcome.confirmed)
            assertFalse(outcome.attempted)
            assertFalse(outcome.unknown)
            assertEquals("focus_candidate_duplicate", outcome.diagnostic?.reason)
            assertEquals(2, outcome.diagnostic?.matchingCandidates)
            assertEquals(2, outcome.diagnostic?.observedNodes)
        }

        // Single structural match with nonblank / missing / null / non-string text -> focus_candidate_nonblank.
        val nonblankNodes = listOf(
            observedNodeJson(textElement = JsonPrimitive("https://private.invalid/token")),
            observedNodeJson(textElement = JsonPrimitive(" ")),
            observedNodeJson(includeText = false),
            observedNodeJson(textElement = JsonNull),
            observedNodeJson(textElement = JsonPrimitive(0)),
            observedNodeJson(textElement = JsonPrimitive(false)),
            observedNodeJson(textElement = buildJsonObject { put("nested", "") }),
            observedNodeJson(textElement = buildJsonArray { add("") }),
        )
        for (node in nonblankNodes) {
            var beforeCalls = 0
            var actionCalls = 0
            val outcome = DebugOneStopQa.guardedChromeClick(
                frame = frame,
                target = target,
                sessionId = "sess-1",
                observe = { observedResult(nodes = listOf(node)) },
                action = { actionCalls++; OperationResult(success = true) },
                beforeAction = { beforeCalls++ },
                editorFocus = true,
            )
            assertEquals(0, beforeCalls)
            assertEquals(0, actionCalls)
            assertFalse(outcome.confirmed)
            assertFalse(outcome.attempted)
            assertFalse(outcome.unknown)
            assertEquals("focus_candidate_nonblank", outcome.diagnostic?.reason)
            assertEquals(0, outcome.diagnostic?.matchingCandidates)
            assertEquals(1, outcome.diagnostic?.observedNodes)
        }
    }

    @Test fun guardedChromeClickEnforcesAuthorityLossBeforePhaseAndAction() = runBlocking {
        val target = ntpFocusTarget()
        val frame = ntpFocusFrame(target)

        // node_actions_allowed = false -> focus_observe_actions_disallowed, 0 dispatch.
        run {
            var beforeCalls = 0
            var actionCalls = 0
            val outcome = DebugOneStopQa.guardedChromeClick(
                frame = frame,
                target = target,
                sessionId = "sess-1",
                observe = { observedResult(nodeActionsAllowed = false) },
                action = { actionCalls++; OperationResult(success = true) },
                beforeAction = { beforeCalls++ },
                editorFocus = true,
            )
            assertEquals(0, beforeCalls)
            assertEquals(0, actionCalls)
            assertFalse(outcome.confirmed)
            assertFalse(outcome.attempted)
            assertFalse(outcome.unknown)
            assertEquals("focus_observe_actions_disallowed", outcome.diagnostic?.reason)
        }

        // Authority revoked during observe -> allowed() check runs BEFORE beforeAction(), 0 dispatch.
        run {
            var isAllowed = true
            var beforeCalls = 0
            var actionCalls = 0
            val outcome = DebugOneStopQa.guardedChromeClick(
                frame = frame,
                target = target,
                sessionId = "sess-1",
                observe = {
                    isAllowed = false
                    observedResult()
                },
                action = { actionCalls++; OperationResult(success = true) },
                beforeAction = { beforeCalls++ },
                editorFocus = true,
                allowed = { isAllowed },
            )
            assertEquals(0, beforeCalls)
            assertEquals(0, actionCalls)
            assertFalse(outcome.confirmed)
            assertFalse(outcome.attempted)
            assertFalse(outcome.unknown)
            assertEquals("focus_authority_revoked", outcome.diagnostic?.reason)
            assertEquals(1, outcome.diagnostic?.matchingCandidates)
            assertEquals(1, outcome.diagnostic?.observedNodes)
        }
    }

    @Test fun guardedChromeClickHandlesClickRefusedUnknownAndSeamOnFocusFailure() = runBlocking {
        val target = ntpFocusTarget()
        val frame = ntpFocusFrame(target)

        // click refused (not attempted, not unknown)
        run {
            var beforeCalls = 0
            val outcome = DebugOneStopQa.guardedChromeClick(
                frame = frame,
                target = target,
                sessionId = "sess-1",
                observe = { observedResult() },
                action = {
                    OperationResult(
                        success = false,
                        data = buildJsonObject {
                            put("action_attempted", false)
                            put("outcome_unknown", false)
                            put("reason_code", "stale_observation")
                        },
                    )
                },
                beforeAction = { beforeCalls++ },
                editorFocus = true,
            )
            assertEquals(1, beforeCalls)
            assertFalse(outcome.confirmed)
            assertFalse(outcome.attempted)
            assertFalse(outcome.unknown)
            assertEquals("focus_click_refused", outcome.diagnostic?.reason)
            assertEquals("stale_observation", outcome.diagnostic?.operationReason)
        }

        // click unknown (attempted + failure)
        run {
            val outcome = DebugOneStopQa.guardedChromeClick(
                frame = frame,
                target = target,
                sessionId = "sess-1",
                observe = { observedResult() },
                action = {
                    OperationResult(
                        success = false,
                        data = buildJsonObject {
                            put("action_attempted", true)
                            put("outcome_unknown", false)
                            put("reason_code", "post_observation_unavailable")
                        },
                    )
                },
                beforeAction = {},
                editorFocus = true,
            )
            assertFalse(outcome.confirmed)
            assertTrue(outcome.attempted)
            assertTrue(outcome.unknown)
            assertEquals("focus_click_unknown", outcome.diagnostic?.reason)
            assertEquals("post_observation_unavailable", outcome.diagnostic?.operationReason)
        }

        // prepareChromeEditorWithSeam propagates diagnostic to onFocusFailure without dispatch on pre-refusal
        run {
            val menu = ControlNode(
                id = 10,
                resourceId = "com.android.chrome:id/menu_button",
                sourcePackage = "com.android.chrome",
                sourceWindowId = 42,
                clickable = true,
                enabled = true,
            )
            val tabsBefore = ControlNode(
                id = 11,
                resourceId = "com.android.chrome:id/tab_switcher_button",
                sourcePackage = "com.android.chrome",
                sourceWindowId = 42,
                clickable = true,
                enabled = true,
                description = "3개 탭 보기",
            )
            val newTabItem = ControlNode(
                id = 16,
                resourceId = "com.android.chrome:id/new_tab_menu_id",
                sourcePackage = "com.android.chrome",
                sourceWindowId = 42,
                clickable = true,
                enabled = true,
            )
            val newTabLabel = ControlNode(
                id = 18,
                parent = 16,
                resourceId = "com.android.chrome:id/menu_item_text",
                sourcePackage = "com.android.chrome",
                sourceWindowId = 42,
                text = "새 탭",
            )
            val tabsAfter = tabsBefore.copy(description = "4개 탭 보기")
            val frames = ArrayDeque(
                listOf(
                    ControlFrame("com.android.chrome", 42, "fp-0", listOf(menu, tabsBefore), configurationRevision = 7L),
                    ControlFrame("com.android.chrome", 42, "fp-1", listOf(newTabItem, newTabLabel), configurationRevision = 7L),
                    ControlFrame("com.android.chrome", 42, "fp-2", listOf(tabsAfter, target), configurationRevision = 7L),
                ),
            )
            val recorded = mutableListOf<Triple<DebugOneStopQa.ChromeFocusDiagnostic, Boolean, Boolean>>()
            val phases = mutableListOf<String>()

            val ready = DebugOneStopQa.prepareChromeEditorWithSeam(
                capture = { frames.removeFirst() },
                inspectWindow = {
                    DebugOneStopQa.ChromeWindowFacts(
                        chromeRoot = true,
                        rootWindowFound = true,
                        applicationWindow = true,
                        active = true,
                        focused = true,
                        chromeOwned = true,
                        rootPresent = true,
                        pictureInPicture = false,
                    )
                },
                clickNode = { f, node, phase ->
                    if (phase == "chrome_editor_focus_dispatch") {
                        DebugOneStopQa.guardedChromeClick(
                            frame = f,
                            target = node,
                            sessionId = "sess-seam",
                            observe = { observedResult(nodes = listOf(observedNodeJson(bounds = "[0,0][10,10]"))) },
                            action = { error("must_not_dispatch") },
                            beforeAction = { phases += phase },
                            editorFocus = true,
                        )
                    } else {
                        phases += phase
                        DebugOneStopQa.ChromeActionOutcome(confirmed = true, attempted = true, unknown = false)
                    }
                },
                dispatchBack = { _, _ -> DebugOneStopQa.ChromeActionOutcome(false, false, false) },
                allowed = { true },
                diagnosticOnly = false,
                onPhase = { phases += it },
                pause = {},
                onFocusFailure = { diag, attempted, unknown -> recorded += Triple(diag, attempted, unknown) },
            )

            assertNull(ready.frame)
            assertEquals("chrome_editor_focus_unconfirmed", ready.failure)
            assertEquals(0, ready.focusClicks)
            assertFalse(ready.unknown)
            assertFalse("chrome_editor_focus_dispatch" in phases)
            assertEquals(1, recorded.size)
            assertEquals("focus_candidate_moved", recorded.single().first.reason)
            assertEquals(0, recorded.single().first.matchingCandidates)
            assertEquals(1, recorded.single().first.observedNodes)
            assertFalse(recorded.single().second)
            assertFalse(recorded.single().third)
        }
    }

    @Test fun focusDiagnosticRedactsUntrustedReasonsAndExcludesSensitiveFields() = runBlocking {
        val target = ntpFocusTarget()
        val frame = ntpFocusFrame(target)
        val untrustedReasons = listOf<JsonElement>(
            JsonPrimitive("private_token"),
            JsonPrimitive("private_draft_123"),
            JsonPrimitive("https://secret.example/tok"),
            JsonPrimitive("contains spaces"),
            JsonPrimitive("a".repeat(81)),
            JsonPrimitive("PRIVATE_UPPER"),
            JsonPrimitive(""),
            JsonPrimitive(42),
            JsonNull,
            buildJsonObject { put("nested", "private_token") },
            buildJsonArray { add("private_draft_123") },
        )

        for (bad in untrustedReasons) {
            val outcome = DebugOneStopQa.guardedChromeClick(
                frame = frame,
                target = target,
                sessionId = "sess-redact",
                observe = {
                    observedResult(
                        success = false,
                        reasonCode = bad,
                        nodes = listOf(
                            observedNodeJson(
                                textElement = JsonPrimitive("https://private.invalid/secret-text"),
                                bounds = "[252,701][1006,953]",
                            ),
                        ),
                    )
                },
                action = { error("must_not_dispatch") },
                beforeAction = { error("must_not_enter_phase") },
                editorFocus = true,
            )
            val diag = requireNotNull(outcome.diagnostic)
            assertEquals("focus_observe_refused", diag.reason)
            assertEquals("unavailable", diag.operationReason)

            val factsJsonObj = diag.redactedFactsJson(outcome.attempted, outcome.unknown)
            val fullJsonObj = diag.redactedJson(outcome.attempted, outcome.unknown)
            assertEquals("unavailable", factsJsonObj["operation_reason_code"]?.jsonPrimitive?.content)
            assertEquals("unavailable", fullJsonObj["operation_reason_code"]?.jsonPrimitive?.content)
            for (serialized in listOf(factsJsonObj.toString(), fullJsonObj.toString())) {
                assertFalse(serialized.contains("private_token"))
                assertFalse(serialized.contains("private_draft_123"))
                assertFalse(serialized.contains("secret.example"))
                assertFalse(serialized.contains("private.invalid"))
                assertFalse(serialized.contains("252,701"))
                assertFalse(serialized.contains("contains spaces"))
                assertFalse(serialized.contains("PRIVATE_UPPER"))
                assertFalse(serialized.contains("a".repeat(81)))
            }
        }

        // Directly constructed diagnostics must also enforce allowlist in both redactedFactsJson and redactedJson.
        for (rawOp in listOf("private_token", "private_draft_123", "https://secret.example/raw-op")) {
            val badDiag = DebugOneStopQa.ChromeFocusDiagnostic(
                reason = "https://secret.example/raw-reason",
                matchingCandidates = 0,
                observedNodes = 1,
                operationReason = rawOp,
            )
            val facts = badDiag.redactedFactsJson(attempted = false, unknown = false)
            val sanitized = badDiag.redactedJson(attempted = false, unknown = false)
            assertEquals("unavailable", facts["operation_reason_code"]?.jsonPrimitive?.content)
            assertEquals("unavailable", sanitized["reason_code"]?.jsonPrimitive?.content)
            assertEquals("unavailable", sanitized["operation_reason_code"]?.jsonPrimitive?.content)
            assertFalse(facts.toString().contains(rawOp))
            assertFalse(sanitized.toString().contains(rawOp))
            assertFalse(sanitized.toString().contains("secret.example"))
        }

        // Explicit allowlisted control/observe/click operation reasons must be preserved in redactedFactsJson.
        val allowedSamples = listOf(
            "secure_window_changed",
            "generic_control_disabled",
            "target_changed",
            "ui_busy",
            "observation_expired",
            "post_observation_incomplete",
        )
        for (allowed in allowedSamples) {
            val outcome = DebugOneStopQa.guardedChromeClick(
                frame = frame,
                target = target,
                sessionId = "sess-allowed",
                observe = { observedResult(success = false, reasonCode = JsonPrimitive(allowed)) },
                action = { error("must_not_dispatch") },
                beforeAction = { error("must_not_enter_phase") },
                editorFocus = true,
            )
            val diag = requireNotNull(outcome.diagnostic)
            assertEquals(allowed, diag.operationReason)
            assertEquals(
                allowed,
                diag.redactedFactsJson(outcome.attempted, outcome.unknown)["operation_reason_code"]?.jsonPrimitive?.content,
            )
            assertEquals(
                allowed,
                diag.redactedJson(outcome.attempted, outcome.unknown)["operation_reason_code"]?.jsonPrimitive?.content,
            )
        }
    }

    @Test fun seamOnFocusFailureRedactedFactsPayloadExcludesUntrustedOperationReasonAndUiData() = runBlocking {
        val target = ntpFocusTarget()
        val menu = ControlNode(
            id = 10,
            resourceId = "com.android.chrome:id/menu_button",
            sourcePackage = "com.android.chrome",
            sourceWindowId = 42,
            clickable = true,
            enabled = true,
        )
        val tabsBefore = ControlNode(
            id = 11,
            resourceId = "com.android.chrome:id/tab_switcher_button",
            sourcePackage = "com.android.chrome",
            sourceWindowId = 42,
            clickable = true,
            enabled = true,
            description = "3개 탭 보기",
        )
        val newTabItem = ControlNode(
            id = 16,
            resourceId = "com.android.chrome:id/new_tab_menu_id",
            sourcePackage = "com.android.chrome",
            sourceWindowId = 42,
            clickable = true,
            enabled = true,
        )
        val newTabLabel = ControlNode(
            id = 18,
            parent = 16,
            resourceId = "com.android.chrome:id/menu_item_text",
            sourcePackage = "com.android.chrome",
            sourceWindowId = 42,
            text = "새 탭",
        )
        val tabsAfter = tabsBefore.copy(description = "4개 탭 보기")
        val frames = ArrayDeque(
            listOf(
                ControlFrame("com.android.chrome", 42, "fp-0", listOf(menu, tabsBefore), configurationRevision = 7L),
                ControlFrame("com.android.chrome", 42, "fp-1", listOf(newTabItem, newTabLabel), configurationRevision = 7L),
                ControlFrame("com.android.chrome", 42, "fp-2", listOf(tabsAfter, target), configurationRevision = 7L),
            ),
        )
        val capturedPayloads = mutableListOf<Pair<String, JsonObject>>()

        val ready = DebugOneStopQa.prepareChromeEditorWithSeam(
            capture = { frames.removeFirst() },
            inspectWindow = {
                DebugOneStopQa.ChromeWindowFacts(
                    chromeRoot = true,
                    rootWindowFound = true,
                    applicationWindow = true,
                    active = true,
                    focused = true,
                    chromeOwned = true,
                    rootPresent = true,
                    pictureInPicture = false,
                )
            },
            clickNode = { f, node, phase ->
                if (phase == "chrome_editor_focus_dispatch") {
                    DebugOneStopQa.guardedChromeClick(
                        frame = f,
                        target = node,
                        sessionId = "sess-seam-redact",
                        observe = {
                            observedResult(
                                success = false,
                                reasonCode = JsonPrimitive("private_token"),
                                nodes = listOf(
                                    observedNodeJson(
                                        textElement = JsonPrimitive("https://private.invalid/secret-draft"),
                                        bounds = "[252,701][1006,953]",
                                    ),
                                ),
                            )
                        },
                        action = { error("must_not_dispatch") },
                        beforeAction = { error("must_not_enter_phase") },
                        editorFocus = true,
                    )
                } else {
                    DebugOneStopQa.ChromeActionOutcome(confirmed = true, attempted = true, unknown = false)
                }
            },
            dispatchBack = { _, _ -> DebugOneStopQa.ChromeActionOutcome(false, false, false) },
            allowed = { true },
            diagnosticOnly = false,
            onPhase = {},
            pause = {},
            onFocusFailure = { diag, attempted, unknown ->
                capturedPayloads += diag.safeReason() to diag.redactedFactsJson(attempted, unknown)
            },
        )

        assertNull(ready.frame)
        assertEquals("chrome_editor_focus_unconfirmed", ready.failure)
        assertEquals(0, ready.focusClicks)
        assertFalse(ready.unknown)
        assertEquals(1, capturedPayloads.size)
        val (stepReason, factsPayload) = capturedPayloads.single()
        assertEquals("focus_observe_refused", stepReason)
        assertEquals("unavailable", factsPayload["operation_reason_code"]?.jsonPrimitive?.content)
        assertEquals(1, factsPayload["observed_nodes"]?.jsonPrimitive?.int)
        assertEquals(false, factsPayload["action_attempted"]?.jsonPrimitive?.boolean)
        assertEquals(false, factsPayload["outcome_unknown"]?.jsonPrimitive?.boolean)
        val serialized = factsPayload.toString()
        assertFalse(serialized.contains("private_token"))
        assertFalse(serialized.contains("private.invalid"))
        assertFalse(serialized.contains("secret-draft"))
        assertFalse(serialized.contains("252,701"))
    }
}
