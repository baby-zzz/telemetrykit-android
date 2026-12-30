package app.babyzzz.telemetrykit.replay

import app.babyzzz.telemetrykit.ElementIds
import app.babyzzz.telemetrykit.TelemetryScrub
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pure JVM encoder converting [WireframeSnapshot] and [WireframeTouch] values into standard `rrweb` v2 JSON events.
 *
 * Emits only standard `rrweb` event types (`4` Meta, `2` FullSnapshot, `3` IncrementalSnapshot `MouseInteraction`)
 * and enforces fail-closed privacy guarantees on every snapshot:
 * - Blocked / media nodes (`blocked == true`, `IMAGE`, `VIDEO`, `WEBVIEW`) emit `rr_width` / `rr_height` empty boxes
 *   with zero children and zero text so the replay player renders hatched blocked placeholders.
 * - Input nodes (`INPUT`) always render `"******"`, never reading or revealing length or content.
 * - Text/button labels are emitted only on exact match in [safeLabels], or when the capture flagged the node `textUnmasked`
 *   (its id is in `unmaskedIdentifiers`), and passed through [scrubber]; any other
 *   text is masked to `*` repeated to a coarse bucket (`4`, `8`, or `16`).
 * - Identifiers (`data-tk-id`) are resolved through [ids] (a known constant, a template, or `[masked]`; never an app's
 *   data-bearing tag as it is) and then [scrubber]; screen names are passed through [scrubber].
 */
