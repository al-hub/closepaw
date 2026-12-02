package ai.closepaw.chatgpt.control

import ai.closepaw.chatgpt.operations.operationHash

internal enum class InitialProofRenewalDenialReason(val code: String) {
    UNKNOWN_OUTCOME_LOCKED("unknown_outcome_locked"),
    GOAL_CAP("goal_cap"),
    CHECKPOINT_CAP("checkpoint_cap"),
    LEDGER_CAPACITY_EXHAUSTED("ledger_capacity_exhausted"),
}

internal data class InitialProofRenewalClaim(
    val allowed: Boolean,
    val denialReason: InitialProofRenewalDenialReason? = null,
    val used: Int,
    val max: Int = InitialProofRenewalLedger.MAX_GOAL_INITIAL_PROOF_RENEWALS,
)

/**
 * Dedicated no-touch initial proof renewal ledger for `visual_key_sequence`.
 *
 * Strictly separated from runtime `SequenceRecoveryBudget` (3 attempts / 15s):
 * - Keyed solely by stable [GoalEditorKey] `(packageName, sourcePackage, stableEditor, className)`
 *   so new sessions, new epochs, new consent epochs, new `request_id`s, re-observe,
 *   `GenericControl.invalidate()`, or same-process reconnects NEVER reset the budget or UNKNOWN lock.
 * - Capped at [MAX_GOAL_INITIAL_PROOF_RENEWALS] (12) renewals per editor goal.
 * - Capped at 1 renewal claim per `(goalEditorKey, checkpointKey)` with ZERO refunds on failure.
 * - Locked permanently for the goal if a submitted key produces `outcome_unknown == true`
 *   or throws/cancels in flight.
 * - Never evicts existing claimed or UNKNOWN-locked entries at capacity; new goals fail closed.
 */
