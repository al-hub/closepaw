package ai.closepaw.chatgpt

import org.junit.Assert.*
import org.junit.Test

class ChatGptServiceStartTest {
    @Test fun debugTunnelRequiresAValidDifferentReleaseTunnelId() {
        val candidate = "tunnel_" + "1".repeat(32)
        val release = "tunnel_" + "2".repeat(32)

        assertTrue(ChatGptMcpService.hasDistinctCandidateTunnel(candidate, release))
        assertFalse(ChatGptMcpService.hasDistinctCandidateTunnel(candidate, " $candidate "))
        assertFalse(ChatGptMcpService.hasDistinctCandidateTunnel(candidate, "not_a_tunnel_id"))
        assertFalse(ChatGptMcpService.hasDistinctCandidateTunnel(candidate, null))
        assertFalse(ChatGptMcpService.hasDistinctCandidateTunnel(null, release))
    }
    @Test fun secureCandidateActionRequiresBothDebugBuildAndCandidatePackage() {
        assertTrue(ChatGptMcpService.allowsCandidateSecureStart(debugBuild = true, captureCandidate = true))
        assertFalse(ChatGptMcpService.allowsCandidateSecureStart(debugBuild = true, captureCandidate = false))
        assertFalse(ChatGptMcpService.allowsCandidateSecureStart(debugBuild = false, captureCandidate = true))
        assertFalse(ChatGptMcpService.allowsCandidateSecureStart(debugBuild = false, captureCandidate = false))
    }

    @Test fun successfulSubmissionRequestsServiceExactlyOnce() {
        var starts = 0
        assertTrue(ChatGptMcpService.requestConnectionStart("connect_start_blocked") { starts++ })
        assertEquals(1, starts)
    }

    @Test fun permissionRevokedAtStartReportsReasonWithoutCrashOrRetry() {
        var starts = 0
        assertFalse(ChatGptMcpService.requestConnectionStart("connect_start_blocked") {
            starts++
            throw SecurityException("private test detail must not enter status")
        })
        assertEquals(1, starts)
        assertEquals("connect_start_blocked:SecurityException", ChatGptMcpService.connectionState.value.error)
        assertFalse(ChatGptMcpService.connectionState.value.running)
    }

    @Test fun backgroundStartRefusalUsesSameBoundedReportingForRestore() {
        var starts = 0
        assertFalse(ChatGptMcpService.requestConnectionStart("auto_connect_blocked") {
            starts++
            throw IllegalStateException("background start refused")
        })
        assertEquals(1, starts)
        assertEquals("auto_connect_blocked:IllegalStateException", ChatGptMcpService.connectionState.value.error)
        assertFalse(ChatGptMcpService.connectionState.value.running)
    }
}
