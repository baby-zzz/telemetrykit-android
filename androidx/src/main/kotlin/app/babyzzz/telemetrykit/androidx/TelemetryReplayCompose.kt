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
