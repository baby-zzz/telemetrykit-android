package app.babyzzz.telemetrykit.androidx

import android.os.Looper
import android.widget.FrameLayout
import android.widget.ProgressBar
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.babyzzz.telemetrykit.replay.WireframeNode
import app.babyzzz.telemetrykit.replay.WireframeRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class WireframeSpinnerTest {
    private fun flatten(nodes: List<WireframeNode>): List<WireframeNode> = nodes + nodes.flatMap { flatten(it.children) }

    private fun captureCompose(content: @Composable () -> Unit): List<WireframeNode> {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).create()
        val activity = controller.get()
        activity.setContentView(ComposeView(activity).apply { setContent(content) })
        controller.start().resume().visible()
        shadowOf(Looper.getMainLooper()).idle()
        return flatten(WireframeCapture.capture(activity)!!.roots)
    }

    @Test
    @Config(qualifiers = "w400dp-h800dp-xhdpi")
    fun `an indeterminate Compose progress indicator is a spinner icon without a box`() {
        val nodes = captureCompose {
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.size(40.dp).background(Color.Red).semantics { progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate })
            }
        }
        val spinner = nodes.single { it.icon == "spinner" }
        assertEquals(WireframeRole.ICON, spinner.role)
        assertEquals(40f, spinner.rect.width, 0.5f)
        assertEquals(40f, spinner.rect.height, 0.5f)
        assertNull(spinner.style)
        assertNull(spinner.identifier)
    }

    @Test
    @Config(qualifiers = "w400dp-h800dp-xhdpi")
    fun `a determinate Compose progress and a linear indeterminate bar are not spinners`() {
        val nodes = captureCompose {
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.size(40.dp).background(Color.Red).semantics { progressBarRangeInfo = ProgressBarRangeInfo(0.5f, 0f..1f) })
                Box(Modifier.size(200.dp, 4.dp).background(Color.Blue).semantics { progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate })
            }
        }
        assertTrue(nodes.none { it.icon == "spinner" })
    }

    @Test
    @Config(qualifiers = "w400dp-h800dp-xhdpi")
    fun `an indeterminate View ProgressBar is a spinner icon, a determinate one is not`() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).create()
        val activity = controller.get()
        val root = FrameLayout(activity)
        root.addView(ProgressBar(activity).apply { isIndeterminate = true; layoutParams = FrameLayout.LayoutParams(96, 96) })
        root.addView(ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply { isIndeterminate = false; progress = 40; layoutParams = FrameLayout.LayoutParams(96, 96) })
        activity.setContentView(root)
        controller.start().resume().visible()
        shadowOf(Looper.getMainLooper()).idle()
        val nodes = flatten(WireframeCapture.capture(activity)!!.roots)
        val spinners = nodes.filter { it.icon == "spinner" }
        assertEquals(1, spinners.size)
        assertEquals(WireframeRole.ICON, spinners[0].role)
        assertNull(spinners[0].style)
    }

    @Test
    fun `spinner shape is roughly square`() {
        assertTrue(WireframeCapture.isSpinnerShape(40f, 40f))
        assertTrue(!WireframeCapture.isSpinnerShape(400f, 8f))
        assertTrue(!WireframeCapture.isSpinnerShape(0f, 8f))
    }
}
