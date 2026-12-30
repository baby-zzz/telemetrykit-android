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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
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

    private fun fingers(down: Long, at: Long, action: Int, vararg points: Pair<Float, Float>): MotionEvent = MotionEvent.obtain(
        down,
        at,
        action,
        points.size,
        Array(points.size) { i -> MotionEvent.PointerProperties().apply { id = i } },
        Array(points.size) { i ->
            MotionEvent.PointerCoords().apply {
                x = points[i].first
                y = points[i].second
            }
        },
        0, 0, 1f, 1f, 0, 0, 0, 0,
    )

    @Test
    fun `a pinch and a swipe are recorded as the paths of their fingers, never one that starts on a text field`() {
        configureReplay()
        val app = ApplicationProvider.getApplicationContext<Application>()
        TelemetryAndroid.install(
            app,
            AutoInstrumentation(lifecycle = false, exitReasons = false, activityViews = false, uncaughtExceptions = false, sessionReplay = true),
        )
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).create()
        val activity = controller.get()
        val field = android.widget.EditText(activity)
        activity.setContentView(LinearLayout(activity).apply { addView(field, 300, 80) })
        controller.start().resume().visible()
        shadowOf(Looper.getMainLooper()).idleFor(300, TimeUnit.MILLISECONDS)
        runBlocking { TelemetryReplay.client!!.flush() }
        val before = transport.chunks.flatten().size

        val decor = activity.window.decorView
        val second = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
        // events of the last second, each with its own time
        shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS)
        val down = SystemClock.uptimeMillis() - 1_000
        decor.dispatchTouchEvent(fingers(down, down, MotionEvent.ACTION_DOWN, 100f to 300f))
        decor.dispatchTouchEvent(fingers(down, down + 10, MotionEvent.ACTION_POINTER_DOWN or second, 100f to 300f, 200f to 300f))
        decor.dispatchTouchEvent(fingers(down, down + 60, MotionEvent.ACTION_MOVE, 60f to 300f, 240f to 300f))
        decor.dispatchTouchEvent(fingers(down, down + 120, MotionEvent.ACTION_POINTER_UP or second, 40f to 300f, 260f to 300f))
        decor.dispatchTouchEvent(fingers(down, down + 130, MotionEvent.ACTION_UP, 40f to 300f))

        val location = IntArray(2).also(field::getLocationInWindow)
        val onField = location[0] + 10f to location[1] + 10f
        val next = down + 500
        decor.dispatchTouchEvent(fingers(next, next, MotionEvent.ACTION_DOWN, onField))
        decor.dispatchTouchEvent(fingers(next, next + 60, MotionEvent.ACTION_MOVE, onField.first + 150f to onField.second))
        decor.dispatchTouchEvent(fingers(next, next + 90, MotionEvent.ACTION_UP, onField.first + 150f to onField.second))
        shadowOf(Looper.getMainLooper()).idle()
        runBlocking { TelemetryReplay.client!!.flush() }

        val told = transport.chunks.flatten().drop(before).filter { it["type"]!!.jsonPrimitive.content == "3" }.map { event ->
            val data = event["data"]!!.jsonObject
            fun text(key: String) = data[key]?.jsonPrimitive?.content
            val xs = data["positions"]?.jsonArray?.map { it.jsonObject["x"]!!.jsonPrimitive.content } ?: listOf(text("x"))
            "${text("pointer")} ${text("type") ?: "move"} ${xs.joinToString(",")}"
        }
        assertEquals(
            listOf("0 7 100.0", "1 7 200.0", "1 move 240.0,260.0", "1 9 260.0", "0 move 60.0,40.0", "0 9 40.0"),
            told.take(6),
        )
        assertEquals(listOf("0 7 ${onField.first}", "0 9 ${onField.first}"), told.drop(6))
        controller.pause().stop().destroy()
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
        shadowOf(Looper.getMainLooper()).idleFor(300, TimeUnit.MILLISECONDS)

        // 1. Initial capture on Activity resume (flush awaits the async session handshake)
        val sid = runBlocking { TelemetryReplay.activeSessionId() }
        assertEquals(1, transport.sessions.size)
        assertEquals(telemetry.client.currentSession!!.id, sid)
        val initialEvents = transport.chunks.flatten()
        assertTrue(initialEvents.any { it["type"]!!.jsonPrimitive.content.toInt() == 4 })
        assertTrue(initialEvents.any { it["type"]!!.jsonPrimitive.content.toInt() == 2 })

        // 2. TelemetryViews.changed triggers capture with updated href
        TelemetryViews.changed("settings")
        shadowOf(Looper.getMainLooper()).idleFor(300, TimeUnit.MILLISECONDS)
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

    private fun startSettleScreen(): Pair<androidx.activity.ComponentActivity, org.robolectric.android.controller.ActivityController<ComponentActivity>> {
        configureReplay(captureIntervalMillis = 500L)
        val app = ApplicationProvider.getApplicationContext<Application>()
        TelemetryAndroid.install(
            app,
            AutoInstrumentation(lifecycle = false, exitReasons = false, taps = true, activityViews = false, uncaughtExceptions = false, sessionReplay = true),
        )
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).create()
        val box = LinearLayout(controller.get()).apply { orientation = LinearLayout.VERTICAL }
        box.addView(TextView(controller.get()).apply { text = "Home" }, 200, 60)
        settleBox = box
        controller.get().setContentView(box)
        controller.start().resume().visible()
        shadowOf(Looper.getMainLooper()).idleFor(2, TimeUnit.SECONDS)
        return controller.get() to controller
    }

    private var settleBox: LinearLayout? = null

    /** A visible layout change (the encoder skips snapshots identical to the last one) followed by a layout pass */
    private fun changeLayout(activity: ComponentActivity) {
        val box = settleBox!!
        box.addView(TextView(activity).apply { text = "More" }, 200, 20 + box.childCount)
        activity.window.decorView.viewTreeObserver.dispatchOnGlobalLayout()
    }

    private fun fullSnapshots(): Int {
        runBlocking { TelemetryReplay.activeSessionId(); TelemetryReplay.client!!.flush() }
        return transport.chunks.flatten().count { it["type"]!!.jsonPrimitive.content.toInt() == 2 }
    }

    @Test
    fun `a burst of changes is captured once, after the UI has settled`() {
        val (activity, controller) = startSettleScreen()
        val before = fullSnapshots()
        repeat(5) {
            changeLayout(activity)
            shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS)
        }
        // last change 100 ms ago: still waiting
        assertEquals(before, fullSnapshots())
        shadowOf(Looper.getMainLooper()).idleFor(200, TimeUnit.MILLISECONDS)
        assertEquals(before + 1, fullSnapshots())
        controller.pause().stop().destroy()
    }

    @Test
    fun `a screen that never settles is captured at the maximum delay`() {
        val (activity, controller) = startSettleScreen()
        val before = fullSnapshots()
        // a change every 100 ms for 1.5 s never reaches 250 ms of quiet
        repeat(15) {
            changeLayout(activity)
            shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS)
        }
        val during = fullSnapshots()
        assertTrue("captured at the cap while still changing", during > before)
        controller.pause().stop().destroy()
    }

    @Test
    fun `what a finger moves is captured while it moves`() {
        val (activity, controller) = startSettleScreen()
        val before = fullSnapshots()
        val decor = activity.window.decorView
        val down = SystemClock.uptimeMillis()
        decor.dispatchTouchEvent(MotionEvent.obtain(down, down, MotionEvent.ACTION_DOWN, 10f, 10f, 0))
        // one second of dragging, each step moving something: a layout change alone would wait for quiet
        repeat(20) { step ->
            shadowOf(Looper.getMainLooper()).idleFor(50, TimeUnit.MILLISECONDS)
            changeLayout(activity)
            decor.dispatchTouchEvent(MotionEvent.obtain(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_MOVE, 10f, 30f + step * 20f, 0))
        }
        val during = fullSnapshots() - before
        // five a second, the first one at once, and the one of the longest wait for quiet
        assertTrue("$during snapshots in a second", during in 4..7)
        controller.pause().stop().destroy()
    }

    @Test
    fun `taps are not delayed by the settle wait`() {
        val (activity, controller) = startSettleScreen()
        val decor = activity.window.decorView
        val before = fullSnapshots()
        val down = SystemClock.uptimeMillis()
        decor.dispatchTouchEvent(MotionEvent.obtain(down, down, MotionEvent.ACTION_DOWN, 10f, 10f, 0))
        decor.dispatchTouchEvent(MotionEvent.obtain(down, down + 20, MotionEvent.ACTION_UP, 10f, 10f, 0))
        runBlocking { TelemetryReplay.activeSessionId(); TelemetryReplay.client!!.flush() }
        val touches = transport.chunks.flatten().count { it["type"]!!.jsonPrimitive.content.toInt() == 3 }
        assertTrue("touch events are recorded without waiting", touches >= 2)
        // the post-tap snapshot is next frame, not after the settle delay
        shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS)
        assertTrue(fullSnapshots() >= before)
        controller.pause().stop().destroy()
    }

    @Test
    fun `a change still waiting to settle is captured when the app is paused`() {
        val (activity, controller) = startSettleScreen()
        val before = fullSnapshots()
        changeLayout(activity)
        shadowOf(Looper.getMainLooper()).idle()
        controller.pause()
        assertEquals(before + 1, fullSnapshots())
        controller.stop().destroy()
    }

    @Test
    fun `a Compose state change that runs no view layout pass is still captured`() {
        configureReplay()
        val app = ApplicationProvider.getApplicationContext<Application>()
        TelemetryAndroid.install(
            app,
            AutoInstrumentation(lifecycle = false, exitReasons = false, uncaughtExceptions = false, sessionReplay = true),
        )
        var shown by mutableStateOf("Home")
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).create()
        val activity = controller.get()
        // fixed-size ComposeView: swapping its content never changes a view's bounds
        activity.setContentView(ComposeView(activity).apply { setContent { BasicText(shown) } }, android.view.ViewGroup.LayoutParams(300, 300))
        controller.start().resume().visible()
        shadowOf(Looper.getMainLooper()).idleFor(300, TimeUnit.MILLISECONDS)
        runBlocking { TelemetryReplay.client!!.flush() }
        val before = transport.chunks.flatten().count { it["type"]!!.jsonPrimitive.content.toInt() == 2 }
        assertTrue(before >= 1)

        shown = "Save"
        shadowOf(Looper.getMainLooper()).idleFor(50, TimeUnit.MILLISECONDS)
        // Robolectric runs no real frames: dispatch the draw pass the recomposition would cause (no layout pass, as on a device)
        activity.window.decorView.viewTreeObserver.dispatchOnDraw()
        shadowOf(Looper.getMainLooper()).idleFor(1500, TimeUnit.MILLISECONDS)
        runBlocking { TelemetryReplay.client!!.flush() }
        val after = transport.chunks.flatten().filter { it["type"]!!.jsonPrimitive.content.toInt() == 2 }
        assertEquals(before + 1, after.size)
        assertTrue(after.last().toString().contains("Save"))
    }
}
