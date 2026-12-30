package app.babyzzz.telemetrykit.androidx

import android.os.Build
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import app.babyzzz.telemetrykit.Telemetry

/**
 * Presses of the device's own buttons, as `device_button` events. The system decides which keys an app gets: volume keys
 * and a watch's multifunction buttons (`KEYCODE_STEM_*`) while a window of the app has the focus; Home and, as a rule,
 * power never arrive, and nothing is guessed for them. Attributes:
 * - `button`: `volume_up`, `volume_down`, `stem_primary`, `stem_1`..`stem_3`, `crown`
 * - `action`: `press`, `long_press` (held for the system's long-press time or more) or, for the crown, `turn`
 * - `duration_ms`: how long a button was held; the event is recorded when it is let go
 * - `direction`: `up` / `down`, for `turn`
 *
 * Observed only: every event still reaches the app unchanged.
 */
internal class DeviceButtons(private val longPressMillis: Long) {
    private val down = mutableSetOf<Int>()
    private val turns = CrownTurns()

    fun onKey(event: KeyEvent) {
        val button = buttonName(event.keyCode) ?: return
        if (isExternal(event)) return
        when (event.action) {
            KeyEvent.ACTION_DOWN -> down.add(event.keyCode)
            // A key that went down in another window (e.g. the button that opened the app) is not this app's press
            KeyEvent.ACTION_UP -> if (down.remove(event.keyCode)) {
                val held = (event.eventTime - event.downTime).coerceAtLeast(0)
                Telemetry.event(
                    EVENT,
                    mapOf("button" to button, "action" to if (held >= longPressMillis) "long_press" else "press", "duration_ms" to held.toString()),
                )
            }
        }
    }

    fun onGenericMotion(event: MotionEvent) {
        if (event.actionMasked != MotionEvent.ACTION_SCROLL || !event.isFromSource(InputDevice.SOURCE_ROTARY_ENCODER)) return
        val direction = turns.turned(event.getAxisValue(MotionEvent.AXIS_SCROLL), event.eventTime) ?: return
        Telemetry.event(EVENT, mapOf("button" to "crown", "action" to "turn", "direction" to direction))
    }

    /** A keyboard's volume keys are not the device's buttons */
    private fun isExternal(event: KeyEvent) = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && event.device?.isExternal == true

    companion object {
        const val EVENT = "device_button"

        fun buttonName(keyCode: Int): String? = when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> "volume_up"
            KeyEvent.KEYCODE_VOLUME_DOWN -> "volume_down"
            KeyEvent.KEYCODE_STEM_PRIMARY -> "stem_primary"
            KeyEvent.KEYCODE_STEM_1 -> "stem_1"
            KeyEvent.KEYCODE_STEM_2 -> "stem_2"
            KeyEvent.KEYCODE_STEM_3 -> "stem_3"
            else -> null
        }
    }
}

/**
 * One turn of the crown is dozens of scroll events: reports the start of a turn, a change of direction, and a turn that
 * goes on once per second. Pure logic, no Android types.
 */
internal class CrownTurns {
    private var lastScroll = Long.MIN_VALUE
    private var lastReport = Long.MIN_VALUE
    private var lastDirection: String? = null

    /** The direction to report (`up` / `down`), or null */
    fun turned(amount: Float, time: Long): String? {
        if (amount == 0f || amount.isNaN()) return null
        val direction = if (amount > 0) "up" else "down"
        val started = lastDirection == null || time - lastScroll > PAUSE_MILLIS
        lastScroll = time
        val sinceReport = if (lastDirection == null) Long.MAX_VALUE else time - lastReport
        // A jitter back and forth is not a new turn each time
        val due = started || (direction != lastDirection && sinceReport >= FLIP_MILLIS) || sinceReport >= REPEAT_MILLIS
        if (!due) return null
        lastReport = time
        lastDirection = direction
        return direction
    }

    private companion object {
        const val PAUSE_MILLIS = 400L
        const val FLIP_MILLIS = 250L
        const val REPEAT_MILLIS = 1_000L
    }
}
