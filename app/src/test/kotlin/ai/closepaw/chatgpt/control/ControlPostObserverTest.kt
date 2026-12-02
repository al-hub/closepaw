package ai.closepaw.chatgpt.control

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ControlPostObserverTest {
    private val before = ControlFrame("example.app", 1, "before", emptyList())
    private fun input(action: String = "click") = buildJsonObject {
        put("action", action); put("package_name", "target.app")
    }

    @Test fun changedCompleteCaptureReturnsWithoutAnyDwell() = runTest {
        var waits = 0
        val expected = before.copy(fingerprint = "after")
        val observer = ControlPostObserver({ testScheduler.currentTime }, { 1L }, { _, _ -> waits++; false }, { expected })
        val observed = observer.observe(before, input(), 0)
        assertEquals(expected, observed.copy(postObserveDiagnostic = null))
        assertEquals(PostObserveDiagnostic(1, PostObserveStopReason.POSTCONDITION_OBSERVED, null, true), observed.postObserveDiagnostic)
        assertEquals(0, waits)
        assertEquals(0L, testScheduler.currentTime)
    }

    @Test fun verifiedHostedTargetDoesNotWaitOrRelaunch() = runTest {
        var waits = 0; var reads = 0
        val expected = before.copy(packageName = "host.app", fingerprint = "host",
            verifiedApplicationPackage = "target.app")
        val observer = ControlPostObserver({ testScheduler.currentTime }, { 1L }, { _, _ -> waits++; false }, { reads++; expected })
        val observed = observer.observe(before, input("open_app"), 0)
        assertEquals(expected, observed.copy(postObserveDiagnostic = null))
        assertEquals(PostObserveDiagnostic(1, PostObserveStopReason.POSTCONDITION_OBSERVED, null, false), observed.postObserveDiagnostic)
        assertEquals(1, reads); assertEquals(0, waits)
    }

    @Test fun launchWaitsForActualTargetEvenIfTheOldAppContentChanged() = runTest {
        var reads = 0
        val expected = before.copy(packageName = "target.app", fingerprint = "target")
        val observer = ControlPostObserver({ testScheduler.currentTime }, { 1L }, { _, _ -> true }, {
            reads++
            if (reads == 1) before.copy(fingerprint = "old-app-refreshed") else expected
        })
        val observed = observer.observe(before, input("open_app"), 0)
        assertEquals(expected, observed.copy(postObserveDiagnostic = null))
        assertEquals(PostObserveDiagnostic(2, PostObserveStopReason.POSTCONDITION_OBSERVED, null, false), observed.postObserveDiagnostic)
        assertEquals(2, reads)
    }

    @Test fun transientIncompleteTreeWaitsForEventThenRunsFreshSecurityScan() = runTest {
        var reads = 0
        val expected = before.copy(fingerprint = "after")
        val observer = ControlPostObserver({ testScheduler.currentTime }, { 1L }, { _, _ -> delay(7); true }, {
            reads++; if (reads == 1) before.copy(truncated = true) else expected
        })
        val observed = observer.observe(before, input(), 0)
        assertEquals(expected, observed.copy(postObserveDiagnostic = null))
        assertEquals(PostObserveDiagnostic(2, PostObserveStopReason.POSTCONDITION_OBSERVED, null, true), observed.postObserveDiagnostic)
        assertEquals(7L, testScheduler.currentTime)
        assertEquals(2, reads)
    }

    @Test fun protectedOrLockedCaptureStopsWithoutWaitingOrReadingAgain() = runTest {
        for (reason in listOf("device_locked", "secure_window", "authentication_boundary", "blocked_or_cautious_app", "secure_window_probe_failed")) {
            var reads = 0; var waits = 0
            val observer = ControlPostObserver({ testScheduler.currentTime }, { 1L }, { _, _ -> waits++; true }, {
                reads++; before.copy(reason = reason)
            })
            val observed = observer.observe(before, input(), 0)
            assertEquals(reason, observed.reason)
            assertEquals(PostObserveDiagnostic(1, PostObserveStopReason.POLICY_REFUSAL, null, false), observed.postObserveDiagnostic)
            assertEquals(1, reads); assertEquals(0, waits)
        }
    }

    @Test fun noEventReturnsBoundedUnchangedEvidenceWithoutReplayingTheAction() = runTest {
        var reads = 0
        val observer = ControlPostObserver({ testScheduler.currentTime }, { 0L }, { _, ms -> delay(ms); false }, { reads++; before })
        val observed = observer.observe(before, input(), 0)
        assertEquals(before, observed.copy(postObserveDiagnostic = null))
        assertEquals(PostObserveDiagnostic(1, PostObserveStopReason.UNCHANGED_NO_EVENT, null, true), observed.postObserveDiagnostic)
        assertEquals(250L, testScheduler.currentTime)
        assertEquals(1, reads)
    }

    @Test fun eventStormCannotCreateAnUnboundedCaptureLoop() = runTest {
        var reads = 0
        val observer = ControlPostObserver({ testScheduler.currentTime }, { reads.toLong() }, { _, _ -> true }, { reads++; before })
        val observed = observer.observe(before, input(), 0)
        assertEquals(before, observed.copy(postObserveDiagnostic = null))
        assertEquals(PostObserveDiagnostic(4, PostObserveStopReason.READ_LIMIT, null, true), observed.postObserveDiagnostic)
        assertEquals(4, reads)
    }

    @Test fun disappearingTransitionWithoutAnotherEventGetsOneBoundedFreshRead() = runTest {
        var reads = 0
        val expected = before.copy(fingerprint = "after")
        val observer = ControlPostObserver({ testScheduler.currentTime }, { 0L },
            { _, ms -> delay(ms); false }, {
                reads++; if (reads == 1) before.copy(reason = "secure_window_changed") else expected
            })
        val observed = observer.observe(before, input(), 0)
        assertEquals(expected, observed.copy(postObserveDiagnostic = null))
        assertEquals(PostObserveDiagnostic(2, PostObserveStopReason.POSTCONDITION_OBSERVED, null, true), observed.postObserveDiagnostic)
        assertEquals(2, reads); assertEquals(100L, testScheduler.currentTime)
    }

    // --- P1-4 R4 Adversarial / Diagnostic Contract Tests (4 cases) ---

    @Test fun p1_4_invalidWindowThenNormalPopupConfirmsInTwoReadsWithZeroReclick() = runBlocking {
        var now = 0L
        var performCalls = 0
        var postReads = 0
        val menuNode = ControlNode(
            id = 141, resourceId = "com.android.chrome:id/menu_button",
            sourcePackage = "com.android.chrome", sourceWindowId = 27853,
            clickable = true, enabled = true, bounds = "960 120 1060 220",
        )
        val initialFrame = ControlFrame(
            packageName = "com.android.chrome", windowId = 27853, fingerprint = "chrome-main",
            nodes = listOf(menuNode),
        )
        val popupSnapshot = ControlWindowSnapshot(
            foregroundWindowId = 27853,
            selectedWindowId = 27902,
            totalWindowCount = 2,
            records = listOf(
                ControlWindowRecord(
                    window = ControlWindow(
                        id = 27853, display = 0, layer = 1, application = true,
                        active = true, focused = true, packageName = "com.android.chrome", hasRoot = true,
                    ),
                    windowType = ControlWindowRecord.TYPE_APPLICATION,
                    bounds = ControlWindowRect(0, 0, 1080, 2400),
                ),
                ControlWindowRecord(
                    window = ControlWindow(
                        id = 27902, display = 0, layer = 2, application = true,
                        active = false, focused = false, packageName = "com.android.chrome", hasRoot = true,
                        parent = 27853,
                    ),
                    windowType = ControlWindowRecord.TYPE_APPLICATION,
                    bounds = ControlWindowRect(520, 120, 1060, 1400),
                ),
            ),
        )
        val popupFrame = ControlFrame(
            packageName = "com.android.chrome", windowId = 27902, foregroundWindowId = 27853,
            fingerprint = "chrome-popup",
            windowContext = popupSnapshot.windowContext(null),
            windowSnapshot = popupSnapshot,
            nodes = listOf(
                ControlNode(
                    id = 201, resourceId = "com.android.chrome:id/new_tab_menu_id",
                    text = "New tab", sourcePackage = "com.android.chrome", sourceWindowId = 27902,
                    clickable = true, enabled = true,
                ),
            ),
        )
        val session = ControlSession().apply { start() }
        val port = object : ControlPort {
            override fun session(): ControlSession = session
            override suspend fun capture(): ControlFrame = initialFrame
            override suspend fun perform(frame: ControlFrame, input: JsonObject, node: ControlNode?): ControlEffect {
                performCalls++
                return ControlEffect(attempted = true, acknowledged = true, reason = "ok")
            }
            override suspend fun captureAfter(frame: ControlFrame, input: JsonObject): ControlFrame =
                ControlPostObserver(
                    now = { now },
                    version = { 0L },
                    awaitChange = { _, ms -> now += ms; false },
                    capture = {
                        postReads++
                        if (postReads == 1) {
                            ControlFrame(
                                "", -1, "", emptyList(),
                                reason = "secure_window_changed",
                                secureWindowChangedSubreason = SecureWindowChangedSubreason.INVALID_WINDOW,
                            )
                        } else {
                            popupFrame
                        }
                    },
                ).observe(frame, input, 0L)
            override suspend fun apps(filter: String): JsonArray = JsonArray(emptyList())
        }
        val control = GenericControl(port, { true }, now = { now })
        val obs = control.observe()
        val obsId = obs.data["observation_id"]!!.jsonPrimitive.content
        val res = control.action(buildJsonObject {
            put("action", "click")
            put("session_id", session.id)
            put("observation_id", obsId)
            put("node_id", 141)
        })

        assertTrue(res.summary, res.success)
        assertEquals(1, performCalls) // zero re-click!
        assertEquals(2, postReads)
        assertEquals(false, res.data["outcome_unknown"]?.jsonPrimitive?.boolean)
        assertEquals(2, res.data["post_observe_reads"]?.jsonPrimitive?.int)
        assertEquals("postcondition_observed", res.data["post_observe_stop_reason"]?.jsonPrimitive?.content)
        assertEquals("invalid_window", res.data["secure_window_changed_subreason"]?.jsonPrimitive?.content)
        assertEquals(true, res.data["post_observe_owner_consistent"]?.jsonPrimitive?.boolean)
    }

    @Test fun p1_4_windowSignatureMismatchWithNoEventStopsAtTwoReadsAsUnknownWithZeroReclick() = runBlocking {
        var now = 0L
        var performCalls = 0
        var postReads = 0
        val menuNode = ControlNode(
            id = 141, resourceId = "com.android.chrome:id/menu_button",
            sourcePackage = "com.android.chrome", sourceWindowId = 27853,
            clickable = true, enabled = true, bounds = "960 120 1060 220",
        )
        val initialFrame = ControlFrame(
            packageName = "com.android.chrome", windowId = 27853, fingerprint = "chrome-main",
            nodes = listOf(menuNode),
        )
        val session = ControlSession().apply { start() }
        val port = object : ControlPort {
            override fun session(): ControlSession = session
            override suspend fun capture(): ControlFrame = initialFrame
            override suspend fun perform(frame: ControlFrame, input: JsonObject, node: ControlNode?): ControlEffect {
                performCalls++
                return ControlEffect(attempted = true, acknowledged = true, reason = "ok")
            }
            override suspend fun captureAfter(frame: ControlFrame, input: JsonObject): ControlFrame =
                ControlPostObserver(
                    now = { now },
                    version = { 0L },
                    awaitChange = { _, ms -> now += ms; false },
                    capture = {
                        postReads++
                        ControlFrame(
                            "", -1, "", emptyList(),
                            reason = "secure_window_changed",
                            secureWindowChangedSubreason = SecureWindowChangedSubreason.WINDOW_SIGNATURE_MISMATCH,
                        )
                    },
                ).observe(frame, input, 0L)
            override suspend fun apps(filter: String): JsonArray = JsonArray(emptyList())
        }
        val control = GenericControl(port, { true }, now = { now })
        val obsId = control.observe().data["observation_id"]!!.jsonPrimitive.content
        val res = control.action(buildJsonObject {
            put("action", "click")
            put("session_id", session.id)
            put("observation_id", obsId)
            put("node_id", 141)
        })

        assertFalse(res.success)
        assertEquals(1, performCalls) // zero re-click!
        assertEquals(2, postReads)
        assertEquals("post_observation_unavailable", res.data["reason_code"]?.jsonPrimitive?.content)
        assertEquals(true, res.data["action_attempted"]?.jsonPrimitive?.boolean)
        assertEquals(true, res.data["outcome_unknown"]?.jsonPrimitive?.boolean)
        assertEquals(2, res.data["post_observe_reads"]?.jsonPrimitive?.int)
        assertEquals("transient_retry_exhausted", res.data["post_observe_stop_reason"]?.jsonPrimitive?.content)
        assertEquals("window_signature_mismatch", res.data["secure_window_changed_subreason"]?.jsonPrimitive?.content)
        assertEquals(false, res.data["post_observe_owner_consistent"]?.jsonPrimitive?.boolean)
    }

    @Test fun p1_4_realSecureWindowAndAuthorityRevocationStopImmediatelyWithZeroExtraReadsOrReclick() = runBlocking {
        for (fatalReason in listOf("secure_window", "accessibility_permission_missing", "generic_control_disabled")) {
            var now = 0L
            var performCalls = 0
            var postReads = 0
            var waits = 0
            val menuNode = ControlNode(
                id = 141, resourceId = "com.android.chrome:id/menu_button",
                sourcePackage = "com.android.chrome", sourceWindowId = 27853,
                clickable = true, enabled = true,
            )
            val initialFrame = ControlFrame(
                packageName = "com.android.chrome", windowId = 27853, fingerprint = "chrome-main",
                nodes = listOf(menuNode),
            )
            val session = ControlSession().apply { start() }
            val port = object : ControlPort {
                override fun session(): ControlSession = session
                override suspend fun capture(): ControlFrame = initialFrame
                override suspend fun perform(frame: ControlFrame, input: JsonObject, node: ControlNode?): ControlEffect {
                    performCalls++
                    return ControlEffect(attempted = true, acknowledged = true, reason = "ok")
                }
                override suspend fun captureAfter(frame: ControlFrame, input: JsonObject): ControlFrame =
                    ControlPostObserver(
                        now = { now },
                        version = { 0L },
                        awaitChange = { _, ms -> waits++; now += ms; true },
                        capture = {
                            postReads++
                            ControlFrame("", -1, "", emptyList(), reason = fatalReason)
                        },
                    ).observe(frame, input, 0L)
                override suspend fun apps(filter: String): JsonArray = JsonArray(emptyList())
            }
            val control = GenericControl(port, { true }, now = { now })
            val obsId = control.observe().data["observation_id"]!!.jsonPrimitive.content
            val res = control.action(buildJsonObject {
                put("action", "click")
                put("session_id", session.id)
                put("observation_id", obsId)
                put("node_id", 141)
            })

            assertFalse(res.success)
            assertEquals(1, performCalls)
            assertEquals(1, postReads)
            assertEquals(0, waits)
            assertEquals(true, res.data["outcome_unknown"]?.jsonPrimitive?.boolean)
            assertEquals("post_observation_unavailable", res.data["reason_code"]?.jsonPrimitive?.content)
            assertEquals(1, res.data["post_observe_reads"]?.jsonPrimitive?.int)
            assertEquals("policy_refusal", res.data["post_observe_stop_reason"]?.jsonPrimitive?.content)
            assertNull(res.data["secure_window_changed_subreason"]?.jsonPrimitive?.contentOrNull)
            assertEquals(false, res.data["post_observe_owner_consistent"]?.jsonPrimitive?.boolean)
        }
    }

    @Test fun p1_4_postObserveDiagnosticExcludesUrlTextBoundsAndPrivateDraft() = runBlocking {
        var now = 0L
        val menuNode = ControlNode(
            id = 141, resourceId = "com.android.chrome:id/menu_button",
            text = "https://private.invalid/secret private_draft_123",
            bounds = "[252,701][1006,953]",
            sourcePackage = "com.android.chrome", sourceWindowId = 27853,
            clickable = true, enabled = true,
        )
        val initialFrame = ControlFrame(
            packageName = "com.android.chrome", windowId = 27853,
            fingerprint = "https://private.invalid/fp/private_draft_123",
            nodes = listOf(menuNode),
        )
        val session = ControlSession().apply { start() }
        val port = object : ControlPort {
            override fun session(): ControlSession = session
            override suspend fun capture(): ControlFrame = initialFrame
            override suspend fun perform(frame: ControlFrame, input: JsonObject, node: ControlNode?): ControlEffect =
                ControlEffect(attempted = true, acknowledged = true, reason = "ok")
            override suspend fun captureAfter(frame: ControlFrame, input: JsonObject): ControlFrame =
                ControlPostObserver(
                    now = { now },
                    version = { 0L },
                    awaitChange = { _, ms -> now += ms; false },
                    capture = {
                        ControlFrame(
                            "", -1, "", emptyList(),
                            reason = "secure_window_changed",
                            secureWindowChangedSubreason = SecureWindowChangedSubreason.WINDOW_SIGNATURE_MISMATCH,
                        )
                    },
                ).observe(frame, input, 0L)
            override suspend fun apps(filter: String): JsonArray = JsonArray(emptyList())
        }
        val control = GenericControl(port, { true }, now = { now })
        val obsId = control.observe().data["observation_id"]!!.jsonPrimitive.content
        val res = control.action(buildJsonObject {
            put("action", "click")
            put("session_id", session.id)
            put("observation_id", obsId)
            put("node_id", 141)
        })

        val serialized = res.data.toString()
        assertFalse(serialized.contains("private.invalid"))
        assertFalse(serialized.contains("private_draft_123"))
        assertFalse(serialized.contains("252,701"))
        assertFalse(serialized.contains("27853"))
        assertEquals("transient_retry_exhausted", res.data["post_observe_stop_reason"]?.jsonPrimitive?.content)
        assertEquals("window_signature_mismatch", res.data["secure_window_changed_subreason"]?.jsonPrimitive?.content)
    }

    @Test fun p1_4_authorityOrSessionEpochChangeDuringAwaitStopsBeforeExtraReadWithZeroReclick() = runBlocking {
        var now = 0L
        var performCalls = 0
        var postReads = 0
        val menuNode = ControlNode(
            id = 141, resourceId = "com.android.chrome:id/menu_button",
            sourcePackage = "com.android.chrome", sourceWindowId = 27853,
            clickable = true, enabled = true,
        )
        val initialFrame = ControlFrame(
            packageName = "com.android.chrome", windowId = 27853, fingerprint = "chrome-main",
            nodes = listOf(menuNode),
        )
        val session = ControlSession().apply { start() }
        val originalEpoch = session.epoch
        val port = object : ControlPort {
            override fun session(): ControlSession = session
            override suspend fun capture(): ControlFrame = initialFrame
            override suspend fun perform(frame: ControlFrame, input: JsonObject, node: ControlNode?): ControlEffect {
                performCalls++
                return ControlEffect(attempted = true, acknowledged = true, reason = "ok")
            }
            override suspend fun captureAfter(frame: ControlFrame, input: JsonObject): ControlFrame =
                ControlPostObserver(
                    now = { now },
                    version = { 0L },
                    awaitChange = { _, ms ->
                        now += ms
                        // Session paused/replaced during awaitChange -> epoch/state changed!
                        session.pause()
                        false
                    },
                    capture = {
                        postReads++
                        ControlFrame(
                            "", -1, "", emptyList(),
                            reason = "secure_window_changed",
                            secureWindowChangedSubreason = SecureWindowChangedSubreason.INVALID_WINDOW,
                        )
                    },
                    authorityActive = {
                        session.state == ControlSession.State.ACTIVE && session.epoch == originalEpoch
                    },
                ).observe(frame, input, 0L)
            override suspend fun apps(filter: String): JsonArray = JsonArray(emptyList())
        }
        val control = GenericControl(port, { true }, now = { now })
        val obsId = control.observe().data["observation_id"]!!.jsonPrimitive.content
        val res = control.action(buildJsonObject {
            put("action", "click")
            put("session_id", session.id)
            put("observation_id", obsId)
            put("node_id", 141)
        })

        assertFalse(res.success)
        assertEquals(1, performCalls) // 0 re-click
        assertEquals(1, postReads) // 0 additional read after authority/epoch loss!
        assertEquals(1, res.data["post_observe_reads"]?.jsonPrimitive?.int)
        assertEquals("policy_refusal", res.data["post_observe_stop_reason"]?.jsonPrimitive?.content)
        assertEquals(false, res.data["post_observe_owner_consistent"]?.jsonPrimitive?.boolean)
    }

    @Test fun p1_4_imageConsentRevocationDuringAwaitWithSameActiveSessionStopsBeforeExtraReadWithZeroReclick() = runBlocking {
        ai.closepaw.security.ImageRevocationAuthority.grantConsent()
        try {
            var now = 0L
            var performCalls = 0
            var postReads = 0
            val menuNode = ControlNode(
                id = 141, resourceId = "com.android.chrome:id/menu_button",
                sourcePackage = "com.android.chrome", sourceWindowId = 27853,
                clickable = true, enabled = true,
            )
            val initialFrame = ControlFrame(
                packageName = "com.android.chrome", windowId = 27853, fingerprint = "chrome-main",
                nodes = listOf(menuNode),
            )
            val session = ControlSession().apply { start() }
            var anchorEpoch = -1L
            var anchorImageConsent = -1L
            val port = object : ControlPort {
                override fun session(): ControlSession = session
                override suspend fun capture(): ControlFrame = initialFrame
                override suspend fun perform(frame: ControlFrame, input: JsonObject, node: ControlNode?): ControlEffect {
                    // Record pre-perform authority anchor (same as AndroidControlPort.perform)
                    anchorEpoch = session.epoch
                    anchorImageConsent = ai.closepaw.security.ImageRevocationAuthority.currentEpoch
                    performCalls++
                    return ControlEffect(attempted = true, acknowledged = true, reason = "ok")
                }
                override suspend fun captureAfter(frame: ControlFrame, input: JsonObject): ControlFrame =
                    ControlPostObserver(
                        now = { now },
                        version = { 0L },
                        awaitChange = { _, ms ->
                            now += ms
                            // Session stays ACTIVE with same epoch, ONLY image consent is revoked during wait!
                            ai.closepaw.security.ImageRevocationAuthority.revokeConsent()
                            false
                        },
                        capture = {
                            postReads++
                            ControlFrame(
                                "", -1, "", emptyList(),
                                reason = "secure_window_changed",
                                secureWindowChangedSubreason = SecureWindowChangedSubreason.INVALID_WINDOW,
                            )
                        },
                        authorityActive = {
                            session.state == ControlSession.State.ACTIVE &&
                                session.epoch == anchorEpoch &&
                                ai.closepaw.security.ImageRevocationAuthority.currentEpoch == anchorImageConsent
                        },
                    ).observe(frame, input, 0L)
                override suspend fun apps(filter: String): JsonArray = JsonArray(emptyList())
            }
            val control = GenericControl(port, { true }, now = { now })
            val obsId = control.observe().data["observation_id"]!!.jsonPrimitive.content
            val res = control.action(buildJsonObject {
                put("action", "click")
                put("session_id", session.id)
                put("observation_id", obsId)
                put("node_id", 141)
            })

            assertFalse(res.success)
            assertEquals(ControlSession.State.ACTIVE, session.state)
            assertEquals(anchorEpoch, session.epoch)
            assertEquals(1, performCalls) // 0 re-click
            assertEquals(1, postReads) // 0 extra capture after image consent revocation!
            assertEquals(1, res.data["post_observe_reads"]?.jsonPrimitive?.int)
            assertEquals("policy_refusal", res.data["post_observe_stop_reason"]?.jsonPrimitive?.content)
            assertEquals(false, res.data["post_observe_owner_consistent"]?.jsonPrimitive?.boolean)
        } finally {
            ai.closepaw.security.ImageRevocationAuthority.grantConsent()
        }
        Unit
    }

    @Test fun p2_1_samePackageDifferentTopLevelWindowReportsOwnerConsistentFalse() = runTest {
        val beforeChrome = ControlFrame("com.android.chrome", 27853, "before", emptyList(), foregroundWindowId = 27853)
        val otherTopLevelChrome = ControlFrame("com.android.chrome", 29999, "after-other-window", emptyList(), foregroundWindowId = 29999)
        val observer = ControlPostObserver({ testScheduler.currentTime }, { 1L }, { _, _ -> false }, { otherTopLevelChrome })
        val observed = observer.observe(beforeChrome, input(), 0L)
        assertEquals(PostObserveStopReason.POSTCONDITION_OBSERVED, observed.postObserveDiagnostic?.stopReason)
        assertEquals(false, observed.postObserveDiagnostic?.ownerConsistent)
    }

    @Test fun p2_1_sameForegroundWindowIdWithoutProvenChildOwnershipReportsOwnerConsistentFalse() = runTest {
        val beforeChrome = ControlFrame("com.android.chrome", 27853, "before", emptyList(), foregroundWindowId = 27853)

        // Case A: same foregroundWindowId, different selected windowId, missing windowSnapshot -> false
        val unprovenNoSnapshot = ControlFrame(
            packageName = "com.android.chrome", windowId = 27902, foregroundWindowId = 27853,
            fingerprint = "after-no-snapshot", nodes = emptyList(), windowSnapshot = null,
        )
        val obsNoSnap = ControlPostObserver({ testScheduler.currentTime }, { 1L }, { _, _ -> false }, { unprovenNoSnapshot })
            .observe(beforeChrome, input(), 0L)
        assertEquals(PostObserveStopReason.POSTCONDITION_OBSERVED, obsNoSnap.postObserveDiagnostic?.stopReason)
        assertEquals(false, obsNoSnap.postObserveDiagnostic?.ownerConsistent)

        // Case B: same foregroundWindowId, different selected windowId, snapshot has unlinked window (no parent/anchor) -> false
        val unlinkedSnapshot = ControlWindowSnapshot(
            foregroundWindowId = 27853,
            selectedWindowId = 27902,
            totalWindowCount = 2,
            records = listOf(
                ControlWindowRecord(
                    window = ControlWindow(
                        id = 27853, display = 0, layer = 1, application = true,
                        active = true, focused = true, packageName = "com.android.chrome", hasRoot = true,
                    ),
                    windowType = ControlWindowRecord.TYPE_APPLICATION,
                    bounds = ControlWindowRect(0, 0, 1080, 2400),
                ),
                ControlWindowRecord(
                    window = ControlWindow(
                        id = 27902, display = 0, layer = 2, application = true,
                        active = false, focused = false, packageName = "com.android.chrome", hasRoot = true,
                        parent = null, anchor = null,
                    ),
                    windowType = ControlWindowRecord.TYPE_APPLICATION,
                    bounds = ControlWindowRect(520, 120, 1060, 1400),
                ),
            ),
        )
        val unlinkedFrame = ControlFrame(
            packageName = "com.android.chrome", windowId = 27902, foregroundWindowId = 27853,
            fingerprint = "after-unlinked", nodes = emptyList(), windowSnapshot = unlinkedSnapshot,
        )
        val obsUnlinked = ControlPostObserver({ testScheduler.currentTime }, { 1L }, { _, _ -> false }, { unlinkedFrame })
            .observe(beforeChrome, input(), 0L)
        assertEquals(PostObserveStopReason.POSTCONDITION_OBSERVED, obsUnlinked.postObserveDiagnostic?.stopReason)
        assertEquals(false, obsUnlinked.postObserveDiagnostic?.ownerConsistent)

        // Case C (R4 P2 #2): valid parent-linked snapshot, BUT blank/empty windowContext -> MUST be false!
        val linkedSnapshot = ControlWindowSnapshot(
            foregroundWindowId = 27853,
            selectedWindowId = 27902,
            totalWindowCount = 2,
            records = listOf(
                ControlWindowRecord(
                    window = ControlWindow(
                        id = 27853, display = 0, layer = 1, application = true,
                        active = true, focused = true, packageName = "com.android.chrome", hasRoot = true,
                    ),
                    windowType = ControlWindowRecord.TYPE_APPLICATION,
                    bounds = ControlWindowRect(0, 0, 1080, 2400),
                ),
                ControlWindowRecord(
                    window = ControlWindow(
                        id = 27902, display = 0, layer = 2, application = true,
                        active = false, focused = false, packageName = "com.android.chrome", hasRoot = true,
                        parent = 27853,
                    ),
                    windowType = ControlWindowRecord.TYPE_APPLICATION,
                    bounds = ControlWindowRect(520, 120, 1060, 1400),
                ),
            ),
        )
        val blankContextFrame = ControlFrame(
            packageName = "com.android.chrome", windowId = 27902, foregroundWindowId = 27853,
            fingerprint = "after-blank-context", windowContext = "", nodes = emptyList(),
            windowSnapshot = linkedSnapshot,
        )
        val obsBlankCtx = ControlPostObserver({ testScheduler.currentTime }, { 1L }, { _, _ -> false }, { blankContextFrame })
            .observe(beforeChrome, input(), 0L)
        assertEquals(PostObserveStopReason.POSTCONDITION_OBSERVED, obsBlankCtx.postObserveDiagnostic?.stopReason)
        assertEquals(false, obsBlankCtx.postObserveDiagnostic?.ownerConsistent)

        // Case D: matching cryptographic windowContext + parent-linked snapshot -> true!
        val provenFrame = blankContextFrame.copy(windowContext = linkedSnapshot.windowContext(null))
        val obsProven = ControlPostObserver({ testScheduler.currentTime }, { 1L }, { _, _ -> false }, { provenFrame })
            .observe(beforeChrome, input(), 0L)
        assertEquals(PostObserveStopReason.POSTCONDITION_OBSERVED, obsProven.postObserveDiagnostic?.stopReason)
        assertEquals(true, obsProven.postObserveDiagnostic?.ownerConsistent)
    }

    // === R4 P1 #3: Authority/consent revoked BEFORE or DURING first capture() fails closed & discards frame ===
    @Test fun p1_4_authorityRevokedBeforeOrDuringFirstCaptureFailsClosedAndDiscardsFrame() = runBlocking {
        // Case A: Image consent already revoked BEFORE first capture() -> 0 capture() calls, reads == 0
        ai.closepaw.security.ImageRevocationAuthority.grantConsent()
        try {
            val anchorConsent = ai.closepaw.security.ImageRevocationAuthority.currentEpoch
            ai.closepaw.security.ImageRevocationAuthority.revokeConsent()
            var captureCalls = 0
            val observer = ControlPostObserver(
                now = { 0L },
                version = { 0L },
                awaitChange = { _, _ -> false },
                capture = {
                    captureCalls++
                    before.copy(fingerprint = "should-never-be-captured")
                },
                authorityActive = { ai.closepaw.security.ImageRevocationAuthority.currentEpoch == anchorConsent },
            )
            val observed = observer.observe(before, input(), 0L)
            assertEquals(0, captureCalls)
            assertEquals("control_authority_revoked", observed.reason)
            assertTrue(observed.nodes.isEmpty())
            assertEquals("", observed.fingerprint)
            assertNull(observed.visual)
            assertEquals(
                PostObserveDiagnostic(0, PostObserveStopReason.POLICY_REFUSAL, null, false),
                observed.postObserveDiagnostic,
            )
        } finally {
            ai.closepaw.security.ImageRevocationAuthority.grantConsent()
        }

        // Case B: Image consent revoked DURING first capture() -> reads == 1, valid captured frame is DISCARDED
        ai.closepaw.security.ImageRevocationAuthority.grantConsent()
        try {
            val anchorConsent = ai.closepaw.security.ImageRevocationAuthority.currentEpoch
            var captureCalls = 0
            val sensitivePostFrame = before.copy(
                fingerprint = "after-valid-frame",
                nodes = listOf(
                    ControlNode(
                        id = 99, text = "private_screen_content",
                        sourcePackage = "example.app", sourceWindowId = 1, clickable = true, enabled = true,
                    ),
                ),
            )
            val observer = ControlPostObserver(
                now = { 0L },
                version = { 0L },
                awaitChange = { _, _ -> false },
                capture = {
                    captureCalls++
                    // Consent revoked while capture() is executing!
                    ai.closepaw.security.ImageRevocationAuthority.revokeConsent()
                    sensitivePostFrame
                },
                authorityActive = { ai.closepaw.security.ImageRevocationAuthority.currentEpoch == anchorConsent },
            )
            val observed = observer.observe(before, input(), 0L)
            assertEquals(1, captureCalls)
            assertEquals("control_authority_revoked", observed.reason)
            assertTrue("captured nodes must be discarded on authority loss", observed.nodes.isEmpty())
            assertEquals("", observed.fingerprint)
            assertNull(observed.visual)
            assertEquals(
                PostObserveDiagnostic(1, PostObserveStopReason.POLICY_REFUSAL, null, false),
                observed.postObserveDiagnostic,
            )
        } finally {
            ai.closepaw.security.ImageRevocationAuthority.grantConsent()
        }
        Unit
    }

    // === R4 P1 #3: actionNative skips publish(post) & omits "observation" when image consent revoked right after captureAfter ===
    @Test fun p1_4_actionNativeSkipsPublishAndOmitsObservationWhenImageConsentRevokedRightAfterCaptureAfter() = runBlocking {
        // Case A: Consent revoked right as captureAfter returns a valid populated frame -> publish(post) skipped, no "observation"
        ai.closepaw.security.ImageRevocationAuthority.grantConsent()
        try {
            var now = 0L
            val menuNode = ControlNode(
                id = 141, resourceId = "com.android.chrome:id/menu_button",
                sourcePackage = "com.android.chrome", sourceWindowId = 27853,
                clickable = true, enabled = true,
            )
            val initialFrame = ControlFrame(
                packageName = "com.android.chrome", windowId = 27853, fingerprint = "chrome-main",
                nodes = listOf(menuNode),
            )
            val validPostFrame = ControlFrame(
                packageName = "com.android.chrome", windowId = 27853, fingerprint = "chrome-after",
                nodes = listOf(
                    ControlNode(
                        id = 202, text = "secret_after_capture_node",
                        sourcePackage = "com.android.chrome", sourceWindowId = 27853,
                        clickable = true, enabled = true,
                    ),
                ),
                postObserveDiagnostic = PostObserveDiagnostic(1, PostObserveStopReason.POSTCONDITION_OBSERVED, null, true),
            )
            val session = ControlSession().apply { start() }
            val port = object : ControlPort {
                override fun session(): ControlSession = session
                override suspend fun capture(): ControlFrame = initialFrame
                override suspend fun perform(frame: ControlFrame, input: JsonObject, node: ControlNode?): ControlEffect =
                    ControlEffect(attempted = true, acknowledged = true, reason = "ok")
                override suspend fun captureAfter(frame: ControlFrame, input: JsonObject): ControlFrame {
                    // Consent revoked immediately before captureAfter returns valid frame to actionNative!
                    ai.closepaw.security.ImageRevocationAuthority.revokeConsent()
                    return validPostFrame
                }
                override suspend fun apps(filter: String): JsonArray = JsonArray(emptyList())
            }
            val control = GenericControl(port, { true }, now = { now })
            val obsId = control.observe().data["observation_id"]!!.jsonPrimitive.content
            val res = control.action(buildJsonObject {
                put("action", "click")
                put("session_id", session.id)
                put("observation_id", obsId)
                put("node_id", 141)
            })
            assertFalse(res.success)
            assertEquals(true, res.data["outcome_unknown"]?.jsonPrimitive?.boolean)
            assertNull("observation must be omitted when image consent revoked before publish", res.data["observation"])
            assertFalse(res.data.toString().contains("secret_after_capture_node"))
            assertEquals("policy_refusal", res.data["post_observe_stop_reason"]?.jsonPrimitive?.content)
            assertEquals(false, res.data["post_observe_owner_consistent"]?.jsonPrimitive?.boolean)
        } finally {
            ai.closepaw.security.ImageRevocationAuthority.grantConsent()
        }

        // Case B: Consent revoked AFTER publish(post) during presentation/timing right before returning result ->
        // "observation" MUST still be omitted and result MUST be success=false!
        ai.closepaw.security.ImageRevocationAuthority.grantConsent()
        try {
            var now = 0L
            val menuNode = ControlNode(
                id = 141, resourceId = "com.android.chrome:id/menu_button",
                sourcePackage = "com.android.chrome", sourceWindowId = 27853,
                clickable = true, enabled = true,
            )
            val initialFrame = ControlFrame(
                packageName = "com.android.chrome", windowId = 27853, fingerprint = "chrome-main",
                nodes = listOf(menuNode),
            )
            val validPostFrame = ControlFrame(
                packageName = "com.android.chrome", windowId = 27853, fingerprint = "chrome-after-2",
                nodes = listOf(
                    ControlNode(
                        id = 203, text = "secret_during_presentation_node",
                        sourcePackage = "com.android.chrome", sourceWindowId = 27853,
                        clickable = true, enabled = true,
                    ),
                ),
                postObserveDiagnostic = PostObserveDiagnostic(1, PostObserveStopReason.POSTCONDITION_OBSERVED, null, true),
            )
            val session = ControlSession().apply { start() }
            val port = object : ControlPort {
                override fun session(): ControlSession = session
                override suspend fun capture(): ControlFrame = initialFrame
                override suspend fun perform(frame: ControlFrame, input: JsonObject, node: ControlNode?): ControlEffect =
                    ControlEffect(attempted = true, acknowledged = true, reason = "ok")
                override suspend fun captureAfter(frame: ControlFrame, input: JsonObject): ControlFrame = validPostFrame
                override suspend fun presentation(phase: ControlSession.VisualPhase, expectedEpoch: Long?) {
                    if (phase == ControlSession.VisualPhase.COMPLETED) {
                        // Consent revoked right before OperationResult construction!
                        ai.closepaw.security.ImageRevocationAuthority.revokeConsent()
                    }
                }
                override suspend fun apps(filter: String): JsonArray = JsonArray(emptyList())
            }
            val control = GenericControl(port, { true }, now = { now })
            val obsId = control.observe().data["observation_id"]!!.jsonPrimitive.content
            val res = control.action(buildJsonObject {
                put("action", "click")
                put("session_id", session.id)
                put("observation_id", obsId)
                put("node_id", 141)
            })
            assertFalse(res.success)
            assertEquals(true, res.data["outcome_unknown"]?.jsonPrimitive?.boolean)
            assertNull("observation must be omitted when image consent revoked before result return", res.data["observation"])
            assertFalse(res.data.toString().contains("secret_during_presentation_node"))
            assertEquals("policy_refusal", res.data["post_observe_stop_reason"]?.jsonPrimitive?.content)
            assertEquals(false, res.data["post_observe_owner_consistent"]?.jsonPrimitive?.boolean)
        } finally {
            ai.closepaw.security.ImageRevocationAuthority.grantConsent()
        }

        // Case C (Copilot P1): Consent passes finalPostAuthorityCurrent (L2370), then revokes RIGHT BEFORE
        // serializing "observation" inside buildJsonObject (L2419) -> MUST omit "observation" and return
        // fail-closed OperationResult(success=false, summary="control_authority_revoked", reason_code="control_authority_revoked")!
        ai.closepaw.security.ImageRevocationAuthority.grantConsent()
        try {
            var now = 0L
            val menuNode = ControlNode(
                id = 141, resourceId = "com.android.chrome:id/menu_button",
                sourcePackage = "com.android.chrome", sourceWindowId = 27853,
                clickable = true, enabled = true,
            )
            val initialFrame = ControlFrame(
                packageName = "com.android.chrome", windowId = 27853, fingerprint = "chrome-main",
                nodes = listOf(menuNode),
            )
            val validPostFrame = ControlFrame(
                packageName = "com.android.chrome", windowId = 27853, fingerprint = "chrome-after-3",
                nodes = listOf(
                    ControlNode(
                        id = 204, text = "secret_before_serialize_node",
                        sourcePackage = "com.android.chrome", sourceWindowId = 27853,
                        clickable = true, enabled = true,
                    ),
                ),
                postObserveDiagnostic = PostObserveDiagnostic(1, PostObserveStopReason.POSTCONDITION_OBSERVED, null, true),
            )
            val session = ControlSession().apply { start() }
            var postCaptureChecks = 0
            var afterCaptureReturned = false
            val port = object : ControlPort {
                override fun session(): ControlSession = session
                override suspend fun capture(): ControlFrame = initialFrame
                override suspend fun perform(frame: ControlFrame, input: JsonObject, node: ControlNode?): ControlEffect =
                    ControlEffect(attempted = true, acknowledged = true, reason = "ok")
                override suspend fun captureAfter(frame: ControlFrame, input: JsonObject): ControlFrame {
                    afterCaptureReturned = true
                    return validPostFrame
                }
                override suspend fun apps(filter: String): JsonArray = JsonArray(emptyList())
            }
            val control = GenericControl(
                port = port,
                allowed = {
                    if (afterCaptureReturned) {
                        postCaptureChecks++
                        // Checks 1..4 (rawPost, publish gate, publish() internal allowed, L2370 finalPostAuthorityCurrent) pass;
                        // check 5 (L2419 right before putting "observation") sees consent revoked!
                        if (postCaptureChecks == 5) {
                            ai.closepaw.security.ImageRevocationAuthority.revokeConsent()
                        }
                    }
                    true
                },
                now = { now },
            )
            val obsId = control.observe().data["observation_id"]!!.jsonPrimitive.content
            val res = control.action(buildJsonObject {
                put("action", "click")
                put("session_id", session.id)
                put("observation_id", obsId)
                put("node_id", 141)
            })
            assertTrue("expected postAuthorityCurrent re-evaluation right before observation serialization", postCaptureChecks >= 5)
            assertFalse(res.success)
            assertEquals("control_authority_revoked", res.summary)
            assertEquals("control_authority_revoked", res.data["reason_code"]?.jsonPrimitive?.content)
            assertEquals(true, res.data["outcome_unknown"]?.jsonPrimitive?.boolean)
            assertNull("observation must be omitted when image consent revoked right before serialization", res.data["observation"])
            assertFalse(res.data.toString().contains("secret_before_serialize_node"))
            assertEquals("policy_refusal", res.data["post_observe_stop_reason"]?.jsonPrimitive?.content)
            assertEquals(false, res.data["post_observe_owner_consistent"]?.jsonPrimitive?.boolean)
        } finally {
            ai.closepaw.security.ImageRevocationAuthority.grantConsent()
        }
        Unit
    }
}
