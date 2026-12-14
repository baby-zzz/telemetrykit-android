package app.babyzzz.telemetrykit.androidx

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.zIndex
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import android.widget.FrameLayout
import android.widget.TextView
import app.babyzzz.telemetrykit.replay.WireframeNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class WireframeZOrderTest {
    private fun flatten(nodes: List<WireframeNode>): List<WireframeNode> = nodes + nodes.flatMap { flatten(it.children) }

    private fun captureOf(content: @androidx.compose.runtime.Composable () -> Unit): List<WireframeNode> {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).create()
        val activity = controller.get()
        activity.setContentView(ComposeView(activity).apply { setContent(content) })
        controller.start().resume().visible()
        shadowOf(Looper.getMainLooper()).idle()
        return WireframeCapture.capture(activity, safeLabels = setOf("a", "b", "c"))!!.roots
    }

    @Composable
    private fun Page() {
        BasicText("a", modifier = Modifier.size(100.dp, 20.dp).testTag("page-a"))
        BasicText("b", modifier = Modifier.size(100.dp, 20.dp).testTag("page-b"))
    }

    private fun z(nodes: List<WireframeNode>, id: String): Int = flatten(nodes).first { it.identifier == id }.zIndex

    @Test
    @Config(qualifiers = "w400dp-h800dp-xhdpi")
    fun `Compose siblings get z-order in draw order`() {
        val roots = captureOf {
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize()) { Page() }
                Box(Modifier.fillMaxSize()) {
                    BasicText("c", modifier = Modifier.size(50.dp, 20.dp).testTag("overlay-c"))
                }
            }
        }
        assertTrue(z(roots, "page-a") < z(roots, "page-b"))
        assertTrue(z(roots, "page-b") < z(roots, "overlay-c"))
    }

    @Test
    @Config(qualifiers = "w400dp-h800dp-xhdpi")
    fun `Compose Modifier zIndex puts an earlier sibling on top`() {
        val roots = captureOf {
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize().zIndex(5f)) {
                    BasicText("c", modifier = Modifier.size(50.dp, 20.dp).testTag("raised-c"))
                }
                Box(Modifier.fillMaxSize()) { Page() }
            }
        }
        assertTrue(z(roots, "page-b") < z(roots, "raised-c"))
    }

    @Test
    @Config(qualifiers = "w400dp-h800dp-xhdpi")
    fun `Compose occluding layer is emitted with an opaque background above earlier siblings`() {
        val roots = captureOf {
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize()) { Page() }
                Box(Modifier.fillMaxSize().telemetryReplayOccludes(Color(0xFF2E063D))) {
                    BasicText("c", modifier = Modifier.size(50.dp, 20.dp).testTag("shield-spinner"))
                }
            }
        }
        val all = flatten(roots)
        val occluder = all.first { it.style?.backgroundColor == "#2e063d" }
        assertEquals(400f, occluder.rect.width, 0.5f)
        assertEquals(800f, occluder.rect.height, 0.5f)
        assertTrue(occluder.children.any { it.identifier == "shield-spinner" })
        val parent = all.first { p -> p.children.contains(occluder) }
        val pageBranch = parent.children.first { it !== occluder && flatten(listOf(it)).any { n -> n.identifier == "page-b" } }
        assertTrue(occluder.zIndex > pageBranch.zIndex)
    }

    @Test
    @Config(qualifiers = "w400dp-h800dp-xhdpi")
    fun `occluding layer background survives the encoder inline`() {
        val roots = captureOf {
            Box(Modifier.fillMaxSize().telemetryReplayOccludes(Color(0xFF2E063D))) {}
        }
        // an empty overlay is still a node with its colour
        assertTrue(flatten(roots).any { it.style?.backgroundColor == "#2e063d" })
    }

    @Test
    @Config(qualifiers = "w400dp-h800dp-xhdpi")
    fun `View children follow draw order by z and marked views are occluding`() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).create()
        val activity = controller.get()
        val root = FrameLayout(activity)
        fun tv(tag: String) = TextView(activity).apply { text = "x"; tag.also { id -> contentDescription = id }; layoutParams = FrameLayout.LayoutParams(100, 40) }
        val raised = tv("raised").apply { elevation = 8f }
        val plain = tv("plain")
        val shield = FrameLayout(activity).apply {
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
            TelemetryReplayOcclusion.markView(this, 0xFF2E063D.toInt())
        }
        root.addView(raised)
        root.addView(plain)
        root.addView(shield)
        activity.setContentView(root)
        controller.start().resume().visible()
        shadowOf(Looper.getMainLooper()).idle()
        val order = WireframeCapture.drawOrderChildren(root)
        assertEquals(listOf(plain, shield, raised).map { System.identityHashCode(it) }.toSet(), order.map { System.identityHashCode(it) }.toSet())
        assertTrue(order.last() === raised)
        assertTrue(order.indexOf(plain) < order.indexOf(shield))
        val nodes = flatten(WireframeCapture.capture(activity)!!.roots)
        assertNotNull(nodes.firstOrNull { it.style?.backgroundColor == "#2e063d" })
        TelemetryReplayOcclusion.unmarkView(shield)
        val after = flatten(WireframeCapture.capture(activity)!!.roots)
        assertTrue(after.none { it.style?.backgroundColor == "#2e063d" })
    }
}
