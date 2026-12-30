package app.babyzzz.telemetrykit.androidx

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.testTag
import androidx.test.core.app.ApplicationProvider
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SwitchButton
import androidx.wear.compose.material3.Text
import app.babyzzz.telemetrykit.replay.NodeState
import app.babyzzz.telemetrykit.replay.ReplayDevice
import app.babyzzz.telemetrykit.replay.WireframeNode
import app.babyzzz.telemetrykit.replay.WireframeRole
import app.babyzzz.telemetrykit.replay.WireframeSnapshot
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

/** Wear OS: the device the replay names, and what the capture makes of Wear Compose on a watch's small round screen */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w227dp-h227dp-small-notlong-round-watch-xhdpi")
class WearCaptureTest {
    private fun flatten(nodes: List<WireframeNode>): List<WireframeNode> = nodes + nodes.flatMap { flatten(it.children) }

    private fun capture(content: @Composable () -> Unit): WireframeSnapshot {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).create()
        val activity = controller.get()
        activity.setContentView(ComposeView(activity).apply { setContent(content) })
        controller.start().resume().visible()
        shadowOf(Looper.getMainLooper()).idle()
        return WireframeCapture.capture(activity, safeLabels = setOf("Arm", "On duty", "Sound"))!!
    }

    private fun device() = ReplayDevices.of(ApplicationProvider.getApplicationContext())

    @Test
    fun `a round watch`() = assertEquals(ReplayDevice("watch", "round"), device())

    @Test
    @Config(qualifiers = "w200dp-h200dp-small-notlong-notround-watch-xhdpi")
    fun `a square watch`() = assertEquals(ReplayDevice("watch", "square"), device())

    @Test
    @Config(qualifiers = "w400dp-h800dp-xhdpi")
    fun `a phone`() = assertEquals(ReplayDevice("phone"), device())

    @Test
    @Config(qualifiers = "sw800dp-w800dp-h1200dp-xhdpi")
    fun `a tablet`() = assertEquals(ReplayDevice("tablet"), device())

    @Test
    fun `a plain Wear screen, its button and its masked name`() {
        val snapshot = capture {
            MaterialTheme {
                Box(Modifier.fillMaxSize().background(Color.Black), Alignment.Center) {
                    Text("Anna")
                    Button(onClick = {}, modifier = Modifier.align(Alignment.BottomCenter).testTag("arm")) { Text("Arm") }
                }
            }
        }
        assertEquals(227, snapshot.viewportWidth)
        assertEquals(227, snapshot.viewportHeight)
        val nodes = flatten(snapshot.roots)
        val button = nodes.first { it.identifier == "arm" }
        assertEquals(WireframeRole.BUTTON, button.role)
        assertNotNull(button.style?.backgroundColor)
        assertTrue((button.style?.cornerRadius ?: 0f) > 10f)
        assertNotNull(nodes.firstOrNull { it.label == "Arm" })
        assertTrue(nodes.none { it.label == "Anna" })
        assertTrue(nodes.any { it.role == WireframeRole.TEXT && it.label == null && it.maskedTextLength > 0 })
    }

    @Test
    fun `a scaffold with the curved clock and a transforming list`() {
        val snapshot = capture {
            MaterialTheme {
                AppScaffold {
                    ScreenScaffold {
                        TransformingLazyColumn(Modifier.fillMaxSize()) {
                            item { Text("On duty") }
                            item { SwitchButton(checked = true, onCheckedChange = {}, modifier = Modifier.fillMaxWidth().testTag("sound")) { Text("Sound") } }
                            item { Button(onClick = {}, modifier = Modifier.fillMaxWidth().testTag("arm")) { Text("Arm") } }
                        }
                    }
                }
            }
        }
        val nodes = flatten(snapshot.roots)
        assertNotNull(nodes.firstOrNull { it.label == "On duty" })
        assertEquals(WireframeRole.BUTTON, nodes.first { it.identifier == "arm" }.role)
        assertTrue(NodeState.CHECKED in nodes.first { it.identifier == "sound" }.state)
        assertNotNull(nodes.first { it.identifier == "arm" }.style?.backgroundColor)
        assertNull(nodes.firstOrNull { it.blocked })
        // the entries lie on the screen, one below the other
        val tops = listOf("sound", "arm").map { id -> nodes.first { it.identifier == id }.rect }
        assertTrue(tops[0].bottom <= tops[1].top + 1f)
        assertTrue(tops.all { it.left >= 0f && it.right <= 227.5f })
    }
}
