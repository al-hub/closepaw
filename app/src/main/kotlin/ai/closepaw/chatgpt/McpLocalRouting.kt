package ai.closepaw.chatgpt

/**
 * An explicitly installed capture-candidate runs alongside the production app.
 * Its MCP server must never bind the production port. Secure tunnel startup is
 * separately authorized by the candidate UI.
 * The local-only candidate still uses McpExecutionSettings' random private path
 * and the normal Android consent / operation authorization checks.
 */
internal object McpLocalRouting {
    private const val CAPTURE_CANDIDATE_PACKAGE = "ai.closepaw.capturecandidate"
    private const val CAPTURE_CANDIDATE_PORT = 18428
    private const val CAPTURE_CANDIDATE_HEALTH_PORT = 18435
    const val RELEASE_HEALTH_PORT = 18425

    fun isCaptureCandidate(packageName: String): Boolean =
        packageName == CAPTURE_CANDIDATE_PACKAGE

    fun port(packageName: String): Int =
        if (isCaptureCandidate(packageName)) CAPTURE_CANDIDATE_PORT else McpHttpServer.DEFAULT_PORT

    fun secureTunnelHealthPort(captureCandidate: Boolean): Int =
        if (captureCandidate) CAPTURE_CANDIDATE_HEALTH_PORT else RELEASE_HEALTH_PORT
}
