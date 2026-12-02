package ai.closepaw.chatgpt.control

import ai.closepaw.chatgpt.operations.operationHash

internal enum class InitialProofRenewalDenialReason(val code: String) {
    UNKNOWN_OUTCOME_LOCKED("unknown_outcome_locked"),
    GOAL_CAP("goal_cap"),
    CHECKPOINT_CAP("checkpoint_cap"),
    LEDGER_CAPACITY_EXHAUSTED("ledger_capacity_exhausted"),
    EDITOR_IDENTITY_CONFLICT("editor_identity_conflict"),
}

internal data class InitialProofRenewalClaim(
    val allowed: Boolean,
    val denialReason: InitialProofRenewalDenialReason? = null,
    val used: Int,
    val max: Int = InitialProofRenewalLedger.MAX_GOAL_INITIAL_PROOF_RENEWALS,
    val handle: InitialProofRenewalLedger.GoalLedgerHandle? = null,
)

internal data class InitialProofRenewalReserve(
    val allowed: Boolean,
    val denialReason: InitialProofRenewalDenialReason? = null,
    val used: Int,
    val handle: InitialProofRenewalLedger.GoalLedgerHandle? = null,
)

/**
 * Dedicated no-touch initial proof renewal ledger for `visual_key_sequence`.
 *
 * Strictly separated from runtime `SequenceRecoveryBudget` (3 attempts / 15s):
 * - Canonical per-editor [GoalState] shared across `native:X` and unique `resource:Y` aliases
 *   when window continuity is proven, consuming only ONE tracked goal slot (`<= 64`, 0 eviction).
 * - Keyed solely by stable [GoalEditorKey] `(packageName, sourcePackage, stableEditor, className)`
 *   so new sessions, new epochs, new consent epochs, new `request_id`s, re-observe,
 *   `GenericControl.invalidate()`, or same-process reconnects NEVER reset budget or UNKNOWN locks.
 * - `windowId` is NEVER part of the map key; it is checked ONLY to gate new alias bindings.
 * - Duplicate `resourceId`s are isolated in [ambiguousResourceKeys] (`<= 64` + fail-closed overflow)
 *   so unrelated sibling editors never merge while bypasses of previously tracked states fail closed.
 * - Capped at [MAX_GOAL_INITIAL_PROOF_RENEWALS] (12) renewals per editor goal and 1 claim per
 *   `(goalState, checkpointKey)` with ZERO refunds on failure.
 * - Permanently locks on UNKNOWN or in-flight Throwable/CancellationException across stable,
 *   alias, duplicate-resource, and anonymous transitions.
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
     * Normalized editor identity extracted from one verified frame.
     * `windowId` is never hashed/keyed into maps and is used solely to validate window continuity
     * when establishing a brand-new `native:X <-> unique resource:Y` alias binding.
     */
    internal data class EditorIdentityDescriptor(
        val primaryKey: GoalEditorKey?,
        val uniqueAliasKey: GoalEditorKey?,
        val duplicateResourceKey: GoalEditorKey?,
        val anonymousScope: AnonymousEditorScope,
        val windowId: Int,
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

    internal class GoalState(
        var anchorWindowId: Int? = null,
    ) {
        var used: Int = 0
        var confirmedKeyOrdinal: Int = 0
        var unknownLocked: Boolean = false
        val claimedCheckpoints: MutableSet<CheckpointKey> = LinkedHashSet()
        var boundNativeKey: GoalEditorKey? = null
        var boundResourceKey: GoalEditorKey? = null
        var windowContinuityBroken: Boolean = false
    }

    /** Opaque handle pinned to the exact [GoalState] admitted at claim/reserve time. */
    internal class GoalLedgerHandle internal constructor(internal val state: GoalState)

    private data class StateResolution(
        val state: GoalState?,
        val denialReason: InitialProofRenewalDenialReason?,
        val used: Int = 0,
    )

    private val lock = Any()
    private val trackedStates = LinkedHashSet<GoalState>()
    private val keyToState = LinkedHashMap<GoalEditorKey, GoalState>()
    private var overflowUnknownLocked: Boolean = false

    private val ambiguousResourceKeys = LinkedHashSet<GoalEditorKey>()
    private var ambiguousResourceOverflow: Boolean = false

    private val anonymousUnknownLocked = LinkedHashSet<AnonymousEditorScope>()
    private var anonymousOverflowUnknownLocked: Boolean = false

    private val stableUnknownFallbackScopes = LinkedHashSet<AnonymousEditorScope>()
    private var stableFallbackOverflowUnknownLocked: Boolean = false

    private val unknownAliasKeys = LinkedHashSet<GoalEditorKey>()
    private var aliasOverflowUnknownLocked: Boolean = false

    internal fun trackedGoalCount(): Int = synchronized(lock) { trackedStates.size }

    internal fun trackedAnonymousUnknownCount(): Int = synchronized(lock) { anonymousUnknownLocked.size }

    internal fun trackedStableFallbackUnknownCount(): Int = synchronized(lock) { stableUnknownFallbackScopes.size }

    internal fun trackedUnknownAliasCount(): Int = synchronized(lock) { unknownAliasKeys.size }

    internal fun trackedAmbiguousResourceCount(): Int = synchronized(lock) { ambiguousResourceKeys.size }

    internal fun isResourceKeyAmbiguous(key: GoalEditorKey): Boolean = synchronized(lock) {
        ambiguousResourceOverflow || key in ambiguousResourceKeys
    }

    private fun isResourceKey(key: GoalEditorKey): Boolean = key.stableEditor.startsWith("resource:")

    private fun recordAmbiguousResourceLocked(key: GoalEditorKey) {
        if (key !in ambiguousResourceKeys) {
            if (ambiguousResourceKeys.size >= maxTrackedGoals) {
                ambiguousResourceOverflow = true
            } else {
                ambiguousResourceKeys.add(key)
            }
        }
    }

    private fun maxUsedLocked(descriptor: EditorIdentityDescriptor): Int {
        var best = 0
        descriptor.primaryKey?.let { k -> keyToState[k]?.used?.let { if (it > best) best = it } }
        descriptor.uniqueAliasKey?.let { k -> keyToState[k]?.used?.let { if (it > best) best = it } }
        descriptor.duplicateResourceKey?.let { k -> keyToState[k]?.used?.let { if (it > best) best = it } }
        return best
    }

    private fun isScopeUnknownLockedLocked(descriptor: EditorIdentityDescriptor): Boolean {
        if (overflowUnknownLocked || anonymousOverflowUnknownLocked || aliasOverflowUnknownLocked) return true
        if (descriptor.anonymousScope in anonymousUnknownLocked) return true
        val primary = descriptor.primaryKey
        val uniqueAlias = descriptor.uniqueAliasKey
        val dupRes = descriptor.duplicateResourceKey
        return if (primary != null) {
            if (keyToState[primary]?.unknownLocked == true || primary in unknownAliasKeys) return true
            if (uniqueAlias != null && (keyToState[uniqueAlias]?.unknownLocked == true || uniqueAlias in unknownAliasKeys)) return true
            dupRes != null && (keyToState[dupRes]?.unknownLocked == true || dupRes in unknownAliasKeys)
        } else {
            if (dupRes != null && (keyToState[dupRes]?.unknownLocked == true || dupRes in unknownAliasKeys)) return true
            stableFallbackOverflowUnknownLocked || descriptor.anonymousScope in stableUnknownFallbackScopes
        }
    }

    /**
     * Single canonical state resolution & alias-binding rule shared by BOTH [claim] and
     * [reserveOrReject] under [lock].
     */
    private fun resolveOrCreateStateLocked(descriptor: EditorIdentityDescriptor): StateResolution {
        // Step 1: Existing UNKNOWN locks always take highest precedence.
        if (isScopeUnknownLockedLocked(descriptor)) {
            return StateResolution(
                state = null,
                denialReason = InitialProofRenewalDenialReason.UNKNOWN_OUTCOME_LOCKED,
                used = maxUsedLocked(descriptor),
            )
        }

        // Step 2: Record duplicate resourceId ambiguity regardless of nativeEditorId presence.
        val dupKey = descriptor.duplicateResourceKey
        if (dupKey != null) {
            recordAmbiguousResourceLocked(dupKey)
        }
        val primaryKey = descriptor.primaryKey ?: return StateResolution(
            state = null,
            denialReason = InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT,
            used = maxUsedLocked(descriptor),
        )

        // Step 3: Prevent bypassing a previously tracked state via duplicate resourceId (R4 A1).
        if (dupKey != null) {
            val dupState = keyToState[dupKey]
            if (dupState != null) {
                if (dupState.unknownLocked) {
                    return StateResolution(null, InitialProofRenewalDenialReason.UNKNOWN_OUTCOME_LOCKED, dupState.used)
                }
                val primaryState = keyToState[primaryKey]
                if (dupState.boundNativeKey == primaryKey) {
                    if (primaryState != null && primaryState !== dupState) {
                        return StateResolution(
                            null,
                            InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT,
                            maxOf(primaryState.used, dupState.used),
                        )
                    }
                    if (dupState.anchorWindowId != null && dupState.anchorWindowId != descriptor.windowId) {
                        dupState.windowContinuityBroken = true
                    }
                    keyToState[primaryKey] = dupState
                    return StateResolution(dupState, null, dupState.used)
                }
                return StateResolution(
                    null,
                    InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT,
                    maxOf(primaryState?.used ?: 0, dupState.used),
                )
            }
        }

        // Step 4: Ambiguous resource ledger & overflow fail-closed (R4 A1).
        val uniqueAliasKey = descriptor.uniqueAliasKey
        if (ambiguousResourceOverflow) {
            if (isResourceKey(primaryKey)) {
                return StateResolution(null, InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT, maxUsedLocked(descriptor))
            }
            if (uniqueAliasKey != null) {
                val statePrimary = keyToState[primaryKey]
                    ?: return StateResolution(null, InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT, maxUsedLocked(descriptor))
                val stateAlias = keyToState[uniqueAliasKey]
                if (stateAlias != null && stateAlias !== statePrimary) {
                    return StateResolution(
                        null,
                        InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT,
                        maxOf(statePrimary.used, stateAlias.used),
                    )
                }
                if (statePrimary.boundResourceKey != null && statePrimary.boundResourceKey != uniqueAliasKey) {
                    return StateResolution(null, InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT, statePrimary.used)
                }
                if (statePrimary.anchorWindowId != null && statePrimary.anchorWindowId != descriptor.windowId) {
                    statePrimary.windowContinuityBroken = true
                }
                return StateResolution(statePrimary, null, statePrimary.used)
            }
        }

        if (primaryKey in ambiguousResourceKeys) {
            return StateResolution(null, InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT, maxUsedLocked(descriptor))
        }
        if (uniqueAliasKey != null && uniqueAliasKey in ambiguousResourceKeys) {
            val statePrimary = keyToState[primaryKey]
            val stateAlias = keyToState[uniqueAliasKey]
            if (stateAlias != null && stateAlias !== statePrimary) {
                return StateResolution(
                    null,
                    InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT,
                    maxOf(statePrimary?.used ?: 0, stateAlias.used),
                )
            }
            if (statePrimary == null) {
                return StateResolution(null, InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT, maxUsedLocked(descriptor))
            }
            if (statePrimary.boundResourceKey != null && statePrimary.boundResourceKey != uniqueAliasKey) {
                return StateResolution(null, InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT, statePrimary.used)
            }
            if (statePrimary.anchorWindowId != null && statePrimary.anchorWindowId != descriptor.windowId) {
                statePrimary.windowContinuityBroken = true
            }
            return StateResolution(statePrimary, null, statePrimary.used)
        }

        // Step 5: Normal key / unique alias resolution, conflict checks, and window continuity (R4 A2).
        val statePrimary = keyToState[primaryKey]
        val cleanUniqueAlias = uniqueAliasKey?.takeIf { it !in ambiguousResourceKeys && !ambiguousResourceOverflow }
        val stateAlias = cleanUniqueAlias?.let { keyToState[it] }

        // Conflict 1: Both keys already map to two distinct GoalStates -> never merge.
        if (statePrimary != null && stateAlias != null && statePrimary !== stateAlias) {
            return StateResolution(
                null,
                InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT,
                maxOf(statePrimary.used, stateAlias.used),
            )
        }
        // Conflict 2: Alias state is already bound to a different native key.
        if (stateAlias != null && stateAlias.boundNativeKey != null && stateAlias.boundNativeKey != primaryKey) {
            return StateResolution(null, InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT, stateAlias.used)
        }
        // Conflict 3: Primary state is already bound to a different resource key.
        if (statePrimary != null && statePrimary.boundResourceKey != null &&
            cleanUniqueAlias != null && statePrimary.boundResourceKey != cleanUniqueAlias) {
            return StateResolution(null, InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT, statePrimary.used)
        }

        val existingState = statePrimary ?: stateAlias
        if (existingState != null) {
            val bindingNewNativeToResource = statePrimary == null && stateAlias != null
            val bindingNewResourceToNative = statePrimary != null && cleanUniqueAlias != null && existingState.boundResourceKey == null
            if (bindingNewNativeToResource || bindingNewResourceToNative) {
                if (existingState.windowContinuityBroken ||
                    existingState.anchorWindowId == null ||
                    existingState.anchorWindowId != descriptor.windowId) {
                    return StateResolution(null, InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT, existingState.used)
                }
                // Persist confirmed alias binding immediately (R4 A3: survives subsequent cap denial).
                if (bindingNewNativeToResource) {
                    existingState.boundNativeKey = primaryKey
                    keyToState[primaryKey] = existingState
                }
                if (bindingNewResourceToNative) {
                    existingState.boundResourceKey = cleanUniqueAlias
                    keyToState[cleanUniqueAlias] = existingState
                }
            } else if (existingState.anchorWindowId != null && existingState.anchorWindowId != descriptor.windowId) {
                existingState.windowContinuityBroken = true
            }
            return StateResolution(existingState, null, existingState.used)
        }

        // Create a single new canonical GoalState (strict <= maxTrackedGoals, 0 eviction).
        if (trackedStates.size >= maxTrackedGoals) {
            return StateResolution(null, InitialProofRenewalDenialReason.LEDGER_CAPACITY_EXHAUSTED, 0)
        }
        val created = GoalState(anchorWindowId = descriptor.windowId)
        trackedStates.add(created)
        keyToState[primaryKey] = created
        if (isResourceKey(primaryKey)) {
            created.boundResourceKey = primaryKey
        } else {
            created.boundNativeKey = primaryKey
        }
        if (cleanUniqueAlias != null) {
            created.boundResourceKey = cleanUniqueAlias
            keyToState[cleanUniqueAlias] = created
        }
        return StateResolution(created, null, 0)
    }

    /** Records duplicate-resource ambiguity observed on an eligible frame without mutating goal slots. */
    fun recordObservedAmbiguity(descriptor: EditorIdentityDescriptor) {
        val dupKey = descriptor.duplicateResourceKey ?: return
        synchronized(lock) {
            recordAmbiguousResourceLocked(dupKey)
        }
    }

    /** Pure read-only lookup: never mutates maps, bindings, or window continuity flags. */
    fun usedFor(descriptor: EditorIdentityDescriptor): Int = synchronized(lock) {
        maxUsedLocked(descriptor)
    }

    fun usedFor(goal: GoalEditorKey): Int = synchronized(lock) {
        keyToState[goal]?.used ?: 0
    }

    fun isScopeUnknownLocked(descriptor: EditorIdentityDescriptor): Boolean = synchronized(lock) {
        isScopeUnknownLockedLocked(descriptor)
    }

    fun isScopeUnknownLocked(
        goal: GoalEditorKey?,
        aliasGoal: GoalEditorKey? = null,
        anonymousScope: AnonymousEditorScope? = null,
    ): Boolean = synchronized(lock) {
        val anon = anonymousScope ?: goal?.let {
            AnonymousEditorScope(it.appPackage, it.editorSourcePackage, it.editorClassName)
        } ?: return@synchronized (overflowUnknownLocked || anonymousOverflowUnknownLocked || aliasOverflowUnknownLocked)
        isScopeUnknownLockedLocked(
            EditorIdentityDescriptor(
                primaryKey = goal,
                uniqueAliasKey = aliasGoal,
                duplicateResourceKey = null,
                anonymousScope = anon,
                windowId = 0,
            ),
        )
    }

    fun isUnknownLocked(goal: GoalEditorKey): Boolean = isScopeUnknownLocked(goal, null, null)

    fun isAnonymousUnknownLocked(scope: AnonymousEditorScope): Boolean = isScopeUnknownLocked(null, null, scope)

    /**
     * Pre-submission capacity reservation for `reuse_key_map = true` sequences (including fresh-proof
     * sequences with zero renewals). Shares [resolveOrCreateStateLocked] with [claim] so conflict,
     * UNKNOWN, and capacity verdicts are 100% consistent.
     */
    fun reserveOrReject(descriptor: EditorIdentityDescriptor): InitialProofRenewalReserve = synchronized(lock) {
        val resolved = resolveOrCreateStateLocked(descriptor)
        val state = resolved.state ?: return InitialProofRenewalReserve(
            allowed = false,
            denialReason = resolved.denialReason,
            used = resolved.used,
            handle = null,
        )
        InitialProofRenewalReserve(
            allowed = true,
            denialReason = null,
            used = state.used,
            handle = GoalLedgerHandle(state),
        )
    }

    fun reserveOrReject(
        goal: GoalEditorKey,
        aliasGoal: GoalEditorKey? = null,
        anonymousScope: AnonymousEditorScope? = null,
    ): Boolean = reserveOrReject(
        EditorIdentityDescriptor(
            primaryKey = goal,
            uniqueAliasKey = aliasGoal,
            duplicateResourceKey = null,
            anonymousScope = anonymousScope ?: AnonymousEditorScope(goal.appPackage, goal.editorSourcePackage, goal.editorClassName),
            windowId = 0,
        ),
    ).allowed

    /**
     * Atomically resolves/binds canonical [GoalState], checks UNKNOWN lock, ambiguity/conflict,
     * capacity cap (`<= 64`, 0 eviction), goal cap (`maxRenewals`), and per-checkpoint cap (`1`).
     * Concurrent claims for the same editor (even across `native:X` and unique `resource:Y`)
     * admit at most one caller. Claims are never refunded on subsequent failure.
     */
    fun claim(descriptor: EditorIdentityDescriptor, editor: ControlNode): InitialProofRenewalClaim = synchronized(lock) {
        val resolved = resolveOrCreateStateLocked(descriptor)
        val state = resolved.state ?: return InitialProofRenewalClaim(
            allowed = false,
            denialReason = resolved.denialReason,
            used = resolved.used,
            max = maxRenewals,
            handle = null,
        )
        if (state.unknownLocked) {
            return InitialProofRenewalClaim(
                allowed = false,
                denialReason = InitialProofRenewalDenialReason.UNKNOWN_OUTCOME_LOCKED,
                used = state.used,
                max = maxRenewals,
                handle = null,
            )
        }
        if (state.used >= maxRenewals) {
            return InitialProofRenewalClaim(
                allowed = false,
                denialReason = InitialProofRenewalDenialReason.GOAL_CAP,
                used = state.used,
                max = maxRenewals,
                handle = null,
            )
        }
        val cp = checkpointKey(state.confirmedKeyOrdinal, editor)
        if (!state.claimedCheckpoints.add(cp)) {
            return InitialProofRenewalClaim(
                allowed = false,
                denialReason = InitialProofRenewalDenialReason.CHECKPOINT_CAP,
                used = state.used,
                max = maxRenewals,
                handle = null,
            )
        }
        state.used++
        InitialProofRenewalClaim(
            allowed = true,
            denialReason = null,
            used = state.used,
            max = maxRenewals,
            handle = GoalLedgerHandle(state),
        )
    }

    fun claim(
        goal: GoalEditorKey,
        editor: ControlNode,
        aliasGoal: GoalEditorKey? = null,
        anonymousScope: AnonymousEditorScope? = null,
    ): InitialProofRenewalClaim = claim(
        EditorIdentityDescriptor(
            primaryKey = goal,
            uniqueAliasKey = aliasGoal,
            duplicateResourceKey = null,
            anonymousScope = anonymousScope ?: AnonymousEditorScope(goal.appPackage, goal.editorSourcePackage, goal.editorClassName),
            windowId = 0,
        ),
        editor,
    )

    /** Advances checkpoint ordinal ONLY on the exact [GoalState] pinned by [handle] (R4 A3). */
    fun recordConfirmedProgress(handle: GoalLedgerHandle?, confirmedKeysDelta: Int) {
        if (handle == null || confirmedKeysDelta <= 0) return
        synchronized(lock) {
            if (!handle.state.unknownLocked) {
                handle.state.confirmedKeyOrdinal += confirmedKeysDelta
            }
        }
    }

    fun recordConfirmedProgress(goal: GoalEditorKey, confirmedKeysDelta: Int) {
        if (confirmedKeysDelta <= 0) return
        synchronized(lock) {
            val state = keyToState[goal] ?: return
            if (!state.unknownLocked) {
                state.confirmedKeyOrdinal += confirmedKeysDelta
            }
        }
    }

    private fun recordUnknownAliasLocked(aliasKey: GoalEditorKey) {
        if (aliasKey !in unknownAliasKeys) {
            if (unknownAliasKeys.size >= maxTrackedGoals) {
                aliasOverflowUnknownLocked = true
            } else {
                unknownAliasKeys.add(aliasKey)
            }
        }
    }

    /**
     * Unified UNKNOWN lock recorder enforcing strict `<= maxTrackedGoals` (64) caps with
     * overflow fail-closed flags across handle, primary, unique alias, duplicate resource,
     * and anonymous scopes.
     */
    fun markUnknown(
        descriptor: EditorIdentityDescriptor?,
        admittedHandle: GoalLedgerHandle? = null,
    ) {
        synchronized(lock) {
            admittedHandle?.state?.let { it.unknownLocked = true }
            if (descriptor == null) {
                if (admittedHandle == null) anonymousOverflowUnknownLocked = true
                return
            }
            val dupKey = descriptor.duplicateResourceKey
            if (dupKey != null) {
                recordAmbiguousResourceLocked(dupKey)
                keyToState[dupKey]?.unknownLocked = true
                recordUnknownAliasLocked(dupKey)
            }
            val primaryKey = descriptor.primaryKey
            if (primaryKey != null) {
                val existingPrimary = keyToState[primaryKey]
                if (existingPrimary != null) {
                    existingPrimary.unknownLocked = true
                } else if (admittedHandle != null) {
                    admittedHandle.state.unknownLocked = true
                    recordUnknownAliasLocked(primaryKey)
                } else if (trackedStates.size < maxTrackedGoals) {
                    val locked = GoalState(anchorWindowId = descriptor.windowId).apply {
                        unknownLocked = true
                        if (isResourceKey(primaryKey)) boundResourceKey = primaryKey else boundNativeKey = primaryKey
                    }
                    trackedStates.add(locked)
                    keyToState[primaryKey] = locked
                } else {
                    overflowUnknownLocked = true
                }
                val uniqueAlias = descriptor.uniqueAliasKey
                if (uniqueAlias != null) {
                    keyToState[uniqueAlias]?.unknownLocked = true
                    if (uniqueAlias != primaryKey) {
                        recordUnknownAliasLocked(uniqueAlias)
                    }
                }
                if (descriptor.anonymousScope !in stableUnknownFallbackScopes) {
                    if (stableUnknownFallbackScopes.size >= maxTrackedGoals) {
                        stableFallbackOverflowUnknownLocked = true
                    } else {
                        stableUnknownFallbackScopes.add(descriptor.anonymousScope)
                    }
                }
            } else {
                if (descriptor.anonymousScope !in anonymousUnknownLocked) {
                    if (anonymousUnknownLocked.size >= maxTrackedGoals) {
                        anonymousOverflowUnknownLocked = true
                    } else {
                        anonymousUnknownLocked.add(descriptor.anonymousScope)
                    }
                }
            }
        }
    }

    fun markUnknown(
        goal: GoalEditorKey?,
        aliasGoal: GoalEditorKey? = null,
        anonymousScope: AnonymousEditorScope? = null,
    ) {
        val anon = anonymousScope ?: goal?.let {
            AnonymousEditorScope(it.appPackage, it.editorSourcePackage, it.editorClassName)
        }
        val descriptor = anon?.let {
            EditorIdentityDescriptor(
                primaryKey = goal,
                uniqueAliasKey = aliasGoal,
                duplicateResourceKey = null,
                anonymousScope = it,
                windowId = 0,
            )
        }
        markUnknown(descriptor, admittedHandle = null)
    }

    fun markAnonymousUnknown(scope: AnonymousEditorScope) = markUnknown(
        EditorIdentityDescriptor(
            primaryKey = null,
            uniqueAliasKey = null,
            duplicateResourceKey = null,
            anonymousScope = scope,
            windowId = 0,
        ),
        admittedHandle = null,
    )

    fun lockUnknown(goal: GoalEditorKey) = markUnknown(goal, null, null)

    companion object {
        const val MAX_GOAL_INITIAL_PROOF_RENEWALS = 12
        const val MAX_TRACKED_GOALS = 64

        fun resolveEditorIdentity(frame: ControlFrame): EditorIdentityDescriptor? {
            if (frame.reason != null || frame.truncated || frame.navigationOnly) return null
            if (frame.packageName.isBlank()) return null
            val editor = frame.inputTarget ?: return null
            if (!editor.focused || !editor.editable || !editor.enabled || editor.password ||
                editor.sourcePackage != frame.packageName || editor.sourceWindowId != frame.windowId) {
                return null
            }
            val resourceCount = if (editor.resourceId.isNotEmpty()) {
                frame.nodes.count {
                    it.resourceId == editor.resourceId && it.className == editor.className &&
                        it.sourceWindowId == editor.sourceWindowId && it.sourcePackage == editor.sourcePackage
                }
            } else 0
            val uniqueResourceKey = if (editor.resourceId.isNotEmpty() && resourceCount == 1) {
                GoalEditorKey(
                    appPackage = frame.packageName,
                    editorSourcePackage = editor.sourcePackage,
                    stableEditor = "resource:${editor.resourceId}",
                    editorClassName = editor.className,
                )
            } else null
            val duplicateResourceKey = if (editor.resourceId.isNotEmpty() && resourceCount > 1) {
                GoalEditorKey(
                    appPackage = frame.packageName,
                    editorSourcePackage = editor.sourcePackage,
                    stableEditor = "resource:${editor.resourceId}",
                    editorClassName = editor.className,
                )
            } else null
            val nativeKey = editor.nativeEditorId?.takeIf { it.isNotBlank() }?.let {
                GoalEditorKey(
                    appPackage = frame.packageName,
                    editorSourcePackage = editor.sourcePackage,
                    stableEditor = "native:$it",
                    editorClassName = editor.className,
                )
            }
            val primaryKey = nativeKey ?: uniqueResourceKey
            val uniqueAliasKey = if (nativeKey != null) uniqueResourceKey else null
            return EditorIdentityDescriptor(
                primaryKey = primaryKey,
                uniqueAliasKey = uniqueAliasKey,
                duplicateResourceKey = duplicateResourceKey,
                anonymousScope = AnonymousEditorScope(
                    appPackage = frame.packageName,
                    editorSourcePackage = editor.sourcePackage,
                    editorClassName = editor.className,
                ),
                windowId = frame.windowId,
            )
        }

        fun resolveGoalEditorKey(frame: ControlFrame): GoalEditorKey? =
            resolveEditorIdentity(frame)?.primaryKey

        fun resolveGoalEditorAliasKey(frame: ControlFrame): GoalEditorKey? {
            val id = resolveEditorIdentity(frame) ?: return null
            return id.uniqueAliasKey ?: id.duplicateResourceKey
        }

        fun resolveAnonymousEditorScope(frame: ControlFrame): AnonymousEditorScope? =
            resolveEditorIdentity(frame)?.anonymousScope

        fun checkpointKey(confirmedKeyOrdinal: Int, editor: ControlNode): CheckpointKey = CheckpointKey(
            confirmedKeyOrdinal = confirmedKeyOrdinal.coerceAtLeast(0),
            textLength = editor.text.length,
            selectionStart = editor.selectionStart,
            selectionEnd = editor.selectionEnd,
            textSha256 = operationHash(editor.text),
        )
    }
}
