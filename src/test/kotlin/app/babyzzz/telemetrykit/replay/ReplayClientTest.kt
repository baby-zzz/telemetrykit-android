package app.babyzzz.telemetrykit.replay

import app.babyzzz.telemetrykit.FakeClock
import app.babyzzz.telemetrykit.InMemoryTelemetryStore
import app.babyzzz.telemetrykit.RecordingTransport
import app.babyzzz.telemetrykit.Telemetry
import app.babyzzz.telemetrykit.TelemetryClient
import app.babyzzz.telemetrykit.TelemetryFixtures
import app.babyzzz.telemetrykit.TelemetryKitInfo
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.zip.GZIPInputStream

@OptIn(ExperimentalCoroutinesApi::class)
class ReplayClientTest {
    private class FakeReplayTransport : ReplayTransport {
        val sessionRequests = mutableListOf<Pair<String, ReplaySessionRequest>>()
        val chunkUploads = mutableListOf<Triple<String, Int, ByteArray>>()
        var sessionResponses = ArrayDeque<ReplayHttpResponse>()
        var chunkResponses = ArrayDeque<ReplayHttpResponse>()
        var sessionFailure: Exception? = null
        var chunkFailure: Exception? = null

        fun respondSession(status: Int, body: String?) {
            sessionResponses.addLast(ReplayHttpResponse(status, body))
        }

        fun respondChunk(vararg statuses: Int) {
            for (s in statuses) chunkResponses.addLast(ReplayHttpResponse(s, null))
        }

        override suspend fun startSession(accessToken: String, request: ReplaySessionRequest): ReplayHttpResponse {
            sessionRequests += accessToken to request
            sessionFailure?.let { throw it }
            return sessionResponses.removeFirstOrNull() ?: ReplayHttpResponse(
                200,
                """{"record":true,"token":"tok-1","expiresAt":9999999999,"maxSessionBytes":5242880,"maxChunkBytes":262144,"bytesUsed":0,"nextSeq":0}""",
            )
        }

        override suspend fun uploadChunk(uploadToken: String, seq: Int, gzippedBody: ByteArray): ReplayHttpResponse {
            chunkUploads += Triple(uploadToken, seq, gzippedBody)
            chunkFailure?.let { throw it }
            return chunkResponses.removeFirstOrNull() ?: ReplayHttpResponse(204, null)
        }

        fun gunzippedChunks(): List<String> = chunkUploads.map { (_, _, bytes) ->
            assertEquals(0x1f.toByte(), bytes[0])
            assertEquals(0x8b.toByte(), bytes[1])
            GZIPInputStream(ByteArrayInputStream(bytes)).use { it.readBytes().decodeToString() }
        }
    }

    private fun snapshot(ts: Long = 1_000L, label: String = "Home", width: Int = 400, id: String? = null) = WireframeSnapshot(
        timestampMs = ts,
        viewportWidth = width,
        viewportHeight = 800,
        screenName = label,
        roots = listOf(
            WireframeNode(
                id = 1,
                role = WireframeRole.TEXT,
                rect = WireframeRect(0f, 0f, 100f, 40f),
                identifier = id,
                label = label,
            ),
        ),
    )

    @After
    fun tearDown() {
        TelemetryReplay.install(null)
        Telemetry.install(null)
    }

    @Test
    fun `off by default and requires opt-in, token, sessionId, and no pauses`() = runTest {
        val store = InMemoryTelemetryStore()
        val transport = FakeReplayTransport()
        var accessToken: String? = "bearer-1"
        var sid: String? = "sess000001"
        val client = ReplayClient(
            configuration = ReplayConfiguration(
                ingestUrl = "https://replay.example/ingest",
                accessTokenProvider = { accessToken },
                safeLabels = setOf("Home"),
            ),
            store = store,
            transport = transport,
            scope = backgroundScope,
            sessionIdProvider = { sid },
            metadataProvider = { ReplayMetadata("my-app", "1.0+1", "android", "development") },
        )

        assertFalse(client.isOptedIn)
        assertFalse(client.shouldCapture())
        client.submitSnapshot(snapshot())
        assertTrue(client.flush())
        assertTrue(transport.sessionRequests.isEmpty())

        client.setOptIn(true)
        assertTrue(client.shouldCapture())
        assertEquals("true", store.getString("session_replay_opt_in"))

        accessToken = null
        assertFalse(client.shouldCapture())
        accessToken = "bearer-1"

        sid = null
        assertFalse(client.shouldCapture())
        sid = "sess000001"

        client.pause("camera")
        assertFalse(client.shouldCapture())
        client.resume("camera")
        assertTrue(client.shouldCapture())
    }

