package app.babyzzz.telemetrykit.androidx

import android.view.View
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.LayoutInfo
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.node.RootForTest
import kotlin.math.abs
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsConfiguration
import androidx.compose.ui.semantics.SemanticsModifier
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextAlign
import app.babyzzz.telemetrykit.ElementIds
import app.babyzzz.telemetrykit.TelemetryScrub
import app.babyzzz.telemetrykit.replay.NodeState
import app.babyzzz.telemetrykit.replay.RrwebEncoder
import app.babyzzz.telemetrykit.replay.WireframeNode
import app.babyzzz.telemetrykit.replay.WireframeRect
import app.babyzzz.telemetrykit.replay.WireframeRole
import app.babyzzz.telemetrykit.replay.WireframeStyle

/**
 * Walks Compose [RootForTest] unmerged semantics trees into platform-agnostic [WireframeNode]s.
 *
 * All Compose classes are confined to this file and only touched when [ComposeSupport.present] is true,
 * keeping `telemetrykit-androidx` free of Compose runtime dependencies when an app does not use Compose.
 */
internal object ComposeWireframeWalker {
    /** The Compose root's size in pixels, for the walk in progress (the capture runs on the main thread, one walk at a time) */
    private val screenSize = ThreadLocal<Pair<Float, Float>>()

    /** The embedded Android views of the walk in progress that no layout has claimed yet; the caller adds what is left on top */
    private val embeddedPool = ThreadLocal<MutableList<WireframeNode>?>()

    /** True for a layout that covers (nearly) the whole Compose root: a scrim or another full-screen dismiss target, never an icon button */
    private fun coversScreen(widthPx: Float, heightPx: Float): Boolean {
        val (w, h) = screenSize.get() ?: return false
        return w > 0f && h > 0f && widthPx >= w * 0.9f && heightPx >= h * 0.9f
    }

    fun tryWalk(
        view: View,
        windowOffsetX: Float,
        windowOffsetY: Float,
        density: Float,
        zIndex: Int,
        roleOverride: WireframeRole?,
        safeLabels: Set<String>,
        blockedIdentifiers: Set<String>,
        unmaskedIdentifiers: ElementIds,
        scrubber: TelemetryScrub,
        nextId: () -> Int,
        embedded: MutableList<WireframeNode>? = null,
    ): List<WireframeNode>? {
        if (view !is RootForTest) return null
        embeddedPool.set(embedded)
        val location = IntArray(2)
        view.getLocationInWindow(location)
        val rootX = windowOffsetX + location[0]
        val rootY = windowOffsetY + location[1]
        val rootSemantics = runCatching { view.semanticsOwner.unmergedRootSemanticsNode }.getOrNull() ?: return null
        screenSize.set(Pair(rootSemantics.boundsInRoot.width, rootSemantics.boundsInRoot.height))
        return walkNode(
            node = rootSemantics,
            rootX = rootX,
            rootY = rootY,
            density = density,
            zIndex = zIndex,
            roleOverride = roleOverride,
            safeLabels = safeLabels,
            blockedIdentifiers = blockedIdentifiers,
            unmaskedIdentifiers = unmaskedIdentifiers,
            scrubber = scrubber,
            nextId = nextId,
        )
    }

