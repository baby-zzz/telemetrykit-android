package app.babyzzz.telemetrykit.androidx

import android.app.Activity
import android.app.Application
import android.os.PowerManager
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class DeviceButtonsTest {
    private lateinit var telemetry: TestTelemetry

    class KeyActivity : ComponentActivity() {
        val keys = mutableListOf<Int>()

        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            keys += event.action
            return true
        }
    }

    @Before
    fun setUp() {
        TelemetryAndroid.resetForTest()
        telemetry = TestTelemetry()
    }

    @After
    fun tearDown() = telemetry.close()

    private fun <T : Activity> launch(type: Class<T>, buttons: Boolean = true): T {
        TelemetryAndroid.install(
            ApplicationProvider.getApplicationContext<Application>(),
            AutoInstrumentation(lifecycle = false, exitReasons = false, uncaughtExceptions = false, activityViews = false, buttons = buttons),
        )
        return Robolectric.buildActivity(type).setup().get()
    }

    private fun Activity.key(code: Int, held: Long, repeats: Int = 0) {
        val down = SystemClock.uptimeMillis()
        for (i in 0..repeats) window.decorView.dispatchKeyEvent(KeyEvent(down, down + i, KeyEvent.ACTION_DOWN, code, i))
        window.decorView.dispatchKeyEvent(KeyEvent(down, down + held, KeyEvent.ACTION_UP, code, 0))
    }

    private fun Activity.scroll(amount: Float, time: Long, source: Int = InputDevice.SOURCE_ROTARY_ENCODER) {
        val properties = arrayOf(MotionEvent.PointerProperties().apply { id = 0 })
        val coords = arrayOf(MotionEvent.PointerCoords().apply { setAxisValue(MotionEvent.AXIS_SCROLL, amount) })
        window.decorView.dispatchGenericMotionEvent(
            MotionEvent.obtain(time, time, MotionEvent.ACTION_SCROLL, 1, properties, coords, 0, 0, 1f, 1f, 0, 0, source, 0),
        )
    }

    private fun pressed() = telemetry.events().filter { it.name == "device_button" }.map { it.attributes.orEmpty() }

    @Test
    fun `a press and a long press of a volume key, once each, and the app still gets the keys`() {
        val activity = launch(KeyActivity::class.java)
        activity.key(KeyEvent.KEYCODE_VOLUME_UP, held = 90)
        activity.key(KeyEvent.KEYCODE_VOLUME_DOWN, held = 1_200, repeats = 5)
        assertEquals(
            listOf(
                mapOf("button" to "volume_up", "action" to "press", "duration_ms" to "90"),
                mapOf("button" to "volume_down", "action" to "long_press", "duration_ms" to "1200"),
            ),
            pressed(),
        )
        assertEquals(2 + 7, activity.keys.size)
    }

    @Test
    fun `a watch's multifunction buttons`() {
        val activity = launch(KeyActivity::class.java)
        for (code in listOf(KeyEvent.KEYCODE_STEM_PRIMARY, KeyEvent.KEYCODE_STEM_1, KeyEvent.KEYCODE_STEM_2, KeyEvent.KEYCODE_STEM_3)) activity.key(code, held = 50)
        assertEquals(listOf("stem_primary", "stem_1", "stem_2", "stem_3"), pressed().map { it["button"] })
    }

    @Test
    fun `other keys, and a key that went down elsewhere, are not reported`() {
        val activity = launch(KeyActivity::class.java)
        activity.key(KeyEvent.KEYCODE_A, held = 50)
        activity.key(KeyEvent.KEYCODE_ENTER, held = 50)
        val now = SystemClock.uptimeMillis()
        activity.window.decorView.dispatchKeyEvent(KeyEvent(now, now + 50, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_STEM_1, 0))
        assertEquals(emptyList<Map<String, String>>(), pressed())
    }

    @Test
    fun `turning the crown, not another scroll`() {
        val activity = launch(ComponentActivity::class.java)
        for (i in 0..5) activity.scroll(1f, 1_000L + i * 20)
        activity.scroll(-1f, 3_000L)
        activity.scroll(-1f, 9_000L, source = InputDevice.SOURCE_MOUSE)
        assertEquals(
            listOf("up", "down").map { mapOf("button" to "crown", "action" to "turn", "direction" to it) },
            pressed(),
        )
    }

    @Test
    fun `the app leaving the screen, and whether the screen went off`() {
        TelemetryAndroid.install(
            ApplicationProvider.getApplicationContext<Application>(),
            AutoInstrumentation(lifecycle = false, exitReasons = false, uncaughtExceptions = false, activityViews = false),
        )
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val power = shadowOf(controller.get().getSystemService(PowerManager::class.java))
        controller.recreate()
        controller.pause().stop()
        controller.restart().resume()
        power.turnScreenOn(false)
        controller.pause().stop()
        assertEquals(listOf("left", "screen_off"), telemetry.events().filter { it.name == "app_left" }.map { it.attributes?.get("reason") })
    }

    @Test
    fun `switched off, nothing is reported`() {
        val activity = launch(KeyActivity::class.java, buttons = false)
        activity.key(KeyEvent.KEYCODE_VOLUME_UP, held = 90)
        assertEquals(emptyList<Map<String, String>>(), pressed())
        assertEquals(2, activity.keys.size)
    }

    @Test
    fun `crown turns - start, change of direction, once per second while it goes on`() {
        val turns = CrownTurns()
        assertNull(turns.turned(0f, 0))
        assertEquals("up", turns.turned(1f, 0))
        assertNull(turns.turned(1f, 100))
        assertNull("jitter", turns.turned(-1f, 200))
        assertEquals("down", turns.turned(-1f, 300))
        assertNull(turns.turned(-1f, 600))
        assertNull(turns.turned(-1f, 950))
        assertEquals("goes on", "down", turns.turned(-1f, 1_300))
        assertNull(turns.turned(-1f, 1_600))
        assertEquals("after a pause", "down", turns.turned(-1f, 2_100))
    }
}
