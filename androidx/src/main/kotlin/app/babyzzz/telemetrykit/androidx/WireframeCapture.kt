package app.babyzzz.telemetrykit.androidx

import android.app.Activity
import android.app.Application
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.DrawableWrapper
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.Window
import android.view.WindowManager
import android.view.inspector.WindowInspector
import android.webkit.WebView
import android.widget.Button
import android.widget.CheckBox
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.VideoView
import androidx.annotation.RequiresApi
import app.babyzzz.telemetrykit.ElementIds
import app.babyzzz.telemetrykit.Telemetry
import app.babyzzz.telemetrykit.TelemetryScrub
import app.babyzzz.telemetrykit.replay.NodeState
import app.babyzzz.telemetrykit.replay.ReplayTheme
import app.babyzzz.telemetrykit.replay.RrwebEncoder
import app.babyzzz.telemetrykit.replay.TelemetryReplay
import app.babyzzz.telemetrykit.replay.WireframeNode
import app.babyzzz.telemetrykit.replay.WireframeRect
import app.babyzzz.telemetrykit.replay.WireframeRole
import app.babyzzz.telemetrykit.replay.WireframeSnapshot
import app.babyzzz.telemetrykit.replay.WireframeStyle
import app.babyzzz.telemetrykit.replay.WireframeTouchPoint
import java.lang.ref.WeakReference
import java.util.Locale
import java.util.WeakHashMap
import kotlin.math.roundToInt

/**
 * Captures a privacy-safe [WireframeSnapshot] of an [Activity]'s windows (`decorView` and API 29+ dialogs/sheets via
 * `WindowInspector.getGlobalWindowViews()`), supporting both classic Android `View` hierarchies and Jetpack Compose
 * semantics trees (when [ComposeSupport.present] is true).
 */
public object WireframeCapture {
    /**
     * Walks the visible window hierarchy of [activity] on the main thread and returns an immutable [WireframeSnapshot],
     * or `null` if the activity window is not visible or laid out yet.
     */
    public fun capture(
        activity: Activity,
        safeLabels: Set<String> = emptySet(),
        blockedIdentifiers: Set<String> = emptySet(),
        screenName: String? = null,
        scrubber: TelemetryScrub = TelemetryScrub.default,
        timestampMs: Long = System.currentTimeMillis(),
        unmaskedIdentifiers: ElementIds = ElementIds.None,
    ): WireframeSnapshot? {
        val window = activity.window ?: return null
        val decorView = window.decorView
        if (!isRenderable(decorView)) return null

        val density = decorView.resources.displayMetrics.density.takeIf { it > 0f } ?: 1f
        val viewportWidth = (decorView.width / density).roundToInt().coerceAtLeast(1)
        val viewportHeight = (decorView.height / density).roundToInt().coerceAtLeast(1)

        var counter = 1
        val nextId: () -> Int = { counter++ }

        val decorScreenLoc = IntArray(2)
        decorView.getLocationOnScreen(decorScreenLoc)

        val windowRoots = collectWindowRoots(decorView)
        val rootNodes = ArrayList<WireframeNode>(windowRoots.size)
        var nextWindowZ = 0
        for ((windowIndex, rootView) in windowRoots.withIndex()) {
            val (offsetX, offsetY) = if (rootView === decorView) {
                0f to 0f
            } else {
                val winScreenLoc = IntArray(2)
                rootView.getLocationOnScreen(winScreenLoc)
                (winScreenLoc[0] - decorScreenLoc[0]).toFloat() to (winScreenLoc[1] - decorScreenLoc[1]).toFloat()
            }
            val roleOverride = if (rootView !== decorView) secondaryWindowRole(rootView) else null
            val walked = walkView(
                view = rootView,
                windowOffsetX = offsetX,
                windowOffsetY = offsetY,
                density = density,
                zIndex = nextWindowZ,
                roleOverride = roleOverride,
                safeLabels = safeLabels,
                blockedIdentifiers = blockedIdentifiers,
                unmaskedIdentifiers = unmaskedIdentifiers,
                scrubber = scrubber,
                nextId = nextId,
            )
            val dim = if (rootView !== decorView && walked.isNotEmpty()) dimBehind(rootView) else null
            if (dim != null) {
                rootNodes.add(
                    WireframeNode(
                        id = nextId(),
                        role = WireframeRole.CONTAINER,
                        rect = WireframeRect(0f, 0f, viewportWidth.toFloat(), viewportHeight.toFloat()),
                        zIndex = nextWindowZ++,
                        style = WireframeStyle(backgroundColor = dim),
                    ),
                )
            }
            for (node in walked) {
                rootNodes.add(node.copy(zIndex = nextWindowZ++))
            }
            if (walked.isEmpty() && windowIndex == 0) {
                nextWindowZ = maxOf(nextWindowZ, 1)
            }
        }

        if (rootNodes.isEmpty()) return null
        return WireframeSnapshot(
            timestampMs = timestampMs,
            viewportWidth = viewportWidth,
            viewportHeight = viewportHeight,
            screenName = screenName,
            roots = rootNodes,
            theme = detectTheme(decorView),
        )
    }

    /** Light/dark theme of the window's configuration (`uiMode` night bit, which follows AppCompat and Compose night mode). */
    internal fun detectTheme(view: View): ReplayTheme? {
        val uiMode = view.resources?.configuration?.uiMode ?: return null
        return if ((uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES) ReplayTheme.DARK else ReplayTheme.LIGHT
    }

    private fun collectWindowRoots(decorView: View): List<View> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return listOf(decorView)
        val globalViews = runCatching { WindowInspectorApi29.globalWindowViews() }.getOrDefault(emptyList())
        if (globalViews.isEmpty()) return listOf(decorView)

        val result = ArrayList<View>(globalViews.size.coerceAtLeast(1))
        result.add(decorView)
        val decorIndex = globalViews.indexOfFirst { it === decorView }
        for ((index, candidate) in globalViews.withIndex()) {
            if (candidate === decorView) continue
            if (decorIndex >= 0 && index < decorIndex) continue
            if (!isRenderable(candidate)) continue
            if (decorView.windowVisibility == View.VISIBLE && candidate.windowVisibility != View.VISIBLE) continue
            val lp = candidate.layoutParams as? WindowManager.LayoutParams
            if (lp?.type == WindowManager.LayoutParams.TYPE_BASE_APPLICATION) continue
            result.add(candidate)
        }
        return result
    }

