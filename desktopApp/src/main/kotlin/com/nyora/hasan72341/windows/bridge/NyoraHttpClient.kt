package com.nyora.windows.bridge

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

class NyoraHttpClient(private val baseUrl: String) {

    private val http = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    val json = Json { ignoreUnknownKeys = true; isLenient = true; encodeDefaults = true }

    suspend fun get(path: String): String = withContext(Dispatchers.IO) {
        val req = Request.Builder().url("$baseUrl$path").get().build()
        execute(req)
    }

    suspend fun getBytes(path: String): ByteArray = withContext(Dispatchers.IO) {
        val req = Request.Builder().url("$baseUrl$path").get().build()
        executeBytes(req)
    }

    suspend fun post(path: String, body: String = "{}"): String = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("$baseUrl$path")
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()
        execute(req)
    }

    suspend fun postBytes(path: String, body: ByteArray): ByteArray = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("$baseUrl$path")
            .post(body.toRequestBody("application/vnd.nyora.backup".toMediaType()))
            .build()
        executeBytes(req)
    }

    suspend fun delete(path: String): String = withContext(Dispatchers.IO) {
        val req = Request.Builder().url("$baseUrl$path").delete().build()
        execute(req)
    }

    suspend fun replaceCatalogue(url: String): String = post(
        "/sources/catalogue",
        json.encodeToString(buildJsonObject { put("url", url) }),
    )

    suspend fun setInstalledSources(ids: List<String>): String = post(
        "/sources/setInstalled",
        json.encodeToString(buildJsonArray { ids.forEach { add(JsonPrimitive(it)) } }),
    )

    private fun execute(request: Request): String = executeBytes(request).decodeToString()

    private fun executeBytes(request: Request): ByteArray = http.newCall(request).execute().use { response ->
        val body = response.body?.bytes() ?: byteArrayOf()
        if (response.isSuccessful) return body
        throw IOException(
            "Nyora helper rejected request (${response.code} ${response.message}): " +
                helperResponseMessage(body.decodeToString()),
        )
    }

    private fun helperResponseMessage(body: String): String = runCatching {
        json.parseToJsonElement(body).jsonObject["error"]?.jsonPrimitive?.contentOrNull
    }.getOrNull()?.takeIf(String::isNotBlank) ?: body.ifBlank { "No response body" }

    inline fun <reified T> parse(body: String): T = json.decodeFromString(body)
}