public class RrwebEncoder(
    private val safeLabels: Set<String> = emptySet(),
    private val scrubber: TelemetryScrub = TelemetryScrub.default,
    private val ids: ElementIds = ElementIds.None,
) {
    /** Binary-compatible constructor of versions before [ids]. */
    @Deprecated("Kept for binary compatibility.", level = DeprecationLevel.HIDDEN)
    public constructor(safeLabels: Set<String>, scrubber: TelemetryScrub) : this(safeLabels, scrubber, ElementIds.None)

    private val lock = Any()
    private var lastWidth: Int? = null
    private var lastHeight: Int? = null
    private var lastScreenName: String? = null
    private var lastSnapshot: WireframeSnapshot? = null
    private var nodeIdMap: Map<Int, Int> = emptyMap()

    /** Resets viewport/screen tracking and node mapping (e.g. when starting a new replay session). */
    public fun reset() {
        synchronized(lock) {
            lastWidth = null
            lastHeight = null
            lastScreenName = null
            lastSnapshot = null
            nodeIdMap = emptyMap()
        }
    }

    /**
     * Encodes [snapshot] as `[Meta, FullSnapshot]` on the first snapshot or whenever viewport dimensions or
     * [WireframeSnapshot.screenName] change, or `[FullSnapshot]` otherwise.
     */
    public fun encodeSnapshot(snapshot: WireframeSnapshot): List<JsonObject> {
        synchronized(lock) {
            val cleanScreen = cleanScreenName(snapshot.screenName)
            val needsMeta = lastWidth != snapshot.viewportWidth ||
                lastHeight != snapshot.viewportHeight ||
                lastScreenName != cleanScreen
            lastWidth = snapshot.viewportWidth
            lastHeight = snapshot.viewportHeight
            lastScreenName = cleanScreen

            val events = ArrayList<JsonObject>(2)
            if (needsMeta) {
                events.add(buildMetaEvent(snapshot.timestampMs, snapshot.viewportWidth, snapshot.viewportHeight, cleanScreen))
            }
            val idMap = HashMap<Int, Int>()
            val full = buildFullSnapshotEvent(snapshot, idMap)
            lastSnapshot = snapshot
            nodeIdMap = idMap
            events.add(full)
            return events
        }
    }

    /** Encodes a single `Meta` (`type: 4`) event for [snapshot]. */
    public fun encodeMeta(snapshot: WireframeSnapshot): JsonObject =
        buildMetaEvent(snapshot.timestampMs, snapshot.viewportWidth, snapshot.viewportHeight, cleanScreenName(snapshot.screenName))

    /** Encodes a single `FullSnapshot` (`type: 2`) event for [snapshot] and updates the internal touch hit-test map. */
    public fun encodeFullSnapshot(snapshot: WireframeSnapshot): JsonObject {
        synchronized(lock) {
            val idMap = HashMap<Int, Int>()
            val event = buildFullSnapshotEvent(snapshot, idMap)
            lastSnapshot = snapshot
            nodeIdMap = idMap
            return event
        }
    }

    /** Encodes [touch] as a standard `rrweb` `IncrementalSnapshot` (`type: 3`, `source: 2` `MouseInteraction`). */
    public fun encodeTouch(touch: WireframeTouch): JsonObject {
        val resolvedId = synchronized(lock) { resolveTouchNodeId(touch) }
        val interactionType = when (touch.action) {
            TouchAction.TOUCH_START -> MOUSE_INTERACTION_TOUCH_START
            TouchAction.TOUCH_END -> MOUSE_INTERACTION_TOUCH_END
            TouchAction.TOUCH_CANCEL -> MOUSE_INTERACTION_TOUCH_CANCEL
            TouchAction.CLICK -> MOUSE_INTERACTION_CLICK
        }
        return buildJsonObject {
            put("type", EVENT_INCREMENTAL_SNAPSHOT)
            put("timestamp", touch.timestampMs)
            put(
                "data",
                buildJsonObject {
                    put("source", INCREMENTAL_SOURCE_MOUSE_INTERACTION)
                    put("type", interactionType)
                    put("id", resolvedId)
                    put("x", roundOneDecimal(touch.x))
                    put("y", roundOneDecimal(touch.y))
                    put("pointerType", POINTER_TYPE_TOUCH)
                    put("pointer", touch.pointer)
                },
            )
        }
    }

    /**
     * Encodes a finger's [path] as a standard `rrweb` `TouchMove` (`type: 3`, `source: 6`) plus `pointer`, the finger's
     * number; `null` without points. A path crosses many elements, so it names none (the body).
     */
    public fun encodeTouchPath(path: WireframeTouchPath): JsonObject? {
        val end = path.points.lastOrNull() ?: return null
        return buildJsonObject {
            put("type", EVENT_INCREMENTAL_SNAPSHOT)
            put("timestamp", end.timestampMs)
            put(
                "data",
                buildJsonObject {
                    put("source", INCREMENTAL_SOURCE_TOUCH_MOVE)
                    put(
                        "positions",
                        buildJsonArray {
                            for (point in path.points) {
                                add(
                                    buildJsonObject {
                                        put("x", roundOneDecimal(point.x))
                                        put("y", roundOneDecimal(point.y))
                                        put("id", ID_BODY)
                                        put("timeOffset", point.timestampMs - end.timestampMs)
                                    },
                                )
                            }
                        },
                    )
                    put("pointer", path.pointer)
                },
            )
        }
    }

    /** Whether the last encoded snapshot has a text field at that point, also one with something else drawn above it. */
    public fun isInputAt(x: Float, y: Float): Boolean {
        fun has(node: WireframeNode): Boolean =
            (node.role == WireframeRole.INPUT && node.rect.contains(x, y)) || node.children.any(::has)
        return synchronized(lock) { lastSnapshot }?.roots?.any(::has) ?: false
    }

    private fun resolveTouchNodeId(touch: WireframeTouch): Int {
        val explicit = touch.nodeId
        if (explicit != null) {
            val mapped = nodeIdMap[explicit]
            if (mapped != null) return mapped
            if (lastSnapshot == null) return explicit
        }
        val snapshot = lastSnapshot ?: return ID_BODY
        val hit = hitTest(snapshot.roots, touch.x, touch.y) ?: return ID_BODY
        return nodeIdMap[hit.id] ?: ID_BODY
    }

    private fun buildMetaEvent(timestampMs: Long, width: Int, height: Int, cleanScreen: String?): JsonObject {
        val href = if (cleanScreen.isNullOrEmpty()) "app://app" else "app://$cleanScreen"
        return buildJsonObject {
            put("type", EVENT_META)
            put("timestamp", timestampMs)
            put(
                "data",
                buildJsonObject {
                    put("href", href)
                    put("width", width)
                    put("height", height)
                },
            )
        }
    }

    private fun buildFullSnapshotEvent(snapshot: WireframeSnapshot, idMap: MutableMap<Int, Int>): JsonObject {
        val dark = snapshot.theme == ReplayTheme.DARK
        var nextId = FIRST_NODE_ID
        val allocId: () -> Int = { nextId++ }
        val bodyChildren = buildJsonArray {
            for (root in snapshot.roots) {
                add(encodeNode(root, snapshot.viewportWidth, snapshot.viewportHeight, idMap, allocId))
            }
        }
        val document = buildJsonObject {
            put("type", NODE_DOCUMENT)
            put("id", ID_DOCUMENT)
            put("compatMode", "CSS1Compat")
            put(
                "childNodes",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("type", NODE_DOCUMENT_TYPE)
                            put("id", ID_DOCTYPE)
                            put("name", "html")
                            put("publicId", "")
                            put("systemId", "")
                        },
                    )
                    add(
                        buildJsonObject {
                            put("type", NODE_ELEMENT)
                            put("id", ID_HTML)
                            put("tagName", "html")
                            put("attributes", buildJsonObject {})
                            put(
                                "childNodes",
                                buildJsonArray {
                                    add(
                                        buildJsonObject {
                                            put("type", NODE_ELEMENT)
                                            put("id", ID_HEAD)
                                            put("tagName", "head")
                                            put("attributes", buildJsonObject {})
                                            put(
                                                "childNodes",
                                                buildJsonArray {
                                                    add(
                                                        buildJsonObject {
                                                            put("type", NODE_ELEMENT)
                                                            put("id", ID_STYLE)
                                                            put("tagName", "style")
                                                            put("attributes", buildJsonObject {})
                                                            put(
                                                                "childNodes",
                                                                buildJsonArray {
                                                                    add(
                                                                        buildJsonObject {
                                                                            put("type", NODE_TEXT)
                                                                            put("id", ID_STYLE_TEXT)
                                                                            put("isStyle", true)
                                                                            put("textContent", WIREFRAME_CSS)
                                                                        },
                                                                    )
                                                                },
                                                            )
                                                        },
                                                    )
                                                },
                                            )
                                        },
                                    )
                                    add(
                                        buildJsonObject {
                                            put("type", NODE_ELEMENT)
                                            put("id", ID_BODY)
                                            put("tagName", "body")
                                            put(
                                                "attributes",
                                                buildJsonObject {
                                                    put("data-tk-theme", if (dark) "dark" else "light")
                                                    put(
                                                        "style",
                                                        "margin:0;padding:0;width:${snapshot.viewportWidth}px;height:${snapshot.viewportHeight}px;background:${if (dark) "#111217" else "#f1f5f9"};position:relative;overflow:hidden;",
                                                    )
                                                },
                                            )
                                            put("childNodes", bodyChildren)
                                        },
                                    )
                                },
                            )
                        },
                    )
                },
            )
        }
        return buildJsonObject {
            put("type", EVENT_FULL_SNAPSHOT)
            put("timestamp", snapshot.timestampMs)
            put(
                "data",
                buildJsonObject {
                    put("node", document)
                    put(
                        "initialOffset",
                        buildJsonObject {
                            put("top", 0)
                            put("left", 0)
                        },
                    )
                },
            )
        }
    }

    private fun encodeNode(
        node: WireframeNode,
        viewportWidth: Int,
        viewportHeight: Int,
        idMap: MutableMap<Int, Int>,
        allocId: () -> Int,
    ): JsonObject {
        val domId = allocId()
        idMap[node.id] = domId
        val isBlocked = isEffectivelyBlocked(node)
        val cleanId = sanitizeIdentifier(node.identifier, scrubber, ids)
        val cleanIcon = if (isBlocked) null else sanitizeIconKey(node.icon)
        val nodeStyle = node.style
        val hasBadge = cleanId != null && (isBlocked || isInteractiveControl(node.role))
        val isCardSurface = isCardSurfaceCandidate(node, viewportWidth, viewportHeight, isBlocked, cleanId) &&
            !(node.rect.width >= viewportWidth * 0.90f && hasCardSurfaceDescendant(node, viewportWidth, viewportHeight, scrubber, ids))
        val isRowControl = (node.role == WireframeRole.RADIO ||
            node.role == WireframeRole.CHECKBOX ||
            node.role == WireframeRole.SWITCH) && node.children.isNotEmpty()
        val isLightFilledButton = node.role == WireframeRole.BUTTON &&
            sanitizeCssColor(nodeStyle?.backgroundColor) == null &&
            isDarkColor(childPreferredTextColor(node)) == true

        val classes = buildString {
            append("tk-node tk-")
            append(roleClass(node.role))
            if (isBlocked) append(" tk-blocked")
            if (isCardSurface) append(" tk-card")
            if (cleanIcon != null) append(" tk-has-icon")
            if (NodeState.DISABLED in node.state) append(" tk-disabled")
            if (NodeState.CHECKED in node.state) append(" tk-checked")
            if (NodeState.SELECTED in node.state) append(" tk-selected")
            if (NodeState.FOCUSED in node.state) append(" tk-focused")
            if (isRowControl) append(" tk-row")
            if (isLightFilledButton) append(" tk-btn-light")
            if (!isBlocked && nodeStyle?.isHeading == true) append(" tk-heading")
            if (hasBadge) append(" tk-id")
        }
        val style = buildString {
            append("position:fixed;left:")
            append(formatDp(node.rect.left))
            append("px;top:")
            append(formatDp(node.rect.top))
            append("px;width:")
            append(formatDp(node.rect.width))
            append("px;height:")
            append(formatDp(node.rect.height))
            append("px;z-index:")
            append(node.zIndex)
            append(';')
            appendNodeInlineStyle(node, nodeStyle, isBlocked)
        }

        val attributes = buildJsonObject {
            put("class", classes)
            put("style", style)
            if (cleanId != null) {
                put("data-tk-id", cleanId)
                if (cleanId != ElementIds.MASKED) put("title", cleanId)
            }
            if (cleanIcon != null) {
                put("data-tk-icon", cleanIcon)
            }
            if (isBlocked) {
                put("rr_width", "${formatDp(node.rect.width)}px")
                put("rr_height", "${formatDp(node.rect.height)}px")
            }
        }

        val childNodes: JsonArray = if (isBlocked || node.role == WireframeRole.ICON) {
            buildJsonArray {}
        } else {
            val text = resolveDisplayText(node)
            buildJsonArray {
                if (text != null) {
                    add(
                        buildJsonObject {
                            put("type", NODE_TEXT)
                            put("id", allocId())
                            put("textContent", text)
                        },
                    )
                }
                for (child in node.children) {
                    add(encodeNode(child, viewportWidth, viewportHeight, idMap, allocId))
                }
            }
        }

        return buildJsonObject {
            put("type", NODE_ELEMENT)
            put("id", domId)
            put("tagName", "div")
            put("attributes", attributes)
            put("childNodes", childNodes)
        }
    }

    private fun resolveDisplayText(node: WireframeNode): String? {
        if (node.role == WireframeRole.ICON) return null
        if (node.role == WireframeRole.INPUT) return INPUT_MASK
        val rawLabel = node.label?.trim()
        if (!rawLabel.isNullOrEmpty()) {
            if (rawLabel in safeLabels || node.textUnmasked) {
                return scrubber.text(rawLabel)
            }
            val bucket = bucketMaskedLength(maxOf(node.maskedTextLength, rawLabel.length))
            return if (bucket > 0) "*".repeat(bucket) else null
        }
        val bucket = bucketMaskedLength(node.maskedTextLength)
        return if (bucket > 0) "*".repeat(bucket) else null
    }

    private fun cleanScreenName(screenName: String?): String? {
        val trimmed = screenName?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val scrubbed = scrubber.text(trimmed).trim()
        return scrubbed.replace(Regex("\\s+"), "-").takeIf { it.isNotEmpty() }
    }

    public companion object {
        public const val INPUT_MASK: String = "******"

        private const val EVENT_FULL_SNAPSHOT = 2
        private const val EVENT_INCREMENTAL_SNAPSHOT = 3
        private const val EVENT_META = 4

        private const val INCREMENTAL_SOURCE_MOUSE_INTERACTION = 2
        private const val INCREMENTAL_SOURCE_TOUCH_MOVE = 6
        private const val MOUSE_INTERACTION_CLICK = 2
        private const val MOUSE_INTERACTION_TOUCH_START = 7
        private const val MOUSE_INTERACTION_TOUCH_END = 9
        private const val MOUSE_INTERACTION_TOUCH_CANCEL = 10
        private const val POINTER_TYPE_TOUCH = 2

        private const val NODE_DOCUMENT = 0
        private const val NODE_DOCUMENT_TYPE = 1
        private const val NODE_ELEMENT = 2
        private const val NODE_TEXT = 3

        private const val ID_DOCUMENT = 1
        private const val ID_DOCTYPE = 2
        private const val ID_HTML = 3
        private const val ID_HEAD = 4
        private const val ID_STYLE = 5
        private const val ID_STYLE_TEXT = 6
        private const val ID_BODY = 7
        private const val FIRST_NODE_ID = 8

        internal const val WIREFRAME_CSS: String =
            ".tk-node{box-sizing:border-box;overflow:hidden;font-family:Roboto,system-ui,-apple-system,sans-serif;font-size:13px;line-height:1.25;color:#0f172a;background:transparent;border:none;}" +
                ".tk-container,.tk-scroll{background:transparent;border:none;}" +
                ".tk-container.tk-card{background:rgba(255,255,255,.06);border:1px solid rgba(255,255,255,.10);border-radius:12px;}" +
                ".tk-text{display:flex;align-items:center;padding:0;line-height:1.2;background:transparent;border:none;color:inherit;overflow-wrap:break-word;}" +
                ".tk-heading{font-size:16px;font-weight:700;}" +
                ".tk-icon{display:flex;align-items:center;justify-content:center;border-radius:999px;background:rgba(148,163,184,.16);}" +
                ".tk-icon::before{content:\"\";width:45%;height:45%;min-width:6px;min-height:6px;max-width:12px;max-height:12px;border-radius:999px;background:rgba(148,163,184,.58);}" +
                ".tk-icon.tk-has-icon::before{display:none;}" +
                ".tk-button{background:rgba(148,163,184,.18);color:inherit;border:1.5px solid rgba(148,163,184,.55);border-radius:20px;display:flex;align-items:center;justify-content:center;font-weight:600;box-shadow:0 1px 2px rgba(15,23,42,.12);}" +
                ".tk-button.tk-btn-light{background:rgba(241,245,249,.92);color:#0f172a;border-color:#cbd5e1;}" +
                ".tk-button.tk-disabled{background:rgba(148,163,184,.12);border-color:rgba(148,163,184,.3);opacity:.5;box-shadow:none;}" +
                ".tk-button.tk-btn-light.tk-disabled{background:rgba(241,245,249,.65);border-color:rgba(203,213,225,.55);color:#0f172a;}" +
                ".tk-tab{background:rgba(0,0,0,.14);color:inherit;border-top:1px solid rgba(255,255,255,.10);border-radius:0;display:flex;align-items:center;justify-content:center;font-weight:500;font-size:12px;}" +
                ".tk-tab.tk-selected{background:rgba(255,255,255,.05);font-weight:700;}" +
                ".tk-input{background:#fff;border:1.5px solid #94a3b8;border-radius:8px;display:flex;align-items:center;padding:0 10px;color:#475569;letter-spacing:1px;}" +
                ".tk-switch:not(.tk-row){border-radius:999px;background:#cbd5e1;border:1.5px solid #94a3b8;display:flex;align-items:center;padding:3px;}" +
                ".tk-switch:not(.tk-row)::before{content:\"\";width:18px;height:18px;border-radius:50%;background:#fff;box-shadow:0 1px 3px rgba(15,23,42,.28);}" +
                ".tk-switch:not(.tk-row).tk-checked{background:#2563eb;border-color:#1d4ed8;}" +
                ".tk-switch:not(.tk-row).tk-checked::before{margin-left:auto;}" +
                ".tk-checkbox:not(.tk-row){background:#fff;border:2px solid #64748b;border-radius:4px;display:flex;align-items:center;justify-content:center;color:#fff;font-size:13px;font-weight:700;line-height:1;}" +
                ".tk-checkbox:not(.tk-row).tk-checked{background:#2563eb;border-color:#2563eb;}" +
                ".tk-checkbox:not(.tk-row).tk-checked::before{content:\"✓\";}" +
                ".tk-radio:not(.tk-row){background:#fff;border:2px solid #64748b;border-radius:999px;display:flex;align-items:center;justify-content:center;}" +
                ".tk-radio:not(.tk-row).tk-checked{border-color:#2563eb;}" +
                ".tk-radio:not(.tk-row).tk-checked::before{content:\"\";width:50%;height:50%;min-width:8px;min-height:8px;max-width:12px;max-height:12px;border-radius:50%;background:#2563eb;}" +
                ".tk-row{background:rgba(148,163,184,.12);border:1px solid rgba(148,163,184,.35);border-radius:10px;}" +
                ".tk-row.tk-checked,.tk-row.tk-selected{background:rgba(99,102,241,.22);border-color:#60a5fa;}" +
                ".tk-selected{border-color:#60a5fa;}" +
                ".tk-focused{outline:2px solid #3b82f6;outline-offset:1px;}" +
                ".tk-disabled{opacity:.45;}" +
                ".tk-dialog,.tk-sheet{background:#fff;color:#0f172a;border:1px solid #cbd5e1;border-radius:16px;box-shadow:0 10px 28px rgba(15,23,42,.24);}"

        private val HEX_COLOR_RE = Regex("^#(?:[0-9a-fA-F]{3}|[0-9a-fA-F]{4}|[0-9a-fA-F]{6}|[0-9a-fA-F]{8})$")
        private val RGB_COLOR_RE = Regex("^rgba?\\(\\s*\\d{1,3}\\s*,\\s*\\d{1,3}\\s*,\\s*\\d{1,3}(?:\\s*,\\s*(?:0(?:\\.\\d+)?|1(?:\\.0+)?|\\.\\d+))?\\s*\\)$")
        private val ALLOWED_ALIGN = setOf("left", "right", "center", "start", "end", "justify")
        private val ICON_KEY_RE = Regex("^[a-z0-9_-]{1,32}$")

        internal fun childPreferredTextColor(node: WireframeNode): String? {
            sanitizeCssColor(node.style?.textColor)?.let { return it }
            for (child in node.children) {
                sanitizeCssColor(child.style?.textColor)?.let { return it }
            }
            return null
        }

        internal fun isDarkColor(cssColor: String?): Boolean? {
            val s = cssColor?.trim() ?: return null
            val rgb = if (s.startsWith("#")) {
                when (s.length) {
                    4, 5 -> intArrayOf(
                        s.substring(1, 2).repeat(2).toInt(16),
                        s.substring(2, 3).repeat(2).toInt(16),
                        s.substring(3, 4).repeat(2).toInt(16),
                    )
                    7, 9 -> intArrayOf(
                        s.substring(1, 3).toInt(16),
                        s.substring(3, 5).toInt(16),
                        s.substring(5, 7).toInt(16),
                    )
                    else -> return null
                }
            } else if (s.startsWith("rgb")) {
                val parts = s.substringAfter('(').substringBefore(')').split(',')
                if (parts.size < 3) return null
                intArrayOf(
                    parts[0].trim().toIntOrNull() ?: return null,
                    parts[1].trim().toIntOrNull() ?: return null,
                    parts[2].trim().toIntOrNull() ?: return null,
                )
            } else {
                return null
            }
            val lum = (0.299 * rgb[0] + 0.587 * rgb[1] + 0.114 * rgb[2]) / 255.0
            return lum < 0.45
        }

        internal fun isInteractiveControl(role: WireframeRole): Boolean = when (role) {
            WireframeRole.BUTTON,
            WireframeRole.INPUT,
            WireframeRole.SWITCH,
            WireframeRole.CHECKBOX,
            WireframeRole.RADIO,
            WireframeRole.TAB,
            -> true
            else -> false
        }

        private fun isCardSurfaceCandidate(
            node: WireframeNode,
            viewportWidth: Int,
            viewportHeight: Int,
            isBlocked: Boolean,
            cleanId: String?,
        ): Boolean = node.role == WireframeRole.CONTAINER &&
            !isBlocked &&
            cleanId != null &&
            node.rect.height >= 40f &&
            sanitizeCssColor(node.style?.backgroundColor) == null &&
            (node.rect.width < viewportWidth * 0.98f || node.rect.height < viewportHeight * 0.80f)

        private fun hasCardSurfaceDescendant(
            node: WireframeNode,
            viewportWidth: Int,
            viewportHeight: Int,
            scrubber: TelemetryScrub,
            ids: ElementIds,
        ): Boolean {
            for (child in node.children) {
                val childBlocked = isEffectivelyBlocked(child)
                val childId = sanitizeIdentifier(child.identifier, scrubber, ids)
                if (isCardSurfaceCandidate(child, viewportWidth, viewportHeight, childBlocked, childId) ||
                    hasCardSurfaceDescendant(child, viewportWidth, viewportHeight, scrubber, ids)
                ) {
                    return true
                }
            }
            return false
        }

        internal fun sanitizeCssColor(raw: String?): String? {
            val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return if (HEX_COLOR_RE.matches(trimmed) || RGB_COLOR_RE.matches(trimmed)) trimmed else null
        }

        internal fun sanitizeTextAlign(raw: String?): String? {
            val lower = raw?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
            return if (lower in ALLOWED_ALIGN) lower else null
        }

        private fun StringBuilder.appendNodeInlineStyle(node: WireframeNode, style: WireframeStyle?, isBlocked: Boolean) {
            if (style == null) return
            val radius = style.cornerRadius
            if (radius != null && radius.isFinite() && radius >= 0f && radius <= 1000f) {
                append("border-radius:")
                append(formatDp(radius))
                append("px;")
            }
            if (isBlocked) return

            sanitizeCssColor(style.backgroundColor)?.let { bg ->
                append("background:")
                append(bg)
                append(';')
            }
            val borderColor = sanitizeCssColor(style.borderColor)
            val borderWidth = style.borderWidth?.takeIf { it.isFinite() && it > 0f && it <= 100f }
            when {
                borderColor != null && borderWidth != null -> {
                    append("border:")
                    append(formatDp(borderWidth))
                    append("px solid ")
                    append(borderColor)
                    append(';')
                }
                borderColor != null -> {
                    append("border:1px solid ")
                    append(borderColor)
                    append(';')
                }
                borderWidth != null -> {
                    append("border-width:")
                    append(formatDp(borderWidth))
                    append("px;border-style:solid;")
                }
            }
            sanitizeCssColor(style.textColor)?.let { color ->
                append("color:")
                append(color)
                append(';')
            }
            val fontSize = style.fontSize
            if (fontSize != null && fontSize.isFinite() && fontSize > 0f && fontSize <= 200f) {
                append("font-size:")
                append(formatDp(fontSize))
                append("px;")
                if (node.role == WireframeRole.TEXT && node.rect.height > 0f && node.rect.height < fontSize * 1.85f) {
                    append("white-space:nowrap;overflow:visible;")
                }
            }
            val fontWeight = style.fontWeight
            if (fontWeight != null && fontWeight in 100..1000) {
                append("font-weight:")
                append(fontWeight)
                append(';')
            }
            sanitizeTextAlign(style.textAlign)?.let { align ->
                append("text-align:")
                append(align)
                append(";justify-content:")
                append(
                    when (align) {
                        "center" -> "center"
                        "right", "end" -> "flex-end"
                        else -> "flex-start"
                    },
                )
                append(';')
            }
        }

        /** Buckets raw text length to `0`, `4`, `8`, or `16` so exact character counts cannot leak. */
        public fun bucketMaskedLength(length: Int): Int = when {
            length <= 0 -> 0
            length <= 4 -> 4
            length <= 8 -> 8
            else -> 16
        }

        internal fun isEffectivelyBlocked(node: WireframeNode): Boolean =
            node.blocked ||
                node.role == WireframeRole.IMAGE ||
                node.role == WireframeRole.VIDEO ||
                node.role == WireframeRole.WEBVIEW

        /**
         * What a node's identifier is recorded as: null without one, else what [ids] allows (the tag itself, a template or
         * [ElementIds.MASKED]), scrubbed and cut to 128 characters.
         */
        internal fun sanitizeIdentifier(identifier: String?, scrubber: TelemetryScrub, ids: ElementIds = ElementIds.None): String? {
            val trimmed = identifier?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val allowed = ids.resolve(trimmed).takeIf { it.isNotEmpty() } ?: return null
            if (allowed == ElementIds.MASKED) return allowed
            return scrubber.text(allowed).trim().takeIf { it.isNotEmpty() }?.take(128)
        }

        internal fun sanitizeIconKey(icon: String?): String? {
            val trimmed = icon?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return if (ICON_KEY_RE.matches(trimmed)) trimmed else null
        }

        internal fun roleClass(role: WireframeRole): String = when (role) {
            WireframeRole.CONTAINER -> "container"
            WireframeRole.TEXT -> "text"
            WireframeRole.BUTTON -> "button"
            WireframeRole.INPUT -> "input"
            WireframeRole.SWITCH -> "switch"
            WireframeRole.CHECKBOX -> "checkbox"
            WireframeRole.RADIO -> "radio"
            WireframeRole.TAB -> "tab"
            WireframeRole.IMAGE -> "image"
            WireframeRole.ICON -> "icon"
            WireframeRole.VIDEO -> "video"
            WireframeRole.DIALOG -> "dialog"
            WireframeRole.SHEET -> "sheet"
            WireframeRole.SCROLL -> "scroll"
            WireframeRole.WEBVIEW -> "webview"
        }

        internal fun formatDp(value: Float): String {
            if (!value.isFinite()) return "0"
            val tenths = (value * 10f).roundToInt()
            if (tenths == 0) return "0"
            val sign = if (tenths < 0) "-" else ""
            val magnitude = abs(tenths)
            val whole = magnitude / 10
            val frac = magnitude % 10
            return if (frac == 0) "$sign$whole" else "$sign$whole.$frac"
        }

        private fun roundOneDecimal(value: Float): Float {
            if (!value.isFinite()) return 0f
            return (value * 10f).roundToInt() / 10f
        }

        /** Finds the topmost / deepest node whose [WireframeNode.rect] contains ([x], [y]). */
        internal fun hitTest(nodes: List<WireframeNode>, x: Float, y: Float): WireframeNode? {
            // Check higher zIndex first, then later draw order
            val ordered = nodes.withIndex().sortedWith(
                compareByDescending<IndexedValue<WireframeNode>> { it.value.zIndex }
                    .thenByDescending { it.index },
            )
            for (entry in ordered) {
                val node = entry.value
                if (!isEffectivelyBlocked(node)) {
                    hitTest(node.children, x, y)?.let { return it }
                }
                if (node.rect.contains(x, y)) return node
            }
            return null
        }

        /**
         * Stable structural hash of [snapshot] for deduplicating identical idle frames.
         * Excludes [WireframeSnapshot.timestampMs] and never hashes raw non-safe label text.
         */
        public fun snapshotHash(
            snapshot: WireframeSnapshot,
            safeLabels: Set<String> = emptySet(),
            scrubber: TelemetryScrub = TelemetryScrub.default,
            ids: ElementIds = ElementIds.None,
        ): String {
            val digest = MessageDigest.getInstance("SHA-256")
            fun feed(value: String) {
                digest.update(value.toByteArray(Charsets.UTF_8))
                digest.update(0)
            }

            fun feedInt(value: Int) {
                digest.update((value ushr 24).toByte())
                digest.update((value ushr 16).toByte())
                digest.update((value ushr 8).toByte())
                digest.update(value.toByte())
            }

            feed(snapshot.theme?.name.orEmpty())

            fun feedNode(node: WireframeNode) {
                val blocked = isEffectivelyBlocked(node)
                feedInt(node.role.ordinal)
                feedInt(node.rect.left.roundToInt())
                feedInt(node.rect.top.roundToInt())
                feedInt(node.rect.width.roundToInt())
                feedInt(node.rect.height.roundToInt())
                feedInt(node.zIndex)
                feed(sanitizeIdentifier(node.identifier, scrubber, ids).orEmpty())
                feed(if (blocked) "" else sanitizeIconKey(node.icon).orEmpty())
                digest.update(if (blocked) 1 else 0)
                var stateMask = 0
                for (st in node.state) stateMask = stateMask or (1 shl st.ordinal)
                feedInt(stateMask)
                val st = node.style
                if (st != null) {
                    digest.update(1)
                    feed(sanitizeCssColor(st.backgroundColor).orEmpty())
                    feed(sanitizeCssColor(st.borderColor).orEmpty())
                    feedInt(((st.borderWidth ?: 0f) * 10f).roundToInt())
                    feedInt(((st.cornerRadius ?: 0f) * 10f).roundToInt())
                    feed(sanitizeCssColor(st.textColor).orEmpty())
                    feedInt(((st.fontSize ?: 0f) * 10f).roundToInt())
                    feedInt(st.fontWeight ?: 0)
                    feed(sanitizeTextAlign(st.textAlign).orEmpty())
                    digest.update(if (st.isHeading) 1 else 0)
                } else {
                    digest.update(0)
                }
                if (blocked) {
                    feedInt(0)
                } else {
                    if (node.role == WireframeRole.INPUT) {
                        feed("I")
                    } else {
                        val rawLabel = node.label?.trim()
                        if (!rawLabel.isNullOrEmpty() && (rawLabel in safeLabels || node.textUnmasked)) {
                            feed("L:${scrubber.text(rawLabel)}")
                        } else {
                            val len = bucketMaskedLength(maxOf(node.maskedTextLength, rawLabel?.length ?: 0))
                            feed("M:$len")
                        }
                    }
                    feedInt(node.children.size)
                    for (child in node.children) {
                        feedNode(child)
                    }
                }
            }

            feedInt(snapshot.viewportWidth)
            feedInt(snapshot.viewportHeight)
            feed(snapshot.screenName?.trim()?.let { scrubber.text(it) }.orEmpty())
            feedInt(snapshot.roots.size)
            for (root in snapshot.roots) {
                feedNode(root)
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
