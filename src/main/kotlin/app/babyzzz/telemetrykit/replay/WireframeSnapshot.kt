package app.babyzzz.telemetrykit.replay

/** Axis-aligned rectangle in viewport coordinates (dp on Android, pt on iOS). */
public data class WireframeRect(
    public val left: Float,
    public val top: Float,
    public val width: Float,
    public val height: Float,
) {
    public val right: Float get() = left + width
    public val bottom: Float get() = top + height

    public fun contains(x: Float, y: Float): Boolean =
        width > 0f && height > 0f && x >= left && x < right && y >= top && y < bottom
}

/** Semantic UI role of a wireframe node, independent of platform UI toolkits. */
public enum class WireframeRole {
    CONTAINER,
    TEXT,
    BUTTON,
    INPUT,
    SWITCH,
    CHECKBOX,
    RADIO,
    TAB,
    IMAGE,
    ICON,
    VIDEO,
    DIALOG,
    SHEET,
    SCROLL,
    WEBVIEW,
}

/** Interactive visual state flags of a wireframe node. */
public enum class NodeState {
    DISABLED,
    CHECKED,
    SELECTED,
    FOCUSED,
}

/**
 * Privacy-safe visual styling hints for a wireframe node (colors, borders, corner radius, typography, heading flag).
 * Contains only numeric geometry/color metadata and semantic heading hints — never raw text or media content.
 */
public data class WireframeStyle(
    public val backgroundColor: String? = null,
    public val borderColor: String? = null,
    public val borderWidth: Float? = null,
    public val cornerRadius: Float? = null,
    public val textColor: String? = null,
    public val fontSize: Float? = null,
    public val fontWeight: Int? = null,
    public val textAlign: String? = null,
    public val isHeading: Boolean = false,
)

/**
 * One immutable node in a captured UI wireframe tree.
 *
 * Privacy invariants:
 * - [label] is only ever populated when an element's static text matches `safeLabels`, or when the capture found the element
 *   (or an ancestor) listed in `ReplayConfiguration.unmaskedIdentifiers` and set [textUnmasked]; otherwise it must stay `null`
 *   and [maskedTextLength] carries only a coarse bucketed hint (`0`, `4`, `8`, or `16`).
 * - [RrwebEncoder] enforces these invariants fail-closed regardless of what a caller constructs.
 */
public data class WireframeNode(
    public val id: Int,
    public val role: WireframeRole,
    public val rect: WireframeRect,
    public val zIndex: Int = 0,
    public val identifier: String? = null,
    public val label: String? = null,
    public val maskedTextLength: Int = 0,
    public val state: Set<NodeState> = emptySet(),
    public val blocked: Boolean = false,
    public val children: List<WireframeNode> = emptyList(),
    public val style: WireframeStyle? = null,
    public val icon: String? = null,
    /** The capture recorded [label] because the element is listed in `unmaskedIdentifiers`, not because it matches `safeLabels`; the encoder then emits the scrubbed label. Never set for inputs. */
    public val textUnmasked: Boolean = false,
) {
    /** Constructor of versions before [textUnmasked]. */
    @Deprecated("Kept for binary compatibility.", level = DeprecationLevel.HIDDEN)
    public constructor(
        id: Int,
        role: WireframeRole,
        rect: WireframeRect,
        zIndex: Int,
        identifier: String?,
        label: String?,
        maskedTextLength: Int,
        state: Set<NodeState>,
        blocked: Boolean,
        children: List<WireframeNode>,
        style: WireframeStyle?,
        icon: String?,
    ) : this(id, role, rect, zIndex, identifier, label, maskedTextLength, state, blocked, children, style, icon, false)
}

/** Immutable UI wireframe snapshot captured on the UI thread and encoded off-thread into rrweb v2 events. */
public data class WireframeSnapshot(
    public val timestampMs: Long,
    public val viewportWidth: Int,
    public val viewportHeight: Int,
    public val screenName: String? = null,
    public val roots: List<WireframeNode>,
    /** Theme detected from the platform for the captured window, `null` when unknown; resolved against the configuration before encoding. */
    public val theme: ReplayTheme? = null,
) {
    /** Constructor of versions before [theme]. */
    @Deprecated("Kept for binary compatibility.", level = DeprecationLevel.HIDDEN)
    public constructor(
        timestampMs: Long,
        viewportWidth: Int,
        viewportHeight: Int,
        screenName: String?,
        roots: List<WireframeNode>,
    ) : this(timestampMs, viewportWidth, viewportHeight, screenName, roots, null)
}

/** Touch interaction kinds mapped to rrweb `MouseInteractions`. */
public enum class TouchAction {
    TOUCH_START,
    TOUCH_END,
    TOUCH_CANCEL,
    CLICK,
}

/** A single touch or tap event in viewport coordinates (dp/pt). [pointer] tells fingers apart that are down together (0 for the first). */
public data class WireframeTouch(
    public val timestampMs: Long,
    public val action: TouchAction,
    public val x: Float,
    public val y: Float,
    public val nodeId: Int? = null,
    public val pointer: Int = 0,
)

/** Where a finger was, and when (dp/pt). */
public data class WireframeTouchPoint(
    public val timestampMs: Long,
    public val x: Float,
    public val y: Float,
)

/** A piece of a finger's path, oldest point first. */
public data class WireframeTouchPath(
    public val pointer: Int,
    public val points: List<WireframeTouchPoint>,
)