    private fun walkNode(
        node: SemanticsNode,
        rootX: Float,
        rootY: Float,
        density: Float,
        zIndex: Int,
        roleOverride: WireframeRole?,
        safeLabels: Set<String>,
        blockedIdentifiers: Set<String>,
        unmaskedIdentifiers: ElementIds,
        scrubber: TelemetryScrub,
        nextId: () -> Int,
        ancestorUnmasked: Boolean = false,
    ): List<WireframeNode> {
        if (!node.layoutInfo.isPlaced) return emptyList()
        val bounds = node.boundsInRoot
        val widthPx = bounds.right - bounds.left
        val heightPx = bounds.bottom - bounds.top
        if (widthPx <= 0f || heightPx <= 0f) return emptyList()
        if (clippedAway(node.layoutInfo, bounds.left, bounds.top, bounds.right, bounds.bottom)) return emptyList()

        val config = node.config
        val rawTag = config.getOrNull(SemanticsProperties.TestTag)
        val cleanId = rawTag?.trim()?.takeIf { it.isNotEmpty() }?.let { scrubber.text(it).trim().takeIf { s -> s.isNotEmpty() } }

        val composeRole = config.getOrNull(SemanticsProperties.Role)
        val hasEditableText = SemanticsProperties.EditableText in config ||
            SemanticsActions.SetText in config ||
            SemanticsProperties.Password in config

        val mappedRole = when {
            hasEditableText -> WireframeRole.INPUT
            composeRole != null -> mapRole(composeRole)
            SemanticsProperties.ToggleableState in config -> WireframeRole.CHECKBOX
            SemanticsProperties.IsDialog in config -> WireframeRole.DIALOG
            SemanticsProperties.VerticalScrollAxisRange in config ||
                SemanticsProperties.HorizontalScrollAxisRange in config -> WireframeRole.SCROLL
            SemanticsProperties.Text in config -> {
                if (SemanticsActions.OnClick in config) WireframeRole.BUTTON else WireframeRole.TEXT
            }
            SemanticsActions.OnClick in config && node.children.isEmpty() -> WireframeRole.BUTTON
            else -> WireframeRole.CONTAINER
        }
        val widthDp = widthPx / density
        val heightDp = heightPx / density
        val isSmallUntaggedIcon = composeRole == Role.Image &&
            roleOverride == null &&
            cleanId == null &&
            widthDp <= WireframeCapture.SMALL_ICON_MAX_DP &&
            heightDp <= WireframeCapture.SMALL_ICON_MAX_DP
        // A vector (Icon(ImageVector), an XML vector) is an icon the app ships, never user data; a bitmap, a loaded photo or an
        // unknown painter stays an image (blocked)
        val painter = if ((composeRole == Role.Image || ReplayIconKey in config) && roleOverride == null) ComposePainters.of(node.layoutInfo) else PainterInfo.NONE
        val isVectorIcon = composeRole == Role.Image && painter.kind == PainterKind.VECTOR
        // A box that says "image" and holds only vector icons (a placeholder where a photo would be) is not a photo either
        val isVectorOnlyWrapper = composeRole == Role.Image && roleOverride == null && painter.kind == PainterKind.NONE && vectorOnly(node)
        // a dismiss target that covers the screen (the modal drawer's scrim: "Close navigation menu") is a layer, not a button
        val isScreenDismissTarget = mappedRole == WireframeRole.BUTTON && node.children.isEmpty() &&
            SemanticsProperties.Text !in config && coversScreen(widthPx, heightPx)
        // an indeterminate circular progress indicator is a spinner; a linear bar (wide and short) and a determinate value stay as they are
        val isSpinner = roleOverride == null &&
            config.getOrNull(SemanticsProperties.ProgressBarRangeInfo) == ProgressBarRangeInfo.Indeterminate &&
            WireframeCapture.isSpinnerShape(widthPx, heightPx)
        // a small round indicator with a value: how far a pull to refresh has come, an upload
        val progress = config.getOrNull(SemanticsProperties.ProgressBarRangeInfo)
        val isRing = roleOverride == null && progress != null && progress != ProgressBarRangeInfo.Indeterminate &&
            widthDp <= WireframeCapture.RING_MAX_DP && WireframeCapture.isSpinnerShape(widthPx, heightPx)
        // a layout that only draws (an `Icon` without a description, a `Canvas`) and says which icon it is
        val isStatedIcon = roleOverride == null && ReplayIconKey in config && SemanticsProperties.Text !in config &&
            (mappedRole == WireframeRole.CONTAINER || mappedRole == WireframeRole.IMAGE) &&
            config[ReplayIconKey].matches(ICON_KEY_RE) && ComposeLayoutChildren.of(node.layoutInfo).isEmpty()
        val role = when {
            roleOverride != null -> roleOverride
            isStatedIcon -> WireframeRole.ICON
            isRing || isSpinner || isSmallUntaggedIcon || isVectorIcon -> WireframeRole.ICON
            isVectorOnlyWrapper || isScreenDismissTarget -> WireframeRole.CONTAINER
            else -> mappedRole
        }

        val blocked = role == WireframeRole.IMAGE ||
            role == WireframeRole.VIDEO ||
            role == WireframeRole.WEBVIEW ||
            (cleanId != null && cleanId in blockedIdentifiers)

        // text of an element the app lists as safe (and of its descendants); inputs and blocked elements return before they read text
        val selfUnmasked = ancestorUnmasked || WireframeCapture.isUnmaskedId(cleanId, unmaskedIdentifiers)

        val states = HashSet<NodeState>(4)
        if (SemanticsProperties.Disabled in config) states += NodeState.DISABLED
        if (config.getOrNull(SemanticsProperties.ToggleableState) == ToggleableState.On) states += NodeState.CHECKED
        if (config.getOrNull(SemanticsProperties.Selected) == true) {
            states += NodeState.SELECTED
            // a selected radio button is the checked one of its group: the player draws its dot from the checked state
            if (role == WireframeRole.RADIO) states += NodeState.CHECKED
        }
        if (config.getOrNull(SemanticsProperties.Focused) == true) states += NodeState.FOCUSED

        val rect = WireframeRect(
            left = (rootX + bounds.left) / density,
            top = (rootY + bounds.top) / density,
            width = widthDp,
            height = heightDp,
        )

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

        val contentDesc = config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ")
        val occludesColor = config.getOrNull(ReplayOccludesKey)?.let { WireframeCapture.formatArgbColor(it) }

        // Solid backgrounds this layout draws: the one that covers exactly its bounds is its own background, others
        // (e.g. a background after padding) become a container around it. An explicit occlusion marker wins.
        val layers = ComposeBackgrounds.layersOf(node.layoutInfo)
        var own: BackgroundLayer? = null
        val outer = ArrayList<BackgroundLayer>(0)
        for (layer in layers) {
            if (layer.matches(bounds.left, bounds.top, widthPx, heightPx)) own = layer else outer += layer
        }
        val explicitIcon = config.getOrNull(ReplayIconKey)?.takeIf { ICON_KEY_RE.matches(it) }

        if (role == WireframeRole.ICON) {
            // The icon of an `Icon` is what it paints (its vector's name), unless the app states it; the test tag and the
            // content description only fill in when the vector says nothing
            val icon = if (isSpinner) WireframeCapture.SPINNER_ICON else if (isRing) WireframeCapture.RING_ICON else explicitIcon ?: WireframeCapture.iconKeyForVectorName(painter.vectorName) ?: WireframeCapture.inferIconKey(cleanId, contentDesc)
            val iconNode = WireframeNode(
                id = nextId(),
                role = WireframeRole.ICON,
                rect = rect,
                zIndex = zIndex,
                // a picture of the app that is none of the known icons: the player can have an asset for its name
                identifier = if (icon == null) cleanId else null,
                label = null,
                maskedTextLength = 0,
                state = states,
                blocked = false,
                children = emptyList(),
                // a spinner is drawn by the player from its icon key alone: no fill, no border box
                style = if (isSpinner) null else iconStyle(own, painter.tintArgb, density),
                icon = icon,
            )
            if (outer.isEmpty()) return listOf(iconNode)
            return groupParts(listOf(ChildPart(outer, listOf(iconNode))), density, rootX, rootY, nextId).map { it.copy(zIndex = zIndex) }
        }

        if (role == WireframeRole.INPUT) {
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
                    blocked = false,
                    children = emptyList(),
                ),
            )
        }

        var safeLabel: String? = null
        var maskedLen = 0
        val textList = config.getOrNull(SemanticsProperties.Text)
        if (!textList.isNullOrEmpty()) {
            val combined = textList.joinToString(" ") { it.text }.trim()
            if (combined.isNotEmpty()) {
                if (combined in safeLabels || selfUnmasked) {
                    safeLabel = combined
                } else {
                    maskedLen = RrwebEncoder.bucketMaskedLength(combined.length)
                }
            }
        }

        val baseStyle = extractStyle(config, rect, density)
        val style = when {
            occludesColor != null -> (baseStyle ?: WireframeStyle()).copy(backgroundColor = occludesColor)
            own != null -> (baseStyle ?: WireframeStyle()).copy(
                backgroundColor = WireframeCapture.formatArgbColor(own.argb),
                cornerRadius = own.radiusPx?.let { it / density },
            )
            else -> baseStyle
        }

        val parts = ArrayList<ChildPart>(node.children.size)
        val partInfos = ArrayList<LayoutInfo>(node.children.size)
        for (child in node.children) {
            val walked =
                walkNode(
                    node = child,
                    rootX = rootX,
                    rootY = rootY,
                    density = density,
                    zIndex = 0,
                    roleOverride = null,
                    safeLabels = safeLabels,
                    blockedIdentifiers = blockedIdentifiers,
                    unmaskedIdentifiers = unmaskedIdentifiers,
                    scrubber = scrubber,
                    nextId = nextId,
                    ancestorUnmasked = selfUnmasked,
                )
            if (walked.isEmpty()) continue
            parts += ChildPart(enclosingLayers(child.layoutInfo, node), walked)
            partInfos += child.layoutInfo
        }
        val children = groupParts(withExtraParts(node, parts, partInfos, density, rootX, rootY, nextId), density, rootX, rootY, nextId)

        val reindexedChildren = WireframeCapture.reindexZOrder(children)
        // A button that shows text is not an icon button: its test tag ("view-cameras-button") and description say what it does,
        // not what it shows, so only the key the app states is used for the button itself. A screen-sized layer never has one.
        val hasText = safeLabel != null || maskedLen > 0 || WireframeCapture.hasTextDescendant(reindexedChildren)
        val selfIcon = when {
            role != WireframeRole.BUTTON && role != WireframeRole.TAB -> null
            role == WireframeRole.BUTTON && coversScreen(widthPx, heightPx) -> explicitIcon
            role == WireframeRole.BUTTON && hasText -> explicitIcon
            // a tab the app did not give a key holds its vector, which says more than the tag ("tab-monitor")
            role == WireframeRole.TAB && explicitIcon == null && WireframeCapture.hasIconDescendant(reindexedChildren) -> null
            else -> explicitIcon ?: WireframeCapture.inferIconKey(cleanId, contentDesc)
        }
        val (resolvedChildren, resolvedIcon) = WireframeCapture.resolveButtonOrTabIcon(role, reindexedChildren, selfIcon)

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
        val result = if (WireframeCapture.isPrunableContainer(candidate)) resolvedChildren else listOf(candidate)
        if (outer.isEmpty() || result.isEmpty()) return result
        return groupParts(listOf(ChildPart(outer, result)), density, rootX, rootY, nextId).map { it.copy(zIndex = zIndex) }
    }

    /** A child's walked nodes with the background layers of the layouts between it and its semantics parent, outermost first */
    private class ChildPart(val layers: List<BackgroundLayer>, val nodes: List<WireframeNode>)

    /** Backgrounds of the layouts that sit between [child] and its semantics [parent] and have no semantics node themselves */
    private fun enclosingLayers(childInfo: LayoutInfo, parent: SemanticsNode): List<BackgroundLayer> {
        val parentInfo = parent.layoutInfo
        var info = childInfo.parentInfo
        var collected: ArrayList<BackgroundLayer>? = null
        var steps = 0
        while (info != null && info !== parentInfo) {
            if (++steps > MAX_ENCLOSING_DEPTH) return emptyList()
            val layers = ComposeBackgrounds.layersOf(info)
            if (layers.isNotEmpty()) {
                if (collected == null) collected = ArrayList(2)
                collected.addAll(layers.asReversed())
            }
            info = info.parentInfo
        }
        // Never reached the parent (a layout tree the walker does not understand): add nothing rather than guess
        if (info == null) return emptyList()
        return collected?.asReversed() ?: emptyList()
    }

    /**
     * Wraps runs of consecutive parts that share their outermost layer in one container of that layer's colour, so the
     * layer occludes what is drawn before it, in the order the layouts are drawn.
     */
    private fun groupParts(
        parts: List<ChildPart>,
        density: Float,
        rootX: Float,
        rootY: Float,
        nextId: () -> Int,
    ): List<WireframeNode> {
        val out = ArrayList<WireframeNode>(parts.size)
        var i = 0
        while (i < parts.size) {
            val part = parts[i]
            if (part.layers.isEmpty()) {
                out.addAll(part.nodes)
                i++
                continue
            }
            val layer = part.layers[0]
            var j = i
            while (j < parts.size && parts[j].layers.isNotEmpty() && parts[j].layers[0].sameLayer(layer)) j++
            val inner = groupParts(
                (i until j).map { ChildPart(parts[it].layers.drop(1), parts[it].nodes) },
                density,
                rootX,
                rootY,
                nextId,
            )
            out += WireframeNode(
                id = nextId(),
                role = WireframeRole.CONTAINER,
                rect = WireframeRect(
                    left = (rootX + layer.left) / density,
                    top = (rootY + layer.top) / density,
                    width = layer.width / density,
                    height = layer.height / density,
                ),
                zIndex = 0,
                identifier = null,
                label = null,
                maskedTextLength = 0,
                state = emptySet(),
                blocked = false,
                children = WireframeCapture.reindexZOrder(inner),
                style = WireframeStyle(
                    backgroundColor = WireframeCapture.formatArgbColor(layer.argb),
                    cornerRadius = layer.radiusPx?.let { it / density },
                ),
            )
            i = j
        }
        return out
    }

    private const val MAX_ENCLOSING_DEPTH = 64
    /**
     * True when a box (in root pixels) lies entirely outside one of the layouts that hold [info]: it is clipped away or waiting
     * off-screen (the pull-to-refresh indicator rests one of its own heights above its box), so the app does not draw it. A
     * layout without a size says nothing and is skipped.
     */
    private fun clippedAway(info: LayoutInfo, left: Float, top: Float, right: Float, bottom: Float): Boolean {
        var ancestor = info.parentInfo
        var steps = 0
        while (ancestor != null && steps++ < MAX_ENCLOSING_DEPTH) {
            val outside = runCatching {
                if (!ancestor!!.isAttached) return@runCatching false
                val coordinates = ancestor!!.coordinates
                val box = coordinates.boxInRoot()
                if (box.width <= 0f || box.height <= 0f) return@runCatching false
                // touching an edge counts as outside; a hairline thin box keeps half of itself as the tolerance
                val tx = minOf(CLIP_TOLERANCE_PX, (right - left) / 4f)
                val ty = minOf(CLIP_TOLERANCE_PX, (bottom - top) / 4f)
                right <= box.left + tx || left >= box.right - tx || bottom <= box.top + ty || top >= box.bottom - ty
            }.getOrDefault(false)
            if (outside) return true
            ancestor = ancestor.parentInfo
        }
        return false
    }

    private fun WireframeNode.scaled(x: Float, y: Float, sx: Float, sy: Float): WireframeNode {
        if (abs(sx - 1f) < 0.001f && abs(sy - 1f) < 0.001f) return this
        val box = WireframeRect(x + (rect.left - x) * sx, y + (rect.top - y) * sy, rect.width * sx, rect.height * sy)
        return copy(rect = box, children = children.map { it.scaled(x, y, sx, sy) })
    }

    private const val CLIP_TOLERANCE_PX = 1f
    private const val MAX_DECORATIVE_DEPTH = 24
    private const val EMBED_TOLERANCE_DP = 1.5f
    private const val MAX_DECORATIVE_VISITS = 400

    private fun leafBackground(child: LayoutInfo, node: SemanticsNode, density: Float, rootX: Float, rootY: Float, nextId: () -> Int): ChildPart? =
        runCatching {
            val layer = ComposeBackgrounds.layersOf(child).lastOrNull() ?: return@runCatching null
            if (clippedAway(child, layer.left, layer.top, layer.left + layer.width, layer.top + layer.height)) return@runCatching null
            val box = WireframeNode(
                id = nextId(),
                role = WireframeRole.CONTAINER,
                rect = WireframeRect((rootX + layer.left) / density, (rootY + layer.top) / density, layer.width / density, layer.height / density),
                zIndex = 0,
                identifier = null,
                label = null,
                maskedTextLength = 0,
                state = emptySet(),
                blocked = false,
                children = emptyList(),
                style = WireframeStyle(backgroundColor = WireframeCapture.formatArgbColor(layer.argb), cornerRadius = layer.radiusPx?.let { it / density }),
            )
            ChildPart(enclosingLayers(child, node), listOf(box))
        }.getOrNull()

    private fun iconStyle(own: BackgroundLayer?, tint: Int?, density: Float): WireframeStyle? {
        if (own == null && tint == null) return null
        return WireframeStyle(
            textColor = tint?.let { WireframeCapture.formatArgbColor(it) },
            backgroundColor = own?.let { WireframeCapture.formatArgbColor(it.argb) },
            cornerRadius = own?.radiusPx?.let { it / density },
        )
    }

    /**
     * What the semantics tree does not hold, found in the layout tree below [node] up to the layouts that have semantics of
     * their own (which the semantics walk visits): the decorative icons (`Icon(imageVector, contentDescription = null)` has no
     * semantics node; only a vector is taken, an icon the app ships, never user data) and the Android views the app embeds
     * (`AndroidView`: the video; they are matched by their bounds to a layout that holds nothing else). Each goes after the
     * semantic child that precedes it in layout order, so a video stays under the controls that are composed after it.
     */
    private fun withExtraParts(
        node: SemanticsNode,
        parts: List<ChildPart>,
        partInfos: List<LayoutInfo>,
        density: Float,
        rootX: Float,
        rootY: Float,
        nextId: () -> Int,
    ): List<ChildPart> {
        val pool = embeddedPool.get()
        // the extras, each with the index of the semantic part it follows (-1: before all)
        val extras = ArrayList<Pair<Int, ChildPart>>(2)
        var visits = 0
        var anchor = -1
        fun claimEmbedded(layout: LayoutInfo): WireframeNode? {
            if (pool == null || pool.isEmpty()) return null
            return runCatching {
                val size = layout.coordinates.size
                val position = layout.coordinates.positionInRoot()
                val left = (rootX + position.x) / density
                val top = (rootY + position.y) / density
                pool.firstOrNull {
                    abs(it.rect.left - left) <= EMBED_TOLERANCE_DP && abs(it.rect.top - top) <= EMBED_TOLERANCE_DP &&
                        abs(it.rect.width - size.width / density) <= EMBED_TOLERANCE_DP &&
                        abs(it.rect.height - size.height / density) <= EMBED_TOLERANCE_DP
                }?.let {
                    pool.remove(it)
                    // the view does not know that Compose draws it larger or smaller (a zoomed video)
                    val box = layout.coordinates.boxInRoot()
                    it.scaled(left, top, box.width / size.width, box.height / size.height)
                }
            }.getOrNull()
        }
        fun visit(info: LayoutInfo, depth: Int) {
            if (depth > MAX_DECORATIVE_DEPTH) return
            for (child in ComposeLayoutChildren.of(info)) {
                if (++visits > MAX_DECORATIVE_VISITS) return
                val semanticIndex = partInfos.indexOfFirst { it === child }
                if (semanticIndex >= 0) {
                    anchor = semanticIndex
                    continue
                }
                if (node.children.any { it.layoutInfo === child }) continue
                if (!child.isPlaced || !child.isAttached) continue
                val painter = ComposePainters.of(child)
                val stated = statedIcon(child)
                if (painter.kind == PainterKind.VECTOR || (stated != null && ComposeLayoutChildren.of(child).isEmpty())) {
                    val part = runCatching {
                        val box = child.coordinates.boxInRoot()
                        if (box.width <= 0f || box.height <= 0f) return@runCatching null
                        if (clippedAway(child, box.left, box.top, box.right, box.bottom)) return@runCatching null
                        val icon = WireframeNode(
                            id = nextId(),
                            role = WireframeRole.ICON,
                            rect = WireframeRect((rootX + box.left) / density, (rootY + box.top) / density, box.width / density, box.height / density),
                            zIndex = 0,
                            identifier = null,
                            label = null,
                            maskedTextLength = 0,
                            state = emptySet(),
                            blocked = false,
                            children = emptyList(),
                            style = iconStyle(null, painter.tintArgb, density),
                            icon = stated ?: WireframeCapture.iconKeyForVectorName(painter.vectorName),
                        )
                        ChildPart(enclosingLayers(child, node), listOf(icon))
                    }.getOrNull()
                    if (part != null) extras += anchor to part
                    continue
                }
                if (ComposeLayoutChildren.of(child).isEmpty()) {
                    val embedded = claimEmbedded(child)
                    if (embedded != null) {
                        extras += anchor to ChildPart(enclosingLayers(child, node), listOf(embedded))
                        continue
                    }
                    // a layout that only paints a background (a skeleton bar, a divider): a box of its colour and shape
                    val box = leafBackground(child, node, density, rootX, rootY, nextId)
                    if (box != null) {
                        extras += anchor to box
                        continue
                    }
                }
                visit(child, depth + 1)
            }
        }
        // a tagged AndroidView is its own semantics node: its video is what it holds
        if (node.children.isEmpty() && ComposeLayoutChildren.of(node.layoutInfo).isEmpty()) {
            claimEmbedded(node.layoutInfo)?.let { extras += -1 to ChildPart(emptyList(), listOf(it)) }
        }
        runCatching { visit(node.layoutInfo, 0) }
        if (extras.isEmpty()) return parts
        val out = ArrayList<ChildPart>(parts.size + extras.size)
        for ((after, part) in extras) if (after < 0) out += part
        for (i in parts.indices) {
            out += parts[i]
            for ((after, part) in extras) if (after == i) out += part
        }
        return out
    }

    /**
     * The key of a `Modifier.telemetryReplayIcon` on a layout the semantics tree does not hold: an icon inside a button that
     * clears its content's semantics to speak with one label of its own
     */
    private fun statedIcon(layout: LayoutInfo): String? = runCatching {
        layout.getModifierInfo().firstNotNullOfOrNull { (it.modifier as? SemanticsModifier)?.semanticsConfiguration?.getOrNull(ReplayIconKey) }
            ?.takeIf { ICON_KEY_RE.matches(it) }
    }.getOrNull()

    private val ICON_KEY_RE = Regex("^[a-z0-9_-]{1,32}$")

    /** True when [node] has at least one image below it and every image there is painted by a vector */
    private fun vectorOnly(node: SemanticsNode): Boolean {
        var vectors = 0
        fun visit(n: SemanticsNode): Boolean {
            for (child in n.children) {
                if (child.config.getOrNull(SemanticsProperties.Role) == Role.Image) {
                    when (ComposePainters.of(child.layoutInfo).kind) {
                        PainterKind.VECTOR -> vectors++
                        else -> return false
                    }
                }
                if (!visit(child)) return false
            }
            return true
        }
        return runCatching { visit(node) }.getOrDefault(false) && vectors > 0
    }

    private fun extractStyle(
        config: SemanticsConfiguration,
        rect: WireframeRect,
        density: Float,
    ): WireframeStyle? {
        val isHeading = SemanticsProperties.Heading in config
        var textColor: String? = null
        var fontSize: Float? = null
        var fontWeight: Int? = null
        var textAlign: String? = null

        runCatching {
            val action = config.getOrNull(SemanticsActions.GetTextLayoutResult)
            val results = ArrayList<TextLayoutResult>(1)
            if (action?.action?.invoke(results) == true && results.isNotEmpty()) {
                val layoutResult = results[0]
                val input = layoutResult.layoutInput
                val textStyle = input.style
                val color = textStyle.color
                if (color != Color.Unspecified) {
                    textColor = WireframeCapture.formatArgbColor(color.toArgb())
                }
                val weight = textStyle.fontWeight?.weight
                if (weight != null && weight in 1..1000 && weight != 400) {
                    fontWeight = weight
                }
                val size = textStyle.fontSize
                if (size.isSp && size.value.isFinite() && size.value > 0f) {
                    val fontScale = input.density.fontScale.takeIf { it > 0f } ?: 1f
                    val rawFontSize = size.value * fontScale
                    val lineCount = layoutResult.lineCount
                    val layoutWidthDp = if (density > 0f && layoutResult.size.width > 0) {
                        layoutResult.size.width / density
                    } else {
                        rect.width
                    }
                    val layoutHeightDp = if (density > 0f && layoutResult.size.height > 0) {
                        layoutResult.size.height / density
                    } else {
                        rect.height
                    }
                    val singleLineWidthDp = if (lineCount == 1 && density > 0f) {
                        (layoutResult.getLineRight(0) - layoutResult.getLineLeft(0)) / density
                    } else {
                        0f
                    }
                    fontSize = WireframeCapture.adjustFontSizeForWeb(
                        rawFontSize = rawFontSize,
                        boxWidthDp = layoutWidthDp,
                        boxHeightDp = layoutHeightDp,
                        lineCount = lineCount,
                        singleLineWidthDp = singleLineWidthDp,
                        fontWeight = weight,
                    )
                }
                textAlign = mapTextAlign(textStyle.textAlign)
            }
        }

        if (!isHeading && textColor == null && fontSize == null && fontWeight == null && textAlign == null) {
            return null
        }
        return WireframeStyle(
            textColor = textColor,
            fontSize = fontSize,
            fontWeight = fontWeight,
            textAlign = textAlign,
            isHeading = isHeading,
        )
    }

    private fun mapTextAlign(align: TextAlign): String? = when (align) {
        TextAlign.Center -> "center"
        TextAlign.Left -> "left"
        TextAlign.Right -> "right"
        TextAlign.Start -> "start"
        TextAlign.End -> "end"
        TextAlign.Justify -> "justify"
        else -> null
    }

    private fun mapRole(role: Role): WireframeRole = when (role) {
        Role.Button -> WireframeRole.BUTTON
        Role.Checkbox -> WireframeRole.CHECKBOX
        Role.Switch -> WireframeRole.SWITCH
        Role.RadioButton -> WireframeRole.RADIO
        Role.Tab -> WireframeRole.TAB
        Role.Image -> WireframeRole.IMAGE
        Role.DropdownList -> WireframeRole.BUTTON
        else -> WireframeRole.CONTAINER
    }
}
