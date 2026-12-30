package app.babyzzz.telemetrykit.androidx

import app.babyzzz.telemetrykit.replay.TouchAction
import app.babyzzz.telemetrykit.replay.WireframeTouchPath
import app.babyzzz.telemetrykit.replay.WireframeTouchPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TouchPathsTest {
    private val log = mutableListOf<String>()
    private val moves = mutableListOf<WireframeTouchPath>()
    private val paths = TouchPaths(
        touch = { log += "${it.pointer} ${it.action} ${it.x.toInt()}" },
        path = {
            log += "${it.pointer} MOVE"
            moves += it
        },
    )

    private fun at(time: Long, x: Float, y: Float = 0f) = WireframeTouchPoint(time, x, y)

    @Test
    fun `a tap has no path`() {
        paths.down(4, at(0, 10f))
        paths.move(4, at(40, 14f))
        paths.up(4, at(90, 13f), tap = true)
        assertEquals(listOf("0 TOUCH_START 10", "0 TOUCH_END 13", "0 CLICK 13"), log)
    }

    @Test
    fun `a swipe is thinned out and keeps where it ended`() {
        paths.down(1, at(0, 0f))
        for (ms in 8L..200L step 8) paths.move(1, at(ms, ms.toFloat()))
        paths.up(1, at(205, 203f))
        assertEquals(listOf("0 TOUCH_START 0", "0 MOVE", "0 TOUCH_END 203"), log)
        assertTrue(moves.single().points.size in 4..8)
        assertEquals(at(205, 203f), moves.single().points.last())
    }

    @Test
    fun `a long drag goes out in pieces and has a limit`() {
        paths.down(1, at(0, 0f))
        for (step in 1..2000) paths.move(1, at(step * 40L, step * 12f))
        paths.up(1, at(80_100, 0f))
        assertTrue(moves.size > 10)
        assertTrue(moves.all { it.points.last().timestampMs - it.points.first().timestampMs <= 600 })
        assertEquals(TouchPaths.MAX_POINTS, moves.sumOf { it.points.size })
    }

    @Test
    fun `two fingers are told apart and numbers are used again`() {
        paths.down(0, at(0, 100f))
        paths.down(1, at(10, 200f))
        paths.move(0, at(60, 60f))
        paths.move(1, at(60, 240f))
        paths.up(0, at(100, 50f))
        paths.down(5, at(120, 0f))
        paths.cancel(130)
        assertEquals(
            listOf("0 TOUCH_START 100", "1 TOUCH_START 200", "0 MOVE", "0 TOUCH_END 50", "0 TOUCH_START 0"),
            log.take(5),
        )
        assertEquals(setOf("1 MOVE", "1 ${TouchAction.TOUCH_CANCEL} 240", "0 ${TouchAction.TOUCH_CANCEL} 0"), log.drop(5).toSet())
    }

    @Test
    fun `a small pinch is followed from its first movement`() {
        paths.down(0, at(0, 100f))
        paths.down(1, at(0, 110f))
        for (step in 1..4) paths.move(1, at(step * 40L, 110f + step * 3))
        paths.up(1, at(200, 122f))
        assertEquals(listOf(113f, 116f, 119f, 122f), moves.single().points.map { it.x })
    }

    @Test
    fun `a finger on a text field is not followed`() {
        paths.down(1, at(0, 5f, 5f), hidden = true)
        paths.move(1, at(50, 90f))
        paths.up(1, at(100, 120f, 80f))
        assertEquals(listOf("0 TOUCH_START 5", "0 TOUCH_END 5"), log)
    }
}