    /** The black the system draws over everything behind a window that asks for it (`FLAG_DIM_BEHIND`: dialogs, sheets), or null */
    private fun dimBehind(rootView: View): String? {
        val params = rootView.layoutParams as? WindowManager.LayoutParams ?: return null
        if (params.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND == 0) return null
        return formatArgbColor((params.dimAmount.coerceIn(0f, 1f) * 255f).roundToInt() shl 24)
    }

    private fun secondaryWindowRole(rootView: View): WireframeRole {
        val name = rootView.javaClass.name
        if (name.contains("BottomSheet", ignoreCase = true)) return WireframeRole.SHEET
        if (rootView is ViewGroup) {
            for (i in 0 until rootView.childCount) {
                val childName = rootView.getChildAt(i).javaClass.name
                if (childName.contains("BottomSheet", ignoreCase = true)) return WireframeRole.SHEET
            }
        }
        return WireframeRole.DIALOG
    }

    private fun walkView(
        view: View,
        windowOffsetX: Float,
        windowOffsetY: Float,
        density: Float,
        zIndex: Int,
        roleOverride: WireframeRole?,
        safeLabels: Set<String>,
        blockedIdentifiers: Set<String>,
        unmaskedIdentifiers: ElementIds,
        ancestorUnmasked: Boolean = false,
        scrubber: TelemetryScrub,
        nextId: () -> Int,
    ): List<WireframeNode> {
        if (!isRenderable(view)) return emptyList()

        if (ComposeSupport.present) {
            val embedded: MutableList<WireframeNode> = ArrayList()
            if (view is ViewGroup && view.childCount > 0) {
                for (i in 0 until view.childCount) {
                    collectEmbeddedAndroidViews(
                        view = view.getChildAt(i),
                        windowOffsetX = windowOffsetX,
                        windowOffsetY = windowOffsetY,
                        density = density,
                        zIndex = i,
                        safeLabels = safeLabels,
                        blockedIdentifiers = blockedIdentifiers,
                        unmaskedIdentifiers = unmaskedIdentifiers,
                        scrubber = scrubber,
                        nextId = nextId,
                        out = embedded,
                    )
                }
            }
            // The embedded views (a video) are drawn where their layout is composed, so they sit under the controls composed
            // after them; the walk takes the ones it finds a layout for, and what is left goes on top
            val composeNodes = ComposeWireframeWalker.tryWalk(
                view = view,
                windowOffsetX = windowOffsetX,
                windowOffsetY = windowOffsetY,
                density = density,
                zIndex = zIndex,
                roleOverride = roleOverride,
                safeLabels = safeLabels,
                blockedIdentifiers = blockedIdentifiers,
                unmaskedIdentifiers = unmaskedIdentifiers,
                scrubber = scrubber,
                nextId = nextId,
                embedded = embedded,
            )
            if (composeNodes != null) {
                val leftover: List<WireframeNode> = if (composeNodes.size == 1 && composeNodes[0].blocked) emptyList() else embedded
                return if (leftover.isEmpty()) {
                    composeNodes
                } else if (composeNodes.size == 1 && !isPrunableContainer(composeNodes[0])) {
                    val only = composeNodes[0]
                    listOf(only.copy(children = reindexZOrder(only.children + leftover)))
                } else {
                    composeNodes + leftover
                }
            }
        }

        val location = IntArray(2)
        view.getLocationInWindow(location)
        val rect = WireframeRect(
            left = (windowOffsetX + location[0]) / density,
            top = (windowOffsetY + location[1]) / density,
            width = view.width / density,
            height = view.height / density,
        )

        val cleanId = viewResourceIdentifier(view, scrubber)
        val (mappedRole, isMediaBlocked) = classifyView(view, rect, cleanId)
        val role = roleOverride ?: mappedRole
        val blocked = isMediaBlocked || (cleanId != null && cleanId in blockedIdentifiers)
        // text of an element the app lists as safe (and of its descendants); never an input field, never a blocked element
        val selfUnmasked = ancestorUnmasked || isUnmaskedId(cleanId, unmaskedIdentifiers)

        val states = HashSet<NodeState>(4)
        if (!view.isEnabled) states += NodeState.DISABLED
        if (view is CompoundButton && view.isChecked) states += NodeState.CHECKED
        if (view.isSelected) states += NodeState.SELECTED
        if (view.isFocused) states += NodeState.FOCUSED

        if (blocked) {
            return listOf(
                WireframeNode(
                    id = nextId(),
                    role = role,
                    rect = rect,
                    zIndex = zIndex,
                    identifier = cleanId,
                    label = null,
                    maskedTextLength = 0,
                    state = states,
                    blocked = true,
                    children = emptyList(),
                ),
            )
        }

        if (role == WireframeRole.ICON) {
            return listOf(
                WireframeNode(
                    id = nextId(),
                    role = WireframeRole.ICON,
                    rect = rect,
                    zIndex = zIndex,
                    identifier = null,
                    label = null,
                    maskedTextLength = 0,
                    state = states,
                    blocked = false,
                    children = emptyList(),
                    icon = if (view is ProgressBar) SPINNER_ICON else inferIconKey(cleanId, view.contentDescription?.toString()),
                ),
            )
        }

        var safeLabel: String? = null
        var maskedLen = 0
        if (role != WireframeRole.INPUT && view is TextView) {
            val unmasked = selfUnmasked && view !is EditText && !isPasswordInput(view)
            val rawText = view.text?.toString()?.trim()
            if (!rawText.isNullOrEmpty()) {
                if (rawText in safeLabels || unmasked) {
                    safeLabel = rawText
                } else {
                    maskedLen = RrwebEncoder.bucketMaskedLength(rawText.length)
                }
            }
        }

        val baseStyle = extractViewStyle(view, role, rect, density)
        val occludesColor = TelemetryReplayOcclusion.colorOf(view)?.let { formatArgbColor(it) }
        val style = if (occludesColor != null) {
            (baseStyle ?: WireframeStyle()).copy(backgroundColor = occludesColor)
        } else {
            baseStyle
        }

        val children = if (view is ViewGroup && view.childCount > 0) {
            ArrayList<WireframeNode>(view.childCount).also { list ->
                for (child in drawOrderChildren(view)) {
                    list.addAll(
                        walkView(
                            view = child,
                            windowOffsetX = windowOffsetX,
                            windowOffsetY = windowOffsetY,
                            density = density,
                            zIndex = 0,
                            roleOverride = null,
                            safeLabels = safeLabels,
                            blockedIdentifiers = blockedIdentifiers,
                            unmaskedIdentifiers = unmaskedIdentifiers,
                            ancestorUnmasked = selfUnmasked,
                            scrubber = scrubber,
                            nextId = nextId,
                        ),
                    )
                }
            }
        } else {
            emptyList()
        }

        val reindexedChildren = reindexZOrder(children)
        val selfIcon = if (role == WireframeRole.BUTTON || role == WireframeRole.TAB) {
            inferIconKey(cleanId, view.contentDescription?.toString())
        } else {
            null
        }
        val (resolvedChildren, resolvedIcon) = resolveButtonOrTabIcon(role, reindexedChildren, selfIcon)

        val candidate = WireframeNode(
            id = nextId(),
            role = role,
            rect = rect,
            zIndex = zIndex,
            identifier = cleanId,
            label = safeLabel,
            textUnmasked = safeLabel != null && selfUnmasked && safeLabel !in safeLabels,
            maskedTextLength = maskedLen,
            state = states,
            blocked = false,
            children = resolvedChildren,
            style = style,
            icon = resolvedIcon,
        )
        return if (isPrunableContainer(candidate)) resolvedChildren else listOf(candidate)
    }

