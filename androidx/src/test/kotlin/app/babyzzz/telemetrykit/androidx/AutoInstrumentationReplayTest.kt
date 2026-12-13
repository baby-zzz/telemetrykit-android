package app.babyzzz.telemetrykit.androidx

import android.app.Application
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.babyzzz.telemetrykit.InMemoryTelemetryStore
import app.babyzzz.telemetrykit.replay.ReplayConfiguration
import app.babyzzz.telemetrykit.replay.ReplayHttpResponse
import app.babyzzz.telemetrykit.replay.ReplaySessionRequest
import app.babyzzz.telemetrykit.replay.ReplayTransport
import app.babyzzz.telemetrykit.replay.TelemetryReplay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.io.ByteArrayInputStream
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

@RunWith(RobolectricTestRunner::class)
class AutoInstrumentationReplayTest {
    private class RecordingReplayTransport : ReplayTransport {
        val sessions = mutableListOf<ReplaySessionRequest>()
        val chunks = mutableListOf<List<kotlinx.serialization.json.JsonObject>>()

        override suspend fun startSession(accessToken: String, request: ReplaySessionRequest): ReplayHttpResponse {
            sessions += request
            return ReplayHttpResponse(
                200,
                """{"record":true,"token":"upload-tok","expiresAt":9999999999,"maxSessionBytes":5242880,"maxChunkBytes":262144}""",
            )
        }

        override suspend fun uploadChunk(uploadToken: String, seq: Int, gzippedBody: ByteArray): ReplayHttpResponse {
            val jsonText = GZIPInputStream(ByteArrayInputStream(gzippedBody)).use { it.readBytes().decodeToString() }
            val arr = Json.parseToJsonElement(jsonText).jsonArray
            chunks += arr.map { it.jsonObject }
            return ReplayHttpResponse(204)
        }
    }

    private lateinit var telemetry: TestTelemetry
    private lateinit var transport: RecordingReplayTransport

    @Before
    fun setUp() {
        TapReporter.resetForTest()
        TelemetryViews.resetForTest()
        TelemetryAndroid.resetForTest()
        TelemetryReplay.install(null)
        telemetry = TestTelemetry()
        telemetry.client.touchSession()
        transport = RecordingReplayTransport()
    }

    @After
    fun tearDown() {
        TelemetryAndroid.resetForTest()
        TelemetryReplay.install(null)
        telemetry.close()
    }

    private fun configureReplay(captureIntervalMillis: Long = 500L) {
        TelemetryReplay.configure(
            ReplayConfiguration(
                ingestUrl = "https://replay.example/ingest",
                accessTokenProvider = { "jwt-token" },
                safeLabels = setOf("Home", "Save"),
                captureIntervalMillis = captureIntervalMillis,
                flushDelayMillis = 60_000L,
            ),
            InMemoryTelemetryStore(),
            transport,
        )
        TelemetryReplay.setOptIn(true)
    }

    @Test
    fun `sessionReplay defaults to false and does not capture when disabled`() {
        configureReplay()
        val app = ApplicationProvider.getApplicationContext<Application>()
        TelemetryAndroid.install(app, AutoInstrumentation(lifecycle = false, exitReasons = false, uncaughtExceptions = false))

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).create()
        controller.get().setContentView(TextView(controller.get()).apply { text = "Home" })
        controller.start().resume().visible()
        shadowOf(Looper.getMainLooper()).idle()

