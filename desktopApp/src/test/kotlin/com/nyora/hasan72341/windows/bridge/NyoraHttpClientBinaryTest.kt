package com.nyora.windows.bridge

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import java.net.InetSocketAddress
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class NyoraHttpClientBinaryTest {
    @Test
    fun backupDownloadPreservesNonUtf8ArchiveBytes() = withServer { baseUrl, _ ->
        val archive = byteArrayOf(0x50, 0x4b, 0x03, 0x04, 0x80.toByte(), 0xff.toByte(), 0x00)

        val downloaded = runBlocking { NyoraHttpClient(baseUrl).getBytes("/backup/export") }

        assertContentEquals(archive, downloaded)
    }

    @Test
    fun backupUploadPreservesNonUtf8ArchiveBytesAndMediaType() = withServer { baseUrl, requests ->
        val archive = byteArrayOf(0x50, 0x4b, 0x03, 0x04, 0x80.toByte(), 0xff.toByte(), 0x00)

        runBlocking {
            NyoraHttpClient(baseUrl).postBytes("/backup/plan?mode=merge", archive)
        }

        assertEquals("POST", requests.single().method)
        assertEquals("/backup/plan?mode=merge", requests.single().target)
        assertEquals("application/vnd.nyora.backup", requests.single().contentType)
        assertContentEquals(archive, requests.single().body)
    }

    private data class CapturedRequest(
        val method: String,
        val target: String,
        val contentType: String?,
        val body: ByteArray,
    )

    private fun withServer(block: (String, MutableList<CapturedRequest>) -> Unit) {
        val archive = byteArrayOf(0x50, 0x4b, 0x03, 0x04, 0x80.toByte(), 0xff.toByte(), 0x00)
        val requests = mutableListOf<CapturedRequest>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            requests += CapturedRequest(
                method = exchange.requestMethod,
                target = exchange.requestURI.toString(),
                contentType = exchange.requestHeaders.getFirst("Content-Type"),
                body = exchange.requestBody.use { it.readBytes() },
            )
            val response = if (exchange.requestMethod == "GET") archive else "{}".encodeToByteArray()
            exchange.sendResponseHeaders(200, response.size.toLong())
            exchange.responseBody.use { it.write(response) }
        }
        server.start()
        try {
            block("http://127.0.0.1:${server.address.port}", requests)
        } finally {
            server.stop(0)
        }
    }
}
