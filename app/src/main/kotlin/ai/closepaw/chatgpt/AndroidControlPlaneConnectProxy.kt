package ai.closepaw.chatgpt

import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Loopback-only HTTP CONNECT proxy used to let Android's Java networking stack
 * perform DNS resolution for the OpenAI control plane. The bundled tunnel-client
 * runtime is built with CGO disabled and can otherwise inherit an unusable
 * loopback resolver on Android.
 */
internal class AndroidControlPlaneConnectProxy(
    private val listenHost: String = "127.0.0.1",
    private val listenPort: Int = 18426,
    private val allowedHost: String = "api.openai.com",
) {
    private val workers: ExecutorService = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "closepaw-control-plane-proxy-worker").apply { isDaemon = true }
    }
    @Volatile private var serverSocket: ServerSocket? = null
    @Volatile private var acceptThread: Thread? = null
    private val activeSockets = mutableSetOf<Socket>()

    @Synchronized
    fun start(): String {
        serverSocket?.let { return "http://$listenHost:${it.localPort}" }
        val server = ServerSocket()
        try {
            server.reuseAddress = true
            server.bind(InetSocketAddress(InetAddress.getByName(listenHost), listenPort), 8)
        } catch (error: Exception) {
            runCatching { server.close() }
            throw error
        }
        serverSocket = server
        acceptThread = Thread({
            while (!server.isClosed) {
                try {
                    val client = server.accept()
                    if (trackSocket(server, client)) {
                        workers.execute {
                            try {
                                handleClient(server, client)
                            } catch (error: SocketException) {
                                if (serverSocket === server) throw error
                            } finally {
                                closeTrackedSocket(client)
                            }
                        }
                    }
                } catch (_: Exception) {
                    // The loop exits if this listener was closed during stop.
                }
            }
        }, "closepaw-control-plane-proxy-accept").apply {
            isDaemon = true
            start()
        }
        return "http://$listenHost:${server.localPort}"
    }

    @Synchronized
    fun stop() {
        val listener = serverSocket
        serverSocket = null
        runCatching { listener?.close() }
        activeSockets.forEach { socket -> runCatching { socket.close() } }
        activeSockets.clear()
        acceptThread?.interrupt()
        acceptThread = null
    }

    @Synchronized
    private fun trackSocket(listener: ServerSocket, socket: Socket): Boolean {
        if (serverSocket !== listener) {
            runCatching { socket.close() }
            return false
        }
        activeSockets.add(socket)
        return true
    }

    @Synchronized
    private fun closeTrackedSocket(socket: Socket) {
        activeSockets.remove(socket)
        runCatching { socket.close() }
    }

    private fun handleClient(listener: ServerSocket, client: Socket) {
        client.use { inbound ->
            if (serverSocket !== listener) return
            inbound.soTimeout = 15_000
            val reader = BufferedReader(InputStreamReader(inbound.getInputStream(), Charsets.US_ASCII))
            val requestLine = reader.readLine() ?: return
            if (serverSocket !== listener) return
            val parts = requestLine.split(' ')
            if (parts.size < 3 || !parts[0].equals("CONNECT", ignoreCase = true)) {
                writeResponse(inbound, "405 Method Not Allowed")
                return
            }

            val authority = parts[1]
            val splitAt = authority.lastIndexOf(':')
            if (splitAt <= 0 || splitAt == authority.lastIndex) {
                writeResponse(inbound, "400 Bad Request")
                return
            }
            val host = authority.substring(0, splitAt).trim('[', ']')
            val port = authority.substring(splitAt + 1).toIntOrNull()
            if (!host.equals(allowedHost, ignoreCase = true) || port != 443) {
                writeResponse(inbound, "403 Forbidden")
                return
            }

            while (true) {
                val header = reader.readLine() ?: return
                if (header.isEmpty()) break
            }

            if (serverSocket !== listener) return
            val outbound = Socket()
            if (!trackSocket(listener, outbound)) return
            try {
                // java.net.Socket(host, port) / InetSocketAddress(host, port) uses
                // Android's platform resolver rather than the child Go runtime's
                // /etc/resolv.conf path.
                outbound.connect(InetSocketAddress(host, port), 10_000)
                outbound.soTimeout = 0
                inbound.soTimeout = 0
                val output = inbound.getOutputStream()
                output.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray(Charsets.US_ASCII))
                output.flush()

                val upstream = workers.submit {
                    runCatching { inbound.getInputStream().copyTo(outbound.getOutputStream()) }
                    runCatching { outbound.shutdownOutput() }
                }
                runCatching { outbound.getInputStream().copyTo(inbound.getOutputStream()) }
                runCatching { inbound.shutdownOutput() }
                runCatching { upstream.get() }
            } catch (_: Exception) {
                if (!outbound.isConnected) writeResponse(inbound, "502 Bad Gateway")
            } finally {
                closeTrackedSocket(outbound)
            }
        }
    }

    private fun writeResponse(socket: Socket, status: String) {
        runCatching {
            socket.getOutputStream().apply {
                write("HTTP/1.1 $status\r\nConnection: close\r\nContent-Length: 0\r\n\r\n".toByteArray(Charsets.US_ASCII))
                flush()
            }
        }
    }
}
