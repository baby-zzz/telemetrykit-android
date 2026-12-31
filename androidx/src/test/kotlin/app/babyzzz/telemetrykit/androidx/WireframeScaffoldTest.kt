package app.babyzzz.telemetrykit.androidx

import androidx.compose.foundation.layout.offset
import androidx.compose.ui.graphics.graphicsLayer
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.ui.draw.drawBehind
import androidx.compose.material3.Button
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberDrawerState
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import app.babyzzz.telemetrykit.replay.WireframeNode
import app.babyzzz.telemetrykit.replay.WireframeRole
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
class WireframeScaffoldTest {
    private fun flatten(nodes: List<WireframeNode>): List<WireframeNode> = nodes + nodes.flatMap { flatten(it.children) }

    private fun captureOf(content: @Composable () -> Unit): List<WireframeNode> {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).create()
        val activity = controller.get()
        activity.setContentView(ComposeView(activity).apply { setContent(content) })
        controller.start().resume().visible()
        shadowOf(Looper.getMainLooper()).idle()
        return WireframeCapture.capture(activity, safeLabels = setOf("Go", "Monitor", "Watch cameras"))!!.roots
    }

    private fun dump(nodes: List<WireframeNode>, depth: Int = 0) {
        for (n in nodes) {
            println("DUMP " + "  ".repeat(depth) + "${n.role} id=${n.identifier} icon=${n.icon} bg=${n.style?.backgroundColor} color=${n.style?.textColor} ${n.rect.left},${n.rect.top} ${n.rect.width}x${n.rect.height}")
            dump(n.children, depth + 1)
        }
    }

    private fun vector(name: String) = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).path(fill = SolidColor(Color.Black)) {
        moveTo(0f, 0f); lineTo(24f, 0f); lineTo(24f, 24f); close()
    }.build()

    private fun byTag(roots: List<WireframeNode>, tag: String) = flatten(roots).first { it.identifier == tag }

    @OptIn(ExperimentalMaterial3Api::class)
    private val screen: @Composable () -> Unit = {
        val drawer = rememberDrawerState(DrawerValue.Open)
        ModalNavigationDrawer(drawerState = drawer, drawerContent = {
            ModalDrawerSheet(Modifier.width(200.dp).testTag("panel")) {
                Row { Icon(vector("Outlined.Person"), contentDescription = null); Spacer(Modifier.width(8.dp)); Text("Profile") }
            }
        }) {
            Scaffold(
                topBar = {
                    TopAppBar(
                        title = { Text("Monitor", modifier = Modifier.testTag("page-title")) },
                        actions = { IconButton(onClick = {}) { Icon(vector("Filled.Person"), contentDescription = "Profile") } },
                        colors = TopAppBarDefaults.topAppBarColors(containerColor = Color(0xFF2E063D), titleContentColor = Color.White, actionIconContentColor = Color.White),
                    )
                },
                floatingActionButton = {
                    FloatingActionButton(onClick = {}, containerColor = Color(0xFF2E063D), contentColor = Color.White, modifier = Modifier.testTag("fab")) {
                        Icon(vector("Filled.Add"), contentDescription = null)
                    }
                },
            ) { Text("Go", Modifier.testTag("body")) }
        }
    }

    @Test
    fun `a Material 3 top app bar is a container of its colour around its title and icons`() {
        val roots = captureOf(screen)
        val title = byTag(roots, "page-title")
        assertEquals("#ffffff", title.style?.textColor)
        val bar = flatten(roots).first { it.children.any { c -> c === title } }
        assertEquals("#2e063d", bar.style?.backgroundColor)
        assertEquals(WireframeRole.CONTAINER, bar.role)
        assertEquals(0f, bar.rect.top, 0.5f)
        assertEquals(400f, bar.rect.width, 0.5f)
        // its profile icon is white
        assertEquals("#ffffff", bar.children.flatMap { flatten(listOf(it)) }.first { it.role == WireframeRole.ICON }.style?.textColor)
    }

    @Test
    fun `the modal drawer scrim is a container of its colour with no icon`() {
        val roots = captureOf(screen)
        val scrim = flatten(roots).first { it.style?.backgroundColor == "rgba(0,0,0,0.32)" }
        assertEquals(WireframeRole.CONTAINER, scrim.role)
        assertNull(scrim.icon)
        assertEquals(400f, scrim.rect.width, 0.5f)
        assertTrue(flatten(roots).none { it.role == WireframeRole.BUTTON && it.icon == "close" })
    }

    @Test
    fun `decorative icons are captured by their vector, with their tint`() {
        val roots = captureOf(screen)
        val panel = byTag(roots, "panel")
        val icon = flatten(listOf(panel)).first { it.role == WireframeRole.ICON }
        assertEquals("person", icon.icon)
        assertEquals(24f, icon.rect.width, 0.5f)
        assertNotNull(icon.style?.textColor)
        val fab = byTag(roots, "fab")
        val fabIcon = fab.children.first { it.role == WireframeRole.ICON }
        assertEquals("add", fabIcon.icon)
        assertEquals("#ffffff", fabIcon.style?.textColor)
    }

    @Test
    fun `vectors of a menu name their icon`() {
        val roots = captureOf {
            androidx.compose.foundation.layout.Column {
                listOf("Outlined.Person", "AutoMirrored.Outlined.HelpOutline", "AutoMirrored.Outlined.Article", "Outlined.BugReport", "Outlined.Language", "Outlined.Shield", "Outlined.Settings", "Outlined.PersonAdd")
                    .forEach { Icon(vector(it), contentDescription = null) }
            }
        }
        assertEquals(
            listOf("person", "help", "document", "bug", "globe", "shield", "settings", "people"),
            flatten(roots).filter { it.role == WireframeRole.ICON }.map { it.icon },
        )
    }

    @Test
    fun `a drawBehind of the app is not read as a background`() {
        val roots = captureOf {
            androidx.compose.foundation.layout.Box(
                Modifier.size(50.dp).testTag("mine").drawBehind { drawRect(Color.Red) },
            ) { Text("Go") }
        }
        assertNull(byTag(roots, "mine").style?.backgroundColor)
    }

    @Test
    fun `a button with text takes no icon from its test tag, an icon button does`() {
        val roots = captureOf {
            androidx.compose.foundation.layout.Column {
                Button(onClick = {}, modifier = Modifier.testTag("view-cameras-button")) { Text("Watch cameras") }
                Button(onClick = {}, modifier = Modifier.telemetryReplayIcon("add").testTag("stated")) { Text("Watch cameras") }
                IconButton(onClick = {}, modifier = Modifier.testTag("add-button")) { Icon(vector("Filled.Mystery"), contentDescription = null) }
            }
        }
        assertNull(byTag(roots, "view-cameras-button").icon)
        assertEquals("add", byTag(roots, "stated").icon)
        assertEquals("add", flatten(listOf(byTag(roots, "add-button"))).first { it.role == WireframeRole.ICON }.icon)
    }

    @Test
    fun `an embedded video stays under the controls composed after it`() {
        val roots = captureOf {
            androidx.compose.foundation.layout.Box(Modifier.size(200.dp).testTag("tile")) {
                androidx.compose.ui.viewinterop.AndroidView(
                    factory = { android.view.TextureView(it) },
                    modifier = Modifier.size(200.dp).testTag("video"),
                )
                Button(onClick = {}, modifier = Modifier.testTag("control")) { Text("Go") }
            }
        }
        val tile = byTag(roots, "tile")
        val videoSide = tile.children.first { c -> flatten(listOf(c)).any { it.role == WireframeRole.VIDEO } }
        assertTrue(flatten(listOf(videoSide)).first { it.role == WireframeRole.VIDEO }.blocked)
        val control = tile.children.first { c -> flatten(listOf(c)).any { it.identifier == "control" } }
        assertTrue("video ${videoSide.zIndex} control ${control.zIndex}", videoSide.zIndex < control.zIndex)
    }

    @Test
    fun `a zoomed video and what is drawn with it keep their zoomed size`() {
        val roots = captureOf {
            androidx.compose.foundation.layout.Box(Modifier.size(200.dp).testTag("tile")) {
                androidx.compose.foundation.layout.Box(Modifier.size(200.dp, 100.dp).graphicsLayer(scaleX = 3f, scaleY = 3f)) {
                    androidx.compose.ui.viewinterop.AndroidView(factory = { android.view.TextureView(it) }, modifier = Modifier.size(200.dp, 100.dp))
                    androidx.compose.foundation.layout.Box(Modifier.offset(90.dp, 40.dp).size(20.dp).background(Color.Red))
                }
                Text("Live", modifier = Modifier.testTag("status"))
            }
        }
        val all = flatten(roots)
        val video = all.first { it.role == WireframeRole.VIDEO }.rect
        assertEquals(listOf(-200f, -100f, 600f, 300f), listOf(video.left, video.top, video.width, video.height))
        val red = all.first { it.style?.backgroundColor == "#ff0000" }.rect
        assertEquals(listOf(70f, 20f, 60f, 60f), listOf(red.left, red.top, red.width, red.height))
        assertEquals(1, all.count { it.identifier == "status" })
    }

    @Test
    fun `text keeps its real size`() {
        val roots = captureOf {
            Text("Monitor", fontSize = 22.sp, modifier = Modifier.testTag("t"))
        }
        val size = byTag(roots, "t").style?.fontSize ?: 0f
        assertTrue("size $size", size >= 21.5f)
    }

    @Test
    fun `a tab that states its icon draws it once`() {
        val roots = captureOf {
            NavigationBar {
                NavigationBarItem(
                    selected = true, onClick = {}, icon = { Icon(vector("Outlined.CameraAlt"), contentDescription = null) }, label = { Text("Cameras") },
                    modifier = Modifier.testTag("tab-cameras").telemetryReplayIcon("photo-camera"),
                )
                NavigationBarItem(
                    selected = false, onClick = {}, icon = { Icon(vector("Outlined.SlowMotionVideo"), contentDescription = null) }, label = { Text("Monitor") },
                    modifier = Modifier.testTag("tab-monitor").telemetryReplayIcon("play-circle"),
                )
            }
        }
        for (tag in listOf("tab-cameras", "tab-monitor")) {
            val tab = byTag(roots, tag)
            assertEquals(tag, 0, flatten(tab.children).count { it.role == WireframeRole.ICON })
            assertNotNull(tab.icon)
        }
        assertEquals("photo-camera", byTag(roots, "tab-cameras").icon)
        assertEquals("play-circle", byTag(roots, "tab-monitor").icon)
    }

    @Test
    fun `a vector tab without a stated icon keeps its one icon`() {
        val roots = captureOf {
            NavigationBar {
                NavigationBarItem(selected = true, onClick = {}, icon = { Icon(vector("Outlined.SlowMotionVideo"), contentDescription = null) }, label = { Text("Monitor") }, modifier = Modifier.testTag("t"))
            }
        }
        val icons = flatten(listOf(byTag(roots, "t"))).filter { it.role == WireframeRole.ICON }
        assertEquals(1, icons.size)
        assertEquals("play-circle", icons[0].icon)
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Test
    fun `the pull to refresh indicator waiting above its box is not drawn`() {
        val roots = captureOf {
            Column(Modifier.fillMaxSize()) {
                androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth().height(50.dp).testTag("ad"))
                PullToRefreshBox(isRefreshing = false, onRefresh = {}, modifier = Modifier.fillMaxSize()) {
                    Column(Modifier.verticalScroll(rememberScrollState()).testTag("list")) { Text("Choose cameras") }
                }
            }
        }
        dump(roots)
        // nothing is drawn in the 50 dp above the box except the ad
        val strays = flatten(roots).filter { it.role == WireframeRole.CONTAINER && it.style?.cornerRadius != null && it.rect.width == 40f && it.rect.height == 40f }
        assertTrue("indicator circle drawn: ${strays.map { it.rect }}", strays.isEmpty())
    }

    private class Pulled(override val distanceFraction: Float) : androidx.compose.material3.pulltorefresh.PullToRefreshState {
        override val isAnimating = false
        override suspend fun animateToThreshold() = Unit
        override suspend fun animateToHidden() = Unit
        override suspend fun snapTo(targetValue: Float) = Unit
    }

    @Test
    fun `a pull to refresh shows a ring where its arrow is, and nothing once it is let go`() {
        fun icons(fraction: Float) = flatten(
            captureOf {
                PullToRefreshBox(isRefreshing = false, onRefresh = {}, state = Pulled(fraction), modifier = Modifier.fillMaxSize()) {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).testTag("list")) { Text("Choose cameras") }
                }
            },
        ).filter { it.role == WireframeRole.ICON }
        val pulled = icons(0.8f).single()
        assertEquals("progress-ring", pulled.icon)
        assertTrue("${pulled.rect}", pulled.rect.left in 180f..200f && pulled.rect.width in 12f..40f)
        assertEquals(emptyList<String>(), icons(0f).map { it.icon })
    }

    @Test
    fun `a vector picture that is no known icon keeps its name`() {
        val roots = captureOf {
            androidx.compose.foundation.Image(vector("Mark"), contentDescription = "Your turn", modifier = Modifier.size(90.dp).testTag("status-face"))
        }
        val face = flatten(roots).single { it.role == WireframeRole.ICON }
        assertEquals("status-face", face.identifier)
        assertNull(face.icon)
    }

    @Test
    fun `a text inside a card with no semantics of its own is captured`() {
        val roots = captureOf {
            androidx.compose.material3.Surface(Modifier.size(200.dp, 80.dp).testTag("card"), color = Color(0xFFF4EEF6)) {
                Text("Go")
            }
        }
        dump(roots)
        assertTrue(flatten(listOf(byTag(roots, "card"))).any { it.label == "Go" })
    }

    @Test
    fun `a skeleton bar that only paints a background is drawn`() {
        val roots = captureOf {
            androidx.compose.foundation.layout.Box(Modifier.size(300.dp, 50.dp).testTag("card").semantics { contentDescription = "loading" }) {
                androidx.compose.foundation.layout.Spacer(
                    Modifier.fillMaxWidth(0.6f).height(18.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(6.dp)).background(Color(0xFFCCCCCC)),
                )
            }
        }
        val bar = flatten(listOf(byTag(roots, "card"))).first { it.style?.backgroundColor == "#cccccc" }
        assertEquals(WireframeRole.CONTAINER, bar.role)
        assertEquals(18f, bar.rect.height, 0.5f)
    }

    @Test
    fun `every icon the Baby Zzz app uses names a key of the player`() {
        val keys = setOf(
            "back", "close", "add", "profile", "settings", "camera", "monitor", "delete", "people", "info", "lock", "bell", "check", "chevron-right",
            "menu", "wifi", "spinner", "play-circle", "photo-camera", "smartphone", "phone", "film", "sparkles", "help", "document", "bug", "globe",
            "shield", "person", "speaker", "add-circle", "headphones", "picture-in-picture", "flashlight", "flashlight-off", "lightbulb", "more-vert",
            "minus", "warning", "chart", "battery-alert", "block", "camera-switch", "camera-off", "gift", "credit-card", "moon", "do-not-disturb",
            "fullscreen", "fullscreen-exit", "grid", "hearing", "person-check", "image", "chevron-down", "chevron-up", "link", "link-off", "mail", "mic",
            "mic-off", "music", "bell-off", "move", "pause", "person-off", "play", "refresh", "stop", "thermometer", "volume-up", "volume-off", "eye",
            "eye-off", "zoom-in", "zoom-out", "logout", "volume-down", "lock-open", "chevron-left",
        )
        val used = mapOf(
            "Filled.Add" to "add", "Filled.AutoAwesome" to "sparkles", "Filled.CheckCircle" to "check", "Filled.Close" to "close",
            "Filled.FlashlightOn" to "flashlight", "Filled.Info" to "info", "Filled.Lightbulb" to "lightbulb", "Filled.MoreVert" to "more-vert",
            "Filled.Remove" to "minus", "Filled.Report" to "warning", "Filled.Warning" to "warning", "Outlined.AccountCircle" to "profile",
            "Outlined.Analytics" to "chart", "Outlined.BatteryAlert" to "battery-alert", "Outlined.Block" to "block", "Outlined.BugReport" to "bug",
            "Outlined.CameraAlt" to "photo-camera", "Outlined.Cameraswitch" to "camera-switch", "Outlined.CardGiftcard" to "gift",
            "Outlined.CreditCard" to "credit-card", "Outlined.DarkMode" to "moon", "Outlined.Delete" to "delete",
            "Outlined.DoNotDisturbOn" to "do-not-disturb", "Outlined.FamilyRestroom" to "people", "Outlined.FlashlightOff" to "flashlight-off",
            "Outlined.Fullscreen" to "fullscreen", "Outlined.FullscreenExit" to "fullscreen-exit", "Outlined.GppGood" to "shield",
            "Outlined.GridView" to "grid", "Outlined.Groups" to "people", "Outlined.Headphones" to "headphones", "Outlined.Hearing" to "hearing",
            "Outlined.HowToReg" to "person-check", "Outlined.Image" to "image", "Outlined.KeyboardArrowDown" to "chevron-down",
            "Outlined.KeyboardArrowUp" to "chevron-up", "Outlined.Language" to "globe", "Outlined.Lightbulb" to "lightbulb", "Outlined.Link" to "link",
            "Outlined.LinkOff" to "link-off", "Outlined.Lock" to "lock", "Outlined.MailOutline" to "mail", "Outlined.Mic" to "mic",
            "Outlined.MicOff" to "mic-off", "Outlined.MusicNote" to "music", "Outlined.NotificationsActive" to "bell",
            "Outlined.NotificationsOff" to "bell-off", "Outlined.OpenWith" to "move", "Outlined.Pause" to "pause", "Outlined.Person" to "person",
            "Outlined.PersonOff" to "person-off", "Outlined.PhoneAndroid" to "phone", "Outlined.PhotoLibrary" to "image",
            "Outlined.PictureInPictureAlt" to "picture-in-picture", "Outlined.PlayArrow" to "play", "Outlined.PrivacyTip" to "shield",
            "Outlined.Refresh" to "refresh", "Outlined.Settings" to "settings", "Outlined.Shield" to "shield", "Outlined.SlowMotionVideo" to "play-circle",
            "Outlined.Speaker" to "speaker", "Outlined.Stop" to "stop", "Outlined.Thermostat" to "thermometer", "Outlined.Tune" to "settings",
            "Outlined.Videocam" to "camera", "Outlined.VideocamOff" to "camera-off", "Outlined.Visibility" to "eye", "Outlined.VisibilityOff" to "eye-off",
            "Outlined.ZoomIn" to "zoom-in", "Outlined.ZoomOut" to "zoom-out", "AutoMirrored.Filled.ArrowBack" to "back",
            "AutoMirrored.Filled.KeyboardArrowRight" to "chevron-right", "AutoMirrored.Outlined.Article" to "document",
            "AutoMirrored.Outlined.HelpOutline" to "help", "AutoMirrored.Outlined.Logout" to "logout", "AutoMirrored.Outlined.VolumeOff" to "volume-off",
            "AutoMirrored.Outlined.VolumeUp" to "volume-up", "AutoMirrored.Outlined.VolumeDown" to "volume-down", "Outlined.LockOpen" to "lock-open",
            "AutoMirrored.Filled.KeyboardArrowLeft" to "chevron-left", "Filled.ChevronLeft" to "chevron-left",
        )
        for ((name, key) in used) {
            assertEquals(name, key, WireframeCapture.iconKeyForVectorName(name))
            assertTrue("$name -> $key is not a player key", key in keys)
        }
    }
}
