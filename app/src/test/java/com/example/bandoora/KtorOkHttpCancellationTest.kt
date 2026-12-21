package com.example.bandoora

import com.sun.net.httpserver.HttpServer
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.request.get
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.client.statement.bodyAsChannel
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPOutputStream

/** JVM loopback transport coverage for the selected Ktor OkHttp engine. This is not Android TLS coverage. */
class KtorOkHttpCancellationTest {

    @Test
    fun consumesSuccessfulChunkedGzipResponse(): Unit = runBlocking {
        val expected = "Bandoora response body".repeat(128).toByteArray()
        LoopbackServer { exchange ->
            val compressed = gzip(expected)
            exchange.responseHeaders.add("Content-Encoding", "gzip")
            exchange.sendResponseHeaders(200, 0)
            exchange.responseBody.use { it.write(compressed) }
        }.use { server ->
            HttpClient(OkHttp).use { client ->
                assertArrayEquals(expected, client.get(server.url).bodyAsBytes())
            }
        }
    }

    @Test
    fun cancellationBeforeResponseHeadersCompletesPromptly(): Unit = runBlocking {
        val requestReceived = CountDownLatch(1)
        val releaseHeaders = CountDownLatch(1)
        LoopbackServer { exchange ->
            requestReceived.countDown()
            releaseHeaders.await(3, TimeUnit.SECONDS)
            runCatching {
                exchange.sendResponseHeaders(200, 0)
                exchange.responseBody.use { it.write("late".toByteArray()) }
            }
        }.use { server ->
            HttpClient(OkHttp).use { client ->
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
                val request = scope.launch { client.get(server.url).bodyAsText() }
                assertTrue(withContext(Dispatchers.IO) { requestReceived.await(2, TimeUnit.SECONDS) })
                request.cancelAndJoin()
                releaseHeaders.countDown()
                scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
            }
        }
    }

    @Test
    fun cancellationDuringPartialChunkedGzipBodyDoesNotBlockCaller(): Unit = runBlocking {
        val headersAndChunkSent = CountDownLatch(1)
        val releaseServer = CountDownLatch(1)
        val compressed = gzip("partial body followed by delayed bytes".repeat(256).toByteArray())
        LoopbackServer { exchange ->
            exchange.responseHeaders.add("Content-Encoding", "gzip")
            exchange.sendResponseHeaders(200, 0)
            exchange.responseBody.write(compressed)
            exchange.responseBody.flush()
            headersAndChunkSent.countDown()
            releaseServer.await(3, TimeUnit.SECONDS)
            runCatching { exchange.responseBody.close() }
        }.use { server ->
            HttpClient(OkHttp).use { client ->
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
                val receivedBodyBytes = CountDownLatch(1)
                val request = scope.launch {
                    client.prepareGet(server.url).execute { response ->
                        val channel = response.bodyAsChannel()
                        val buffer = ByteArray(32)
                        if (channel.readAvailable(buffer) > 0) receivedBodyBytes.countDown()
                        while (!channel.isClosedForRead) channel.readAvailable(buffer)
                    }
                }
                assertTrue(withContext(Dispatchers.IO) { headersAndChunkSent.await(2, TimeUnit.SECONDS) })
                assertTrue(withContext(Dispatchers.IO) { receivedBodyBytes.await(2, TimeUnit.SECONDS) })
                request.cancelAndJoin()
                releaseServer.countDown()
                scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
            }
        }
    }

    @Test
    fun requestTimeoutIsReportedAndDoesNotPoisonNextRequest(): Unit = runBlocking {
        val requestReceived = CountDownLatch(1)
        val releaseHeaders = CountDownLatch(1)
        LoopbackServer { exchange ->
            if (exchange.requestURI.path == "/slow") {
                requestReceived.countDown()
                releaseHeaders.await(2, TimeUnit.SECONDS)
                runCatching {
                    exchange.sendResponseHeaders(200, 0)
                    exchange.responseBody.use { it.write("late".toByteArray()) }
                }
            } else {
                val body = "next request works".toByteArray()
                exchange.sendResponseHeaders(200, body.size.toLong())
                exchange.responseBody.use { it.write(body) }
            }
        }.use { server ->
            HttpClient(OkHttp) {
                install(HttpTimeout) { requestTimeoutMillis = 700 }
            }.use { client ->
                assertEquals("next request works", client.get(server.url + "/warm").bodyAsText())
                val timeout = runCatching { client.get(server.url + "/slow").bodyAsText() }.exceptionOrNull()
                assertTrue("expected request timeout, got $timeout", timeout is HttpRequestTimeoutException)
                assertTrue(withContext(Dispatchers.IO) { requestReceived.await(2, TimeUnit.SECONDS) })
                releaseHeaders.countDown()
                assertEquals("next request works", client.get(server.url + "/ok").bodyAsText())
            }
        }
    }

    @Test
    fun interruptedConnectionFailsWithoutBreakingSubsequentRequest(): Unit = runBlocking {
        LoopbackServer { exchange ->
            if (exchange.requestURI.path == "/broken") {
                exchange.sendResponseHeaders(200, 100)
                runCatching { exchange.responseBody.use { it.write(byteArrayOf(1, 2, 3, 4, 5)) } }
            } else {
                val body = "recovered".toByteArray()
                exchange.sendResponseHeaders(200, body.size.toLong())
                exchange.responseBody.use { it.write(body) }
            }
        }.use { server ->
            HttpClient(OkHttp) {
                install(HttpTimeout) { requestTimeoutMillis = 1_000 }
            }.use { client ->
                val failure = runCatching { client.get(server.url + "/broken").bodyAsBytes() }.exceptionOrNull()
                assertTrue("expected truncated-response failure, got $failure", failure != null)
                assertEquals("recovered", client.get(server.url + "/ok").bodyAsText())
            }
        }
    }

    private class LoopbackServer(handler: (com.sun.net.httpserver.HttpExchange) -> Unit) : AutoCloseable {
        private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        private val executor = Executors.newCachedThreadPool { runnable ->
            Thread(runnable, "ktor-okhttp-test-server").apply { isDaemon = true }
        }
        val url: String
            get() = "http://127.0.0.1:${server.address.port}"

        init {
            server.executor = executor
            server.createContext("/") { exchange -> handler(exchange) }
            server.start()
        }

        override fun close() {
            server.stop(0)
            executor.shutdownNow()
        }
    }

    private fun gzip(bytes: ByteArray): ByteArray = ByteArrayOutputStream().use { output ->
        GZIPOutputStream(output).use { it.write(bytes) }
        output.toByteArray()
    }
}
