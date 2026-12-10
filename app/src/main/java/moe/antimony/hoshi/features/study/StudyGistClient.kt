package moe.antimony.hoshi.features.study

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** A sync failure the settings screen can name in plain words. Messages never include the token. */
internal class StudySyncException(val failure: StudySyncFailure, message: String, cause: Throwable? = null) :
    Exception(message, cause)

internal enum class StudySyncFailure {
    NotConfigured,
    TokenRefused,
    GistNotFound,
    Offline,
    DamagedFile,
    Server,
}

/** One read of a gist: the files Shiori cares about (text, or null when absent) and its versions. */
internal data class GistSnapshot(
    val id: String,
    val files: Map<String, String?>,
    /** Newest first. */
    val versions: List<String>,
)

/**
 * The small part of the GitHub gist API Shiori needs. Same calls and headers as the N2 drill's
 * `js/sync.js`, so the two stay interchangeable on one gist.
 */
internal class StudyGistClient(
    private val token: String,
    private val client: OkHttpClient = defaultClient,
    private val apiBase: HttpUrl = "https://api.github.com".toHttpUrl(),
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** The GitHub login the token belongs to. */
    suspend fun checkToken(): String =
        ((api("GET", "user") as? JsonObject)?.get("login") as? JsonPrimitive)?.contentOrNull
            ?: throw StudySyncException(StudySyncFailure.Server, "GitHub did not say who the token belongs to")

    /** The id of the user's gist that holds the drill's progress file, or null. Up to 10 pages of 100. */
    suspend fun findDrillGist(): String? {
        for (page in 1..10) {
            val list = api("GET", "gists?per_page=100&page=$page") as? JsonArray ?: return null
            val hit = list.firstOrNull { gist ->
                (gist as? JsonObject)?.get("files")?.let { it as? JsonObject }?.containsKey(StudyGistFiles.DRILL_FILE) == true
            }
            if (hit != null) return (hit.jsonObject["id"] as? JsonPrimitive)?.contentOrNull
            if (list.size < 100) break
        }
        return null
    }

    /** The current gist, with the content of [names]. A new address each time so no cache answers. */
    suspend fun read(id: String, names: Collection<String>): GistSnapshot {
        val gist = api("GET", "gists/${id.urlSegment()}?_=${clock()}") as? JsonObject
            ?: throw StudySyncException(StudySyncFailure.Server, "GitHub sent back an empty reply")
        return GistSnapshot(id, filesOf(gist, names), versionsOf(gist))
    }

    /** The content of [names] as they were at one earlier version. */
    suspend fun readVersion(id: String, version: String, names: Collection<String>): Map<String, String?> {
        val gist = api("GET", "gists/${id.urlSegment()}/${version.urlSegment()}") as? JsonObject ?: return names.associateWith { null }
        return filesOf(gist, names)
    }

    /** Replace only [files] in the gist (other files, like the drill's, are untouched). Returns versions, newest first. */
    suspend fun write(id: String, files: Map<String, String>): List<String> {
        val body = buildJsonObject {
            putJsonObject("files") { files.forEach { (name, content) -> putJsonObject(name) { put("content", content) } } }
        }
        val gist = api("PATCH", "gists/${id.urlSegment()}", body) as? JsonObject
        val versions = gist?.let(::versionsOf).orEmpty()
        if (versions.isNotEmpty()) return versions
        val commits = api("GET", "gists/${id.urlSegment()}/commits?per_page=30&_=${clock()}") as? JsonArray ?: return emptyList()
        return commits.mapNotNull { ((it as? JsonObject)?.get("version") as? JsonPrimitive)?.contentOrNull }
    }

    private suspend fun filesOf(gist: JsonObject, names: Collection<String>): Map<String, String?> {
        val files = gist["files"] as? JsonObject
        return names.associateWith { name ->
            val file = files?.get(name) as? JsonObject ?: return@associateWith null
            val truncated = (file["truncated"] as? JsonPrimitive)?.booleanOrNull == true
            val raw = (file["raw_url"] as? JsonPrimitive)?.contentOrNull
            if (truncated && raw != null) {
                // The API cuts files over about 1 MB; the raw address (no token needed) has all of it.
                send(Request.Builder().url(raw).get().build(), authorized = false)
            } else {
                (file["content"] as? JsonPrimitive)?.contentOrNull
            }
        }
    }

    private fun versionsOf(gist: JsonObject): List<String> =
        (gist["history"] as? JsonArray).orEmpty().mapNotNull { ((it as? JsonObject)?.get("version") as? JsonPrimitive)?.contentOrNull }

    private suspend fun api(method: String, path: String, body: JsonObject? = null): JsonElement {
        val url = (apiBase.toString().trimEnd('/') + "/" + path).toHttpUrl()
        val requestBody = body?.toString()?.toRequestBody("application/json".toMediaType())
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .method(method, requestBody)
            .build()
        val text = send(request, authorized = true)
        return if (text.isBlank()) JsonNull else runCatching { StudyGistFiles.json.parseToJsonElement(text) }.getOrElse {
            throw StudySyncException(StudySyncFailure.Server, "GitHub sent back a reply that is not JSON", it)
        }
    }

    private suspend fun send(request: Request, authorized: Boolean): String = withContext(io) {
        val signed = if (authorized) request.newBuilder().header("Authorization", "Bearer $token").build() else request
        val response = try {
            client.newCall(signed).execute()
        } catch (error: IOException) {
            throw StudySyncException(StudySyncFailure.Offline, "Offline or GitHub unreachable", error)
        }
        response.use {
            when {
                it.isSuccessful -> it.body?.string().orEmpty()
                it.code == 401 || it.code == 403 -> throw StudySyncException(StudySyncFailure.TokenRefused, "GitHub refused the token")
                it.code == 404 -> throw StudySyncException(StudySyncFailure.GistNotFound, "Gist not found")
                else -> throw StudySyncException(StudySyncFailure.Server, "GitHub error ${it.code}")
            }
        }
    }

    private fun String.urlSegment(): String = java.net.URLEncoder.encode(this, "UTF-8")

    companion object {
        private val defaultClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .callTimeout(60, TimeUnit.SECONDS)
                .build()
        }
    }
}