        assertNull(runBlocking { TelemetryReplay.activeSessionId() })
        assertTrue(transport.sessions.isEmpty())
        assertTrue(transport.chunks.isEmpty())
    }

    @Test
    fun `captures on resume, TelemetryViews, TapWindowCallback touch + next frame, and throttles layout bursts`() {
        configureReplay(captureIntervalMillis = 500L)
        val app = ApplicationProvider.getApplicationContext<Application>()
        TelemetryAndroid.install(
            app,
            AutoInstrumentation(
                lifecycle = false,
                exitReasons = false,
                taps = true,
                activityViews = false,
                uncaughtExceptions = false,
                sessionReplay = true,
            ),
        )

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).create()
        val activity = controller.get()
        val container = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val label = TextView(activity).apply { text = "Home" }
        container.addView(label, 200, 60)
        val composeView = ComposeView(activity).apply {
            setContent {
                Column {
                    Box(Modifier.size(80.dp).testTag("save-btn").clickable(role = Role.Button) {})
                    BasicText("Home")
                }
            }
        }
        container.addView(composeView, 300, 300)
        activity.setContentView(container)

        controller.start().resume().visible()
        shadowOf(Looper.getMainLooper()).idle()

        // 1. Initial capture on Activity resume (flush awaits the async session handshake)
        val sid = runBlocking { TelemetryReplay.activeSessionId() }
        assertEquals(1, transport.sessions.size)
        assertEquals(telemetry.client.currentSession!!.id, sid)
        val initialEvents = transport.chunks.flatten()
        assertTrue(initialEvents.any { it["type"]!!.jsonPrimitive.content.toInt() == 4 })
        assertTrue(initialEvents.any { it["type"]!!.jsonPrimitive.content.toInt() == 2 })

        // 2. TelemetryViews.changed triggers capture with updated href
        TelemetryViews.changed("settings")
        shadowOf(Looper.getMainLooper()).idle()
        val afterView = runBlocking {
            TelemetryReplay.client!!.flush()
            transport.chunks.last()
        }
        val metaEvent = afterView.first { it["type"]!!.jsonPrimitive.content.toInt() == 4 }
        assertEquals("app://settings", metaEvent["data"]!!.jsonObject["href"]!!.jsonPrimitive.content)

        // 3. TapWindowCallback records TouchStart + TouchEnd + Click AND preserves Compose click telemetry
        shadowOf(Looper.getMainLooper()).idleFor(600, TimeUnit.MILLISECONDS)
        val decor = activity.window.decorView
        val root = TapSemantics.roots(decor).first()
        val location = IntArray(2)
        (root as View).getLocationInWindow(location)
        val x = location[0] + 40f
        val y = location[1] + 40f
        val down = SystemClock.uptimeMillis()
        decor.dispatchTouchEvent(MotionEvent.obtain(down, down, MotionEvent.ACTION_DOWN, x, y, 0))
        decor.dispatchTouchEvent(MotionEvent.obtain(down, down + 20, MotionEvent.ACTION_UP, x, y, 0))
        shadowOf(Looper.getMainLooper()).idle()

        // Both click tracking and replay touch events fired
        assertEquals(1, telemetry.events().count { it.name == "click" })
        runBlocking { TelemetryReplay.client!!.flush() }
        val touchEvents = transport.chunks.flatten().filter { it["type"]!!.jsonPrimitive.content.toInt() == 3 }
        val interactionTypes = touchEvents.map { it["data"]!!.jsonObject["type"]!!.jsonPrimitive.content.toInt() }
        assertTrue(7 in interactionTypes) // TouchStart
        assertTrue(9 in interactionTypes) // TouchEnd
        assertTrue(2 in interactionTypes) // Click

        // 4. Rapid layout bursts within captureIntervalMillis throttle to trailing capture and stop cleanly when idle
        val chunksBeforeLayout = transport.chunks.size
        container.addView(TextView(activity).apply { text = "Dynamic1" }, 200, 60)
        decor.viewTreeObserver.dispatchOnGlobalLayout()
        container.addView(TextView(activity).apply { text = "Dynamic2" }, 200, 60)
        decor.viewTreeObserver.dispatchOnGlobalLayout()
        shadowOf(Looper.getMainLooper()).idleFor(600, TimeUnit.MILLISECONDS)
        runBlocking { TelemetryReplay.client!!.flush() }
        assertTrue(transport.chunks.size > chunksBeforeLayout)

        // Idle screen produces zero additional chunks over time
        val chunksWhenIdle = transport.chunks.size
        shadowOf(Looper.getMainLooper()).idleFor(5, TimeUnit.SECONDS)
        runBlocking { TelemetryReplay.client!!.flush() }
        assertEquals(chunksWhenIdle, transport.chunks.size)

        controller.pause().stop().destroy()
    }
}
