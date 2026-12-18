package app.babyzzz.telemetrykit.androidx

import android.content.res.Resources
import android.os.Looper
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import app.babyzzz.telemetrykit.ElementIds
import app.babyzzz.telemetrykit.replay.RrwebEncoder
import app.babyzzz.telemetrykit.replay.WireframeNode
import kotlinx.serialization.json.JsonArray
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
@Config(qualifiers = "w400dp-h800dp-xhdpi")
class WireframeUnmaskTest {
    private val languageIds = ElementIds(setOf("language-title"), listOf("language-*"))

    private fun flatten(nodes: List<WireframeNode>): List<WireframeNode> = nodes + nodes.flatMap { flatten(it.children) }

    private fun labels(roots: List<WireframeNode>): List<String> = flatten(roots).mapNotNull { it.label }

    private fun masked(roots: List<WireframeNode>): Int = flatten(roots).count { it.maskedTextLength > 0 }

    private fun composeCapture(
        unmasked: ElementIds = languageIds,
        blocked: Set<String> = emptySet(),
        content: @androidx.compose.runtime.Composable () -> Unit,
    ): List<WireframeNode> {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).create()
        val activity = controller.get()
        activity.setContentView(ComposeView(activity).apply { setContent(content) })
        controller.start().resume().visible()
        shadowOf(Looper.getMainLooper()).idle()
        return WireframeCapture.capture(activity, blockedIdentifiers = blocked, unmaskedIdentifiers = unmasked)!!.roots
    }

    private fun viewCapture(
        unmasked: ElementIds = languageIds,
        blocked: Set<String> = emptySet(),
        build: (ComponentActivity) -> View,
    ): List<WireframeNode> {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).create()
        val activity = controller.get()
        activity.setContentView(build(activity))
        controller.start().resume().visible()
        shadowOf(Looper.getMainLooper()).idle()
        return WireframeCapture.capture(activity, blockedIdentifiers = blocked, unmaskedIdentifiers = unmasked)!!.roots
    }

    @Test
    fun `a Compose row matched by a template unmasks its child text and a sibling stays masked`() {
        val roots = composeCapture {
            Column {
                Row(Modifier.selectable(selected = false, role = Role.RadioButton, onClick = {}).testTag("language-de")) { BasicText("Deutsch") }
                Row(Modifier.testTag("camera-row-Anna")) { BasicText("Anna's room") }
            }
        }
        assertTrue(labels(roots).contains("Deutsch"))
        assertTrue(!labels(roots).contains("Anna's room"))
        assertEquals(1, masked(roots))
    }

    @Test
    fun `a constant id unmasks too and an app with no list masks everything`() {
        val content: @androidx.compose.runtime.Composable () -> Unit = { Column(Modifier.testTag("language-title")) { BasicText("Language") } }
        assertTrue(labels(composeCapture(content = content)).contains("Language"))
        val none = composeCapture(unmasked = ElementIds.None, content = content)
        assertTrue(labels(none).isEmpty())
        assertEquals(1, masked(none))
    }

    @Test
    fun `a blocked identifier wins over an unmasked match`() {
        val roots = composeCapture(blocked = setOf("language-de")) {
            Column { Row(Modifier.testTag("language-de")) { BasicText("Deutsch") } }
        }
        val node = flatten(roots).first { it.identifier == "language-de" }
        assertTrue(node.blocked)
        assertTrue(labels(roots).isEmpty())
    }

    @Test
    fun `a Compose text field inside an unmasked row stays an input with no text`() {
        val roots = composeCapture {
            var text by remember { mutableStateOf("secret name") }
            Column(Modifier.testTag("language-search")) {
                BasicText("Deutsch")
                BasicTextField(value = text, onValueChange = { text = it }, modifier = Modifier.testTag("language-field"))
            }
        }
        assertTrue(labels(roots).contains("Deutsch"))
        assertTrue(!labels(roots).contains("secret name"))
        val field = flatten(roots).first { it.identifier == "language-field" }
        assertNull(field.label)
        assertEquals(0, field.maskedTextLength)
    }

    @Test
    fun `View path unmasks by resource entry name`() {
        val ids = ElementIds(setOf("lang_row"))
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).create()
        val activity = controller.get()
        val row = NamedRow(activity, "lang_row").apply { orientation = LinearLayout.VERTICAL }
        row.addView(TextView(activity).apply { text = "Deutsch" })
        row.addView(EditText(activity).apply { setText("typed secret") })
        val other = TextView(activity).apply { text = "Anna" }
        activity.setContentView(LinearLayout(activity).apply { addView(row); addView(other) })
        controller.start().resume().visible()
        shadowOf(Looper.getMainLooper()).idle()
        val roots = WireframeCapture.capture(activity, unmaskedIdentifiers = ids)!!.roots
        assertTrue(labels(roots).contains("Deutsch"))
        assertTrue(!labels(roots).contains("typed secret"))
        assertTrue(!labels(roots).contains("Anna"))
        val blockedRoots = WireframeCapture.capture(activity, blockedIdentifiers = setOf("lang_row"), unmaskedIdentifiers = ids)!!.roots
        assertTrue(labels(blockedRoots).isEmpty())
    }

    @Test
    fun `end to end the encoded rrweb JSON has the unmasked text and nothing else in plaintext`() {
        val ids = ElementIds(emptySet(), listOf("language-*"))
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).create()
        val activity = controller.get()
        activity.setContentView(
            ComposeView(activity).apply {
                setContent {
                    var text by remember { mutableStateOf("secret name") }
                    Column {
                        Row(Modifier.selectable(selected = false, role = Role.RadioButton, onClick = {}).testTag("language-de")) { BasicText("Deutsch") }
                        Row(Modifier.testTag("camera-row-Anna")) { BasicText("Anna's room") }
                        BasicTextField(value = text, onValueChange = { text = it }, modifier = Modifier.testTag("language-field"))
                    }
                }
            },
        )
        controller.start().resume().visible()
        shadowOf(Looper.getMainLooper()).idle()
        val snapshot = WireframeCapture.capture(activity, unmaskedIdentifiers = ids)!!
        val json = JsonArray(RrwebEncoder().encodeSnapshot(snapshot)).toString()
        assertTrue(json.contains("Deutsch"))
        assertTrue(!json.contains("Anna"))
        assertTrue(!json.contains("secret name"))
        // without the list the same capture encodes no plaintext
        val none = WireframeCapture.capture(activity)!!
        assertTrue(!JsonArray(RrwebEncoder().encodeSnapshot(none)).toString().contains("Deutsch"))
    }

    /** A view whose id has a resource entry name (Robolectric has no app resources for it). */
    private class NamedRow(private val activity: ComponentActivity, private val entry: String) : LinearLayout(activity) {
        init { id = 0x7f0a0001 }

        @Suppress("DEPRECATION")
        override fun getResources(): Resources = object : Resources(activity.resources.assets, activity.resources.displayMetrics, activity.resources.configuration) {
            override fun getResourceEntryName(resid: Int): String = if (resid == id) entry else super.getResourceEntryName(resid)
        }
    }
}