    @Test
    fun `the session request says which device records, and nothing when it is not known`() = runTest {
        suspend fun requestWith(device: ReplayDevice?): ReplaySessionRequest {
            val transport = FakeReplayTransport()
            val client = ReplayClient(
                configuration = ReplayConfiguration(
                    ingestUrl = "https://replay.example/ingest", optInDefault = true, accessTokenProvider = { "bearer-1" }, device = device,
                ),
                store = InMemoryTelemetryStore(),
                transport = transport,
                scope = backgroundScope,
                sessionIdProvider = { "sess000001" },
                metadataProvider = { ReplayMetadata("my-app", "1.0+1", "wearos", "development") },
            )
            client.submitSnapshot(snapshot())
            client.flush()
            return transport.sessionRequests.first().second
        }
        val watch = requestWith(ReplayDevice(ReplayDevice.FORM_WATCH, ReplayDevice.SHAPE_ROUND))
        assertEquals("watch", watch.formFactor)
        assertEquals("round", watch.screenShape)
        assertEquals("telemetrykit-android", watch.sdkName)
        assertEquals(TelemetryKitInfo.VERSION, watch.sdkVersion)
        val unknown = ReplayJson.codec.encodeToString(ReplaySessionRequest.serializer(), requestWith(null))
        assertFalse(unknown, "formFactor" in unknown || "screenShape" in unknown)
    }

    @Test
    fun `handshake emits session_replay event and uploads gzipped rrweb chunk`() = runTest {
        val faroTransport = RecordingTransport()
        val clock = FakeClock(millis = 1_765_570_000_000L)
        val store = InMemoryTelemetryStore()
        val faro = TelemetryFixtures.client(backgroundScope, faroTransport, remote = TelemetryClient.RemoteGate.ENABLED, clock = clock, store = store)
        faro.touchSession()
        Telemetry.install(faro)

        val replayTransport = FakeReplayTransport()
        TelemetryReplay.configure(
            ReplayConfiguration(
                ingestUrl = "https://replay.example/ingest/",
                accessTokenProvider = { "access-jwt-token" },
                safeLabels = setOf("Home"),
                flushDelayMillis = 10_000L,
            ),
            store,
            replayTransport,
        )
        TelemetryReplay.setOptIn(true)
        assertTrue(TelemetryReplay.isAvailable())
        assertTrue(TelemetryReplay.isOptedIn())

        TelemetryReplay.recordSnapshot(snapshot(ts = 1_765_570_000_100L))
        runCurrent()

        // Handshake executed with Bearer token and emitted session_replay event
        assertEquals(1, replayTransport.sessionRequests.size)
        val (bearer, req) = replayTransport.sessionRequests.single()
        assertEquals("access-jwt-token", bearer)
        assertEquals(faro.currentSession!!.id, req.sessionId)
        assertEquals("my-app", req.app)
        assertEquals("android", req.platform)

        faro.flush()
        val faroEvents = faroTransport.payloads().flatMap { it.events.orEmpty() }
        assertTrue(faroEvents.any { it.name == "session_replay" && it.attributes?.get("replay_session_id") == req.sessionId })

        // Nothing uploaded yet before flushDelayMillis
        assertTrue(replayTransport.chunkUploads.isEmpty())

        // Advance timer past 10s -> flushes buffered events
        advanceTimeBy(10_001L)
        runCurrent()
        assertEquals(1, replayTransport.chunkUploads.size)
        assertEquals("tok-1", replayTransport.chunkUploads.single().first)
        assertEquals(0, replayTransport.chunkUploads.single().second)

        val decoded = Json.parseToJsonElement(replayTransport.gunzippedChunks().single()).jsonArray
        assertEquals(2, decoded.size) // Meta + FullSnapshot
        assertEquals(4, decoded[0].jsonObject["type"]!!.jsonPrimitive.content.toInt())
        assertEquals(2, decoded[1].jsonObject["type"]!!.jsonPrimitive.content.toInt())

        assertEquals(faro.currentSession!!.id, TelemetryReplay.activeSessionId())
    }

