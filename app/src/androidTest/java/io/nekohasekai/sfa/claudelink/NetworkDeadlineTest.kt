package io.nekohasekai.sfa.claudelink

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

@RunWith(AndroidJUnit4::class)
class NetworkDeadlineTest {
    private fun fixture(body: (Socket) -> Unit, check: (Int) -> Unit) {
        ServerSocket(0).use { server ->
            var client: Socket? = null
            val worker = thread(isDaemon = true) { runCatching { server.accept().also { client = it }.use(body) } }
            try { check(server.localPort) } finally { client?.close(); server.close(); worker.interrupt() }
        }
    }

    private fun deadline(scheme: String, port: Int) = runBlocking {
        val start = System.nanoTime()
        try {
            LinkNetwork.request("$scheme://127.0.0.1:$port/", false, systemRoute = true, timeoutMs = 400)
            fail("Expected absolute deadline")
        } catch (_: SocketTimeoutException) { }
        assertTrue("Request remained blocked", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < 2000)
    }

    @Test fun silentHttpServerCannotHoldCallerOpen() = fixture({ Thread.sleep(10_000) }) { deadline("http", it) }
    @Test fun stalledTlsHandshakeCannotHoldCallerOpen() = fixture({ Thread.sleep(10_000) }) { deadline("https", it) }
    @Test fun slowDripBodyCannotExtendTheAbsoluteDeadline() = fixture({ socket ->
        val output = socket.getOutputStream()
        output.write("HTTP/1.1 200 OK\r\nContent-Length: 100\r\n\r\n".toByteArray()); output.flush()
        repeat(100) { output.write(65); output.flush(); Thread.sleep(100) }
    }) { deadline("http", it) }
    @Test fun statusOnlyProbeDoesNotWaitForThePageBody() = fixture({ socket ->
        socket.getOutputStream().apply { write("HTTP/1.1 200 OK\r\nContent-Length: 100000\r\n\r\n".toByteArray()); flush() }
        Thread.sleep(10_000)
    }) { port -> runBlocking {
        val response = LinkNetwork.request("http://127.0.0.1:$port/", false, systemRoute = true, readBody = false, timeoutMs = 1000)
        assertEquals(200, response.code); assertEquals("", response.body)
    } }
}