internal class InitialProofRenewalLedger(
    private val maxRenewals: Int = MAX_GOAL_INITIAL_PROOF_RENEWALS,
    private val maxTrackedGoals: Int = MAX_TRACKED_GOALS,
) {
    init {
        require(maxRenewals >= 0)
        require(maxTrackedGoals > 0)
    }

    /**
     * Stable editor-goal identity. Never includes volatile `sessionId`, `sessionEpoch`,
     * `consentEpoch`, `windowId`, `observation_id`, `visual_id`, `request_id`, or timestamps.
     */
    internal data class GoalEditorKey(
        val appPackage: String,
        val editorSourcePackage: String,
        val stableEditor: String,
        val editorClassName: String,
    )

    /**
     * Conservative identity for anonymous editors lacking both `nativeEditorId` and a unique
     * `resourceId`. Used strictly to persist UNKNOWN locks without resetting on re-observe
     * or new sessions, bounded to [maxTrackedGoals] entries with fail-closed overflow.
     */
    internal data class AnonymousEditorScope(
        val appPackage: String,
        val editorSourcePackage: String,
        val editorClassName: String,
    )

    /**
     * Content-hashed checkpoint identity. Raw editor text is never retained or emitted.
     * `confirmedKeyOrdinal` advances ONLY after independently verified key effects.
     */
    internal data class CheckpointKey(
        val confirmedKeyOrdinal: Int,
        val textLength: Int,
        val selectionStart: Int,
        val selectionEnd: Int,
        val textSha256: String,
    )

    private class GoalState {
        var used: Int = 0
        var confirmedKeyOrdinal: Int = 0
        var unknownLocked: Boolean = false
        val claimedCheckpoints: MutableSet<CheckpointKey> = LinkedHashSet()
    }

    private val lock = Any()
    private val goals = LinkedHashMap<GoalEditorKey, GoalState>()
    private var overflowUnknownLocked: Boolean = false
    private val anonymousUnknownLocked = LinkedHashSet<AnonymousEditorScope>()
    private var anonymousOverflowUnknownLocked: Boolean = false
    private val stableUnknownFallbackScopes = LinkedHashSet<AnonymousEditorScope>()
    private var stableFallbackOverflowUnknownLocked: Boolean = false
    private val unknownAliasKeys = LinkedHashSet<GoalEditorKey>()
    private var aliasOverflowUnknownLocked: Boolean = false

    internal fun trackedGoalCount(): Int = synchronized(lock) { goals.size }

    internal fun trackedAnonymousUnknownCount(): Int = synchronized(lock) { anonymousUnknownLocked.size }

    internal fun trackedStableFallbackUnknownCount(): Int = synchronized(lock) { stableUnknownFallbackScopes.size }

    internal fun trackedUnknownAliasCount(): Int = synchronized(lock) { unknownAliasKeys.size }

    fun usedFor(goal: GoalEditorKey): Int = synchronized(lock) {
        goals[goal]?.used ?: 0
    }

    private fun isScopeUnknownLockedLocked(
        goal: GoalEditorKey?,
        aliasGoal: GoalEditorKey?,
        anonymousScope: AnonymousEditorScope?,
    ): Boolean {
        if (overflowUnknownLocked || anonymousOverflowUnknownLocked || aliasOverflowUnknownLocked) return true
        if (anonymousScope != null && anonymousScope in anonymousUnknownLocked) return true
        return if (goal != null) {
            if (goals[goal]?.unknownLocked == true || goal in unknownAliasKeys) return true
            aliasGoal != null && (goals[aliasGoal]?.unknownLocked == true || aliasGoal in unknownAliasKeys)
        } else {
            stableFallbackOverflowUnknownLocked ||
                (anonymousScope != null && anonymousScope in stableUnknownFallbackScopes)
        }
    }

    /**
     * Bidirectional UNKNOWN lock check (all guarded by [lock]):
     * - Anonymous -> Stable transition: if [anonymousScope] is in [anonymousUnknownLocked]
     *   (or [anonymousOverflowUnknownLocked] is set), BOTH anonymous and newly-stable requests
     *   for the same `(appPackage, editorSourcePackage, editorClassName)` are refused.
     * - Stable -> Anonymous transition: if a stable goal went UNKNOWN, its [anonymousScope]
     *   is recorded in [stableUnknownFallbackScopes] (bounded to `<= maxTrackedGoals` with
     *   [stableFallbackOverflowUnknownLocked]) and checked ONLY for anonymous requests
     *   (`goal == null`), preventing bypass when a stable ID disappears without over-blocking
     *   distinct sibling editors that carry a different stable ID.
     * - Stable alias transition (`native:X` <-> `resource:Y`): [unknownAliasKeys] (`<= maxTrackedGoals`
     *   with [aliasOverflowUnknownLocked]) blocks BOTH `native:X + resource:Y -> resource:Y` AND
     *   `resource:Y -> native:X + resource:Y` without consuming 2 slots in [goals] for one editor.
     */
    fun isScopeUnknownLocked(
        goal: GoalEditorKey?,
        aliasGoal: GoalEditorKey? = null,
        anonymousScope: AnonymousEditorScope? = null,
    ): Boolean = synchronized(lock) {
        isScopeUnknownLockedLocked(goal, aliasGoal, anonymousScope)
    }

    fun isUnknownLocked(goal: GoalEditorKey): Boolean = isScopeUnknownLocked(goal, null, null)

    fun isAnonymousUnknownLocked(scope: AnonymousEditorScope): Boolean = isScopeUnknownLocked(null, null, scope)

    /**
     * Pre-submission capacity reservation for all sequences (including fresh-proof sequences
     * with zero renewals). Never expands [goals] beyond [maxTrackedGoals]; returns `false`
     * when capacity is exhausted or any UNKNOWN/overflow lock applies so the caller
     * fails closed with zero OS submissions.
     */
    fun reserveOrReject(
        goal: GoalEditorKey,
        aliasGoal: GoalEditorKey? = null,
        anonymousScope: AnonymousEditorScope? = null,
    ): Boolean = synchronized(lock) {
        if (isScopeUnknownLockedLocked(goal, aliasGoal, anonymousScope)) return false
        if (goals.containsKey(goal)) return true
        if (goals.size >= maxTrackedGoals) return false
        goals[goal] = GoalState()
        true
    }

    /**
     * Atomically checks unknown lock (including anonymous -> stable and native <-> resource alias
     * transitions), fail-closed capacity cap (never evicting existing claimed/locked entries),
     * goal cap (`maxRenewals`), and per-checkpoint cap (`1`).
     * Concurrent claims for the same `(goal, checkpoint)` admit at most one caller.
     * Claims are never refunded on subsequent capture or equivalence failure.
     */
    fun claim(
        goal: GoalEditorKey,
        editor: ControlNode,
        aliasGoal: GoalEditorKey? = null,
        anonymousScope: AnonymousEditorScope? = null,
    ): InitialProofRenewalClaim = synchronized(lock) {
        if (isScopeUnknownLockedLocked(goal, aliasGoal, anonymousScope)) {
            return InitialProofRenewalClaim(
                allowed = false,
                denialReason = InitialProofRenewalDenialReason.UNKNOWN_OUTCOME_LOCKED,
                used = goals[goal]?.used ?: 0,
                max = maxRenewals,
            )
        }
        val existing = goals[goal]
        if (existing == null && goals.size >= maxTrackedGoals) {
            return InitialProofRenewalClaim(
                allowed = false,
                denialReason = InitialProofRenewalDenialReason.LEDGER_CAPACITY_EXHAUSTED,
                used = 0,
                max = maxRenewals,
            )
        }
        val state = existing ?: GoalState().also { goals[goal] = it }
        if (state.unknownLocked) {
            return InitialProofRenewalClaim(
                allowed = false,
                denialReason = InitialProofRenewalDenialReason.UNKNOWN_OUTCOME_LOCKED,
                used = state.used,
                max = maxRenewals,
            )
        }
        if (state.used >= maxRenewals) {
            return InitialProofRenewalClaim(
                allowed = false,
                denialReason = InitialProofRenewalDenialReason.GOAL_CAP,
                used = state.used,
                max = maxRenewals,
            )
        }
        val cp = checkpointKey(state.confirmedKeyOrdinal, editor)
        if (!state.claimedCheckpoints.add(cp)) {
            return InitialProofRenewalClaim(
                allowed = false,
                denialReason = InitialProofRenewalDenialReason.CHECKPOINT_CAP,
                used = state.used,
                max = maxRenewals,
            )
        }
        state.used++
        InitialProofRenewalClaim(
            allowed = true,
            denialReason = null,
            used = state.used,
            max = maxRenewals,
        )
    }

    fun recordConfirmedProgress(goal: GoalEditorKey, confirmedKeysDelta: Int) {
        if (confirmedKeysDelta <= 0) return
        synchronized(lock) {
            val state = goals[goal] ?: run {
                if (goals.size >= maxTrackedGoals) return
                GoalState().also { goals[goal] = it }
            }
            if (!state.unknownLocked) {
                state.confirmedKeyOrdinal += confirmedKeysDelta
            }
        }
    }

    /**
     * Unified UNKNOWN lock recorder enforcing strict `<= maxTrackedGoals` (64) caps with
     * overflow fail-closed flags for stable, alias, and anonymous editor scopes:
     * - When [goal] != null: locks [goal] in [goals], records [aliasGoal] (if distinct) in
     *   [unknownAliasKeys] to block `native:X <-> resource:Y` alias bypasses without consuming
     *   a second slot in [goals], AND records [anonymousScope] in [stableUnknownFallbackScopes]
     *   to block stable -> anonymous bypasses.
     * - When [goal] == null: records [anonymousScope] in [anonymousUnknownLocked] (or flips
     *   [anonymousOverflowUnknownLocked] if unavailable/full) to block anonymous -> stable
     *   and anonymous -> anonymous bypasses.
     */
    fun markUnknown(
        goal: GoalEditorKey?,
        aliasGoal: GoalEditorKey? = null,
        anonymousScope: AnonymousEditorScope? = null,
    ) {
        synchronized(lock) {
            if (goal != null) {
                val existing = goals[goal]
                if (existing != null) {
                    existing.unknownLocked = true
                } else if (goals.size < maxTrackedGoals) {
                    goals[goal] = GoalState().apply { unknownLocked = true }
                } else {
                    overflowUnknownLocked = true
                }
                if (aliasGoal != null && aliasGoal != goal && aliasGoal !in unknownAliasKeys) {
                    if (unknownAliasKeys.size >= maxTrackedGoals) {
                        aliasOverflowUnknownLocked = true
                    } else {
                        unknownAliasKeys.add(aliasGoal)
                    }
                }
                if (anonymousScope != null && anonymousScope !in stableUnknownFallbackScopes) {
                    if (stableUnknownFallbackScopes.size >= maxTrackedGoals) {
                        stableFallbackOverflowUnknownLocked = true
                    } else {
                        stableUnknownFallbackScopes.add(anonymousScope)
                    }
                }
            } else if (anonymousScope != null) {
                if (anonymousScope !in anonymousUnknownLocked) {
                    if (anonymousUnknownLocked.size >= maxTrackedGoals) {
                        anonymousOverflowUnknownLocked = true
                    } else {
                        anonymousUnknownLocked.add(anonymousScope)
                    }
                }
            } else {
                anonymousOverflowUnknownLocked = true
            }
        }
    }

    fun markAnonymousUnknown(scope: AnonymousEditorScope) = markUnknown(null, null, scope)

    fun lockUnknown(goal: GoalEditorKey) = markUnknown(goal, null, null)

    companion object {
        const val MAX_GOAL_INITIAL_PROOF_RENEWALS = 12
        const val MAX_TRACKED_GOALS = 64

        fun resolveGoalEditorKey(frame: ControlFrame): GoalEditorKey? {
            if (frame.reason != null || frame.truncated || frame.navigationOnly) return null
            if (frame.packageName.isBlank()) return null
            val editor = frame.inputTarget ?: return null
            if (!editor.focused || !editor.editable || !editor.enabled || editor.password ||
                editor.sourcePackage != frame.packageName || editor.sourceWindowId != frame.windowId) {
                return null
            }
            val stableEditor = editor.nativeEditorId?.takeIf { it.isNotBlank() }?.let { "native:$it" }
                ?: editor.resourceId.takeIf { id ->
                    id.isNotEmpty() && frame.nodes.count {
                        it.resourceId == id && it.className == editor.className &&
                            it.sourceWindowId == editor.sourceWindowId && it.sourcePackage == editor.sourcePackage
                    } == 1
                }?.let { "resource:$it" }
                ?: return null
            return GoalEditorKey(
                appPackage = frame.packageName,
                editorSourcePackage = editor.sourcePackage,
                stableEditor = stableEditor,
                editorClassName = editor.className,
            )
        }

        /**
         * Resolves the secondary `resource:<resourceId>` alias key whenever the focused editor
         * carries BOTH a non-blank `nativeEditorId` AND a non-empty `resourceId` (regardless of
         * whether `resourceId` was unique at the moment of UNKNOWN), so `native:X + duplicate
         * resource:Y -> unique resource:Y` transitions are still blocked while sibling editors
         * with a different `resourceId` remain unaffected.
         */
        fun resolveGoalEditorAliasKey(frame: ControlFrame): GoalEditorKey? {
            if (frame.reason != null || frame.truncated || frame.navigationOnly) return null
            if (frame.packageName.isBlank()) return null
            val editor = frame.inputTarget ?: return null
            if (!editor.focused || !editor.editable || !editor.enabled || editor.password ||
                editor.sourcePackage != frame.packageName || editor.sourceWindowId != frame.windowId) {
                return null
            }
            if (editor.nativeEditorId.isNullOrBlank() || editor.resourceId.isEmpty()) return null
            return GoalEditorKey(
                appPackage = frame.packageName,
                editorSourcePackage = editor.sourcePackage,
                stableEditor = "resource:${editor.resourceId}",
                editorClassName = editor.className,
            )
        }

        fun resolveAnonymousEditorScope(frame: ControlFrame): AnonymousEditorScope? {
            if (frame.reason != null || frame.truncated || frame.navigationOnly) return null
            if (frame.packageName.isBlank()) return null
            val editor = frame.inputTarget ?: return null
            if (!editor.focused || !editor.editable || !editor.enabled || editor.password ||
                editor.sourcePackage != frame.packageName || editor.sourceWindowId != frame.windowId) {
                return null
            }
            return AnonymousEditorScope(
                appPackage = frame.packageName,
                editorSourcePackage = editor.sourcePackage,
                editorClassName = editor.className,
            )
        }

        fun checkpointKey(confirmedKeyOrdinal: Int, editor: ControlNode): CheckpointKey = CheckpointKey(
            confirmedKeyOrdinal = confirmedKeyOrdinal.coerceAtLeast(0),
            textLength = editor.text.length,
            selectionStart = editor.selectionStart,
            selectionEnd = editor.selectionEnd,
            textSha256 = operationHash(editor.text),
        )
    }
}