    /**
     * The children of [group] in the order they are drawn (the last one is on top): custom drawing order when the group
     * enables it, then a stable sort by `z` (elevation + translationZ), as ViewGroup does.
     */
    internal fun drawOrderChildren(group: ViewGroup): List<View> {
        val count = group.childCount
        val ordered = ArrayList<View>(count)
        val custom = customDrawingOrderEnabled(group)
        for (i in 0 until count) {
            val index = if (custom) {
                runCatching { CHILD_DRAWING_ORDER?.invoke(group, count, i) as? Int }.getOrNull()?.takeIf { it in 0 until count } ?: i
            } else {
                i
            }
            ordered.add(group.getChildAt(index))
        }
        return if (ordered.any { it.z != 0f }) ordered.sortedBy { it.z } else ordered
    }

    private fun customDrawingOrderEnabled(group: ViewGroup): Boolean =
        runCatching { IS_DRAWING_ORDER_ENABLED?.invoke(group) as? Boolean }.getOrNull() == true

    private val IS_DRAWING_ORDER_ENABLED: java.lang.reflect.Method? = runCatching {
        ViewGroup::class.java.getDeclaredMethod("isChildrenDrawingOrderEnabled").also { it.isAccessible = true }
    }.getOrNull()

    private val CHILD_DRAWING_ORDER: java.lang.reflect.Method? = runCatching {
        ViewGroup::class.java.getDeclaredMethod("getChildDrawingOrder", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
            .also { it.isAccessible = true }
    }.getOrNull()

    private fun collectEmbeddedAndroidViews(
        view: View,
        windowOffsetX: Float,
        windowOffsetY: Float,
        density: Float,
        zIndex: Int,
        safeLabels: Set<String>,
        blockedIdentifiers: Set<String>,
        unmaskedIdentifiers: ElementIds,
        scrubber: TelemetryScrub,
        nextId: () -> Int,
        out: MutableList<WireframeNode>,
    ) {
        if (!isRenderable(view)) return
        val className = view.javaClass.name
        if (view is ViewGroup && (className.endsWith("AndroidViewsHandler") || className.endsWith("ViewHolder"))) {
            for (i in 0 until view.childCount) {
                collectEmbeddedAndroidViews(
                    view = view.getChildAt(i),
                    windowOffsetX = windowOffsetX,
                    windowOffsetY = windowOffsetY,
                    density = density,
                    zIndex = zIndex + i,
                    safeLabels = safeLabels,
                    blockedIdentifiers = blockedIdentifiers,
                    unmaskedIdentifiers = unmaskedIdentifiers,
                    scrubber = scrubber,
                    nextId = nextId,
                    out = out,
                )
            }
            return
        }
        out.addAll(
            walkView(
                view = view,
                windowOffsetX = windowOffsetX,
                windowOffsetY = windowOffsetY,
                density = density,
                zIndex = zIndex,
                roleOverride = null,
                safeLabels = safeLabels,
                blockedIdentifiers = blockedIdentifiers,
                unmaskedIdentifiers = unmaskedIdentifiers,
                scrubber = scrubber,
                nextId = nextId,
            ),
        )
    }

    /** Whether [id] (a scrubbed test tag or resource entry name) is one the app lists as safe to record unmasked. */
    internal fun isUnmaskedId(id: String?, ids: ElementIds): Boolean {
        if (id.isNullOrEmpty()) return false
        val resolved = ids.resolve(id)
        return resolved.isNotEmpty() && resolved != ElementIds.MASKED
    }

    private fun isPasswordInput(view: TextView): Boolean =
        view.transformationMethod is android.text.method.PasswordTransformationMethod

    internal fun isPrunableContainer(node: WireframeNode): Boolean =
        node.role == WireframeRole.CONTAINER &&
            !node.blocked &&
            node.style == null &&
            node.identifier == null &&
            node.icon == null &&
            node.label == null &&
            node.maskedTextLength == 0 &&
            node.state.isEmpty()

    private val NON_ALNUM_RE = Regex("[^a-z0-9]+")

    private val ICON_KEYWORD_RULES: List<Pair<String, Set<String>>> = listOf(
        "back" to setOf("back", "previous"),
        "close" to setOf("close", "dismiss", "clear"),
        "chevron-right" to setOf("chevron", "forward", "next"),
        "delete" to setOf("delete", "remove", "trash", "bin"),
        "lock" to setOf("lock", "unlock", "privacy", "security", "shield", "biometric", "passcode", "pin"),
        "bell" to setOf("bell", "alert", "alerts", "alerting", "notification", "notifications", "alarm", "snooze"),
        "wifi" to setOf("wifi", "wlan"),
        "sparkles" to setOf("sparkles", "sparkle", "upgrade", "premium", "magic"),
        "people" to setOf("people", "person", "member", "members", "family", "families", "group", "groups", "invite"),
        "profile" to setOf("profile", "account", "user", "avatar"),
        "settings" to setOf("settings", "setting", "preferences", "prefs", "gear", "cog", "tune"),
        // before "camera": "Add camera" is an add button, not a camera
        "add" to setOf("add", "plus", "create", "new"),
        "camera" to setOf("camera", "cameras", "videocam", "webcam", "video"),
        "monitor" to setOf("monitor", "monitoring", "display", "watch"),
        "info" to setOf("info", "information", "about", "help", "legal"),
        "check" to setOf("check", "checked", "checkmark", "done", "confirm", "save"),
        "menu" to setOf("menu", "hamburger", "drawer", "more"),
    )

    /**
     * Rules for the name of a Compose vector (`Filled.PlayCircle`, a name of the icon set, never user data): each key needs
     * all of its tokens. Tried before [ICON_KEYWORD_RULES], because a vector name says what the icon is while a test tag or a
     * description says what the button does.
     */
    private val VECTOR_NAME_RULES: List<Pair<String, Set<String>>> = listOf(
        "play-circle" to setOf("play", "circle"),
        "play-circle" to setOf("slow", "motion"),
        // list rows of an app's menus: the icon the vector says (the player draws these keys)
        "people" to setOf("person", "add"),
        "person-off" to setOf("person", "off"),
        "person" to setOf("person"),
        "help" to setOf("help"),
        "help" to setOf("question"),
        "document" to setOf("article"),
        "document" to setOf("description"),
        "document" to setOf("document"),
        "bug" to setOf("bug"),
        "globe" to setOf("language"),
        "globe" to setOf("public"),
        "globe" to setOf("globe"),
        "shield" to setOf("shield"),
        // the glyphs of the Material icons an app uses (the player draws every key named here)
        "headphones" to setOf("headphones"),
        "headphones" to setOf("headset"),
        "picture-in-picture" to setOf("picture", "in", "picture"),
        "sparkles" to setOf("awesome"),
        "flashlight-off" to setOf("flashlight", "off"),
        "flashlight" to setOf("flashlight"),
        "lightbulb" to setOf("lightbulb"),
        "more-vert" to setOf("more", "vert"),
        "more-vert" to setOf("more", "horiz"),
        "minus" to setOf("remove"),
        "warning" to setOf("warning"),
        "warning" to setOf("report"),
        "chart" to setOf("analytics"),
        "battery-alert" to setOf("battery"),
        "block" to setOf("block"),
        "camera-switch" to setOf("cameraswitch"),
        "camera-switch" to setOf("camera", "switch"),
        "camera-switch" to setOf("flip", "camera"),
        "camera-off" to setOf("videocam", "off"),
        "gift" to setOf("giftcard"),
        "gift" to setOf("card", "giftcard"),
        "credit-card" to setOf("credit", "card"),
        "moon" to setOf("dark", "mode"),
        "do-not-disturb" to setOf("do", "not", "disturb"),
        "fullscreen-exit" to setOf("fullscreen", "exit"),
        "fullscreen" to setOf("fullscreen"),
        "grid" to setOf("grid", "view"),
        "hearing" to setOf("hearing"),
        "person-check" to setOf("how", "to", "reg"),
        "image" to setOf("image"),
        "image" to setOf("photo", "library"),
        "chevron-down" to setOf("keyboard", "arrow", "down"),
        "chevron-up" to setOf("keyboard", "arrow", "up"),
        "chevron-right" to setOf("keyboard", "arrow", "right"),
        "chevron-left" to setOf("keyboard", "arrow", "left"),
        "chevron-left" to setOf("chevron", "left"),
        "link-off" to setOf("link", "off"),
        "link" to setOf("link"),
        "mail" to setOf("mail"),
        "mic-off" to setOf("mic", "off"),
        "mic" to setOf("mic"),
        "music" to setOf("music", "note"),
        "bell-off" to setOf("notifications", "off"),
        "move" to setOf("open", "with"),
        "pause" to setOf("pause"),
        "play" to setOf("play", "arrow"),
        "shield" to setOf("gpp"),
        "shield" to setOf("privacy", "tip"),
        "refresh" to setOf("refresh"),
        "speaker" to setOf("speaker"),
        "volume-off" to setOf("volume", "off"),
        "volume-up" to setOf("volume", "up"),
        "volume-down" to setOf("volume", "down"),
        "lock-open" to setOf("lock", "open"),
        "stop" to setOf("stop"),
        "thermometer" to setOf("thermostat"),
        "eye-off" to setOf("visibility", "off"),
        "eye" to setOf("visibility"),
        "zoom-in" to setOf("zoom", "in"),
        "zoom-out" to setOf("zoom", "out"),
        "logout" to setOf("logout"),
        "photo-camera" to setOf("photo", "camera"),
        "photo-camera" to setOf("camera", "alt"),
        "phone" to setOf("smartphone"),
        "phone" to setOf("phone", "android"),
        "phone" to setOf("phone", "iphone"),
        "phone" to setOf("mobile"),
        "film" to setOf("movie"),
        "film" to setOf("theaters"),
        "film" to setOf("film"),
        "film" to setOf("slideshow"),
    )

    private val CAMEL_BOUNDARY_RE = Regex("(?<=[a-z0-9])(?=[A-Z])")
    private val NON_ALNUM_ANY_CASE_RE = Regex("[^A-Za-z0-9]+")

    /**
     * The icon key for [identifier] (a test tag) or [contentDescription], by keywords. The text is only matched against
     * the fixed vocabulary, so what is returned is always one of the library's keys, never the text.
     */
    /** The icon key of an indeterminate progress indicator, which the player draws as an animated spinner */
    internal const val SPINNER_ICON = "spinner"

    /** The same ring standing still: a round indicator that shows a value */
    internal const val RING_ICON = "progress-ring"
    internal const val RING_MAX_DP = 64f

    /** A spinner is about as wide as it is tall; a wide, short indeterminate bar is not one */
    internal fun isSpinnerShape(width: Float, height: Float): Boolean =
        width > 0f && height > 0f && width / height <= 2f && height / width <= 2f

    internal fun inferIconKey(identifier: String?, contentDescription: String?): String? =
        matchIconKeyword(identifier) ?: matchIconKeyword(contentDescription?.takeIf { it.length <= 80 })

    /** The icon key for a Compose vector's [name] (`Filled.PlayCircle`), or null when it is not one the library knows */
    internal fun iconKeyForVectorName(name: String?): String? {
        val spaced = name?.take(80)?.replace(CAMEL_BOUNDARY_RE, " ") ?: return null
        val tokens = spaced.split(NON_ALNUM_ANY_CASE_RE).map { it.lowercase(Locale.US) }.filter { it.isNotEmpty() }.toSet()
        if (tokens.isEmpty()) return null
        for ((key, needed) in VECTOR_NAME_RULES) if (tokens.containsAll(needed)) return key
        return matchIconKeyword(spaced)
    }

    private fun matchIconKeyword(raw: String?): String? {
        val trimmed = raw?.trim()?.lowercase(Locale.US)?.takeIf { it.isNotEmpty() } ?: return null
        val tokens = trimmed.split(NON_ALNUM_RE).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return null
        val joined = tokens.joinToString("-")
        if ("chevron-right" in joined || "arrow-forward" in joined || "navigate-next" in joined) return "chevron-right"
        if ("arrow-back" in joined || "navigate-up" in joined) return "back"
        for ((iconKey, keywords) in ICON_KEYWORD_RULES) {
            if (tokens.any { it in keywords }) return iconKey
        }
        return null
    }

    /** True when [nodes] hold a text (shown or masked) anywhere below them, not counting a nested button's own */
    internal fun hasTextDescendant(nodes: List<WireframeNode>): Boolean = nodes.any {
        it.role == WireframeRole.TEXT || it.label != null || it.maskedTextLength > 0 || hasTextDescendant(it.children)
    }

    internal fun resolveButtonOrTabIcon(
        role: WireframeRole,
        children: List<WireframeNode>,
        selfIcon: String?,
    ): Pair<List<WireframeNode>, String?> {
        // A tab that has an icon key (the app's own, or the one its tag says) draws that glyph itself; the decorative icon it
        // also holds is the same glyph and would be drawn over it
        if (role == WireframeRole.TAB) return (if (selfIcon != null) withoutIcons(children) else children) to selfIcon
        if (role != WireframeRole.BUTTON) return children to null
        var hasIconDescendant = false
        val updated = propagateIconToDescendants(children, selfIcon) { hasIconDescendant = true }
        return updated to if (hasIconDescendant) null else selfIcon
    }

    private fun withoutIcons(nodes: List<WireframeNode>): List<WireframeNode> {
        if (nodes.none { it.role == WireframeRole.ICON || it.children.isNotEmpty() }) return nodes
        return reindexZOrder(
            nodes.filterNot { it.role == WireframeRole.ICON && !it.blocked }
                .map { if (it.children.isEmpty()) it else it.copy(children = withoutIcons(it.children)) },
        )
    }

    /** True when [nodes] hold an icon (not a blocked image) anywhere below them */
    internal fun hasIconDescendant(nodes: List<WireframeNode>): Boolean =
        nodes.any { (it.role == WireframeRole.ICON && !it.blocked) || hasIconDescendant(it.children) }

    private fun propagateIconToDescendants(
        nodes: List<WireframeNode>,
        fallbackIcon: String?,
        onIconFound: () -> Unit,
    ): List<WireframeNode> {
        if (nodes.isEmpty()) return nodes
        var changed = false
        val out = ArrayList<WireframeNode>(nodes.size)
        for (child in nodes) {
            val mapped = when {
                child.blocked || child.role == WireframeRole.BUTTON || child.role == WireframeRole.TAB -> child
                child.role == WireframeRole.ICON -> {
                    onIconFound()
                    if (child.icon == null && fallbackIcon != null) {
                        changed = true
                        child.copy(icon = fallbackIcon)
                    } else {
                        child
                    }
                }
                child.children.isNotEmpty() -> {
                    val sub = propagateIconToDescendants(child.children, fallbackIcon, onIconFound)
                    if (sub !== child.children) {
                        changed = true
                        child.copy(children = sub)
                    } else {
                        child
                    }
                }
                else -> child
            }
            out += mapped
        }
        return if (changed) out else nodes
    }

    internal fun reindexZOrder(nodes: List<WireframeNode>): List<WireframeNode> {
        if (nodes.isEmpty()) return nodes
        return nodes.mapIndexed { index, node -> if (node.zIndex == index) node else node.copy(zIndex = index) }
    }

    internal fun formatArgbColor(argb: Int): String? {
        val alpha = Color.alpha(argb)
        if (alpha == 0) return null
        val r = Color.red(argb)
        val g = Color.green(argb)
        val b = Color.blue(argb)
        if (alpha == 255) {
            return String.format(Locale.US, "#%02x%02x%02x", r, g, b)
        }
        val a = ((alpha / 255f) * 100f).roundToInt() / 100f
        if (a <= 0f) return null
        val aStr = if (a >= 1f) "1" else String.format(Locale.US, "%.2f", a).trimEnd('0').trimEnd('.')
        return "rgba($r,$g,$b,$aStr)"
    }

    internal const val SMALL_ICON_MAX_DP: Float = 36f

    /**
     * The player lays text out with `line-height: 1.2`, so the font may fill 1 / 1.2 of the line box the app laid it out in
     * (Material's own line heights are 1.25 to 1.5 times the font size, so the text keeps its real size). A text box is as
     * wide as its text, so the width budget only leaves the small slack a browser's metrics of the same font differ by:
     * the earlier 12 to 14 % made every single-line text about 10 % smaller than the app's.
     */
    internal const val MAX_FONT_TO_LINE_BOX: Float = 0.8f

    internal fun adjustFontSizeForWeb(
        rawFontSize: Float,
        boxWidthDp: Float,
        boxHeightDp: Float,
        lineCount: Int,
        singleLineWidthDp: Float,
        fontWeight: Int?,
    ): Float {
        if (!rawFontSize.isFinite() || rawFontSize <= 0f) return rawFontSize
        var adjusted = rawFontSize
        if (lineCount == 1) {
            if (boxHeightDp > 0f) {
                adjusted = minOf(adjusted, boxHeightDp * MAX_FONT_TO_LINE_BOX)
            }
            if (singleLineWidthDp > 0f && boxWidthDp > 0f) {
                val slack = if (fontWeight != null && fontWeight >= 500) 1.05f else 1.03f
                val maxWidthBudget = boxWidthDp / slack
                if (singleLineWidthDp > maxWidthBudget) {
                    adjusted = minOf(adjusted, adjusted * (maxWidthBudget / singleLineWidthDp))
                }
            }
        } else if (lineCount > 1 && boxHeightDp > 0f) {
            val maxMultiLineSize = boxHeightDp / (lineCount * 1.25f)
            if (adjusted > maxMultiLineSize) {
                adjusted = maxMultiLineSize
            }
        }
        return adjusted.coerceAtLeast(1f)
    }

    private fun extractViewStyle(view: View, role: WireframeRole, rect: WireframeRect, density: Float): WireframeStyle? {
        var backgroundColor: String? = null
        var cornerRadius: Float? = null

        extractDrawableStyle(view.background, view.drawableState, density)?.let { (bg, radius) ->
            backgroundColor = bg
            cornerRadius = radius
        }

        var textColor: String? = null
        var fontSize: Float? = null
        var fontWeight: Int? = null
        var textAlign: String? = null

        if (role != WireframeRole.INPUT && view is TextView) {
            val rawFontSize = (view.textSize / density).takeIf { it.isFinite() && it > 0f }
            textColor = formatArgbColor(view.currentTextColor)
            val typeface = view.typeface
            fontWeight = when {
                typeface != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                    typeface.weight in 1..1000 && typeface.weight != 400 -> typeface.weight
                typeface != null && (typeface.isBold || (typeface.style and Typeface.BOLD) != 0) -> 700
                view.paint?.isFakeBoldText == true -> 700
                else -> null
            }
            if (rawFontSize != null) {
                val layout = view.layout
                val lines = layout?.lineCount ?: 0
                val singleLineWidthDp = if (lines == 1 && density > 0f) {
                    runCatching { layout.getLineWidth(0) / density }.getOrDefault(0f)
                } else {
                    0f
                }
                fontSize = adjustFontSizeForWeb(
                    rawFontSize = rawFontSize,
                    boxWidthDp = rect.width,
                    boxHeightDp = rect.height,
                    lineCount = lines,
                    singleLineWidthDp = singleLineWidthDp,
                    fontWeight = fontWeight,
                )
            }
            textAlign = mapViewTextAlign(view)
        }

        if (backgroundColor == null && cornerRadius == null && textColor == null &&
            fontSize == null && fontWeight == null && textAlign == null
        ) {
            return null
        }
        return WireframeStyle(
            backgroundColor = backgroundColor,
            cornerRadius = cornerRadius,
            textColor = textColor,
            fontSize = fontSize,
            fontWeight = fontWeight,
            textAlign = textAlign,
        )
    }

    private fun extractDrawableStyle(
        drawable: Drawable?,
        drawableState: IntArray,
        density: Float,
    ): Pair<String?, Float?>? {
        if (drawable == null) return null
        return when (drawable) {
            is ColorDrawable -> formatArgbColor(drawable.color)?.let { it to null }
            is GradientDrawable -> {
                val color = drawable.color?.let { list ->
                    formatArgbColor(list.getColorForState(drawableState, list.defaultColor))
                }
                val radiusPx = drawable.cornerRadius.takeIf { it > 0f }
                    ?: runCatching { drawable.cornerRadii?.firstOrNull { it > 0f } }.getOrNull()
                val radiusDp = radiusPx?.let { (it / density).takeIf { r -> r.isFinite() && r > 0f } }
                if (color == null && radiusDp == null) null else color to radiusDp
            }
            is DrawableWrapper -> extractDrawableStyle(drawable.drawable, drawableState, density)
            is LayerDrawable -> {
                for (i in 0 until drawable.numberOfLayers) {
                    if (drawable.getId(i) == android.R.id.mask) continue
                    extractDrawableStyle(drawable.getDrawable(i), drawableState, density)?.let { return it }
                }
                null
            }
            else -> null
        }
    }

    private fun mapViewTextAlign(view: TextView): String? = when (view.textAlignment) {
        View.TEXT_ALIGNMENT_CENTER -> "center"
        View.TEXT_ALIGNMENT_TEXT_END, View.TEXT_ALIGNMENT_VIEW_END -> "end"
        View.TEXT_ALIGNMENT_TEXT_START, View.TEXT_ALIGNMENT_VIEW_START -> "start"
        else -> when (view.gravity and Gravity.RELATIVE_HORIZONTAL_GRAVITY_MASK) {
            Gravity.CENTER_HORIZONTAL -> "center"
            Gravity.END -> "end"
            Gravity.RIGHT -> "right"
            Gravity.LEFT -> "left"
            Gravity.START -> "start"
            else -> null
        }
    }

    private fun classifyView(view: View, rect: WireframeRect, cleanId: String?): Pair<WireframeRole, Boolean> = when {
        view is ProgressBar && view.isIndeterminate && isSpinnerShape(rect.width, rect.height) -> WireframeRole.ICON to false
        view is WebView -> WireframeRole.WEBVIEW to true
        view is VideoView -> WireframeRole.VIDEO to true
        view is SurfaceView -> WireframeRole.VIDEO to true
        view is TextureView -> WireframeRole.VIDEO to true
        view is ImageView -> {
            val isSmallUntaggedIcon = cleanId == null &&
                rect.width > 0f &&
                rect.height > 0f &&
                rect.width <= SMALL_ICON_MAX_DP &&
                rect.height <= SMALL_ICON_MAX_DP
            if (isSmallUntaggedIcon) WireframeRole.ICON to false else WireframeRole.IMAGE to true
        }
        view is EditText -> WireframeRole.INPUT to false
        view is Switch -> WireframeRole.SWITCH to false
        view is RadioButton -> WireframeRole.RADIO to false
        view is CheckBox -> WireframeRole.CHECKBOX to false
        view is CompoundButton -> {
            val role = if (view.javaClass.simpleName.contains("Switch", ignoreCase = true)) {
                WireframeRole.SWITCH
            } else {
                WireframeRole.CHECKBOX
            }
            role to false
        }
        view is Button -> WireframeRole.BUTTON to false
        view is TextView -> WireframeRole.TEXT to false
        view is ScrollView || view is HorizontalScrollView -> WireframeRole.SCROLL to false
        view is ViewGroup -> {
            val name = view.javaClass.name
            val role = when {
                name.contains("RecyclerView") || name.contains("NestedScrollView") -> WireframeRole.SCROLL
                view.childCount == 0 && view.isClickable -> WireframeRole.BUTTON
                else -> WireframeRole.CONTAINER
            }
            role to false
        }
        view.isClickable -> WireframeRole.BUTTON to false
        else -> WireframeRole.CONTAINER to false
    }

    private fun viewResourceIdentifier(view: View, scrubber: TelemetryScrub): String? {
        val id = view.id
        if (id == View.NO_ID || id == 0) return null
        val entryName = runCatching { view.resources.getResourceEntryName(id) }.getOrNull() ?: return null
        return scrubber.text(entryName).trim().takeIf { it.isNotEmpty() }
    }

    private fun isRenderable(view: View): Boolean =
        view.visibility == View.VISIBLE && view.alpha > 0f && view.width > 0 && view.height > 0

    @RequiresApi(Build.VERSION_CODES.Q)
    private object WindowInspectorApi29 {
        fun globalWindowViews(): List<View> = WindowInspector.getGlobalWindowViews()
    }
}

/** Observes touch interactions from [TapWindowCallback] for session replay. */
internal interface ReplayTouchObserver {
    /** Every change of every finger; [tap]: with the last finger's lift, whether the gesture was a tap */
    fun onTouch(window: Window, event: MotionEvent, tap: Boolean = false)

