package app.babyzzz.telemetrykit.androidx

import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.semantics

internal val ReplayOccludesKey: SemanticsPropertyKey<Int> = SemanticsPropertyKey("TelemetryReplayOccludes")

internal var SemanticsPropertyReceiver.replayOccludes: Int by ReplayOccludesKey

/**
 * Declares this layout an opaque layer for native session replay. A `Box` with only a background has no semantics node,
 * so a full-screen overlay (sign-in shield, privacy screen) would be missing from the wireframe and could not hide the
 * page beneath it. With this modifier the capture emits the layout as a container with its bounds and [background] as an
 * opaque background, above everything drawn before it, so everything under it is hidden in the replay. The colour is the
 * only data added; text and identifiers inside follow the usual masking rules. Use the colour the overlay really draws.
 *
 * Put it on the overlay's outermost modifier chain, e.g. `Modifier.fillMaxSize().background(c).telemetryReplayOccludes(c)`.
 */
public fun Modifier.telemetryReplayOccludes(background: Color): Modifier =
    semantics { replayOccludes = background.toArgb() }

internal val ReplayIconKey: SemanticsPropertyKey<String> = SemanticsPropertyKey("TelemetryReplayIcon")

internal var SemanticsPropertyReceiver.replayIcon: String by ReplayIconKey

private val ICON_KEY = Regex("^[a-z0-9_-]{1,32}$")

/**
 * States which icon this layout shows in native session replay, by one of the replay player's icon keys (`add`, `back`,
 * `camera`, `play-circle`, `phone`, ... lower case letters, digits, `-` and `_`, at most 32 characters; any other value is
 * ignored). Put it on the `Icon`, or on the button, FAB or tab that holds the icon: the key then wins over what the
 * library infers from the icon's vector name, test tag and content description, which can be wrong. An icon loaded from an
 * XML drawable (`painterResource`) has no name of its own: state its key. The key also counts on an icon inside a layout
 * that clears its content's semantics, and on a `Canvas` that draws an icon. A fixed key you choose, never text from the UI.
 */
public fun Modifier.telemetryReplayIcon(key: String): Modifier =
    if (ICON_KEY.matches(key)) semantics { replayIcon = key } else this
