package app.babyzzz.telemetrykit.androidx

import app.babyzzz.telemetrykit.replay.TouchAction
import app.babyzzz.telemetrykit.replay.WireframeTouch
import app.babyzzz.telemetrykit.replay.WireframeTouchPath
import app.babyzzz.telemetrykit.replay.WireframeTouchPoint
import kotlin.math.hypot

/**
 * Turns pointer events into what a replay shows of them: each finger's start, its path and its end. A path begins once the
 * finger left the tap's tolerance, is thinned out and goes out in pieces, so a long drag is not lost when the app ends.
 * Pure logic, no Android types; positions are in dp, times in milliseconds.
 */
internal class TouchPaths(
    private val touch: (WireframeTouch) -> Unit,
    private val path: (WireframeTouchPath) -> Unit,
) {
    private class Finger(val pointer: Int, val start: WireframeTouchPoint, val hidden: Boolean) {
        var last = start
        var waiting = ArrayList<WireframeTouchPoint>()
        var count = 0
        var moving = false
    }

    private val fingers = HashMap<Int, Finger>()

    /** Whether a finger has left the place it came down on */
    val moving: Boolean get() = fingers.values.any { it.moving }

    /** [hidden]: the finger came down where its path must not be recorded (a text field); only its start is told */
    fun down(id: Int, at: WireframeTouchPoint, hidden: Boolean = false) {
        finish(id, null, TouchAction.TOUCH_CANCEL)
        val used = fingers.values.map { it.pointer }
        val pointer = (0..used.size).first { it !in used }
        fingers[id] = Finger(pointer, at, hidden)
        send(pointer, TouchAction.TOUCH_START, at)
    }

    fun move(id: Int, to: WireframeTouchPoint) {
        val finger = fingers[id] ?: return
        if (finger.hidden || !accept(finger, to, last = false, alone = fingers.size == 1)) return
        if (to.timestampMs - finger.waiting.first().timestampMs >= PIECE_MILLIS) flush(finger)
    }

    fun up(id: Int, at: WireframeTouchPoint, tap: Boolean = false) {
        val finger = fingers[id] ?: return
        finish(id, at, TouchAction.TOUCH_END)
        if (tap) send(finger.pointer, TouchAction.CLICK, at)
    }

    /** All fingers: the system took the gesture away */
    fun cancel(timestampMs: Long) {
        for (id in fingers.keys.toList()) {
            val last = fingers[id]?.last ?: continue
            finish(id, last.copy(timestampMs = timestampMs), TouchAction.TOUCH_CANCEL)
        }
    }

    private fun finish(id: Int, at: WireframeTouchPoint?, action: TouchAction) {
        val alone = fingers.size == 1
        val finger = fingers.remove(id) ?: return
        var end = at ?: finger.last
        if (finger.hidden) end = end.copy(x = finger.start.x, y = finger.start.y) else accept(finger, end, last = true, alone = alone)
        flush(finger)
        send(finger.pointer, action, end)
    }

    private fun accept(finger: Finger, point: WireframeTouchPoint, last: Boolean, alone: Boolean): Boolean {
        if (finger.count >= MAX_POINTS) return false
        if (!finger.moving) {
            if (distance(finger.start, point) <= if (alone) TOLERANCE_DP else MIN_STEP_DP) return false
            finger.moving = true
        }
        val step = distance(finger.last, point)
        val due = step >= MIN_STEP_DP && point.timestampMs - finger.last.timestampMs >= MIN_INTERVAL_MILLIS
        if (step == 0f || !(last || due)) return false
        finger.last = point
        finger.count++
        finger.waiting.add(point)
        return true
    }

    private fun flush(finger: Finger) {
        if (finger.waiting.isEmpty()) return
        path(WireframeTouchPath(finger.pointer, finger.waiting))
        finger.waiting = ArrayList()
    }

    private fun send(pointer: Int, action: TouchAction, at: WireframeTouchPoint) =
        touch(WireframeTouch(at.timestampMs, action, at.x, at.y, pointer = pointer))

    private fun distance(a: WireframeTouchPoint, b: WireframeTouchPoint) = hypot(a.x - b.x, a.y - b.y)

    companion object {
        /** For one finger; with several down nothing is a tap, and a pinch may be small */
        const val TOLERANCE_DP = 10f
        const val MIN_STEP_DP = 2f
        const val MIN_INTERVAL_MILLIS = 33L
        const val PIECE_MILLIS = 500L

        /** Per finger and gesture: about 20 s of steady movement */
        const val MAX_POINTS = 600
    }
}
