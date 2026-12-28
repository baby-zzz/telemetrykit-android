package app.babyzzz.telemetrykit.androidx

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.webkit.WebView
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.VideoView
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import app.babyzzz.telemetrykit.replay.ReplayTheme
import app.babyzzz.telemetrykit.replay.NodeState
import app.babyzzz.telemetrykit.replay.RrwebEncoder
import app.babyzzz.telemetrykit.replay.WireframeNode
import app.babyzzz.telemetrykit.replay.WireframeRole
import kotlinx.serialization.json.JsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class WireframeCaptureTest {
    private fun flatten(nodes: List<WireframeNode>): List<WireframeNode> =
        nodes + nodes.flatMap { flatten(it.children) }

    @Suppress("DEPRECATION")
    private fun createLegacySwitch(context: Context): Switch = Switch(context)

    @Test
    @Config(qualifiers = "w400dp-h800dp-night-xhdpi")
    fun `detects dark theme from the window night mode`() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).create().get()
        assertEquals(ReplayTheme.DARK, WireframeCapture.detectTheme(activity.window.decorView))
    }

    @Test
    @Config(qualifiers = "w400dp-h800dp-notnight-xhdpi")
    fun `detects light theme when night mode is off`() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).create().get()
        assertEquals(ReplayTheme.LIGHT, WireframeCapture.detectTheme(activity.window.decorView))
    }

    @Test
    @Config(qualifiers = "w400dp-h800dp-xhdpi")
    fun `captures Android View hierarchy generically with blocked media, input masking, states, and dp bounds`() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).create()
        val activity = controller.get()

        val root = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(activity)
        val container = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

        val safeText = TextView(activity).apply { text = "Settings" }
        val personalText = TextView(activity).apply { text = "Baby Alice" }
        val button = Button(activity).apply {
            id = android.R.id.button1
            text = "Save"
            isEnabled = false
        }
        val edit = EditText(activity).apply {
            setText("super-secret-password-value")
            isSelected = true
        }
        val switchView = createLegacySwitch(activity).apply { isChecked = true }
        val checkBox = CheckBox(activity).apply { isChecked = true }
        val radio = RadioButton(activity).apply { isChecked = false }
        val image = ImageView(activity)
        val surface = SurfaceView(activity)
        val texture = TextureView(activity)
        val video = VideoView(activity)
        val web = WebView(activity)
        val invisible = TextView(activity).apply {
            text = "Hidden"
            visibility = View.GONE
        }
        val zeroAlpha = TextView(activity).apply {
            text = "Transparent"
            alpha = 0f
        }
        val blockedById = TextView(activity).apply {
            id = android.R.id.text1
            text = "SafeOrNot"
        }

        container.addView(safeText, 200, 60)
        container.addView(personalText, 200, 60)
        container.addView(button, 200, 80)
        container.addView(edit, 300, 80)
        container.addView(switchView, 100, 60)
        container.addView(checkBox, 100, 60)
        container.addView(radio, 100, 60)
        container.addView(image, 120, 120)
        container.addView(surface, 320, 180)
        container.addView(texture, 320, 180)
        container.addView(video, 320, 180)
        container.addView(web, 320, 180)
        container.addView(invisible, 200, 60)
        container.addView(zeroAlpha, 200, 60)
        container.addView(blockedById, 200, 60)
        scroll.addView(container, 400, 2000)
        root.addView(scroll, 400, 800)

        activity.setContentView(root)
        controller.start().resume().visible()
        shadowOf(Looper.getMainLooper()).idle()
        // Robolectric's stub WebViewProvider.setFrame leaves WebView bounds at 0x0; set frame directly
        if (web.width == 0 || web.height == 0) {
            web.left = 0
            web.top = 0
            web.right = 320
            web.bottom = 180
        }

        val snapshot = WireframeCapture.capture(
            activity = activity,
            safeLabels = setOf("Settings", "Save", "SafeOrNot"),
            blockedIdentifiers = setOf("text1"),
            screenName = "ViewScreen",
            timestampMs = 1_765_570_000_000L,
        )
        assertNotNull(snapshot)
        snapshot!!
        assertEquals("ViewScreen", snapshot.screenName)
        assertTrue(snapshot.viewportWidth > 0)
        assertTrue(snapshot.viewportHeight > 0)

        val all = flatten(snapshot.roots)
        // xhdpi density is 2.0: 200px -> 100dp
        val safeNode = all.first { it.label == "Settings" }
        assertEquals(WireframeRole.TEXT, safeNode.role)
        assertEquals(100f, safeNode.rect.width, 0.5f)
        assertEquals(30f, safeNode.rect.height, 0.5f)

        // Personal text is masked, never stored raw
        val textNodes = all.filter { it.role == WireframeRole.TEXT && it.label == null && !it.blocked }
        assertEquals(1, textNodes.size)
        assertEquals(16, textNodes.single().maskedTextLength) // "Baby Alice" length 10 -> bucket 16

        val btnNode = all.first { it.role == WireframeRole.BUTTON }
        assertEquals("button1", btnNode.identifier)
        assertEquals("Save", btnNode.label)
        assertTrue(NodeState.DISABLED in btnNode.state)

        val inputNode = all.first { it.role == WireframeRole.INPUT }
        assertNull(inputNode.label)
        assertEquals(0, inputNode.maskedTextLength)
        assertTrue(NodeState.SELECTED in inputNode.state)

        val switchNode = all.first { it.role == WireframeRole.SWITCH }
        assertTrue(NodeState.CHECKED in switchNode.state)

        val checkNode = all.first { it.role == WireframeRole.CHECKBOX }
        assertTrue(NodeState.CHECKED in checkNode.state)

        val radioNode = all.first { it.role == WireframeRole.RADIO }
        assertFalse(NodeState.CHECKED in radioNode.state)

        assertTrue(all.any { it.role == WireframeRole.SCROLL })
        assertTrue(all.any { it.role == WireframeRole.IMAGE && it.blocked })
        assertEquals(3, all.count { it.role == WireframeRole.VIDEO && it.blocked })
        assertTrue(all.any { it.role == WireframeRole.WEBVIEW && it.blocked })

        val blockedIdNode = all.first { it.identifier == "text1" }
        assertTrue(blockedIdNode.blocked)
        assertNull(blockedIdNode.label)

        // Verify encoded rrweb JSON contains zero secret/personal text
        val encodedJson = JsonArray(RrwebEncoder(setOf("Settings", "Save")).encodeSnapshot(snapshot)).toString()
        assertFalse("super-secret-password-value" in encodedJson)
        assertFalse("Baby Alice" in encodedJson)
        assertFalse("Hidden" in encodedJson)
        assertFalse("Transparent" in encodedJson)
        assertFalse("SafeOrNot" in encodedJson)
    }

    @Test
    @Config(qualifiers = "w400dp-h800dp-xhdpi")
    fun `captures Compose semantics tree, EditableText fail-closed, states, safeLabels, and embedded AndroidView`() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).create()
        val activity = controller.get()
        val focusRequester = FocusRequester()

        activity.setContentView(
            ComposeView(activity).apply {
                setContent {
                    var textValue by remember { mutableStateOf("PrivatePin9876") }
                    Column {
                        BasicText("Confirm", Modifier.testTag("confirm-label"))
                        BasicText("Alice@secret.org", Modifier.testTag("user-a@example.com"))
                        Box(
                            Modifier
                                .size(80.dp, 40.dp)
                                .testTag("save-btn")
                                .clickable(role = Role.Button, enabled = false) {},
                        )
                        Box(
                            Modifier
                                .size(60.dp, 30.dp)
                                .testTag("alert-switch")
                                .toggleable(value = true, role = Role.Switch, onValueChange = {}),
                        )
                        Box(
                            Modifier
                                .size(60.dp, 30.dp)
                                .testTag("tab-1")
                                .selectable(selected = true, role = Role.Tab, onClick = {}),
                        )
                        Box(
                            Modifier
                                .size(100.dp, 100.dp)
                                .testTag("avatar-img")
                                .semantics { role = Role.Image },
                        )
                        BasicTextField(
                            value = textValue,
                            onValueChange = { textValue = it },
                            modifier = Modifier
                                .size(200.dp, 48.dp)
                                .testTag("secret-field")
                                .focusRequester(focusRequester)
                                .focusable(),
                        )
                        AndroidView(
                            factory = { ctx -> SurfaceView(ctx) },
                            modifier = Modifier.size(160.dp, 90.dp),
                        )
                    }
                }
            },
        )
        controller.start().resume().visible()
        shadowOf(Looper.getMainLooper()).idle()

        val snapshot = WireframeCapture.capture(
            activity = activity,
            safeLabels = setOf("Confirm"),
            screenName = "ComposeScreen",
        )
        assertNotNull(snapshot)
        snapshot!!
        val all = flatten(snapshot.roots)

        val confirm = all.first { it.identifier == "confirm-label" }
        assertEquals(WireframeRole.TEXT, confirm.role)
        assertEquals("Confirm", confirm.label)

        val masked = all.first { it.identifier == "[email]" || it.identifier == "user-[email]" }
        assertNull(masked.label)
        assertEquals(16, masked.maskedTextLength)

        val btn = all.first { it.identifier == "save-btn" }
        assertEquals(WireframeRole.BUTTON, btn.role)
        assertTrue(NodeState.DISABLED in btn.state)
        assertEquals(80f, btn.rect.width, 1f)
        assertEquals(40f, btn.rect.height, 1f)

        val sw = all.first { it.identifier == "alert-switch" }
        assertEquals(WireframeRole.SWITCH, sw.role)
        assertTrue(NodeState.CHECKED in sw.state)

        val tab = all.first { it.identifier == "tab-1" }
        assertEquals(WireframeRole.TAB, tab.role)
        assertTrue(NodeState.SELECTED in tab.state)

        val img = all.first { it.identifier == "avatar-img" }
        assertEquals(WireframeRole.IMAGE, img.role)
        assertTrue(img.blocked)

        val input = all.first { it.identifier == "secret-field" }
        assertEquals(WireframeRole.INPUT, input.role)
        assertNull(input.label)
        assertTrue(input.children.isEmpty())

        // Embedded AndroidView SurfaceView was also captured and blocked!
        assertTrue(all.any { it.role == WireframeRole.VIDEO && it.blocked })

        val encoded = JsonArray(RrwebEncoder(setOf("Confirm")).encodeSnapshot(snapshot)).toString()
        assertFalse("PrivatePin9876" in encoded)
        assertFalse("Alice@secret.org" in encoded)
        assertFalse("a@example.com" in encoded)
        assertTrue("******" in encoded)
    }

    @Test
    fun `captures secondary dialog window on API 29+ via WindowInspector`() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).create()
        val activity = controller.get()
        activity.setContentView(TextView(activity).apply { text = "Main" })
        controller.start().resume().visible()
        shadowOf(Looper.getMainLooper()).idle()

        val dialog = AlertDialog.Builder(activity)
            .setTitle("Confirm")
            .setMessage("Secret dialog message")
            .setPositiveButton("OK", null)
            .show()
        shadowOf(Looper.getMainLooper()).idle()

        val snapshot = WireframeCapture.capture(activity, safeLabels = setOf("Main", "Confirm", "OK"))
        assertNotNull(snapshot)
        snapshot!!
        assertTrue("Expected activity + dialog roots, got ${snapshot.roots.size}", snapshot.roots.size >= 2)
        assertEquals(0, snapshot.roots[0].zIndex)
        // the dim the system draws behind the dialog, over the whole screen, then the dialog itself
        val (dim, dialogRoot) = snapshot.roots[1] to snapshot.roots[2]
        assertEquals(WireframeRole.CONTAINER, dim.role)
        val amount = dialog.window!!.attributes.dimAmount
        assertTrue("dim ${dim.style?.backgroundColor} for $amount", dim.style!!.backgroundColor!!.startsWith("rgba(0,0,0,"))
        assertEquals(snapshot.viewportWidth.toFloat(), dim.rect.width, 0.5f)
        assertEquals(snapshot.viewportHeight.toFloat(), dim.rect.height, 0.5f)
        assertEquals(WireframeRole.DIALOG, dialogRoot.role)
        assertTrue(dim.zIndex > snapshot.roots[0].zIndex)
        assertTrue(dialogRoot.zIndex > dim.zIndex)

        val all = flatten(snapshot.roots)
        assertTrue(all.any { it.label == "OK" })
        assertFalse(all.any { it.label == "Secret dialog message" })
        dialog.dismiss()
    }

    @Test
    @Config(sdk = [34])
    fun `a dialog that does not dim the screen draws no layer behind it`() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).create()
        val activity = controller.get()
        activity.setContentView(TextView(activity).apply { text = "Main" })
        controller.start().resume().visible()
        val dialog = AlertDialog.Builder(activity).setTitle("Confirm").create()
        dialog.window!!.clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        dialog.show()
        shadowOf(Looper.getMainLooper()).idle()

        val roots = WireframeCapture.capture(activity, safeLabels = setOf("Main", "Confirm"))!!.roots
        assertEquals(WireframeRole.DIALOG, roots[1].role)
        assertTrue(flatten(roots).none { it.style?.backgroundColor?.startsWith("rgba(0,0,0") == true })
    }

    @Test
    @Config(qualifiers = "w400dp-h800dp-xhdpi")
    fun `prunes pure layout containers and extracts View drawables and TextView typography`() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).create()
        val activity = controller.get()

        val outerWrapper = FrameLayout(activity)
        val innerWrapper = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#FFFFFF"))
                cornerRadius = 24f // 12dp at xhdpi
            }
        }
        val transparentWrapper = FrameLayout(activity).apply {
            background = ColorDrawable(Color.TRANSPARENT)
        }
        val heading = TextView(activity).apply {
            text = "Title"
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 40f) // 20dp at xhdpi
            setTextColor(Color.parseColor("#112233"))
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            gravity = Gravity.CENTER_HORIZONTAL
        }
        transparentWrapper.addView(heading, 300, 60)
        card.addView(transparentWrapper, 320, 80)
        innerWrapper.addView(card, 340, 120)
        outerWrapper.addView(innerWrapper, 400, 800)

        activity.setContentView(outerWrapper)
        controller.start().resume().visible()
        shadowOf(Looper.getMainLooper()).idle()

        val snapshot = WireframeCapture.capture(activity, safeLabels = setOf("Title"))!!
        val all = flatten(snapshot.roots)

        // Nested pure wrappers (outerWrapper, innerWrapper, transparentWrapper) are pruned; card (with GradientDrawable) stays
        val cardNode = all.first { it.style?.backgroundColor == "#ffffff" && it.role == WireframeRole.CONTAINER }
        assertEquals(12f, cardNode.style?.cornerRadius ?: 0f, 0.2f)
        // Transparent wrapper around heading was pruned, so heading is hoisted directly inside card
        assertEquals(1, cardNode.children.size)

        val headingNode = cardNode.children.single()
        assertEquals("Title", headingNode.label)
        assertEquals("#112233", headingNode.style?.textColor)
        assertEquals(20f, headingNode.style?.fontSize ?: 0f, 0.2f)
        assertEquals(700, headingNode.style?.fontWeight)
        assertEquals("center", headingNode.style?.textAlign)
        // Only the activity's decorView/content + card + heading remain (no unstyled wrapper cascade)
        assertFalse(all.any { it.role == WireframeRole.CONTAINER && it.style == null && it.identifier == null })
    }

    @Test
    @Config(qualifiers = "w400dp-h800dp-xhdpi")
    fun `extracts Compose Heading and TextStyle via GetTextLayoutResult and prunes layout wrappers`() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).create()
        val activity = controller.get()

        activity.setContentView(
            ComposeView(activity).apply {
                setContent {
                    Column {
                        Box {
                            BasicText(
                                text = "Privacy",
                                style = TextStyle(
                                    color = ComposeColor(0xFF334455),
                                    fontSize = 20.sp,
                                    fontWeight = FontWeight.Bold,
                                    textAlign = TextAlign.Center,
                                ),
                                modifier = Modifier
                                    .size(200.dp, 40.dp)
                                    .semantics { heading() }
                                    .testTag("privacy-heading"),
                            )
                        }
                        Box {
                            BasicText(
                                text = "Personal Secret Name",
                                style = TextStyle(fontSize = 14.sp),
                                modifier = Modifier.size(200.dp, 24.dp),
                            )
                        }
                    }
                }
            },
        )
        controller.start().resume().visible()
        shadowOf(Looper.getMainLooper()).idle()

        val snapshot = WireframeCapture.capture(activity, safeLabels = setOf("Privacy"))!!
        val all = flatten(snapshot.roots)

        val heading = all.first { it.identifier == "privacy-heading" }
        assertEquals("Privacy", heading.label)
        assertTrue(heading.style?.isHeading == true)
        assertEquals("#334455", heading.style?.textColor)
        assertEquals(20f, heading.style?.fontSize ?: 0f, 0.5f)
        assertEquals(700, heading.style?.fontWeight)
        assertEquals("center", heading.style?.textAlign)

        val masked = all.first { it.role == WireframeRole.TEXT && it.label == null }
        assertEquals(16, masked.maskedTextLength)
        assertEquals(14f, masked.style?.fontSize ?: 0f, 0.5f)

        // Compose Column and Box wrappers without style/id/state were pruned
        assertFalse(all.any { it.role == WireframeRole.CONTAINER && it.style == null && it.identifier == null })
    }

    @Test
    @Config(qualifiers = "w400dp-h800dp-xhdpi")
    fun `maps small untagged icons to non-blocked ICON role while blocking brand-logo and large images, and caps single-line fontSize`() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).create()
        val activity = controller.get()

        val root = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val smallIconView = ImageView(activity) // 24dp at xhdpi (48px)
        val largeImageView = ImageView(activity) // 60dp at xhdpi (120px)
        val composeView = ComposeView(activity).apply {
            setContent {
                CompositionLocalProvider(LocalDensity provides Density(density = 2f, fontScale = 1.3f)) {
                    Column {
                        // Small untagged icon -> ICON, not blocked
                        Box(Modifier.size(24.dp, 24.dp).semantics { role = Role.Image })
                        // Small tagged brand-logo -> stays IMAGE, blocked
                        Box(Modifier.size(24.dp, 24.dp).testTag("brand-logo").semantics { role = Role.Image })
                        // Small tagged icon in blockedIdentifiers -> stays IMAGE, blocked
                        Box(Modifier.size(24.dp, 24.dp).testTag("secret-badge").semantics { role = Role.Image })
                        // Large untagged image -> stays IMAGE, blocked
                        Box(Modifier.size(64.dp, 64.dp).semantics { role = Role.Image })
                        // Tight single-line heading at 1.3x fontScale without explicit lineHeight
                        BasicText(
                            text = "Choose cameras",
                            style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.SemiBold),
                            modifier = Modifier.testTag("section-title"),
                        )
                    }
                }
            }
        }
        root.addView(smallIconView, 48, 48)
        root.addView(largeImageView, 120, 120)
        root.addView(composeView, 800, 1000)

        activity.setContentView(root)
        controller.start().resume().visible()
        shadowOf(Looper.getMainLooper()).idle()

        val snapshot = WireframeCapture.capture(
            activity = activity,
            safeLabels = setOf("Choose cameras"),
            blockedIdentifiers = setOf("secret-badge"),
        )!!
        val all = flatten(snapshot.roots)

        val icons = all.filter { it.role == WireframeRole.ICON }
        assertEquals(2, icons.size) // smallIconView + untagged Compose 24dp Role.Image
        assertTrue(icons.all { !it.blocked && it.identifier == null && it.label == null && it.children.isEmpty() })

        val brandLogo = all.first { it.identifier == "brand-logo" }
        assertEquals(WireframeRole.IMAGE, brandLogo.role)
        assertTrue(brandLogo.blocked)

        val blockedBadge = all.first { it.identifier == "secret-badge" }
        assertEquals(WireframeRole.IMAGE, blockedBadge.role)
        assertTrue(blockedBadge.blocked)

        // Large View ImageView (60dp) + large Compose Role.Image (64dp) remain blocked IMAGE
        assertEquals(2, all.count { it.role == WireframeRole.IMAGE && it.blocked && it.identifier == null })

        val heading = all.first { it.identifier == "section-title" }
        val headingFont = heading.style?.fontSize ?: 0f
        assertTrue("Expected fontSize > 0, got $headingFont", headingFont > 0f)
        // Must be cleanly capped below 0.8 * boxHeight and below raw 22.1px so CSS line-height 1.2 never clips
        assertTrue(
            "Expected fontSize ($headingFont) <= 0.81 * rect.height (${heading.rect.height})",
            headingFont <= heading.rect.height * 0.81f,
        )
        assertTrue("Expected fontSize ($headingFont) < 20f", headingFont < 20f)
    }

    @Test
    @Config(qualifiers = "w400dp-h800dp-xhdpi")
    fun `infers generic allowlisted icon keys on ICON, BUTTON, and TAB and propagates button icon to untagged ICON child`() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).create()
        val activity = controller.get()

        val root = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val viewIcon = ImageView(activity).apply { contentDescription = "Close" }
        val composeView = ComposeView(activity).apply {
            setContent {
                Column {
                    // Parent BUTTON with localized child ICON -> propagates "back" from testTag to ICON child
                    Box(
                        Modifier
                            .size(40.dp, 40.dp)
                            .testTag("back-button")
                            .clickable(role = Role.Button) {},
                    ) {
                        Box(
                            Modifier
                                .size(24.dp, 24.dp)
                                .semantics {
                                    role = Role.Image
                                    contentDescription = "Atrás"
                                },
                        )
                    }
                    // Parent FAB with untagged ICON child -> "people" on ICON child, null on parent
                    Box(
                        Modifier
                            .size(56.dp, 56.dp)
                            .testTag("add-member-button")
                            .clickable(role = Role.Button) {},
                    ) {
                        Box(
                            Modifier
                                .size(24.dp, 24.dp)
                                .semantics {
                                    role = Role.Image
                                    contentDescription = "Add family member"
                                },
                        )
                    }
                    // Icon-only BUTTON without ICON child -> "profile" directly on BUTTON
                    Box(
                        Modifier
                            .size(40.dp, 40.dp)
                            .testTag("profile-button")
                            .semantics { contentDescription = "Profile and settings" }
                            .clickable(role = Role.Button) {},
                    )
                    // Tabs -> "monitor" and "camera"
                    Box(
                        Modifier
                            .size(160.dp, 64.dp)
                            .testTag("tab-monitor")
                            .selectable(selected = true, role = Role.Tab, onClick = {}),
                    )
                    Box(
                        Modifier
                            .size(160.dp, 64.dp)
                            .testTag("tab-cameras")
                            .selectable(selected = false, role = Role.Tab, onClick = {}),
                    )
                    // Untagged ICON with non-allowlisted PII text -> stays null, never leaks raw description
                    Box(
                        Modifier
                            .size(24.dp, 24.dp)
                            .semantics {
                                role = Role.Image
                                contentDescription = "Baby Alice secret badge"
                            },
                    )
                }
            }
        }
        root.addView(viewIcon, 48, 48)
        root.addView(composeView, 800, 1200)

        activity.setContentView(root)
        controller.start().resume().visible()
        shadowOf(Looper.getMainLooper()).idle()

        val snapshot = WireframeCapture.capture(activity)!!
        val all = flatten(snapshot.roots)

        val closeViewIcon = all.first { it.role == WireframeRole.ICON && it.icon == "close" }
        assertNull(closeViewIcon.identifier)

        val backBtn = all.first { it.identifier == "back-button" }
        assertNull(backBtn.icon)
        assertEquals("back", backBtn.children.single().icon)

        val addMemberBtn = all.first { it.identifier == "add-member-button" }
        assertNull(addMemberBtn.icon)
        assertEquals("people", addMemberBtn.children.single().icon)

        val profileBtn = all.first { it.identifier == "profile-button" }
        assertEquals("profile", profileBtn.icon)

        val monitorTab = all.first { it.identifier == "tab-monitor" }
        assertEquals("monitor", monitorTab.icon)

        val camerasTab = all.first { it.identifier == "tab-cameras" }
        assertEquals("camera", camerasTab.icon)

        val unknownIcons = all.filter {
            it.role == WireframeRole.ICON &&
                it != closeViewIcon &&
                it != backBtn.children.single() &&
                it != addMemberBtn.children.single()
        }
        assertEquals(1, unknownIcons.size)
        assertNull(unknownIcons.single().icon)

        val encoded = JsonArray(RrwebEncoder().encodeSnapshot(snapshot)).toString()
        assertFalse("Alice" in encoded)
        assertFalse("Atrás" in encoded)
        assertTrue("\"data-tk-icon\":\"back\"" in encoded)
        assertTrue("\"data-tk-icon\":\"people\"" in encoded)
        assertTrue("\"data-tk-icon\":\"profile\"" in encoded)
        assertTrue("\"data-tk-icon\":\"monitor\"" in encoded)
        assertTrue("\"data-tk-icon\":\"camera\"" in encoded)
        assertTrue("\"data-tk-icon\":\"close\"" in encoded)
    }
}
