package com.nyora.windows

import com.nyora.windows.bridge.CatalogEntry
import com.nyora.windows.bridge.NyoraHttpClient
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CancellationException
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
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DataDrivenCatalogueTest {
    @Test
    fun onboardingSelectionIsUnavailableWhenCatalogueIsEmpty() {
        assertNull(
            onboardingInstalledSourceIds(
                entries = emptyList(),
                selectedLanguages = emptySet(),
                includeNsfw = false,
            ),
        )
    }

    @Test
    fun onboardingSelectionIsUnavailableWhenEverySourceIsFilteredOut() {
        assertNull(
            onboardingInstalledSourceIds(
                entries = listOf(catalogEntry("data:adult", "en", isNsfw = true)),
                selectedLanguages = emptySet(),
                includeNsfw = false,
            ),
        )
    }

    @Test
    fun onboardingSelectionReturnsExactIdsForSelectedLanguages() {
        val entries = listOf(
            catalogEntry("data:english", "EN"),
            catalogEntry("data:spanish", "es"),
            catalogEntry("data:english-adult", "en", isNsfw = true),
        )

        assertEquals(
            listOf("data:english"),
            onboardingInstalledSourceIds(
                entries = entries,
                selectedLanguages = setOf("EN"),
                includeNsfw = false,
            ),
        )
    }

    @Test
    fun onboardingSelectionFallsBackToEveryEligibleSourceForUnavailableLanguage() {
        val entries = listOf(
            catalogEntry("data:english", "en"),
            catalogEntry("data:spanish", "es"),
            catalogEntry("data:adult", "ja", isNsfw = true),
        )

        assertEquals(
            listOf("data:english", "data:spanish"),
            onboardingInstalledSourceIds(
                entries = entries,
                selectedLanguages = setOf("fr"),
                includeNsfw = false,
            ),
        )
    }

    @Test
    fun invalidDraftDoesNotEnterAnUnrelatedPreferenceSnapshot() = runBlocking {
        val preferences = CataloguePreferenceState("https://example.com/accepted.json")
        preferences.editDraft("not a URL")
        val workflow = preferenceWorkflow(preferences)

        val result = workflow.apply(preferences.draftUrl)

        assertEquals(
            CatalogueApplyResult.Rejected("Enter a valid HTTPS catalogue URL."),
            result,
        )
        assertEquals("https://example.com/accepted.json", preferences.urlForPreferenceSnapshot())
    }

    @Test
    fun helperRejectedDraftDoesNotEnterAnUnrelatedPreferenceSnapshot() = runBlocking {
        val preferences = CataloguePreferenceState("https://example.com/accepted.json")
        preferences.editDraft("https://example.com/rejected.json")
        val workflow = preferenceWorkflow(
            preferences = preferences,
            replaceCatalogue = { throw IOException("helper rejected catalogue") },
        )

        val result = workflow.apply(preferences.draftUrl)

        assertEquals(
            CatalogueApplyResult.Rejected("Catalogue update failed: helper rejected catalogue"),
            result,
        )
        assertEquals("https://example.com/accepted.json", preferences.urlForPreferenceSnapshot())
    }

    @Test
    fun persistedAcceptedUrlAdvancesFuturePreferenceSnapshots() = runBlocking {
        val preferences = CataloguePreferenceState("https://example.com/accepted.json")
        preferences.editDraft(" https://example.com/new.json ")
        val persisted = mutableListOf<String>()
        val workflow = preferenceWorkflow(
            preferences = preferences,
            persistUrl = {
                assertEquals(
                    "https://example.com/accepted.json",
                    preferences.urlForPreferenceSnapshot(),
                )
                persisted += it
            },
        )

        val result = workflow.apply(preferences.draftUrl)

        assertEquals(CatalogueApplyResult.Applied("https://example.com/new.json"), result)
        assertEquals(listOf("https://example.com/new.json"), persisted)
        assertEquals("https://example.com/new.json", preferences.urlForPreferenceSnapshot())
    }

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

    @Test
    fun invalidCatalogueUrlIsRejectedWithoutSideEffects() = runBlocking {
        val events = mutableListOf<String>()
        val workflow = catalogueWorkflow(events)

        val result = workflow.apply("http://example.com/catalogue.json")

        assertEquals(
            CatalogueApplyResult.Rejected("Enter a valid HTTPS catalogue URL."),
            result,
        )
        assertEquals(emptyList(), events)
    }

    @Test
    fun helperRejectionDoesNotPersistOrReload() = runBlocking {
        val events = mutableListOf<String>()
        val workflow = catalogueWorkflow(
            events = events,
            replaceCatalogue = { throw IOException("helper rejected catalogue") },
        )

        val result = workflow.apply(" https://example.com/rejected.json ")

        assertEquals(
            CatalogueApplyResult.Rejected("Catalogue update failed: helper rejected catalogue"),
            result,
        )
        assertEquals(
            listOf("replace:https://example.com/rejected.json"),
            events,
        )
    }

    @Test
    fun acceptedCatalogueIsPersistedThenReloadsSourcesAndCatalogue() = runBlocking {
        val events = mutableListOf<String>()
        val workflow = catalogueWorkflow(events)

        val result = workflow.apply(" https://example.com/accepted.json ")

        assertEquals(
            CatalogueApplyResult.Applied("https://example.com/accepted.json"),
            result,
        )
        assertEquals(
            listOf(
                "replace:https://example.com/accepted.json",
                "persist:https://example.com/accepted.json",
                "reload:sources",
                "reload:catalogue",
            ),
            events,
        )
    }

    @Test
    fun acceptedCatalogueRemainsSavedWhenRefreshIsIncomplete() = runBlocking {
        val events = mutableListOf<String>()
        val workflow = catalogueWorkflow(
            events = events,
            reloadSources = { throw IOException("source refresh failed") },
            reloadCatalogue = { throw IOException("catalogue refresh failed") },
        )

        val result = workflow.apply("https://example.com/saved.json")

        assertEquals(
            CatalogueApplyResult.SavedRefreshIncomplete(
                url = "https://example.com/saved.json",
                message = "Catalogue saved, but refresh was incomplete: " +
                    "source refresh failed; catalogue refresh failed",
            ),
            result,
        )
        assertEquals(
            listOf(
                "replace:https://example.com/saved.json",
                "persist:https://example.com/saved.json",
                "reload:sources",
                "reload:catalogue",
            ),
            events,
        )
    }

    @Test
    fun acceptedCatalogueStillReloadsWhenUrlPersistenceFails() = runBlocking {
        val events = mutableListOf<String>()
        val preferences = CataloguePreferenceState("https://example.com/previous.json")
        val workflow = catalogueWorkflow(
            events = events,
            persistUrl = { url ->
                preferences.persistAccepted(url) {
                    throw IOException("preferences are read-only")
                }
            },
        )

        val result = workflow.apply("https://example.com/accepted-not-saved.json")

        assertEquals(
            CatalogueApplyResult.AcceptedPersistenceFailed(
                url = "https://example.com/accepted-not-saved.json",
                message = "Catalogue accepted, but its URL could not be saved: preferences are read-only",
            ),
            result,
        )
        assertEquals(
            listOf(
                "replace:https://example.com/accepted-not-saved.json",
                "persist:https://example.com/accepted-not-saved.json",
                "reload:sources",
                "reload:catalogue",
            ),
            events,
        )
        assertEquals("https://example.com/accepted-not-saved.json", preferences.draftUrl)
        assertEquals("https://example.com/previous.json", preferences.urlForPreferenceSnapshot())
    }

    @Test
    fun cancellationDuringReplacePropagatesWithoutPersistOrReload() = runBlocking {
        val events = mutableListOf<String>()
        val workflow = catalogueWorkflow(
            events = events,
            replaceCatalogue = { throw CancellationException("replace cancelled") },
        )

        val error = assertFailsWith<CancellationException> {
            workflow.apply("https://example.com/catalogue.json")
        }

        assertEquals("replace cancelled", error.message)
        assertEquals(listOf("replace:https://example.com/catalogue.json"), events)
    }

    @Test
    fun cancellationDuringPersistencePropagatesWithoutReload() = runBlocking {
        val events = mutableListOf<String>()
        val workflow = catalogueWorkflow(
            events = events,
            persistUrl = { throw CancellationException("persist cancelled") },
        )

        val error = assertFailsWith<CancellationException> {
            workflow.apply("https://example.com/catalogue.json")
        }

        assertEquals("persist cancelled", error.message)
        assertEquals(
            listOf(
                "replace:https://example.com/catalogue.json",
                "persist:https://example.com/catalogue.json",
            ),
            events,
        )
    }

    @Test
    fun cancellationDuringEitherRefreshPropagatesWithoutLaterOperations() = runBlocking {
        val cases = listOf(
            "sources" to listOf(
                "replace:https://example.com/catalogue.json",
                "persist:https://example.com/catalogue.json",
                "reload:sources",
            ),
            "catalogue" to listOf(
                "replace:https://example.com/catalogue.json",
                "persist:https://example.com/catalogue.json",
                "reload:sources",
                "reload:catalogue",
            ),
        )

        cases.forEach { (phase, expectedEvents) ->
            val events = mutableListOf<String>()
            val workflow = catalogueWorkflow(
                events = events,
                reloadSources = {
                    if (phase == "sources") throw CancellationException("sources cancelled")
                },
                reloadCatalogue = {
                    if (phase == "catalogue") throw CancellationException("catalogue cancelled")
                },
            )

            val error = assertFailsWith<CancellationException> {
                workflow.apply("https://example.com/catalogue.json")
            }

            assertEquals("$phase cancelled", error.message)
            assertEquals(expectedEvents, events, phase)
        }
    }

    @Test
    fun applySessionResetsBusyAfterCancellationAndRejectsDuplicateStarts() = runBlocking {
        val busyEvents = mutableListOf<Boolean>()
        val session = CatalogueApplySession(
            applyCatalogue = { throw CancellationException("apply cancelled") },
            onUpdatingChanged = { busyEvents += it },
        )

        assertTrue(session.tryBegin())
        assertFalse(session.tryBegin())
        assertFailsWith<CancellationException> {
            session.runStarted("https://example.com/catalogue.json")
        }

        assertFalse(session.isUpdating)
        assertEquals(listOf(true, false), busyEvents)
    }

    private fun catalogueWorkflow(
        events: MutableList<String>,
        replaceCatalogue: suspend (String) -> Unit = {},
        persistUrl: suspend (String) -> Unit = {},
        reloadSources: suspend () -> Unit = {},
        reloadCatalogue: suspend () -> Unit = {},
    ) = CatalogueApplyWorkflow(
        replaceCatalogue = { url ->
            events += "replace:$url"
            replaceCatalogue(url)
        },
        persistUrl = { url ->
            events += "persist:$url"
            persistUrl(url)
        },
        reloadSources = {
            events += "reload:sources"
            reloadSources()
        },
        reloadCatalogue = {
            events += "reload:catalogue"
            reloadCatalogue()
        },
    )

    private fun preferenceWorkflow(
        preferences: CataloguePreferenceState,
        replaceCatalogue: suspend (String) -> Unit = {},
        persistUrl: suspend (String) -> Unit = {},
    ) = CatalogueApplyWorkflow(
        replaceCatalogue = replaceCatalogue,
        persistUrl = { url -> preferences.persistAccepted(url, persistUrl) },
        reloadSources = {},
        reloadCatalogue = {},
    )

    private data class CapturedRequest(val method: String, val path: String, val body: String)

    private fun catalogEntry(id: String, lang: String, isNsfw: Boolean = false) = CatalogEntry(
        id = id,
        name = id,
        lang = lang,
        engine = "DataDriven",
        contentType = "MANGA",
        isBroken = false,
        isInstalled = false,
        isNsfw = isNsfw,
    )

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
