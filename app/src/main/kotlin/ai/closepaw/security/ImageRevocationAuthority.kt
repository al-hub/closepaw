package ai.closepaw.security

/**
 * Synchronous, process-local image consent authority. This complements OS consent; it
 * cannot obtain a projection or bypass Android permissions. Each grant/revoke advances
 * the epoch, including repeated revocations. Epochs are never reset or reused.
 *
 * Consumers must validate their captured epoch again before delivering image data.
 * This authority alone does not gate MCP responses or clear image caches.
 */
object ImageRevocationAuthority {
    private var epoch = 0L
    private var granted = false

    val currentEpoch: Long
        @Synchronized get() = epoch

    val isConsentGranted: Boolean
        @Synchronized get() = granted

    /** Call only after obtaining a real OS projection and consuming its consent token. */
    @Synchronized
    internal fun grantConsent(): Long = advanceEpoch(true)

    /** Prevent a late projection setup from overwriting a concurrent revocation. */
    @Synchronized
    internal fun grantConsentIfCurrent(expectedEpoch: Long): Boolean {
        if (epoch != expectedEpoch) return false
        advanceEpoch(true)
        return true
    }

    @Synchronized
    fun revokeConsent(): Long = advanceEpoch(false)

    @Synchronized
    fun isConsentStillValid(epoch: Long): Boolean = granted && this.epoch == epoch

    /**
     * Synchronous, non-suspending conditional commit linearized under this authority's monitor.
     * Preserves the existing epoch-only contract (does not require `granted == true` so
     * non-projection key-map fixtures with a stable epoch remain valid; OS/image disclosure gates
     * still enforce `isConsentStillValid`).
     *
     * Lock order invariant: callers may hold `ControlSession` monitor before entering, and [commit]
     * MUST perform only short, pure in-memory ledger updates (no I/O, OS calls, session calls/transitions,
     * external callbacks, or swallowing of cancellation/exceptions).
     *
     * Returns `null` when [epoch] != [expectedEpoch]; otherwise returns the result of [commit].
     */
    @Synchronized
    internal fun <T> commitIfEpochCurrent(expectedEpoch: Long, commit: () -> T): T? {
        if (epoch != expectedEpoch) return null
        return commit()
    }

    fun getCurrentEpochValue(): Long = currentEpoch

    // Called under this object's monitor. Exhaustion fails closed rather than wrapping.
    private fun advanceEpoch(consent: Boolean): Long {
        granted = false
        check(epoch < Long.MAX_VALUE) { "Image consent epoch exhausted" }
        epoch += 1
        granted = consent
        return epoch
    }
}
