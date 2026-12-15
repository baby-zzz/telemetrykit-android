package app.babyzzz.telemetrykit.androidx

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.babyzzz.telemetrykit.replay.WireframeNode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w400dp-h800dp-xhdpi")
class WireframeBackgroundTest {
    @After
    fun restoreReader() {
        ComposeBackgrounds.fieldReader = { field, target -> field.get(target) }
    }

    private fun flatten(nodes: List<WireframeNode>): List<WireframeNode> = nodes + nodes.flatMap { flatten(it.children) }

    private fun captureOf(content: @androidx.compose.runtime.Composable () -> Unit): List<WireframeNode> {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).create()
        val activity = controller.get()
        activity.setContentView(ComposeView(activity).apply { setContent(content) })
        controller.start().resume().visible()
        shadowOf(Looper.getMainLooper()).idle()
        return WireframeCapture.capture(activity, safeLabels = setOf("a", "b", "c"))!!.roots
    }

    private fun byColor(roots: List<WireframeNode>, color: String) = flatten(roots).firstOrNull { it.style?.backgroundColor == color }

    private fun parentOf(roots: List<WireframeNode>, node: WireframeNode) = flatten(roots).first { p -> p.children.any { it === node } }

    private fun z(roots: List<WireframeNode>, node: WireframeNode): Pair<WireframeNode, Int> = parentOf(roots, node) to node.zIndex

    @Test
    fun `a coloured layer with semantics occludes the page beneath it`() {
        val roots = captureOf {
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize()) { BasicText("a", Modifier.size(100.dp, 20.dp).testTag("page")) }
                Box(Modifier.fillMaxSize().background(Color(0xFF112233)).semantics { }) {
                    BasicText("b", Modifier.size(100.dp, 20.dp).testTag("layer-text"))
                }
            }
        }
        val layer = byColor(roots, "#112233")!!
        assertEquals(400f, layer.rect.width, 0.5f)
        assertEquals(800f, layer.rect.height, 0.5f)
        assertTrue(layer.children.any { it.identifier == "layer-text" })
        val parent = parentOf(roots, layer)
        val page = parent.children.first { flatten(listOf(it)).any { n -> n.identifier == "page" } }
        assertTrue(layer.zIndex > page.zIndex)
    }

    @Test
    fun `a plain background box without semantics still becomes a layer above earlier siblings`() {
        val roots = captureOf {
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize()) { BasicText("a", Modifier.size(100.dp, 20.dp).testTag("page")) }
                Box(Modifier.fillMaxSize().background(Color(0xFF445566))) {
                    BasicText("b", Modifier.size(100.dp, 20.dp).testTag("layer-text"))
                }
            }
        }
        val layer = byColor(roots, "#445566")!!
        assertTrue(layer.children.any { it.identifier == "layer-text" })
        val parent = parentOf(roots, layer)
        val page = parent.children.first { flatten(listOf(it)).any { n -> n.identifier == "page" } }
        assertTrue(layer.zIndex > page.zIndex)
    }

    @Test
    fun `alpha is preserved`() {
        val roots = captureOf {
            Box(Modifier.fillMaxSize().background(Color(0x80FF0000)).semantics { }) { BasicText("a", Modifier.testTag("t")) }
        }
        assertNotNull(byColor(roots, "rgba(255,0,0,0.5)"))
    }

    @Test
    fun `a background inside padding wraps the node with its own bounds`() {
        val roots = captureOf {
            Box(Modifier.fillMaxSize().padding(20.dp).background(Color(0xFF00FF00)).semantics { }) {
                BasicText("a", Modifier.size(100.dp, 20.dp).testTag("t"))
            }
        }
        val layer = byColor(roots, "#00ff00")!!
        assertEquals(360f, layer.rect.width, 0.5f)
        assertEquals(20f, layer.rect.left, 0.5f)
    }

    @Test
    fun `rounded corners are captured and a circle uses half the size`() {
        val roots = captureOf {
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.size(100.dp).background(Color(0xFF0000FF), RoundedCornerShape(12.dp)).semantics { }) { BasicText("a", Modifier.testTag("t1")) }
                Box(Modifier.size(40.dp).background(Color(0xFFFF00FF), CircleShape).semantics { }) { BasicText("b", Modifier.testTag("t2")) }
            }
        }
        assertEquals(12f, byColor(roots, "#0000ff")!!.style!!.cornerRadius!!, 0.5f)
        assertEquals(20f, byColor(roots, "#ff00ff")!!.style!!.cornerRadius!!, 0.5f)
    }

    @Test
    fun `the occlusion marker wins over the detected colour`() {
        val roots = captureOf {
            Box(Modifier.fillMaxSize().background(Color(0xFF111111)).telemetryReplayOccludes(Color(0xFF2E063D))) {
                BasicText("a", Modifier.testTag("t"))
            }
        }
        assertNotNull(byColor(roots, "#2e063d"))
        assertNull(byColor(roots, "#111111"))
    }

    @Test
    fun `a gradient brush yields no colour and a solid brush does`() {
        val roots = captureOf {
            Box(Modifier.size(100.dp).background(Brush.linearGradient(listOf(Color.Red, Color.Blue), Offset.Zero, Offset(10f, 10f))).semantics { }) {
                BasicText("a", Modifier.testTag("t1"))
            }
            Box(Modifier.size(50.dp).background(SolidColor(Color(0xFF123456)), alpha = 0.5f).semantics { }) { BasicText("b", Modifier.testTag("t2")) }
        }
        assertTrue(flatten(roots).none { it.style?.backgroundColor == "#ff0000" || it.style?.backgroundColor == "#0000ff" })
        assertNotNull(byColor(roots, "rgba(18,52,86,0.5)"))
    }

    @Test
    fun `a shape that is not a rounded rectangle yields no colour`() {
        val roots = captureOf {
            Box(
                Modifier.size(100.dp).background(
                    Color(0xFF778899),
                    androidx.compose.foundation.shape.GenericShape { size, _ ->
                        moveTo(0f, 0f)
                        lineTo(size.width, 0f)
                        lineTo(0f, size.height)
                        close()
                    },
                ).semantics { },
            ) { BasicText("a", Modifier.testTag("t")) }
        }
        assertNull(byColor(roots, "#778899"))
    }

    @Test
    fun `a failing reflection yields no colour and does not crash`() {
        // the cache is per class: use a field reader that throws for every read
        ComposeBackgrounds.fieldReader = { _, _ -> error("reflection broke") }
        val roots = captureOf {
            Box(Modifier.fillMaxSize().background(Color(0xFFABCDEF)).semantics { }) { BasicText("a", Modifier.testTag("t")) }
        }
        assertNull(byColor(roots, "#abcdef"))
        assertTrue(flatten(roots).any { it.identifier == "t" })
    }

    @Test
    fun `other modifier elements are not mistaken for a background`() {
        // the window's own View background is captured by the View path: compare with an empty screen
        val baseline = flatten(captureOf { Box(Modifier.fillMaxSize()) }).mapNotNull { it.style?.backgroundColor }.toSet()
        val roots = captureOf {
            Box(Modifier.fillMaxSize()) { Box(Modifier.size(100.dp).padding(4.dp).semantics { }) { BasicText("a", Modifier.testTag("t")) } }
        }
        assertEquals(baseline, flatten(roots).mapNotNull { it.style?.backgroundColor }.toSet())
    }
}
