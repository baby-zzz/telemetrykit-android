package app.babyzzz.telemetrykit.androidx

import android.view.View
import androidx.annotation.ColorInt
import java.util.Collections
import java.util.WeakHashMap

/**
 * Declares opaque layers for native session replay (Views). A plain surface that is only a background (a full-screen
 * splash, a privacy screen) has no node of its own in the captured wireframe, so it cannot hide what is beneath it.
 * Marking the view makes the capture emit it as a container with this colour as an opaque background, drawn above
 * everything drawn before it. The colour is the only data added. For Compose use `Modifier.telemetryReplayOccludes`.
 */
public object TelemetryReplayOcclusion {
    private val marked: MutableMap<View, Int> = Collections.synchronizedMap(WeakHashMap())

    /** Marks [view] (and its subtree) as an opaque layer of [color] (ARGB) in replay wireframes. Main thread */
    @JvmStatic
    public fun markView(view: View, @ColorInt color: Int) {
        marked[view] = color
    }

    /** Removes a mark set by [markView] */
    @JvmStatic
    public fun unmarkView(view: View) {
        marked.remove(view)
    }

    internal fun colorOf(view: View): Int? = marked[view]
}