    fun onInteractionFinished(window: Window)
}

/**
 * Coordinates lifecycle, layout, view-change, and touch triggers for [TelemetryReplay] with zero background timers
 * while idle and debounced [ViewTreeObserver.OnGlobalLayoutListener] captures (`settleMillis`, `maxSettleDelayMillis`); taps keep the throttle (`captureIntervalMillis`).
 */
internal class ReplayActivityController(
    private val uptimeMillis: () -> Long = SystemClock::uptimeMillis,
) : Application.ActivityLifecycleCallbacks, ReplayTouchObserver {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val layoutListeners = WeakHashMap<View, ViewTreeObserver.OnGlobalLayoutListener>()
    private val drawListeners = WeakHashMap<View, ViewTreeObserver.OnDrawListener>()
    private var currentActivity: WeakReference<Activity>? = null
    private var lastCaptureUptimeMs: Long = Long.MIN_VALUE
    private var lastCaptureCostMs = 0L
    private var movingRunnable: Runnable? = null
    private var trailingRunnable: Runnable? = null
    private var settleRunnable: Runnable? = null
    private var firstUnsettledUptimeMs: Long = Long.MIN_VALUE

    val captureListener: () -> Unit = {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            scheduleSettledActive()
        } else {
            mainHandler.post { scheduleSettledActive() }
        }
    }

