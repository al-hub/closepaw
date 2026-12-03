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
 *   when editor continuity ([EditorIdentityDescriptor.continuityAnchor]) is proven, consuming
 *   only ONE tracked goal slot (`<= 64`, 0 eviction).
 * - Keyed solely by stable [GoalEditorKey] `(packageName, sourcePackage, stableEditor, className)`
 *   so new sessions, new epochs, new consent epochs, new `request_id`s, re-observe,
 *   `GenericControl.invalidate()`, or same-process reconnects NEVER reset budget or UNKNOWN locks.
 * - `continuityAnchor` hashes `(windowId, bounds, windowContext, configurationRevision)` without
 *   retaining raw values and is enforced consistently across all existing-state re-entries.
 * - Full key quarantine (`quarantinedKeys <= 64`, overflow fail-closed) with transitive unbound-key
 *   quarantine and full 2-state conflict quarantine prevents solo-key bypasses after any conflict.
 * - Duplicate `resourceId`s are isolated in [ambiguousResourceKeys] (`<= 64` + fail-closed overflow)
 *   so unrelated sibling editors never merge while bypasses of previously tracked states fail closed.
 * - Capped at [MAX_GOAL_INITIAL_PROOF_RENEWALS] (12) renewals per editor goal and 1 claim per
 *   `(goalState, checkpointKey)` with ZERO refunds on failure.
 * - Permanently locks on UNKNOWN or in-flight Throwable/CancellationException across stable,
 *   alias, duplicate-resource, and anonymous transitions, and simultaneously quarantines unbound
 *   keys arriving on an UNKNOWN-locked scope.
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
     * `continuityAnchor` is a one-way hash of `(windowId, editor.bounds, windowContext,
     * configurationRevision)` — never stored as a map key and never retaining raw coordinates/text.
     */
    internal data class EditorIdentityDescriptor(
        val primaryKey: GoalEditorKey?,
        val uniqueAliasKey: GoalEditorKey?,
        val duplicateResourceKey: GoalEditorKey?,
        val anonymousScope: AnonymousEditorScope,
        val windowId: Int,
        val continuityAnchor: String = computeContinuityAnchor(windowId, windowId, "", "", 0L),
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
        val anchorContinuity: String,
    ) {
        var used: Int = 0
        var confirmedKeyOrdinal: Int = 0
        var unknownLocked: Boolean = false
        val claimedCheckpoints: MutableSet<CheckpointKey> = LinkedHashSet()
        var boundNativeKey: GoalEditorKey? = null
        var boundResourceKey: GoalEditorKey? = null
        var continuityBroken: Boolean = false
        var quarantined: Boolean = false
    }

    /** Opaque handle pinned to the exact [GoalState] and [continuityAnchor] admitted at claim/reserve time. */
    internal class GoalLedgerHandle internal constructor(
        internal val state: GoalState,
        internal val continuityAnchor: String,
        internal val admittedDuplicateResourceKey: GoalEditorKey? = null,
    )

    private data class StateResolution(
        val state: GoalState?,
        val denialReason: InitialProofRenewalDenialReason?,
        val used: Int = 0,
    )

    private val lock = Any()
    private val trackedStates = LinkedHashSet<GoalState>()
    private val keyToState = LinkedHashMap<GoalEditorKey, GoalState>()
    private var overflowUnknownLocked: Boolean = false

    private val quarantinedKeys = LinkedHashSet<GoalEditorKey>()
    private var quarantineOverflow: Boolean = false

    private val ambiguousResourceKeys = LinkedHashSet<GoalEditorKey>()
    private var ambiguousResourceOverflow: Boolean = false

    private val anonymousUnknownLocked = LinkedHashSet<AnonymousEditorScope>()
    private var anonymousOverflowUnknownLocked: Boolean = false

    private val stableUnknownFallbackScopes = LinkedHashSet<AnonymousEditorScope>()
    private var stableFallbackOverflowUnknownLocked: Boolean = false

    private val unknownAliasKeys = LinkedHashSet<GoalEditorKey>()
    private var aliasOverflowUnknownLocked: Boolean = false

    internal fun trackedGoalCount(): Int = synchronized(lock) { trackedStates.size }

    internal fun trackedQuarantinedKeyCount(): Int = synchronized(lock) { quarantinedKeys.size }

    internal fun trackedAnonymousUnknownCount(): Int = synchronized(lock) { anonymousUnknownLocked.size }

    internal fun trackedStableFallbackUnknownCount(): Int = synchronized(lock) { stableUnknownFallbackScopes.size }

    internal fun trackedUnknownAliasCount(): Int = synchronized(lock) { unknownAliasKeys.size }

    internal fun trackedAmbiguousResourceCount(): Int = synchronized(lock) { ambiguousResourceKeys.size }

    internal fun isResourceKeyAmbiguous(key: GoalEditorKey): Boolean = synchronized(lock) {
        ambiguousResourceOverflow || key in ambiguousResourceKeys
    }

    internal fun isKeyQuarantined(key: GoalEditorKey): Boolean = synchronized(lock) {
        quarantineOverflow || key in quarantinedKeys || keyToState[key]?.quarantined == true
    }

    private fun isResourceKey(key: GoalEditorKey): Boolean = key.stableEditor.startsWith("resource:")

    private fun quarantineKeyLocked(key: GoalEditorKey) {
        if (key !in quarantinedKeys) {
            if (quarantinedKeys.size >= maxTrackedGoals) {
                quarantineOverflow = true
            } else {
                quarantinedKeys.add(key)
            }
        }
    }

    private fun quarantineUnboundKeysLocked(descriptor: EditorIdentityDescriptor) {
        descriptor.primaryKey?.takeIf { keyToState[it] == null }?.let { quarantineKeyLocked(it) }
        descriptor.uniqueAliasKey?.takeIf { keyToState[it] == null }?.let { quarantineKeyLocked(it) }
        descriptor.duplicateResourceKey?.let { quarantineKeyLocked(it) }
    }

    private fun quarantineStateLocked(state: GoalState) {
        state.quarantined = true
        state.boundNativeKey?.let { quarantineKeyLocked(it) }
        state.boundResourceKey?.let { quarantineKeyLocked(it) }
    }

    /**
     * Copilot P1: When any key/scope in [descriptor] hits an existing UNKNOWN lock,
     * simultaneously lock and quarantine EVERY bound state AND every unbound key carried
     * by [descriptor] so a conflicting partner key (e.g., `Y` in `X+Y` when `X` is UNKNOWN)
     * can never be reused solo afterward.
     */
    private fun quarantineAndLockAllOnUnknownLocked(descriptor: EditorIdentityDescriptor) {
        descriptor.duplicateResourceKey?.let { recordAmbiguousResourceLocked(it) }
        val keys = listOfNotNull(
            descriptor.primaryKey,
            descriptor.uniqueAliasKey,
            descriptor.duplicateResourceKey,
        )
        for (k in keys) {
            val existing = keyToState[k]
            if (existing != null) {
                existing.unknownLocked = true
                quarantineStateLocked(existing)
            } else {
                quarantineKeyLocked(k)
                recordUnknownAliasLocked(k)
            }
        }
    }

    private fun isKeyOrStateQuarantinedLocked(key: GoalEditorKey?): Boolean {
        if (key == null) return false
        return key in quarantinedKeys || keyToState[key]?.quarantined == true
    }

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
     * Single canonical state resolution, quarantine, continuity, and alias-binding rule shared by
     * [claim], [reserveOrReject], and [verifyAdmittedContinuation] under [lock].
     */
    private fun resolveOrCreateStateLocked(descriptor: EditorIdentityDescriptor): StateResolution {
        // Step 1: Existing UNKNOWN locks always take highest precedence, and simultaneously
        // lock + quarantine ALL bound states and unbound keys arriving on the locked scope.
        if (isScopeUnknownLockedLocked(descriptor)) {
            quarantineAndLockAllOnUnknownLocked(descriptor)
            return StateResolution(
                state = null,
                denialReason = InitialProofRenewalDenialReason.UNKNOWN_OUTCOME_LOCKED,
                used = maxUsedLocked(descriptor),
            )
        }

        // Step 2: Full 3-key quarantine & overflow check with transitive unbound-key quarantine.
        val anyQuarantined = quarantineOverflow ||
            isKeyOrStateQuarantinedLocked(descriptor.primaryKey) ||
            isKeyOrStateQuarantinedLocked(descriptor.uniqueAliasKey) ||
            isKeyOrStateQuarantinedLocked(descriptor.duplicateResourceKey)
        if (anyQuarantined) {
            descriptor.duplicateResourceKey?.let { recordAmbiguousResourceLocked(it) }
            quarantineUnboundKeysLocked(descriptor)
            return StateResolution(
                state = null,
                denialReason = InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT,
                used = maxUsedLocked(descriptor),
            )
        }

        // Step 3: Record duplicate resourceId ambiguity regardless of nativeEditorId presence.
        val dupKey = descriptor.duplicateResourceKey
        if (dupKey != null) {
            recordAmbiguousResourceLocked(dupKey)
        }
        val primaryKey = descriptor.primaryKey ?: run {
            quarantineUnboundKeysLocked(descriptor)
            return StateResolution(
                state = null,
                denialReason = InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT,
                used = maxUsedLocked(descriptor),
            )
        }

        // Step 4: Prevent bypassing a previously tracked state via duplicate resourceId (R4 A1).
        if (dupKey != null) {
            val dupState = keyToState[dupKey]
            if (dupState != null) {
                if (dupState.unknownLocked) {
                    quarantineAndLockAllOnUnknownLocked(descriptor)
                    return StateResolution(null, InitialProofRenewalDenialReason.UNKNOWN_OUTCOME_LOCKED, dupState.used)
                }
                val primaryState = keyToState[primaryKey]
                if (primaryState != null && primaryState !== dupState) {
                    quarantineStateLocked(primaryState)
                    quarantineStateLocked(dupState)
                    quarantineKeyLocked(primaryKey)
                    quarantineKeyLocked(dupKey)
                    return StateResolution(
                        null,
                        InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT,
                        maxOf(primaryState.used, dupState.used),
                    )
                }
                if (dupState.boundNativeKey == primaryKey) {
                    if (dupState.quarantined || dupState.continuityBroken ||
                        dupState.anchorContinuity != descriptor.continuityAnchor) {
                        dupState.continuityBroken = true
                        quarantineUnboundKeysLocked(descriptor)
                        return StateResolution(null, InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT, dupState.used)
                    }
                    keyToState[primaryKey] = dupState
                    return StateResolution(dupState, null, dupState.used)
                }
                quarantineUnboundKeysLocked(descriptor)
                return StateResolution(
                    null,
                    InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT,
                    maxOf(primaryState?.used ?: 0, dupState.used),
                )
            }
        }

        // Step 5: Ambiguous resource ledger & overflow fail-closed (R4 A1).
        val uniqueAliasKey = descriptor.uniqueAliasKey
        if (ambiguousResourceOverflow) {
            if (isResourceKey(primaryKey)) {
                quarantineUnboundKeysLocked(descriptor)
                return StateResolution(null, InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT, maxUsedLocked(descriptor))
            }
            if (uniqueAliasKey != null) {
                val statePrimary = keyToState[primaryKey]
                val stateAlias = keyToState[uniqueAliasKey]
                if (statePrimary != null && stateAlias != null && stateAlias !== statePrimary) {
                    quarantineStateLocked(statePrimary)
                    quarantineStateLocked(stateAlias)
                    quarantineKeyLocked(primaryKey)
                    quarantineKeyLocked(uniqueAliasKey)
                    return StateResolution(
                        null,
                        InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT,
                        maxOf(statePrimary.used, stateAlias.used),
                    )
                }
                if (statePrimary == null) {
                    quarantineUnboundKeysLocked(descriptor)
                    return StateResolution(null, InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT, maxUsedLocked(descriptor))
                }
                if (statePrimary.boundResourceKey != null && statePrimary.boundResourceKey != uniqueAliasKey) {
                    recordAmbiguousResourceLocked(uniqueAliasKey)
                    quarantineUnboundKeysLocked(descriptor)
                    return StateResolution(null, InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT, statePrimary.used)
                }
                if (statePrimary.quarantined || statePrimary.continuityBroken ||
                    statePrimary.anchorContinuity != descriptor.continuityAnchor) {
                    statePrimary.continuityBroken = true
                    quarantineUnboundKeysLocked(descriptor)
                    return StateResolution(null, InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT, statePrimary.used)
                }
                return StateResolution(statePrimary, null, statePrimary.used)
            }
        }

        if (primaryKey in ambiguousResourceKeys) {
            quarantineUnboundKeysLocked(descriptor)
            return StateResolution(null, InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT, maxUsedLocked(descriptor))
        }
        if (uniqueAliasKey != null && uniqueAliasKey in ambiguousResourceKeys) {
            val statePrimary = keyToState[primaryKey]
            val stateAlias = keyToState[uniqueAliasKey]
            if (statePrimary != null && stateAlias != null && stateAlias !== statePrimary) {
                quarantineStateLocked(statePrimary)
                quarantineStateLocked(stateAlias)
                quarantineKeyLocked(primaryKey)
                quarantineKeyLocked(uniqueAliasKey)
                return StateResolution(
                    null,
                    InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT,
                    maxOf(statePrimary.used, stateAlias.used),
                )
            }
            if (stateAlias != null && stateAlias !== statePrimary) {
                quarantineUnboundKeysLocked(descriptor)
                return StateResolution(null, InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT, stateAlias.used)
            }
            if (statePrimary == null) {
                quarantineUnboundKeysLocked(descriptor)
                return StateResolution(null, InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT, maxUsedLocked(descriptor))
            }
            if (statePrimary.boundResourceKey != null && statePrimary.boundResourceKey != uniqueAliasKey) {
                recordAmbiguousResourceLocked(uniqueAliasKey)
                quarantineUnboundKeysLocked(descriptor)
                return StateResolution(null, InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT, statePrimary.used)
            }
            if (statePrimary.quarantined || statePrimary.continuityBroken ||
                statePrimary.anchorContinuity != descriptor.continuityAnchor) {
                statePrimary.continuityBroken = true
                quarantineUnboundKeysLocked(descriptor)
                return StateResolution(null, InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT, statePrimary.used)
            }
            return StateResolution(statePrimary, null, statePrimary.used)
        }

        // Step 6: Normal key / unique alias resolution, conflict quarantine, and continuity check.
        val statePrimary = keyToState[primaryKey]
        val cleanUniqueAlias = uniqueAliasKey?.takeIf { it !in ambiguousResourceKeys && !ambiguousResourceOverflow }
        val stateAlias = cleanUniqueAlias?.let { keyToState[it] }

        // Conflict 1 (2-state conflict): Both keys already map to two distinct GoalStates ->
        // never merge; quarantine BOTH states and ALL bound keys.
        if (statePrimary != null && stateAlias != null && statePrimary !== stateAlias) {
            quarantineStateLocked(statePrimary)
            quarantineStateLocked(stateAlias)
            quarantineKeyLocked(primaryKey)
            quarantineKeyLocked(cleanUniqueAlias)
            return StateResolution(
                null,
                InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT,
                maxOf(statePrimary.used, stateAlias.used),
            )
        }
        // Conflict 2 (Single new-key conflict X1+Y -> X2+Y): Alias state already bound to different native key.
        // Quarantine unbound X2 only so healthy X1+Y remains intact.
        if (stateAlias != null && stateAlias.boundNativeKey != null && stateAlias.boundNativeKey != primaryKey) {
            quarantineUnboundKeysLocked(descriptor)
            return StateResolution(null, InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT, stateAlias.used)
        }
        // Conflict 3 (Single new-key conflict X+Y -> X+Z): Primary state already bound to different resource key.
        // Record Z ambiguous & quarantine unbound Z only so healthy X+Y remains intact.
        if (statePrimary != null && statePrimary.boundResourceKey != null &&
            cleanUniqueAlias != null && statePrimary.boundResourceKey != cleanUniqueAlias) {
            recordAmbiguousResourceLocked(cleanUniqueAlias)
            quarantineUnboundKeysLocked(descriptor)
            return StateResolution(null, InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT, statePrimary.used)
        }

        val existingState = statePrimary ?: stateAlias
        if (existingState != null) {
            if (existingState.quarantined) {
                quarantineUnboundKeysLocked(descriptor)
                return StateResolution(null, InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT, existingState.used)
            }
            // Enforce continuity anchor consistently across ALL existing-state re-entries (claim & reserveOrReject).
            if (existingState.continuityBroken || existingState.anchorContinuity != descriptor.continuityAnchor) {
                existingState.continuityBroken = true
                quarantineUnboundKeysLocked(descriptor)
                return StateResolution(null, InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT, existingState.used)
            }
            val bindingNewNativeToResource = statePrimary == null && stateAlias != null
            val bindingNewResourceToNative = statePrimary != null && cleanUniqueAlias != null && existingState.boundResourceKey == null
            // Persist confirmed alias binding immediately (R4 A3: survives subsequent cap denial).
            if (bindingNewNativeToResource) {
                existingState.boundNativeKey = primaryKey
                keyToState[primaryKey] = existingState
            }
            if (bindingNewResourceToNative) {
                existingState.boundResourceKey = cleanUniqueAlias
                keyToState[cleanUniqueAlias] = existingState
            }
            return StateResolution(existingState, null, existingState.used)
        }

        // Create a single new canonical GoalState (strict <= maxTrackedGoals, 0 eviction).
        if (trackedStates.size >= maxTrackedGoals) {
            return StateResolution(null, InitialProofRenewalDenialReason.LEDGER_CAPACITY_EXHAUSTED, 0)
        }
        val created = GoalState(anchorContinuity = descriptor.continuityAnchor)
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

    /** Pure read-only lookup: never mutates maps, bindings, quarantine, or continuity flags. */
    fun usedFor(descriptor: EditorIdentityDescriptor): Int = synchronized(lock) {
        maxUsedLocked(descriptor)
    }

    fun usedFor(goal: GoalEditorKey): Int = synchronized(lock) {
        keyToState[goal]?.used ?: 0
    }

    internal fun confirmedKeyOrdinalFor(goal: GoalEditorKey): Int = synchronized(lock) {
        keyToState[goal]?.confirmedKeyOrdinal ?: 0
    }

    internal fun <T> withLedgerLockForTesting(block: () -> T): T = synchronized(lock) {
        block()
    }

    internal fun confirmedKeyOrdinalForTesting(handle: GoalLedgerHandle): Int = synchronized(lock) {
        handle.state.confirmedKeyOrdinal
    }

    internal fun confirmedKeyOrdinalForTesting(goal: GoalEditorKey): Int = synchronized(lock) {
        keyToState[goal]?.confirmedKeyOrdinal ?: 0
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
     * Unified admission gate for pure-anonymous `reuse_key_map = true` fresh-proof requests
     * (`primaryKey == null && duplicateResourceKey == null`). Checks UNKNOWN lock and
     * quarantine/ambiguity overflow under [lock] while preserving `p1a_12` anonymous operation.
     */
    fun admitAnonymousFresh(descriptor: EditorIdentityDescriptor): InitialProofRenewalReserve = synchronized(lock) {
        if (isScopeUnknownLockedLocked(descriptor)) {
            quarantineAndLockAllOnUnknownLocked(descriptor)
            return InitialProofRenewalReserve(
                allowed = false,
                denialReason = InitialProofRenewalDenialReason.UNKNOWN_OUTCOME_LOCKED,
                used = maxUsedLocked(descriptor),
                handle = null,
            )
        }
        if (quarantineOverflow || ambiguousResourceOverflow ||
            descriptor.primaryKey != null || descriptor.duplicateResourceKey != null) {
            descriptor.duplicateResourceKey?.let { recordAmbiguousResourceLocked(it) }
            quarantineUnboundKeysLocked(descriptor)
            return InitialProofRenewalReserve(
                allowed = false,
                denialReason = InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT,
                used = maxUsedLocked(descriptor),
                handle = null,
            )
        }
        InitialProofRenewalReserve(
            allowed = true,
            denialReason = null,
            used = 0,
            handle = null,
        )
    }

    /**
     * Pre-submission capacity reservation for `reuse_key_map = true` sequences (including fresh-proof
     * sequences with zero renewals). Shares [resolveOrCreateStateLocked] with [claim] so conflict,
     * quarantine, continuity, UNKNOWN, and capacity verdicts are 100% consistent.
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
            handle = GoalLedgerHandle(state, descriptor.continuityAnchor, descriptor.duplicateResourceKey),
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
     * Atomically resolves/binds canonical [GoalState], checks UNKNOWN lock, quarantine, ambiguity,
     * continuity, capacity cap (`<= 64`, 0 eviction), goal cap (`maxRenewals`), and per-checkpoint cap (`1`).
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
            handle = GoalLedgerHandle(state, descriptor.continuityAnchor, descriptor.duplicateResourceKey),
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

    /**
     * Zero-allocation re-verification of every mid-sequence and post-read frame (`newer`,
     * mid-loop recovery/follow-up, per-key `confirmedFrame`, and final `finalFrame`) against
     * the admitted handle. NEVER creates a new [GoalState] for unregistered or foreign keys;
     * quarantines unbound/conflicting keys and fails closed on any identity, ambiguity,
     * quarantine, UNKNOWN, or structural continuity violation.
     */
    fun verifyAdmittedContinuation(
        handle: GoalLedgerHandle?,
        freshIdentity: EditorIdentityDescriptor?,
    ): InitialProofRenewalDenialReason? = synchronized(lock) {
        if (freshIdentity == null) {
            handle?.state?.let { it.continuityBroken = true }
            return InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT
        }
        if (isScopeUnknownLockedLocked(freshIdentity) || handle?.state?.unknownLocked == true) {
            quarantineAndLockAllOnUnknownLocked(freshIdentity)
            handle?.state?.let {
                it.unknownLocked = true
                quarantineStateLocked(it)
            }
            return InitialProofRenewalDenialReason.UNKNOWN_OUTCOME_LOCKED
        }
        val dupKey = freshIdentity.duplicateResourceKey
        if (dupKey != null) {
            val unchangedNativeDuplicateSibling = handle != null &&
                handle.admittedDuplicateResourceKey == dupKey &&
                freshIdentity.primaryKey != null &&
                freshIdentity.primaryKey == handle.state.boundNativeKey &&
                handle.state.boundResourceKey == null &&
                keyToState[dupKey] == null &&
                !quarantineOverflow &&
                dupKey !in quarantinedKeys &&
                !handle.state.quarantined &&
                !handle.state.continuityBroken &&
                handle.state.anchorContinuity == freshIdentity.continuityAnchor &&
                handle.continuityAnchor == handle.state.anchorContinuity
            if (!unchangedNativeDuplicateSibling) {
                recordAmbiguousResourceLocked(dupKey)
                quarantineUnboundKeysLocked(freshIdentity)
                handle?.state?.let { it.continuityBroken = true }
                return InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT
            }
        }
        if (quarantineOverflow || ambiguousResourceOverflow) {
            quarantineUnboundKeysLocked(freshIdentity)
            return InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT
        }
        if (handle == null) {
            if (freshIdentity.primaryKey != null || freshIdentity.uniqueAliasKey != null) {
                quarantineUnboundKeysLocked(freshIdentity)
                return InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT
            }
            return null
        }
        val state = handle.state
        if (state.quarantined || state.continuityBroken) {
            quarantineUnboundKeysLocked(freshIdentity)
            return InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT
        }
        if (state.anchorContinuity != freshIdentity.continuityAnchor || handle.continuityAnchor != state.anchorContinuity) {
            state.continuityBroken = true
            quarantineUnboundKeysLocked(freshIdentity)
            return InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT
        }
        val primary = freshIdentity.primaryKey ?: run {
            state.continuityBroken = true
            quarantineUnboundKeysLocked(freshIdentity)
            return InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT
        }
        val uniqueAlias = freshIdentity.uniqueAliasKey
        if (primary in quarantinedKeys || primary in ambiguousResourceKeys || keyToState[primary]?.quarantined == true ||
            (uniqueAlias != null && (uniqueAlias in quarantinedKeys || uniqueAlias in ambiguousResourceKeys ||
                keyToState[uniqueAlias]?.quarantined == true))) {
            quarantineUnboundKeysLocked(freshIdentity)
            return InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT
        }
        val statePrimary = keyToState[primary]
        val stateAlias = uniqueAlias?.let { keyToState[it] }
        // Zero-creation guarantee: unregistered/foreign keys (neither maps to admitted state)
        // NEVER allocate a new GoalState; quarantine all keys/foreign states and fail closed.
        if (statePrimary !== state && stateAlias !== state) {
            quarantineUnboundKeysLocked(freshIdentity)
            if (statePrimary != null) quarantineStateLocked(statePrimary)
            if (stateAlias != null) quarantineStateLocked(stateAlias)
            quarantineKeyLocked(primary)
            uniqueAlias?.let { quarantineKeyLocked(it) }
            state.continuityBroken = true
            return InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT
        }
        if ((statePrimary != null && statePrimary !== state) || (stateAlias != null && stateAlias !== state)) {
            quarantineStateLocked(state)
            if (statePrimary != null && statePrimary !== state) quarantineStateLocked(statePrimary)
            if (stateAlias != null && stateAlias !== state) quarantineStateLocked(stateAlias)
            quarantineKeyLocked(primary)
            uniqueAlias?.let { quarantineKeyLocked(it) }
            quarantineUnboundKeysLocked(freshIdentity)
            return InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT
        }
        if (isResourceKey(primary)) {
            if (state.boundResourceKey != null && state.boundResourceKey != primary) {
                recordAmbiguousResourceLocked(primary)
                quarantineUnboundKeysLocked(freshIdentity)
                return InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT
            }
        } else {
            if (state.boundNativeKey != null && state.boundNativeKey != primary) {
                quarantineUnboundKeysLocked(freshIdentity)
                return InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT
            }
        }
        if (uniqueAlias != null && state.boundResourceKey != null && state.boundResourceKey != uniqueAlias) {
            recordAmbiguousResourceLocked(uniqueAlias)
            quarantineUnboundKeysLocked(freshIdentity)
            return InitialProofRenewalDenialReason.EDITOR_IDENTITY_CONFLICT
        }
        // Admitted state & identical continuity verified: link any newly observed clean alias
        // onto the existing state without allocating any new GoalState.
        if (statePrimary == null && stateAlias === state && !isResourceKey(primary) && state.boundNativeKey == null) {
            state.boundNativeKey = primary
            keyToState[primary] = state
        }
        if (uniqueAlias != null && statePrimary === state && stateAlias == null && state.boundResourceKey == null) {
            state.boundResourceKey = uniqueAlias
            keyToState[uniqueAlias] = state
        }
        null
    }

    /**
     * Short, pure in-memory ordinal increment on the exact admitted [handle].
     * Returns `true` ONLY when `confirmedKeyOrdinal` actually advanced; returns `false` on ledger no-op.
     * Key-only progress recording and reverse-lock authorization callbacks are intentionally unsupported.
     */
    fun recordConfirmedProgress(handle: GoalLedgerHandle?, confirmedKeysDelta: Int): Boolean {
        if (handle == null || confirmedKeysDelta <= 0) return false
        return synchronized(lock) {
            val state = handle.state
            if (state.unknownLocked || state.quarantined || state.continuityBroken ||
                handle.continuityAnchor != state.anchorContinuity) {
                return@synchronized false
            }
            state.confirmedKeyOrdinal += confirmedKeysDelta
            true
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
     * Unified UNKNOWN lock & quarantine recorder enforcing strict `<= maxTrackedGoals` (64) caps
     * with overflow fail-closed flags across handle, primary, unique alias, duplicate resource,
     * and anonymous scopes.
     */
    fun markUnknown(
        descriptor: EditorIdentityDescriptor?,
        admittedHandle: GoalLedgerHandle? = null,
    ) {
        synchronized(lock) {
            admittedHandle?.state?.let {
                it.unknownLocked = true
                quarantineStateLocked(it)
            }
            if (descriptor == null) {
                if (admittedHandle == null) anonymousOverflowUnknownLocked = true
                return
            }
            val dupKey = descriptor.duplicateResourceKey
            if (dupKey != null) {
                recordAmbiguousResourceLocked(dupKey)
                keyToState[dupKey]?.let {
                    it.unknownLocked = true
                    quarantineStateLocked(it)
                }
                quarantineKeyLocked(dupKey)
                recordUnknownAliasLocked(dupKey)
            }
            val primaryKey = descriptor.primaryKey
            if (primaryKey != null) {
                val existingPrimary = keyToState[primaryKey]
                if (existingPrimary != null) {
                    existingPrimary.unknownLocked = true
                    quarantineStateLocked(existingPrimary)
                } else if (admittedHandle != null) {
                    admittedHandle.state.unknownLocked = true
                    quarantineStateLocked(admittedHandle.state)
                    quarantineKeyLocked(primaryKey)
                    recordUnknownAliasLocked(primaryKey)
                } else if (trackedStates.size < maxTrackedGoals) {
                    val locked = GoalState(anchorContinuity = descriptor.continuityAnchor).apply {
                        unknownLocked = true
                        if (isResourceKey(primaryKey)) boundResourceKey = primaryKey else boundNativeKey = primaryKey
                    }
                    trackedStates.add(locked)
                    keyToState[primaryKey] = locked
                    quarantineStateLocked(locked)
                } else {
                    overflowUnknownLocked = true
                    quarantineKeyLocked(primaryKey)
                }
                val uniqueAlias = descriptor.uniqueAliasKey
                if (uniqueAlias != null) {
                    keyToState[uniqueAlias]?.let {
                        it.unknownLocked = true
                        quarantineStateLocked(it)
                    }
                    quarantineKeyLocked(uniqueAlias)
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

        internal fun computeContinuityAnchor(
            windowId: Int,
            foregroundWindowId: Int,
            editorBounds: String,
            windowContext: String,
            configurationRevision: Long,
            editorParentId: Int = -1,
            parentSignature: String = "none",
            webEditorContainerId: Int = -1,
            webContainerSignature: String = "none",
            ancestorStructureHash: String = "",
        ): String {
            val parts = listOf(
                "editor_continuity",
                windowId.toString(),
                foregroundWindowId.toString(),
                editorBounds,
                windowContext,
                configurationRevision.toString(),
                editorParentId.toString(),
                parentSignature,
                webEditorContainerId.toString(),
                webContainerSignature,
                ancestorStructureHash,
            )
            return operationHash(parts.joinToString("|") { "${it.length}:$it" })
        }

        internal fun computeContinuityAnchor(frame: ControlFrame, editor: ControlNode): String {
            val parentNode = if (editor.parent >= 0) frame.nodes.firstOrNull { it.id == editor.parent } else null
            val parentSignature = if (parentNode != null) {
                listOf(
                    "present",
                    parentNode.className,
                    parentNode.resourceId,
                    parentNode.bounds,
                    parentNode.parent.toString(),
                    parentNode.webEditorContainer.toString(),
                ).joinToString("|") { "${it.length}:$it" }
            } else "none"
            val webNode = if (editor.webEditorContainer >= 0) frame.nodes.firstOrNull { it.id == editor.webEditorContainer } else null
            val webContainerSignature = if (webNode != null) {
                listOf(
                    "present",
                    webNode.className,
                    webNode.resourceId,
                    webNode.bounds,
                    webNode.parent.toString(),
                ).joinToString("|") { "${it.length}:$it" }
            } else "none"
            return computeContinuityAnchor(
                windowId = frame.windowId,
                foregroundWindowId = frame.foregroundWindowId,
                editorBounds = editor.bounds,
                windowContext = frame.windowContext,
                configurationRevision = frame.configurationRevision,
                editorParentId = editor.parent,
                parentSignature = parentSignature,
                webEditorContainerId = editor.webEditorContainer,
                webContainerSignature = webContainerSignature,
                ancestorStructureHash = editor.ancestorStructureHash,
            )
        }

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
                continuityAnchor = computeContinuityAnchor(frame, editor),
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
