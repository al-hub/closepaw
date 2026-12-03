package ai.closepaw.chatgpt.control

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive

internal enum class PostObserveStopReason(val code: String) {
    POSTCONDITION_OBSERVED("postcondition_observed"),
    UNCHANGED_NO_EVENT("unchanged_no_event"),
    TRANSIENT_RETRY_EXHAUSTED("transient_retry_exhausted"),
    POLICY_REFUSAL("policy_refusal"),
    DEADLINE("deadline"),
    READ_LIMIT("read_limit"),
}

internal enum class SecureWindowChangedSubreason(val code: String) {
    INVALID_WINDOW("invalid_window"),
    WINDOW_SIGNATURE_MISMATCH("window_signature_mismatch"),
}

internal data class PostObserveDiagnostic(
    val reads: Int,
    val stopReason: PostObserveStopReason,
    val secureWindowChangedSubreason: SecureWindowChangedSubreason? = null,
    val ownerConsistent: Boolean = false,
)

/** Events are wakeups, never evidence of success. Every result is a freshly guarded capture. */
internal class ControlPostObserver(
    private val now: () -> Long,
    private val version: () -> Long,
    private val awaitChange: suspend (Long, Long) -> Boolean,
    private val capture: suspend () -> ControlFrame,
    private val authorityActive: () -> Boolean = { true },
) {
    private fun isTransient(frame: ControlFrame): Boolean =
        frame.reason in TRANSIENT_REASONS || (frame.reason == null && frame.truncated)

    private fun isUnchanged(before: ControlFrame, post: ControlFrame): Boolean =
        post.reason == null && post.fingerprint == before.fingerprint &&
            post.packageName == before.packageName && post.windowId == before.windowId

    private fun isLaunchPending(input: JsonObject, post: ControlFrame): Boolean =
        input["action"]?.jsonPrimitive?.content == "open_app" &&
            post.reason == null && !post.matchesApplication(input["package_name"]?.jsonPrimitive?.content)

    private fun isOwnedChildWindowProven(post: ControlFrame): Boolean {
        val snapshot = post.windowSnapshot ?: return false
        if (snapshot.truncated) return false
        if (snapshot.totalWindowCount < 1 || snapshot.records.size != snapshot.totalWindowCount) return false
        if (snapshot.foregroundWindowId != post.foregroundWindowId || snapshot.selectedWindowId != post.windowId) return false
        if (post.windowContext.isBlank() || snapshot.windowContext(post.keyboard) != post.windowContext) return false
        val selection = ControlWindowPolicy.select(
            foreground = post.foregroundWindowId,
            pkg = post.packageName,
            windows = snapshot.records.map { it.window },
        )
        return selection.reason == null &&
            selection.foreground == post.foregroundWindowId &&
            selection.target == post.windowId &&
            post.foregroundWindowId in selection.members &&
            post.windowId in selection.members
    }

    private fun isOwnerConsistent(before: ControlFrame, post: ControlFrame): Boolean {
        if (before.reason != null || post.reason != null) return false
        if (before.truncated || post.truncated) return false
        if (before.packageName.isEmpty() || before.packageName != post.packageName) return false
        if (before.windowId < 0 || post.windowId < 0) return false
        if (before.windowId == post.windowId) return true
        return before.foregroundWindowId >= 0 &&
            before.foregroundWindowId == post.foregroundWindowId &&
            isOwnedChildWindowProven(post)
    }

    suspend fun observe(before: ControlFrame, input: JsonObject, since: Long): ControlFrame {
        val deadline = now() + 1600L
        var seen = since
        var lastSubreason: SecureWindowChangedSubreason? = null

        fun authorityRevokedFrame(
            readCount: Int,
            subreason: SecureWindowChangedSubreason?,
        ): ControlFrame = ControlFrame(
            packageName = "",
            windowId = -1,
            fingerprint = "",
            nodes = emptyList(),
            reason = "control_authority_revoked",
            visual = null,
            secureWindowChangedSubreason = subreason,
            postObserveDiagnostic = PostObserveDiagnostic(
                reads = readCount,
                stopReason = PostObserveStopReason.POLICY_REFUSAL,
                secureWindowChangedSubreason = subreason,
                ownerConsistent = false,
            ),
        )

        // Pre-capture authority gate: 0 capture() calls if session/epoch/consent was already revoked.
        if (!authorityActive()) return authorityRevokedFrame(readCount = 0, subreason = null)
        var post = capture()
        var reads = 1
        lastSubreason = post.secureWindowChangedSubreason
        // Post-capture authority gate: discard frame if authority/consent dropped during capture().
        if (!authorityActive()) return authorityRevokedFrame(readCount = reads, subreason = lastSubreason)

        fun finish(frame: ControlFrame, stopReason: PostObserveStopReason): ControlFrame =
            frame.copy(
                postObserveDiagnostic = PostObserveDiagnostic(
                    reads = reads,
                    stopReason = stopReason,
                    secureWindowChangedSubreason = lastSubreason ?: frame.secureWindowChangedSubreason,
                    ownerConsistent = isOwnerConsistent(before, frame),
                ),
            )

        while (reads < 4 && now() < deadline) {
            val transient = isTransient(post)
            val unchanged = isUnchanged(before, post)
            val launchPending = isLaunchPending(input, post)
            // Protected/locked/unavailable-policy states stop immediately, even if an event follows.
            if (post.reason != null && !transient) return finish(post, PostObserveStopReason.POLICY_REFUSAL)
            if (!transient && !unchanged && !launchPending) return finish(post, PostObserveStopReason.POSTCONDITION_OBSERVED)
            val remaining = (deadline - now()).coerceAtLeast(1)
            // A no-change acknowledgement must not add the entire transition deadline.
            val eventBudget = if (unchanged && !launchPending && !transient) minOf(remaining, 250L) else remaining
            val woke = awaitChange(seen, if (transient) minOf(eventBudget, 100L) else eventBudget)
            // Re-verify session/epoch/authority/consent immediately after waiting before publishing or re-reading.
            if (!authorityActive()) return authorityRevokedFrame(readCount = reads, subreason = lastSubreason)
            if (!woke && !(transient && reads == 1 && now() < deadline)) {
                val reason = when {
                    transient -> PostObserveStopReason.TRANSIENT_RETRY_EXHAUSTED
                    unchanged && !launchPending -> PostObserveStopReason.UNCHANGED_NO_EVENT
                    now() >= deadline -> PostObserveStopReason.DEADLINE
                    else -> PostObserveStopReason.UNCHANGED_NO_EVENT
                }
                return finish(post, reason)
            }
            seen = version()
            post = capture()
            reads++
            post.secureWindowChangedSubreason?.let { lastSubreason = it }
            // Re-verify immediately after capture() so a frame captured across revocation is never used.
            if (!authorityActive()) return authorityRevokedFrame(readCount = reads, subreason = lastSubreason)
        }
        val finalTransient = isTransient(post)
        val finalUnchanged = isUnchanged(before, post)
        val finalLaunchPending = isLaunchPending(input, post)
        val finalReason = when {
            post.reason != null && !finalTransient -> PostObserveStopReason.POLICY_REFUSAL
            !finalTransient && !finalUnchanged && !finalLaunchPending -> PostObserveStopReason.POSTCONDITION_OBSERVED
            reads >= 4 -> PostObserveStopReason.READ_LIMIT
            else -> PostObserveStopReason.DEADLINE
        }
        return finish(post, finalReason)
    }

    private companion object {
        val TRANSIENT_REASONS = setOf(
            "active_root_missing",
            "foreground_application_required",
            "secure_window_changed",
            "screen_changed",
            "owned_window_root_changed",
        )
    }
}
