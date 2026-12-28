package app.babyzzz.telemetrykit.r8check

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberDrawerState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import app.babyzzz.telemetrykit.androidx.WireframeCapture
import app.babyzzz.telemetrykit.replay.WireframeNode

/**
 * Shows one of each thing the capture reads from Compose by reflection, captures it and logs a line per check (tag `R8Check`).
 * Never use a Brush here: it would keep the field of `Modifier.background` that R8 otherwise removes, and hide the failure.
 */
class MainActivity : ComponentActivity() {
    private fun vector(name: String) = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).path(fill = SolidColor(Color.Black)) {
        moveTo(0f, 0f); lineTo(24f, 0f); lineTo(24f, 24f); close()
    }.build()

    private fun flatten(nodes: List<WireframeNode>): List<WireframeNode> = nodes + nodes.flatMap { flatten(it.children) }

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(
            ComposeView(this).apply {
                setContent {
                    ModalNavigationDrawer(
                        drawerState = rememberDrawerState(DrawerValue.Open),
                        scrimColor = Color(0x52010203),
                        drawerContent = {
                            ModalDrawerSheet(Modifier.width(200.dp), drawerContainerColor = Color(0xFF101112)) {
                                Row { Icon(vector("Outlined.Settings"), contentDescription = null); Text("Settings") }
                            }
                        },
                    ) {
                        Scaffold(
                            topBar = { TopAppBar(title = { Text("Bar") }, colors = TopAppBarDefaults.topAppBarColors(containerColor = Color(0xFF202122))) },
                            bottomBar = {
                                NavigationBar(containerColor = Color(0xFF303132)) {
                                    NavigationBarItem(selected = true, onClick = {}, icon = { Icon(vector("Outlined.Image"), contentDescription = null) }, label = { Text("Tab") })
                                }
                            },
                        ) { padding ->
                            Column(Modifier.padding(padding)) {
                                Button(onClick = {}, colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF404142))) { Text("Go") }
                                Row(Modifier.size(80.dp).background(Color(0xFF505152), RoundedCornerShape(8.dp))) { Text("Box") }
                            }
                        }
                    }
                    // never shown: R8 merges the sheet's scrim lambda with the drawer's when an app has both
                    if (intent.hasExtra("sheet")) ModalBottomSheet(onDismissRequest = {}) { Text("Sheet") }
                    AlertDialog(onDismissRequest = {}, confirmButton = { Text("OK") }, title = { Text("Dialog") })
                }
            },
        )
        Handler(Looper.getMainLooper()).postDelayed(::check, 2_500)
    }

    private fun check() {
        val roots = WireframeCapture.capture(this)?.roots.orEmpty()
        val all = flatten(roots)
        val colors = all.mapNotNull { it.style?.backgroundColor }
        val icons = all.mapNotNull { it.icon }
        val checks = linkedMapOf(
            "vector name in the drawer" to ("settings" in icons),
            "vector name in a tab" to ("image" in icons),
            "drawer sheet background" to ("#101112" in colors),
            "navigation bar background" to ("#303132" in colors),
            "button background" to ("#404142" in colors),
            "Modifier.background" to ("#505152" in colors),
            "top app bar (drawBehind)" to ("#202122" in colors),
            "drawer scrim (drawBehind)" to ("rgba(1,2,3,0.32)" in colors),
            "dialog dim" to (roots.size > 2 && roots.any { it.children.isEmpty() && it.style?.backgroundColor?.startsWith("rgba(0,0,0,") == true }),
        )
        checks.forEach { (name, ok) -> Log.i(TAG, "${if (ok) "PASS" else "FAIL"} $name") }
        Log.i(TAG, "RESULT ${if (checks.values.all { it }) "PASS" else "FAIL"} colors=$colors icons=$icons")
    }

    private companion object {
        const val TAG = "R8Check"
    }
}
