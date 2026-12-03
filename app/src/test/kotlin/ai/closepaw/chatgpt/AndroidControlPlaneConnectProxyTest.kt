package ai.closepaw.chatgpt

import java.net.InetSocketAddress
import java.net.BindException
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.URI
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidControlPlaneConnectProxyTest {
    @Test fun candidateListenerCanStopAndRestartWithoutReplacingReleaseListener() {
        val release = AndroidControlPlaneConnectProxy()
        val candidate = AndroidControlPlaneConnectProxy(listenPort = 0)
        try {
            val releaseUrl = URI(release.start())
            val candidateUrl = URI(candidate.start())
            assertEquals(18426, releaseUrl.port)
            assertEquals("127.0.0.1", candidateUrl.host)
            assertTrue(candidateUrl.port > 0)
            assertNotEquals(releaseUrl.port, candidateUrl.port)
            assertEquals(candidateUrl.toString(), candidate.start())
            assertRespondsLocally(releaseUrl)
            assertRespondsLocally(candidateUrl)

            Socket().use { pending ->
                pending.connect(InetSocketAddress(candidateUrl.host, candidateUrl.port), 2_000)
                pending.soTimeout = 2_000
                // Incomplete CONNECT request, so the proxy never tries upstream.
                pending.getOutputStream().write("CONNECT api.openai.com:443 HTTP/1.1\r\n".toByteArray(Charsets.US_ASCII))
                candidate.stop()
                val closedWithoutResponse = try {
                    pending.getInputStream().read() == -1
                } catch (_: SocketException) {
                    true
                }
                assertTrue(closedWithoutResponse)
            }
            assertReleased(candidateUrl)
            assertRespondsLocally(releaseUrl)
            val restartedCandidate = URI(candidate.start())
            assertNotEquals(releaseUrl.port, restartedCandidate.port)
            assertRespondsLocally(restartedCandidate)
            assertRespondsLocally(releaseUrl)
        } finally {
            candidate.stop()
            release.stop()
        }
    }

    private fun assertReleased(url: URI) {
        val deadline = System.nanoTime() + 2_000_000_000L
        while (true) {
            try {
                ServerSocket().use { probe ->
                    probe.reuseAddress = true
                    probe.bind(InetSocketAddress(url.host, url.port))
                }
                return
            } catch (error: BindException) {
                if (System.nanoTime() >= deadline) throw error
                Thread.sleep(20)
            }
        }
    }

    private fun assertRespondsLocally(url: URI) {
        Socket().use { socket ->
            socket.connect(InetSocketAddress(url.host, url.port), 2_000)
            socket.soTimeout = 2_000
            socket.getOutputStream().write("GET / HTTP/1.1\r\n\r\n".toByteArray(Charsets.US_ASCII))
            assertEquals("HTTP/1.1 405 Method Not Allowed", socket.getInputStream().bufferedReader().readLine())
        }
    }
}