    @Test
    fun `sampling refusal marks session declined and drops buffered events`() = runTest {
        val store = InMemoryTelemetryStore()
        val transport = FakeReplayTransport()
        transport.respondSession(200, """{"record":false,"reason":"sampling"}""")
        var startedCount = 0
        val client = ReplayClient(
            configuration = ReplayConfiguration(
                ingestUrl = "https://replay.example/ingest",
                accessTokenProvider = { "bearer-1" },
                safeLabels = setOf("Home"),
            ),
            store = store,
            transport = transport,
            scope = backgroundScope,
            sessionIdProvider = { "sess000001" },
            metadataProvider = { ReplayMetadata("app", "1.0", "android", "dev") },
            onSessionStarted = { startedCount++ },
        )
        client.setOptIn(true)
        client.submitSnapshot(snapshot())
        runCurrent()

        assertEquals(0, startedCount)
        assertFalse(client.shouldCapture())
        assertEquals(0, client.bufferedEventCount)
        assertTrue(transport.chunkUploads.isEmpty())
        assertNull(client.activeSessionId())
    }

    @Test
    fun `deduplicates identical snapshots and flushes at flushBytes threshold`() = runTest {
        val store = InMemoryTelemetryStore()
        val transport = FakeReplayTransport()
        val client = ReplayClient(
            configuration = ReplayConfiguration(
                ingestUrl = "https://replay.example/ingest",
                accessTokenProvider = { "bearer-1" },
                safeLabels = setOf("Home", "Next"),
                flushBytes = 100, // small threshold triggers immediate flush on first snapshot
                flushDelayMillis = 60_000L,
            ),
            store = store,
            transport = transport,
            scope = backgroundScope,
            sessionIdProvider = { "sess000001" },
            metadataProvider = { ReplayMetadata("app", "1.0", "android", "dev") },
        )
        client.setOptIn(true)

        client.submitSnapshot(snapshot(ts = 1_000L, label = "Home"))
        runCurrent()
        assertEquals(1, transport.chunkUploads.size)

        // Identical snapshot with new timestamp is dropped
        client.submitSnapshot(snapshot(ts = 2_000L, label = "Home"))
        runCurrent()
        assertEquals(0, client.bufferedEventCount)
        assertEquals(1, transport.chunkUploads.size)

        // Distinct snapshot triggers upload seq=1
        client.submitSnapshot(snapshot(ts = 3_000L, label = "Next"))
        runCurrent()
        assertEquals(2, transport.chunkUploads.size)
        assertEquals(1, transport.chunkUploads[1].second)
    }

    @Test
    fun `tripwire rejects JWTs and inline media data URIs before upload`() = runTest {
        val store = InMemoryTelemetryStore()
        val transport = FakeReplayTransport()
        val jwtLike = "eyJhbGciOiJSUzI1NiJ9.eyJzdWIiOiJ1c2VyLTEifQ.sig"
        val imgLike = "data:image/png;base64," + "A".repeat(250)
        val audioLike = "data:audio/webm;base64,AAAA"

        assertFalse(ReplayTripwire.isSafe("""[{"type":2,"timestamp":1,"data":{"t":"$jwtLike"}}]""", 1))
        assertFalse(ReplayTripwire.isSafe("""[{"type":2,"timestamp":1,"data":{"t":"$imgLike"}}]""", 1))
        assertFalse(ReplayTripwire.isSafe("""[{"type":2,"timestamp":1,"data":{"t":"$audioLike"}}]""", 1))
        assertTrue(ReplayTripwire.isSafe("""[{"type":2,"timestamp":1,"data":{"t":"ok"}}]""", 1))

        // Even if a label somehow matched a safeLabels entry containing a JWT, client tripwire blocks the chunk
        val client = ReplayClient(
            configuration = ReplayConfiguration(
                ingestUrl = "https://replay.example/ingest",
                accessTokenProvider = { "bearer-1" },
                safeLabels = setOf(jwtLike),
            ),
            store = store,
            transport = transport,
            scope = backgroundScope,
            sessionIdProvider = { "sess000001" },
            metadataProvider = { ReplayMetadata("app", "1.0", "android", "dev") },
        )
        client.setOptIn(true)
        client.submitSnapshot(snapshot(label = jwtLike))
        assertFalse(client.flush())
        assertTrue(transport.chunkUploads.isEmpty())
        assertFalse(client.shouldCapture())
    }

