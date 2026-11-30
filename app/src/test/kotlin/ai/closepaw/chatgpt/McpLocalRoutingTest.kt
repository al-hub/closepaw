package ai.closepaw.chatgpt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class McpLocalRoutingTest {
    @Test fun productionRetainsExistingPortAndTunnelBehavior() {
        assertEquals(18424, McpLocalRouting.port("ai.closepaw"))
        assertEquals(18425, McpLocalRouting.secureTunnelHealthPort(captureCandidate = false))
        assertFalse(McpLocalRouting.isCaptureCandidate("ai.closepaw"))
    }

    @Test fun candidateUsesDedicatedLocalAndSecureTunnelHealthPorts() {
        assertEquals(18428, McpLocalRouting.port("ai.closepaw.capturecandidate"))
        assertEquals(18435, McpLocalRouting.secureTunnelHealthPort(captureCandidate = true))
        assertTrue(McpLocalRouting.isCaptureCandidate("ai.closepaw.capturecandidate"))
    }

    @Test fun onlyTheExactCandidatePackageGetsDebugIsolation() {
        assertEquals(18424, McpLocalRouting.port("ai.closepaw.capturecandidate.extra"))
        assertFalse(McpLocalRouting.isCaptureCandidate("ai.closepaw.debug"))
    }
}
