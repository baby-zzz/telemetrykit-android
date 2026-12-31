package app.babyzzz.telemetrykit.androidx

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.role
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.babyzzz.telemetrykit.replay.WireframeNode
import app.babyzzz.telemetrykit.replay.NodeState
import app.babyzzz.telemetrykit.replay.WireframeRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w400dp-h800dp-xhdpi")
class WireframeMaterial3Test {
    private fun flatten(nodes: List<WireframeNode>): List<WireframeNode> = nodes + nodes.flatMap { flatten(it.children) }

    private fun captureOf(content: @androidx.compose.runtime.Composable () -> Unit): List<WireframeNode> {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).create()
        val activity = controller.get()
        activity.setContentView(ComposeView(activity).apply { setContent(content) })
        controller.start().resume().visible()
        shadowOf(Looper.getMainLooper()).idle()
        return WireframeCapture.capture(activity, safeLabels = setOf("Go"))!!.roots
    }

    private fun vector(name: String) = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).path(fill = SolidColor(Color.Black)) {
        moveTo(0f, 0f); lineTo(24f, 0f); lineTo(24f, 24f); close()
    }.build()

    private fun byTag(roots: List<WireframeNode>, tag: String) = flatten(roots).first { it.identifier == tag }

    @Test
    fun `a Material 3 Button, enabled or not, has its container colour and radius`() {
        val roots = captureOf {
            Column {
                Button(onClick = {}, modifier = Modifier.testTag("on")) { Text("Go") }
                Button(onClick = {}, enabled = false, modifier = Modifier.testTag("off")) { Text("Go") }
            }
        }
        val on = byTag(roots, "on")
        assertEquals("#6750a4", on.style?.backgroundColor)
        assertEquals(20f, on.style?.cornerRadius ?: 0f, 0.5f)
        val off = byTag(roots, "off")
        assertTrue(off.style?.backgroundColor?.startsWith("rgba(") == true)
        assertTrue(NodeState.DISABLED in off.state)
    }

    @Test
    fun `Material 3 checkbox, radio, switch and toggleable rows carry checked and selected state`() {
        val roots = captureOf {
            Column {
                Checkbox(checked = true, onCheckedChange = {}, modifier = Modifier.testTag("cb-on"))
                Checkbox(checked = false, onCheckedChange = {}, modifier = Modifier.testTag("cb-off"))
                RadioButton(selected = true, onClick = {}, modifier = Modifier.testTag("rb-on"))
                RadioButton(selected = false, onClick = {}, modifier = Modifier.testTag("rb-off"))
                Switch(checked = true, onCheckedChange = {}, modifier = Modifier.testTag("sw"))
                Row(Modifier.testTag("row-cb").toggleable(true, role = Role.Checkbox, onValueChange = {})) { Checkbox(checked = true, onCheckedChange = null); Text("Go") }
                Row(Modifier.testTag("row-rb").selectable(true, role = Role.RadioButton, onClick = {})) { RadioButton(selected = true, onClick = null); Text("Go") }
            }
        }
        assertTrue(NodeState.CHECKED in byTag(roots, "cb-on").state)
        assertTrue(NodeState.CHECKED !in byTag(roots, "cb-off").state)
        assertEquals(WireframeRole.RADIO, byTag(roots, "rb-on").role)
        assertTrue(byTag(roots, "rb-on").state.containsAll(listOf(NodeState.SELECTED, NodeState.CHECKED)))
        assertTrue(byTag(roots, "rb-off").state.isEmpty())
        assertTrue(NodeState.CHECKED in byTag(roots, "sw").state)
        assertTrue(NodeState.CHECKED in byTag(roots, "row-cb").state)
        assertEquals(WireframeRole.RADIO, byTag(roots, "row-rb").role)
        assertTrue(NodeState.CHECKED in byTag(roots, "row-rb").state)
    }

    @Test
    fun `an Icon is read from its vector, not from the text around it`() {
        val roots = captureOf {
            Column {
                Icon(vector("Filled.PlayCircle"), contentDescription = "Monitor", modifier = Modifier.testTag("a"))
                Icon(vector("Outlined.PhotoCamera"), contentDescription = "Cameras", modifier = Modifier.testTag("b"))
                Icon(vector("Rounded.Smartphone"), contentDescription = "Remove device", modifier = Modifier.testTag("c"))
                Icon(vector("Filled.Add"), contentDescription = "Add camera", modifier = Modifier.testTag("d"))
                Icon(vector("Filled.Mystery"), contentDescription = "Delete", modifier = Modifier.testTag("e"))
                Icon(vector("Filled.PlayCircle"), contentDescription = "x", modifier = Modifier.telemetryReplayIcon("add").testTag("f"))
                Icon(vector("Filled.PlayCircle"), contentDescription = "x", modifier = Modifier.telemetryReplayIcon("Not A Key!").testTag("g"))
            }
        }
        val icons = flatten(roots).filter { it.role == WireframeRole.ICON }
        assertEquals(7, icons.size)
        assertTrue(icons.all { !it.blocked && it.identifier == null })
        assertEquals(listOf("play-circle", "photo-camera", "phone", "add", "delete", "add", "play-circle"), icons.map { it.icon })
    }

    /** An XML drawable's vector has no name; the watch's round buttons speak with one label and hide their content */
    @Test
    fun `an unnamed icon shows the key the app states, also below cleared semantics, and not what the label says`() {
        val label = "Stop the live video"
        val roots = captureOf {
            Column {
                Box(Modifier.size(48.dp).testTag("stop").semantics { role = Role.Button; contentDescription = label }) {
                    Column(Modifier.clearAndSetSemantics {}) {
                        Icon(vector(""), contentDescription = null, modifier = Modifier.telemetryReplayIcon("close").size(24.dp))
                    }
                }
                // turned upside down, as one drawing used for four arrows
                Box(Modifier.size(48.dp).testTag("down").semantics { role = Role.Button; contentDescription = "Move the camera down" }) {
                    Icon(vector(""), contentDescription = null, modifier = Modifier.telemetryReplayIcon("chevron-down").size(30.dp).rotate(180f))
                }
                Box(Modifier.size(60.dp).testTag("next").clearAndSetSemantics {}) {
                    Icon(vector(""), contentDescription = null, modifier = Modifier.telemetryReplayIcon("mic").size(12.dp))
                }
                Canvas(Modifier.testTag("signal").telemetryReplayIcon("signal-3").background(Color.Black).clearAndSetSemantics { contentDescription = "3/4" }.size(24.dp, 20.dp)) {}
                Box(Modifier.testTag("group").telemetryReplayIcon("mic")) { Text("Go") }
            }
        }
        for ((tag, key, size) in listOf(Triple("stop", "close", 24f), Triple("down", "chevron-down", 30f), Triple("next", "mic", 12f))) {
            val holder = byTag(roots, tag)
            val icon = flatten(holder.children).single { it.role == WireframeRole.ICON }
            assertEquals(tag, key, icon.icon)
            assertEquals(tag, size, icon.rect.width, 0.5f)
            assertEquals(tag, null, holder.icon)
        }
        val signal = flatten(roots).single { it.icon == "signal-3" }
        assertEquals(WireframeRole.ICON, signal.role)
        assertEquals("#000000", signal.style?.backgroundColor)
        // a layout that holds something keeps what it holds
        assertEquals(WireframeRole.CONTAINER, byTag(roots, "group").role)
        assertTrue(flatten(byTag(roots, "group").children).any { it.role == WireframeRole.TEXT })
    }

    @Test
    fun `a button without a vector takes the key stated by the app over its text`() {
        val roots = captureOf {
            Column {
                Button(onClick = {}, modifier = Modifier.telemetryReplayIcon("add").testTag("fab")) { Text("Add camera") }
            }
        }
        assertEquals("add", byTag(roots, "fab").icon)
    }

    @Test
    fun `a vector icon, however big, is an icon and a bitmap is a blocked image`() {
        val roots = captureOf {
            Column {
                Icon(vector("Filled.Movie"), contentDescription = "Placeholder", modifier = Modifier.size(80.dp).background(Color(0xFFD0BCFF), RoundedCornerShape(16.dp)))
                androidx.compose.foundation.Image(
                    androidx.compose.ui.graphics.painter.ColorPainter(Color.Red),
                    contentDescription = "Soak camera",
                    modifier = Modifier.size(80.dp).testTag("photo"),
                )
            }
        }
        val icon = flatten(roots).first { it.role == WireframeRole.ICON }
        assertEquals("film", icon.icon)
        assertEquals("#d0bcff", icon.style?.backgroundColor)
        assertEquals(16f, icon.style?.cornerRadius ?: 0f, 0.5f)
        assertEquals(80f, icon.rect.width, 0.5f)
        val photo = byTag(roots, "photo")
        assertEquals(WireframeRole.IMAGE, photo.role)
        assertTrue(photo.blocked || photo.role == WireframeRole.IMAGE)
    }

    @Test
    fun `a box that says image and holds only a vector is a container, one that holds a bitmap stays an image`() {
        val roots = captureOf {
            Column {
                Box(Modifier.size(80.dp).testTag("vec").semantics { role = Role.Image }) { Icon(vector("Filled.Movie"), contentDescription = "x") }
                Box(Modifier.size(80.dp).testTag("bmp").semantics { role = Role.Image }) {
                    androidx.compose.foundation.Image(androidx.compose.ui.graphics.painter.ColorPainter(Color.Red), contentDescription = "x")
                }
                Box(Modifier.size(80.dp).testTag("none").semantics { role = Role.Image })
            }
        }
        assertEquals(WireframeRole.CONTAINER, byTag(roots, "vec").role)
        assertEquals(WireframeRole.IMAGE, byTag(roots, "bmp").role)
        assertEquals(WireframeRole.IMAGE, byTag(roots, "none").role)
        assertTrue(flatten(roots).any { it.role == WireframeRole.ICON && it.icon == "film" })
    }
}