    @Test
    fun `401 re-authenticates once and retries chunk, 429 stops session`() = runTest {
        val store = InMemoryTelemetryStore()
        val transport = FakeReplayTransport()
        transport.respondSession(200, """{"record":true,"token":"tok-old","expiresAt":9999999999,"maxSessionBytes":500000,"maxChunkBytes":262144}""")
        transport.respondSession(200, """{"record":true,"token":"tok-new","expiresAt":9999999999,"maxSessionBytes":500000,"maxChunkBytes":262144}""")
        transport.respondChunk(401, 204, 429)

        val client = ReplayClient(
            configuration = ReplayConfiguration(
                ingestUrl = "https://replay.example/ingest",
                accessTokenProvider = { "bearer-1" },
                safeLabels = setOf("Home", "Second"),
            ),
            store = store,
            transport = transport,
            scope = backgroundScope,
            sessionIdProvider = { "sess000001" },
            metadataProvider = { ReplayMetadata("app", "1.0", "android", "dev") },
        )
        client.setOptIn(true)
        client.submitSnapshot(snapshot(label = "Home"))
        runCurrent()

        assertTrue(client.flush())
        assertEquals(2, transport.chunkUploads.size)
        assertEquals("tok-old", transport.chunkUploads[0].first)
        assertEquals("tok-new", transport.chunkUploads[1].first)
        assertEquals(0, transport.chunkUploads[1].second)

        // Next chunk gets 429 -> stops session
        client.submitSnapshot(snapshot(ts = 2_000L, label = "Second"))
        assertFalse(client.flush())
        assertFalse(client.shouldCapture())
    }

    @Test
    fun `pause flushes prior events and blocks capture until all pause reasons clear`() = runTest {
        val store = InMemoryTelemetryStore()
        val transport = FakeReplayTransport()
        val client = ReplayClient(
            configuration = ReplayConfiguration(
                ingestUrl = "https://replay.example/ingest",
                accessTokenProvider = { "bearer-1" },
                safeLabels = setOf("Home", "Camera", "After"),
            ),
            store = store,
            transport = transport,
            scope = backgroundScope,
            sessionIdProvider = { "sess000001" },
            metadataProvider = { ReplayMetadata("app", "1.0", "android", "dev") },
        )
        client.setOptIn(true)
        client.submitSnapshot(snapshot(label = "Home"))
        runCurrent()

        client.pause("camera")
        client.pause("privacy-modal")
        runCurrent()
        // Buffered "Home" was flushed on pause
        assertEquals(1, transport.chunkUploads.size)

        // Ignored while paused
        client.submitSnapshot(snapshot(ts = 2_000L, label = "Camera"))
        assertEquals(0, client.bufferedEventCount)

        client.resume("camera")
        assertFalse(client.shouldCapture()) // still paused for privacy-modal

        client.resume("privacy-modal")
        assertTrue(client.shouldCapture())
        client.submitSnapshot(snapshot(ts = 3_000L, label = "After"))
        assertTrue(client.flush())
        assertEquals(2, transport.chunkUploads.size)
    }

    @Test
    fun `opt-out and sign-out immediately discard buffer and activeSessionId returns null`() = runTest {
        val store = InMemoryTelemetryStore()
        val transport = FakeReplayTransport()
        val client = ReplayClient(
            configuration = ReplayConfiguration(
                ingestUrl = "https://replay.example/ingest",
                accessTokenProvider = { "bearer-1" },
                safeLabels = setOf("Home", "Two"),
            ),
            store = store,
            transport = transport,
            scope = backgroundScope,
            sessionIdProvider = { "sess000001" },
            metadataProvider = { ReplayMetadata("app", "1.0", "android", "dev") },
        )
        client.setOptIn(true)
        client.submitSnapshot(snapshot(label = "Home"))
        assertTrue(client.bufferedEventCount > 0)

        client.setOptIn(false)
        assertEquals(0, client.bufferedEventCount)
        assertNull(client.activeSessionId())
        assertTrue(transport.chunkUploads.isEmpty())

        // Re-enable, upload one chunk, then sign out
        client.setOptIn(true)
        client.submitSnapshot(snapshot(label = "Home"))
        assertEquals("sess000001", client.activeSessionId())

        client.submitSnapshot(snapshot(ts = 2_000L, label = "Two"))
        assertTrue(client.bufferedEventCount > 0)
        client.onSignOut()
        assertEquals(0, client.bufferedEventCount)
        assertNull(client.activeSessionId())
    }

