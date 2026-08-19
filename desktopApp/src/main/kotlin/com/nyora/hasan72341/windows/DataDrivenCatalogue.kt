package com.nyora.windows

import com.nyora.windows.bridge.CatalogEntry
import kotlinx.coroutines.CancellationException
import java.net.URI

object DataDrivenCatalogue {
    const val DEFAULT_URL =
        "https://raw.githubusercontent.com/Nyora-Manga/nyora-data-driven/main/catalogue.json"

    fun validatedUrl(value: String): String? {
        val trimmed = value.trim()
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        return trimmed.takeIf {
            uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrBlank()
        }
    }
}

/**
 * Resolve the exact installed-source set chosen during onboarding. A null result
 * means there is no safe non-empty submission yet, so the UI must stay disabled.
 */
internal fun onboardingInstalledSourceIds(
    entries: List<CatalogEntry>,
    selectedLanguages: Set<String>,
    includeNsfw: Boolean,
): List<String>? {
    val eligible = entries.filter { includeNsfw || !it.isNsfw }
    if (eligible.isEmpty()) return null

    val normalizedLanguages = selectedLanguages.mapTo(mutableSetOf()) { it.lowercase() }
    val matching = eligible.filter {
        normalizedLanguages.isEmpty() || it.lang.lowercase() in normalizedLanguages
    }
    return matching.ifEmpty { eligible }.map { it.id }
}

class CataloguePreferenceState(initialUrl: String) {
    private var lastPersistedUrl =
        DataDrivenCatalogue.validatedUrl(initialUrl) ?: DataDrivenCatalogue.DEFAULT_URL

    var draftUrl: String = lastPersistedUrl
        private set

    fun editDraft(value: String) {
        draftUrl = value
    }

    fun urlForPreferenceSnapshot(): String = lastPersistedUrl

    suspend fun persistAccepted(url: String, persist: suspend (String) -> Unit) {
        draftUrl = url
        persist(url)
        lastPersistedUrl = url
    }
}

class CatalogueApplySession(
    private val applyCatalogue: suspend (String) -> CatalogueApplyResult,
    private val onUpdatingChanged: (Boolean) -> Unit,
) {
    var isUpdating: Boolean = false
        private set

    fun tryBegin(): Boolean {
        if (isUpdating) return false
        isUpdating = true
        onUpdatingChanged(true)
        return true
    }

    suspend fun runStarted(value: String): CatalogueApplyResult {
        check(isUpdating) { "Catalogue apply session was not started" }
        return try {
            applyCatalogue(value)
        } finally {
            isUpdating = false
            onUpdatingChanged(false)
        }
    }
}

sealed interface CatalogueApplyResult {
    data class Rejected(val message: String) : CatalogueApplyResult
    data class Applied(val url: String) : CatalogueApplyResult
    data class SavedRefreshIncomplete(val url: String, val message: String) : CatalogueApplyResult
    data class AcceptedPersistenceFailed(val url: String, val message: String) : CatalogueApplyResult
}

class CatalogueApplyWorkflow(
    private val replaceCatalogue: suspend (String) -> Unit,
    private val persistUrl: suspend (String) -> Unit,
    private val reloadSources: suspend () -> Unit,
    private val reloadCatalogue: suspend () -> Unit,
) {
    suspend fun apply(value: String): CatalogueApplyResult {
        val url = DataDrivenCatalogue.validatedUrl(value)
            ?: return CatalogueApplyResult.Rejected("Enter a valid HTTPS catalogue URL.")

        try {
            replaceCatalogue(url)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            return CatalogueApplyResult.Rejected(
                "Catalogue update failed: ${error.message ?: "Unknown helper error"}",
            )
        }

        val persistenceError = try {
            persistUrl(url)
            null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            error.message ?: "Preferences could not be written"
        }

        val refreshErrors = buildList {
            try {
                reloadSources()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                add(error.message ?: "Source refresh failed")
            }
            try {
                reloadCatalogue()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                add(error.message ?: "Catalogue refresh failed")
            }
        }
        return if (persistenceError != null) {
            val refreshMessage = refreshErrors
                .takeIf { it.isNotEmpty() }
                ?.joinToString(prefix = "; refresh was incomplete: ", separator = "; ")
                .orEmpty()
            CatalogueApplyResult.AcceptedPersistenceFailed(
                url = url,
                message = "Catalogue accepted, but its URL could not be saved: $persistenceError$refreshMessage",
            )
        } else if (refreshErrors.isEmpty()) {
            CatalogueApplyResult.Applied(url)
        } else {
            CatalogueApplyResult.SavedRefreshIncomplete(
                url = url,
                message = "Catalogue saved, but refresh was incomplete: ${refreshErrors.joinToString("; ")}",
            )
        }
    }
}