    override fun onActivityResumed(activity: Activity) {
        try {
            currentActivity = WeakReference(activity)
            val decor = activity.window?.decorView ?: return
            attachLayoutListener(activity, decor)
            if (decor.width > 0 && decor.height > 0) {
                captureNow(activity)
            }
        } catch (_: Throwable) {
            // telemetry never throws into the app
        }
    }

    override fun onActivityPaused(activity: Activity) {
        try {
            activity.window?.decorView?.let(::detachLayoutListener)
            if (currentActivity?.get() === activity) {
                // a change still waiting for the UI to settle is captured now: the screen may not come back
                val pending = settleRunnable != null
                cancelTrailing()
                if (pending) captureNow(activity)
                currentActivity = null
            }
        } catch (_: Throwable) {
            // telemetry never throws into the app
        }
    }

    override fun onActivityDestroyed(activity: Activity) {
        try {
            activity.window?.decorView?.let(::detachLayoutListener)
            if (currentActivity?.get() === activity) {
                currentActivity = null
                cancelTrailing()
            }
        } catch (_: Throwable) {
            // telemetry never throws into the app
        }
    }

    private val paths = TouchPaths(TelemetryReplay::recordTouch, TelemetryReplay::recordTouchPath)

    override fun onTouch(window: Window, event: MotionEvent, tap: Boolean) {
        try {
            if (!TelemetryReplay.shouldCapture()) return
            val density = window.decorView.resources.displayMetrics.density.takeIf { it > 0f } ?: 1f
            val now = Telemetry.client?.nowMillis ?: System.currentTimeMillis()
            val timestamp = now - (uptimeMillis() - event.eventTime).coerceIn(0L, MAX_EVENT_AGE_MILLIS)
            fun point(index: Int) = WireframeTouchPoint(timestamp, event.getX(index) / density, event.getY(index) / density)
            val index = event.actionIndex
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                    // a new gesture: whatever is left of the last one never got its end
                    if (event.actionMasked == MotionEvent.ACTION_DOWN) paths.cancel(timestamp)
                    val at = point(index)
                    paths.down(event.getPointerId(index), at, hidden = TelemetryReplay.isInputAt(at.x, at.y))
                }
                MotionEvent.ACTION_MOVE -> {
                    for (i in 0 until event.pointerCount) paths.move(event.getPointerId(i), point(i))
                    if (paths.moving) scheduleMovingCapture(window)
                }
                MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP -> paths.up(event.getPointerId(index), point(index), tap)
                MotionEvent.ACTION_CANCEL -> paths.cancel(timestamp)
            }
        } catch (_: Throwable) {
            // telemetry never throws into the app
        }
    }

    /**
     * What a finger moves (a list, a pull to refresh) is followed while it moves: every [MOVING_INTERVAL_MS], or less often
     * where a snapshot takes long, so that snapshots use at most a twentieth of the main thread's time.
     */
    private fun scheduleMovingCapture(window: Window) {
        if (movingRunnable != null) return
        val pace = (lastCaptureCostMs * MOVING_COST_FACTOR).coerceIn(MOVING_INTERVAL_MS, DEFAULT_CAPTURE_INTERVAL_MS)
        val since = if (lastCaptureUptimeMs == Long.MIN_VALUE) pace else uptimeMillis() - lastCaptureUptimeMs
        val windowRef = WeakReference(window)
        val runnable = Runnable {
            movingRunnable = null
            val active = currentActivity?.get()
            if (active != null && active.window === windowRef.get()) captureNow(active)
        }
        movingRunnable = runnable
        mainHandler.postDelayed(runnable, (pace - since).coerceAtLeast(1L))
    }

    override fun onInteractionFinished(window: Window) {
        try {
            if (!TelemetryReplay.shouldCapture()) return
            val decor = window.decorView
            decor.postOnAnimation {
                val active = currentActivity?.get()
                if (active != null && active.window === window) {
                    scheduleThrottledCapture(active)
                }
            }
        } catch (_: Throwable) {
            // telemetry never throws into the app
        }
    }

    private fun attachLayoutListener(activity: Activity, decor: View) {
        if (layoutListeners.containsKey(decor)) return
        val activityRef = WeakReference(activity)
        val listener = ViewTreeObserver.OnGlobalLayoutListener {
            val target = activityRef.get() ?: return@OnGlobalLayoutListener
            if (target === currentActivity?.get()) {
                scheduleSettledCapture(target)
            }
        }
        val observer = decor.viewTreeObserver
        if (observer.isAlive) {
            observer.addOnGlobalLayoutListener(listener)
            layoutListeners[decor] = listener
        }
        // Compose lays out and draws inside its own view: a recomposition (a screen shown or hidden inside the same
        // ComposeView, an enabled button) never runs a view-level layout pass, only a draw. Identical snapshots are dropped
        // by the replay client's hash, so an animation that keeps drawing costs one walk per maxSettleDelayMillis at most.
        val drawListener = ViewTreeObserver.OnDrawListener {
            val target = activityRef.get() ?: return@OnDrawListener
            if (target === currentActivity?.get()) {
                scheduleSettledCapture(target)
            }
        }
        if (observer.isAlive) {
            observer.addOnDrawListener(drawListener)
            drawListeners[decor] = drawListener
        }
    }

    private fun detachLayoutListener(decor: View) {
        val listener = layoutListeners.remove(decor)
        val observer = decor.viewTreeObserver
        if (listener == null) {
            drawListeners.remove(decor)?.let { if (observer.isAlive) observer.removeOnDrawListener(it) }
            return
        }
        if (observer.isAlive) {
            observer.removeOnGlobalLayoutListener(listener)
        }
        drawListeners.remove(decor)?.let { if (observer.isAlive) observer.removeOnDrawListener(it) }
    }

    private fun scheduleThrottledCapture(activity: Activity) {
        if (!TelemetryReplay.shouldCapture()) {
            cancelTrailing()
            return
        }
        val interval = TelemetryReplay.configuration()?.captureIntervalMillis ?: DEFAULT_CAPTURE_INTERVAL_MS
        val now = uptimeMillis()
        val elapsed = if (lastCaptureUptimeMs == Long.MIN_VALUE) interval else now - lastCaptureUptimeMs
        if (elapsed >= interval) {
            cancelTrailing()
            captureNow(activity)
            return
        }
        if (trailingRunnable != null) return
        val activityRef = WeakReference(activity)
        val runnable = Runnable {
            trailingRunnable = null
            val target = activityRef.get() ?: return@Runnable
            if (target === currentActivity?.get()) {
                captureNow(target)
            }
        }
        trailingRunnable = runnable
        mainHandler.postDelayed(runnable, (interval - elapsed).coerceAtLeast(1L))
    }

    private fun scheduleSettledActive() {
        val active = currentActivity?.get() ?: return
        scheduleSettledCapture(active)
    }

    /**
     * Debounces a change: the snapshot is taken once nothing changed for `settleMillis` (so not in the middle of a
     * crossfade or other animation), and at the latest `maxSettleDelayMillis` after the first unsettled change.
     */
    private fun scheduleSettledCapture(activity: Activity) {
        if (!TelemetryReplay.shouldCapture()) {
            cancelTrailing()
            return
        }
        val config = TelemetryReplay.configuration()
        val settle = config?.settleMillis ?: DEFAULT_SETTLE_MS
        val maxDelay = config?.maxSettleDelayMillis ?: DEFAULT_MAX_SETTLE_MS
        val now = uptimeMillis()
        if (firstUnsettledUptimeMs == Long.MIN_VALUE) firstUnsettledUptimeMs = now
        val untilCap = firstUnsettledUptimeMs + maxDelay - now
        val delay = minOf(settle, untilCap).coerceAtLeast(1L)
        settleRunnable?.let(mainHandler::removeCallbacks)
        val activityRef = WeakReference(activity)
        val runnable = Runnable {
            settleRunnable = null
            firstUnsettledUptimeMs = Long.MIN_VALUE
            val target = activityRef.get() ?: return@Runnable
            if (target === currentActivity?.get()) captureNow(target)
        }
        settleRunnable = runnable
        mainHandler.postDelayed(runnable, delay)
    }

    private fun captureNow(activity: Activity) {
        if (!TelemetryReplay.shouldCapture()) return
        val config = TelemetryReplay.configuration() ?: return
        val client = Telemetry.client
        val started = SystemClock.elapsedRealtimeNanos()
        val snapshot = WireframeCapture.capture(
            activity = activity,
            safeLabels = config.safeLabels,
            blockedIdentifiers = config.blockedIdentifiers,
            unmaskedIdentifiers = config.unmaskedIdentifiers,
            screenName = client?.currentView,
            scrubber = client?.configuration?.scrub ?: TelemetryScrub.default,
            timestampMs = client?.nowMillis ?: System.currentTimeMillis(),
        ) ?: return
        lastCaptureCostMs = (SystemClock.elapsedRealtimeNanos() - started) / 1_000_000
        lastCaptureUptimeMs = uptimeMillis()
        TelemetryReplay.recordSnapshot(snapshot)
    }

    private fun cancelTrailing() {
        movingRunnable?.let(mainHandler::removeCallbacks)
        movingRunnable = null
        trailingRunnable?.let(mainHandler::removeCallbacks)
        trailingRunnable = null
        settleRunnable?.let(mainHandler::removeCallbacks)
        settleRunnable = null
        firstUnsettledUptimeMs = Long.MIN_VALUE
    }

    internal fun reset() {
        cancelTrailing()
        for ((decor, listener) in layoutListeners.entries) {
            runCatching {
                val observer = decor.viewTreeObserver
                if (observer.isAlive) observer.removeOnGlobalLayoutListener(listener)
            }
        }
        layoutListeners.clear()
        for ((decor, listener) in drawListeners.entries) {
            runCatching {
                val observer = decor.viewTreeObserver
                if (observer.isAlive) observer.removeOnDrawListener(listener)
            }
        }
        drawListeners.clear()
        currentActivity = null
        lastCaptureUptimeMs = Long.MIN_VALUE
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit

    override fun onActivityStarted(activity: Activity) = Unit

    override fun onActivityStopped(activity: Activity) = Unit

    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

    private companion object {
        /** Events come late when the main thread is busy; more than this is a clock of another kind */
        const val MAX_EVENT_AGE_MILLIS = 10_000L
        const val DEFAULT_CAPTURE_INTERVAL_MS = 500L
        const val DEFAULT_SETTLE_MS = 250L
        const val MOVING_INTERVAL_MS = 200L
        const val MOVING_COST_FACTOR = 20L
        const val DEFAULT_MAX_SETTLE_MS = 1000L
    }
}
