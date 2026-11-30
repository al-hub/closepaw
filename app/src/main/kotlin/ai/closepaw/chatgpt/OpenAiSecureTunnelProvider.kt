package ai.closepaw.chatgpt

import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.URL
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal class OpenAiSecureTunnelProvider(
    private val binaryResolver: OpenAiTunnelBinaryResolver,
    private val configProvider: () -> SecureMcpTunnelConfig?,
    private val mcpPath: String = McpHttpServer.DEFAULT_MCP_PATH,
    private val readyProbe: (String) -> Boolean = ::probeReady,
    private val controlPlaneProxy: AndroidControlPlaneConnectProxy = AndroidControlPlaneConnectProxy(),
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val exclusiveHandoff: Boolean = false,
    private val healthPort: Int = McpLocalRouting.RELEASE_HEALTH_PORT,
) : TunnelProvider {
    private val healthListenAddr = "127.0.0.1:$healthPort"
    private val readyUrl = "http://$healthListenAddr/readyz"
    private val processRef = AtomicReference<Process?>(null)
    private val _status = MutableStateFlow<TunnelStatus>(TunnelStatus.Stopped)
    override val status: StateFlow<TunnelStatus> = _status.asStateFlow()
    private var logJob: Job? = null
    private var readyJob: Job? = null
    private var waitingForExit = false

    @Synchronized
    override fun start(localPort: Int) {
        if (waitingForExit || processRef.get() != null) return

        val binary = binaryResolver.resolve()
        if (binary == null) {
            _status.value = TunnelStatus.Failed("secure_tunnel_runtime_unavailable")
            return
        }
        val config = configProvider()
        if (config == null) {
            _status.value = TunnelStatus.Failed("secure_tunnel_not_configured")
            return
        }

        SecureTunnelRuntimeLogBuffer.clear()
        _status.value = TunnelStatus.Starting
        val controlPlaneProxyUrl = try {
            controlPlaneProxy.start()
        } catch (error: Exception) {
            _status.value = TunnelStatus.Failed("control_plane_proxy_start_failed:${error.javaClass.simpleName}")
            return
        }
        // The proxy already owns its listener. Refuse a stale readiness port
        // before launching a candidate that could otherwise read the old runtime's ready response.
        if (exclusiveHandoff && !readyPortAvailable()) {
            controlPlaneProxy.stop()
            _status.value = TunnelStatus.Failed("secure_tunnel_ready_port_in_use")
            return
        }
        val process = try {
            ProcessBuilder(
                binary.absolutePath,
                "run",
                "--health.listen-addr", healthListenAddr,
                "--log.level=info",
                "--log.format=struct-text",
            ).apply {
                redirectErrorStream(true)
                environment()["CONTROL_PLANE_API_KEY"] = config.runtimeApiKey
                environment()["CONTROL_PLANE_TUNNEL_ID"] = config.tunnelId
                environment()["CONTROL_PLANE_HTTP_PROXY"] = controlPlaneProxyUrl
                environment()["MCP_SERVER_URL"] = "http://127.0.0.1:$localPort$mcpPath"
            }.start()
        } catch (error: Exception) {
            controlPlaneProxy.stop()
            _status.value = TunnelStatus.Failed(
                "secure_tunnel_start_failed:${error.javaClass.simpleName}"
            )
            return
        }
        processRef.set(process)

        logJob = scope.launch {
            try {
                process.inputStream.bufferedReader().useLines { lines ->
                    lines.forEach { line ->
                        SecureTunnelRuntimeLogBuffer.append(line)
                    }
                }
                val exitCode = process.waitFor()
                if (processRef.compareAndSet(process, null) && _status.value !is TunnelStatus.Stopped) {
                    _status.value = TunnelStatus.Failed("secure_tunnel_exited:$exitCode")
                }
            } catch (error: Exception) {
                if (ownsFailedProcess(process) && _status.value !is TunnelStatus.Stopped) {
                    _status.value = TunnelStatus.Failed(
                        "secure_tunnel_io_failed:${error.javaClass.simpleName}"
                    )
                }
            }
        }

        readyJob = scope.launch {
            repeat(READY_ATTEMPTS) {
                if (processRef.get() !== process || !process.isAlive) return@launch
                if (readyProbe(readyUrl)) {
                    if (processRef.get() === process && process.isAlive) {
                        _status.value = TunnelStatus.Connected(tunnelId = config.tunnelId)
                    }
                    return@launch
                }
                delay(READY_POLL_MS)
            }
            if (processRef.get() === process && process.isAlive && _status.value is TunnelStatus.Starting) {
                _status.value = TunnelStatus.Failed("secure_tunnel_not_ready")
            }
        }
    }

    private fun ownsFailedProcess(process: Process): Boolean =
        if (exclusiveHandoff) processRef.get() === process else processRef.compareAndSet(process, null)

    @Synchronized
    override fun stop() {
        _status.value = TunnelStatus.Stopped
        readyJob?.cancel()
        readyJob = null
        logJob?.cancel()
        logJob = null
        if (exclusiveHandoff) {
            stopAfterProcessExit()
            return
        }
        controlPlaneProxy.stop()
        processRef.getAndSet(null)?.let { process ->
            runCatching { process.destroy() }
            if (process.isAlive) runCatching { process.destroyForcibly() }
        }
    }

    private fun stopAfterProcessExit() {
        if (waitingForExit) return
        val process = processRef.get()
        if (process == null || !process.isAlive) {
            processRef.set(null)
            controlPlaneProxy.stop()
            return
        }
        waitingForExit = true
        runCatching { process.destroy() }
        if (process.isAlive) runCatching { process.destroyForcibly() }
        // Keep the proxy bound until the child actually exits, even when the
        // service scope has been cancelled. No waiting on Android's main thread.
        Thread({
            if (runCatching { process.waitFor() }.isSuccess) {
                synchronized(this) {
                    processRef.compareAndSet(process, null)
                    controlPlaneProxy.stop()
                    waitingForExit = false
                }
            }
        }, "closepaw-debug-tunnel-stop").apply { isDaemon = true }.start()
    }

    private fun readyPortAvailable(): Boolean = runCatching {
        ServerSocket().use { socket ->
            socket.reuseAddress = true
            socket.bind(InetSocketAddress("127.0.0.1", healthPort))
        }
    }.isSuccess

    companion object {
        internal const val READY_URL = "http://127.0.0.1:${McpLocalRouting.RELEASE_HEALTH_PORT}/readyz"
        private const val READY_ATTEMPTS = 60
        private const val READY_POLL_MS = 500L

        private fun probeReady(url: String): Boolean = runCatching {
            val connection = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 500
                readTimeout = 500
                useCaches = false
            }
            try {
                connection.responseCode in 200..299
            } finally {
                connection.disconnect()
            }
        }.getOrDefault(false)
    }
}
