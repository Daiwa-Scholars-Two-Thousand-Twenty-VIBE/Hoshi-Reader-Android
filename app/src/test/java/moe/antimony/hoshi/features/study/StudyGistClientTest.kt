package moe.antimony.hoshi.features.study

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class StudyGistClientTest {
    private val server = MockWebServer()
    private val token = "fake-test-token-never-shown-123"

    @Before fun start() = server.start()
    @After fun stop() = server.shutdown()

    private fun client() = StudyGistClient(token, apiBase = server.url("/"), clock = { 42 })
    private fun route(handler: (RecordedRequest) -> MockResponse) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = handler(request)
        }
    }

    @Test
    fun findsTheDrillGistOnPageTwoWithTheDrillsHeaders() = runTest {
        val others = (0 until 100).joinToString(",") { """{"id":"o$it","files":{"notes.md":{}}}""" }
        route { request ->
            when (request.path) {
                "/gists?per_page=100&page=1" -> MockResponse().setBody("[$others]")
                "/gists?per_page=100&page=2" -> MockResponse().setBody("""[{"id":"mine","files":{"${StudyGistFiles.DRILL_FILE}":{}}}]""")
                else -> MockResponse().setResponseCode(500)
            }
        }
        assertEquals("mine", client().findDrillGist())
        val first = server.takeRequest()
        assertEquals("Bearer $token", first.getHeader("Authorization"))
        assertEquals("application/vnd.github+json", first.getHeader("Accept"))
        assertEquals("2022-11-28", first.getHeader("X-GitHub-Api-Version"))
    }

    @Test
    fun readFollowsRawUrlWithoutTheTokenWhenTruncated() = runTest {
        val raw = server.url("/raw/log.json").toString()
        route { request ->
            when (request.path) {
                "/gists/g1?_=42" -> MockResponse().setBody(
                    """{"id":"g1","history":[{"version":"v2"},{"version":"v1"}],"files":{
                        "${StudyGistFiles.READING_LOG_FILE}":{"content":"{\"app\":\"shi","truncated":true,"raw_url":"$raw"},
                        "${StudyGistFiles.DRILL_FILE}":{"content":"{}"}}}""",
                )
                "/raw/log.json" -> MockResponse().setBody("""{"app":"shiori","kind":"reading-log"}""")
                else -> MockResponse().setResponseCode(500)
            }
        }
        val snapshot = client().read("g1", listOf(StudyGistFiles.READING_LOG_FILE, StudyGistFiles.CAPTURES_FILE))
        assertEquals(listOf("v2", "v1"), snapshot.versions)
        assertEquals("""{"app":"shiori","kind":"reading-log"}""", snapshot.files[StudyGistFiles.READING_LOG_FILE])
        assertNull(snapshot.files[StudyGistFiles.CAPTURES_FILE])
        server.takeRequest()
        assertNull(server.takeRequest().getHeader("Authorization"))
    }

    @Test
    fun writePatchesOnlyShioriFiles() = runTest {
        route { MockResponse().setBody("""{"id":"g1","history":[{"version":"new"},{"version":"old"}]}""") }
        val versions = client().write("g1", mapOf(StudyGistFiles.READING_LOG_FILE to "{\"a\":1}"))
        assertEquals(listOf("new", "old"), versions)
        val request = server.takeRequest()
        assertEquals("PATCH", request.method)
        assertEquals("/gists/g1", request.path)
        val files = Json.parseToJsonElement(request.body.readUtf8()).jsonObject.getValue("files").jsonObject
        assertEquals(setOf(StudyGistFiles.READING_LOG_FILE), files.keys)
        assertEquals("{\"a\":1}", files.getValue(StudyGistFiles.READING_LOG_FILE).jsonObject.getValue("content").jsonPrimitive.content)
    }

    @Test
    fun refusedTokenAndOfflineAreNamed() = runTest {
        route { MockResponse().setResponseCode(401) }
        try {
            client().checkToken(); fail()
        } catch (error: StudySyncException) {
            assertEquals(StudySyncFailure.TokenRefused, error.failure)
            assertEquals(false, error.message!!.contains(token))
        }
        try {
            // Nothing listens on port 1.
            StudyGistClient(token, apiBase = "http://127.0.0.1:1/".toHttpUrl()).checkToken(); fail()
        } catch (error: StudySyncException) {
            assertEquals(StudySyncFailure.Offline, error.failure)
        }
    }
}
