package com.nyora.windows

import com.nyora.windows.bridge.NyoraHttpClient
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException
import java.net.InetSocketAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class DataDrivenCatalogueTest {
    @Test
    fun validatesOnlyTrimmedHttpsUrlsWithAHost() {
        val cases = listOf(
            " https://example.com/catalogue.json " to "https://example.com/catalogue.json",
            "HTTPS://example.com/catalogue.json" to "HTTPS://example.com/catalogue.json",
            "http://example.com/catalogue.json" to null,
            "https:///catalogue.json" to null,
            "not a url" to null,
        )

        cases.forEach { (input, expected) ->
            assertEquals(expected, DataDrivenCatalogue.validatedUrl(input), input)
        }
    }

    @Test
    fun sendsStructuredCatalogueAndInstalledSourceRequests() = withServer { baseUrl, requests ->
        runBlocking {
            NyoraHttpClient(baseUrl).apply {
                replaceCatalogue("https://catalogue.example/a?quoted=\"yes\"&tag=space value")
                setInstalledSources(listOf("data:source-a", "quoted-\"id", "emoji-猫"))
            }
        }

        assertEquals("POST", requests[0].method)
        assertEquals("/sources/catalogue", requests[0].path)
        assertEquals(
            "https://catalogue.example/a?quoted=\"yes\"&tag=space value",
            Json.parseToJsonElement(requests[0].body).jsonObject["url"]!!.jsonPrimitive.content,
        )
        assertEquals("POST", requests[1].method)
        assertEquals("/sources/setInstalled", requests[1].path)
        assertEquals(
            listOf("data:source-a", "quoted-\"id", "emoji-猫"),
            Json.parseToJsonElement(requests[1].body).jsonArray.map { it.jsonPrimitive.content },
        )
    }

    @Test
    fun rejectsHelperErrorsForEveryHttpVerb() = withServer { baseUrl, _ ->
        runBlocking {
            val client = NyoraHttpClient(baseUrl)
            listOf<suspend () -> String>(
                { client.get("/get-error") },
                { client.post("/post-error") },
                { client.delete("/delete-error") },
            ).forEach { request ->
                val error = assertFailsWith<IOException> { request() }
                assertTrue(error.message.orEmpty().contains("helper rejected request"))
                assertTrue(error.message.orEmpty().contains("source unavailable"))
            }
        }
    }

    @Test
    fun rejectsRedirectsWithoutRequestingTheRedirectTarget() = withServer { baseUrl, requests ->
        runBlocking {
            val error = assertFailsWith<IOException> {
                NyoraHttpClient(baseUrl).get("/redirect-error")
            }
            assertTrue(error.message.orEmpty().contains("302"))
            assertTrue(error.message.orEmpty().contains("catalogue redirect not allowed"))
        }

        assertEquals(listOf("/redirect-error"), requests.map { it.path })
    }

    private data class CapturedRequest(val method: String, val path: String, val body: String)

    private fun withServer(block: (String, MutableList<CapturedRequest>) -> Unit) {
        val requests = mutableListOf<CapturedRequest>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            val body = exchange.requestBody.bufferedReader().use { it.readText() }
            requests += CapturedRequest(exchange.requestMethod, exchange.requestURI.path, body)
            val response = when (exchange.requestURI.path) {
                "/redirect-error" -> {
                    exchange.responseHeaders.add("Location", "/redirect-target")
                    "{\"error\":\"catalogue redirect not allowed\"}" to 302
                }
                else -> if (exchange.requestURI.path.endsWith("-error")) {
                    "{\"error\":\"source unavailable\"}" to 503
                } else {
                    "{}" to 200
                }
            }
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(response.second, response.first.toByteArray().size.toLong())
            exchange.responseBody.use { it.write(response.first.toByteArray()) }
        }
        server.start()
        try {
            block("http://127.0.0.1:${server.address.port}", requests)
        } finally {
            server.stop(0)
        }
    }
}
