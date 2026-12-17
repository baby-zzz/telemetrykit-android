package app.babyzzz.telemetrykit.androidx

import android.view.View
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsConfiguration
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextAlign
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
    fun tryWalk(
        view: View,
        windowOffsetX: Float,
        windowOffsetY: Float,
        density: Float,
        zIndex: Int,
        roleOverride: WireframeRole?,
        safeLabels: Set<String>,
        blockedIdentifiers: Set<String>,
        scrubber: TelemetryScrub,
        nextId: () -> Int,
    ): List<WireframeNode>? {
        if (view !is RootForTest) return null
        val location = IntArray(2)
        view.getLocationInWindow(location)
        val rootX = windowOffsetX + location[0]
        val rootY = windowOffsetY + location[1]
        val rootSemantics = runCatching { view.semanticsOwner.unmergedRootSemanticsNode }.getOrNull() ?: return null
        return walkNode(
            node = rootSemantics,
            rootX = rootX,
            rootY = rootY,
            density = density,
            zIndex = zIndex,
            roleOverride = roleOverride,
            safeLabels = safeLabels,
            blockedIdentifiers = blockedIdentifiers,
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
        scrubber: TelemetryScrub,
        nextId: () -> Int,
    ): List<WireframeNode> {
        if (!node.layoutInfo.isPlaced) return emptyList()
        val bounds = node.boundsInRoot
        val widthPx = bounds.right - bounds.left
        val heightPx = bounds.bottom - bounds.top
        if (widthPx <= 0f || heightPx <= 0f) return emptyList()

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
        val painter = if (composeRole == Role.Image && roleOverride == null) ComposePainters.of(node.layoutInfo) else PainterInfo.NONE
        val isVectorIcon = painter.kind == PainterKind.VECTOR
        // A box that says "image" and holds only vector icons (a placeholder where a photo would be) is not a photo either
        val isVectorOnlyWrapper = composeRole == Role.Image && roleOverride == null && painter.kind == PainterKind.NONE && vectorOnly(node)
        val role = when {
            roleOverride != null -> roleOverride
            isSmallUntaggedIcon || isVectorIcon -> WireframeRole.ICON
            isVectorOnlyWrapper -> WireframeRole.CONTAINER
            else -> mappedRole
        }

        val blocked = role == WireframeRole.IMAGE ||
            role == WireframeRole.VIDEO ||
            role == WireframeRole.WEBVIEW ||
            (cleanId != null && cleanId in blockedIdentifiers)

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
            val iconNode = WireframeNode(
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
                style = own?.let {
                    WireframeStyle(backgroundColor = WireframeCapture.formatArgbColor(it.argb), cornerRadius = it.radiusPx?.let { r -> r / density })
                },
                icon = explicitIcon ?: WireframeCapture.iconKeyForVectorName(painter.vectorName) ?: WireframeCapture.inferIconKey(cleanId, contentDesc),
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
                if (combined in safeLabels) {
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
                    scrubber = scrubber,
                    nextId = nextId,
                )
            if (walked.isEmpty()) continue
            parts += ChildPart(enclosingLayers(child, node), walked)
        }
        val children = groupParts(parts, density, rootX, rootY, nextId)

        val reindexedChildren = WireframeCapture.reindexZOrder(children)
        val selfIcon = if (role == WireframeRole.BUTTON || role == WireframeRole.TAB) {
            explicitIcon ?: WireframeCapture.inferIconKey(cleanId, contentDesc)
        } else {
            null
        }
        val (resolvedChildren, resolvedIcon) = WireframeCapture.resolveButtonOrTabIcon(role, reindexedChildren, selfIcon)

        val candidate = WireframeNode(
            id = nextId(),
            role = role,
            rect = rect,
            zIndex = zIndex,
            identifier = cleanId,
            label = safeLabel,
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
    private fun enclosingLayers(child: SemanticsNode, parent: SemanticsNode): List<BackgroundLayer> {
        val parentInfo = parent.layoutInfo
        var info = child.layoutInfo.parentInfo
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