    @Test
    fun `maxBufferBytes overflow stops session and transient IOException keeps events`() = runTest {
        val store = InMemoryTelemetryStore()
        val transport = FakeReplayTransport()
        transport.chunkFailure = IOException("offline")

        val client = ReplayClient(
            configuration = ReplayConfiguration(
                ingestUrl = "https://replay.example/ingest",
                accessTokenProvider = { "bearer-1" },
                safeLabels = setOf("Home"),
                maxBufferBytes = 8_192,
            ),
            store = store,
            transport = transport,
            scope = backgroundScope,
            sessionIdProvider = { "sess000001" },
            metadataProvider = { ReplayMetadata("app", "1.0", "android", "dev") },
        )
        client.setOptIn(true)
        client.submitSnapshot(snapshot(label = "Home"))
        assertFalse(client.flush())
        // Kept in buffer after transient IOException
        assertEquals(2, client.bufferedEventCount)

        // Now succeeds once network recovers
        transport.chunkFailure = null
        assertTrue(client.flush())
        assertEquals(0, client.bufferedEventCount)
        assertEquals(2, transport.chunkUploads.size)

        // Overflow drops buffer and declines session
        val tinyClient = ReplayClient(
            configuration = ReplayConfiguration(
                ingestUrl = "https://replay.example/ingest",
                accessTokenProvider = { "bearer-1" },
                maxBufferBytes = 50,
            ),
            store = InMemoryTelemetryStore(),
            transport = transport,
            scope = backgroundScope,
            sessionIdProvider = { "sess000002" },
            metadataProvider = { ReplayMetadata("app", "1.0", "android", "dev") },
        )
        tinyClient.setOptIn(true)
        tinyClient.submitSnapshot(snapshot())
        assertEquals(0, tinyClient.bufferedEventCount)
        assertFalse(tinyClient.shouldCapture())
    }

    @Test
    fun `session rotation flushes previous session and starts fresh sequence`() = runTest {
        val store = InMemoryTelemetryStore()
        val transport = FakeReplayTransport()
        var currentSid = "sess000001"
        val client = ReplayClient(
            configuration = ReplayConfiguration(
                ingestUrl = "https://replay.example/ingest",
                accessTokenProvider = { "bearer-1" },
                safeLabels = setOf("Screen1", "Screen2"),
            ),
            store = store,
            transport = transport,
            scope = backgroundScope,
            sessionIdProvider = { currentSid },
            metadataProvider = { ReplayMetadata("app", "1.0", "android", "dev") },
        )
        client.setOptIn(true)
        client.submitSnapshot(snapshot(label = "Screen1"))
        runCurrent()

        currentSid = "sess000002"
        client.submitSnapshot(snapshot(ts = 2_000L, label = "Screen2"))
        runCurrent()
        assertTrue(client.flush())

        assertEquals(2, transport.sessionRequests.size)
        assertEquals("sess000001", transport.sessionRequests[0].second.sessionId)
        assertEquals("sess000002", transport.sessionRequests[1].second.sessionId)
        assertEquals(2, transport.chunkUploads.size)
        assertEquals(0, transport.chunkUploads[0].second)
        assertEquals(0, transport.chunkUploads[1].second)
    }

    @Test
    fun `pre-emptive token refresh triggers before upload when within 60s of expiry`() = runTest {
        val clock = FakeClock(millis = 1_000_000L)
        val store = InMemoryTelemetryStore()
        val transport = FakeReplayTransport()
        transport.respondSession(200, """{"record":true,"token":"tok-1","expiresAt":1050,"maxSessionBytes":500000,"maxChunkBytes":262144}""")
        transport.respondSession(200, """{"record":true,"token":"tok-2","expiresAt":5000,"maxSessionBytes":500000,"maxChunkBytes":262144}""")

        val client = ReplayClient(
            configuration = ReplayConfiguration(
                ingestUrl = "https://replay.example/ingest",
                accessTokenProvider = { "bearer-1" },
                safeLabels = setOf("Home"),
            ),
            store = store,
            transport = transport,
            scope = backgroundScope,
            sessionIdProvider = { "sess000001" },
            metadataProvider = { ReplayMetadata("app", "1.0", "android", "dev") },
            now = clock.now,
        )
        client.setOptIn(true)
        client.submitSnapshot(snapshot(label = "Home"))
        runCurrent()

        assertTrue(client.flush())
        assertEquals(2, transport.sessionRequests.size)
        assertEquals("tok-2", transport.chunkUploads.single().first)
    }
}
