package com.nyora.windows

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

