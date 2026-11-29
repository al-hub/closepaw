package ai.closepaw.chatgpt

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal class ClosePawStatusTool(
    private val versionName: String,
    private val versionCode: Int,
    private val applicationId: String? = null,
    private val buildCommitSha: String? = null,
) {
    fun snapshot(): JsonObject = buildJsonObject {
        put("status", "succeeded")
        put("summary", "ClosePaw is reachable and responding.")
        put("app", "ClosePaw")
        put("version_name", versionName)
        put("version_code", versionCode)
        if (applicationId != null && McpLocalRouting.isCaptureCandidate(applicationId)) {
            put("application_id", applicationId)
            buildCommitSha?.takeIf(BUILD_COMMIT_SHA::matches)?.let { put("build_commit_sha", it) }
        }
        put("capability", "status")
        put("operation_contract_version", 1)
        put("operation_discovery_tool", "discover_operations")
        put("supported_read_apps", buildJsonArray {
            BrowserReadTarget.supported.forEach { target ->
                add(buildJsonObject {
                    put("id", target.id)
                    put("package_name", target.packageName)
                    put("display_name", target.displayName)
                })
            }
        })
    }
}

private val BUILD_COMMIT_SHA = Regex("[0-9a-f]{40}")
