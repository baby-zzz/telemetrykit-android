package app.babyzzz.telemetrykit.replay

import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Verifies [OkHttpReplayTransport] wire headers, URLs, and lack of cookies/redirects against MockWebServer. */
class OkHttpReplayTransportTest {
    private val server = MockWebServer()

    @After
    fun stop() = server.shutdown()

    @Test
    fun `startSession posts JSON with Bearer authorization and no cookies`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"record":true,"token":"u-tok"}"""))
        val transport = OkHttpReplayTransport(server.url("/replay/ingest/").toString())

        val response = transport.startSession(
            "jwt-abc",
            ReplaySessionRequest("sess01", "baby-zzz", "1.0+1", "android", "development"),
        )
        assertEquals(200, response.status)
        assertEquals("""{"record":true,"token":"u-tok"}""", response.body)

        val recorded = server.takeRequest()
        assertEquals("POST", recorded.method)
        assertEquals("/replay/ingest/session", recorded.path)
        assertEquals("Bearer jwt-abc", recorded.getHeader("Authorization"))
        assertEquals("application/json", recorded.getHeader("Content-Type")?.substringBefore(";"))
        assertNull(recorded.getHeader("Cookie"))
        assertEquals(
            """{"sessionId":"sess01","app":"baby-zzz","version":"1.0+1","platform":"android","environment":"development"}""",
            recorded.body.readUtf8(),
        )
    }

    @Test
    fun `uploadChunk posts octet-stream with Replay authorization and seq query parameter`() = runTest {
        server.enqueue(MockResponse().setResponseCode(204))
        val transport = OkHttpReplayTransport(server.url("/replay/ingest").toString())
        val payload = ReplayJson.gzip("""[{"type":4,"timestamp":1,"data":{}}]""".toByteArray())

        val response = transport.uploadChunk("upload-hmac-token", seq = 7, gzippedBody = payload)
        assertEquals(204, response.status)

        val recorded = server.takeRequest()
        assertEquals("POST", recorded.method)
        assertEquals("/replay/ingest/chunk?seq=7", recorded.path)
        assertEquals("Replay upload-hmac-token", recorded.getHeader("Authorization"))
        assertEquals("application/octet-stream", recorded.getHeader("Content-Type"))
        assertNull(recorded.getHeader("Cookie"))
        assertArrayEquals(payload, recorded.body.readByteArray())
    }

    @Test
    fun `does not follow redirects`() = runTest {
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", server.url("/elsewhere").toString()))
        val transport = OkHttpReplayTransport(server.url("/replay/ingest").toString())

        val response = transport.uploadChunk("tok", 0, byteArrayOf(1, 2, 3))
        assertEquals(302, response.status)
        assertEquals(1, server.requestCount)
    }
}
