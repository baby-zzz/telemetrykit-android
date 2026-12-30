package app.babyzzz.telemetrykit.androidx

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.LayoutInfo
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.findRootCoordinates
import java.lang.reflect.Field
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/** Where Compose draws this layout, a zoom (`graphicsLayer`) included: `size` alone is the size before it */
internal fun LayoutCoordinates.boxInRoot(): Rect = findRootCoordinates().localBoundingBoxOf(this, clipBounds = false)

/** One solid background a layout draws, in pixels relative to the Compose root. Colour and shape only, never content */
internal class BackgroundLayer(
    val owner: Any,
    val index: Int,
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float,
    @JvmField val argb: Int,
    val radiusPx: Float?,
) {
    fun sameLayer(other: BackgroundLayer): Boolean = owner === other.owner && index == other.index

    fun matches(l: Float, t: Float, w: Float, h: Float): Boolean =
        abs(left - l) <= TOLERANCE_PX && abs(top - t) <= TOLERANCE_PX && abs(width - w) <= TOLERANCE_PX && abs(height - h) <= TOLERANCE_PX

    private companion object {
        const val TOLERANCE_PX = 1f
    }
}

/**
 * Finds the solid backgrounds (`Modifier.background`, which Surface, Card and Button use) of a Compose layout node.
 *
 * The background modifier's fields are not public API, so they are read reflectively and recognised by their types
 * (a packed colour, a [Brush], an alpha and a [Shape]) rather than by class or field names, which an app's R8 renames.
 * The lookup is cached per class and fails soft: anything unexpected means no background, never an exception.
 */
internal object ComposeBackgrounds {
    private class Fields(val color: Field, val brush: Field, val alpha: Field, val shape: Field)

    private val NOT_A_BACKGROUND = Any()
    private val cache = ConcurrentHashMap<Class<*>, Any>()

    /** Test seam: reads a reflective field. Replaced in tests to simulate a failing reflection */
    internal var fieldReader: (Field, Any) -> Any? = { field, target -> field.get(target) }

    private fun fieldsOf(type: Class<*>): Fields? {
        val cached = cache[type]
        if (cached != null) return cached as? Fields
        val found = runCatching { resolve(type) }.getOrNull()
        cache[type] = found ?: NOT_A_BACKGROUND
        return found
    }

    private fun resolve(type: Class<*>): Fields? {
        var color: Field? = null
        var brush: Field? = null
        var alpha: Field? = null
        var shape: Field? = null
        for (f in type.declaredFields) {
            if (java.lang.reflect.Modifier.isStatic(f.modifiers)) continue
            val t = f.type
            when {
                t == java.lang.Long.TYPE -> { if (color != null) return null; color = f }
                t == java.lang.Float.TYPE -> { if (alpha != null) return null; alpha = f }
                Brush::class.java.isAssignableFrom(t) -> { if (brush != null) return null; brush = f }
                Shape::class.java.isAssignableFrom(t) -> { if (shape != null) return null; shape = f }
            }
        }
        if (color == null || brush == null || alpha == null || shape == null) return null
        return Fields(color, brush, alpha, shape).also {
            it.color.setAccessible(true)
            it.brush.setAccessible(true)
            it.alpha.setAccessible(true)
            it.shape.setAccessible(true)
        }
    }

    /** The background layers of [info]'s own modifiers, drawn first to last. Empty when there is none or reading fails */
    fun layersOf(info: LayoutInfo): List<BackgroundLayer> {
        val modifiers = runCatching { info.getModifierInfo() }.getOrNull() ?: return emptyList()
        var result: ArrayList<BackgroundLayer>? = null
        for ((i, mi) in modifiers.withIndex()) {
            val element: Any = mi.modifier
            val fields = fieldsOf(element.javaClass)
            val coordinates = mi.coordinates
            if (fields == null) {
                // not a `Modifier.background`: a Material 3 container it paints with `drawBehind` (top app bar, drawer scrim)
                val drawn = runCatching {
                    if (!coordinates.isAttached) return@runCatching null
                    val size = coordinates.size
                    if (size.width <= 0 || size.height <= 0) return@runCatching null
                    val box = coordinates.boxInRoot()
                    val painted = paintedColorOf(element)
                    if (painted != null) {
                        // Wear Compose paints its containers; their shape is the clip before the paint
                        val clip = (i - 1 downTo 0).firstNotNullOfOrNull { clipShapeOf(modifiers[it].modifier) }
                        val outline = clip?.createOutline(Size(size.width.toFloat(), size.height.toFloat()), info.layoutDirection, info.density)
                        val radius = (outline as? Outline.Rounded)?.let(::uniformRadius)
                        return@runCatching BackgroundLayer(info, i, box.left, box.top, box.width, box.height, painted, radius?.times(box.width / size.width))
                    }
                    val argb = materialFillOf(element) ?: return@runCatching null
                    BackgroundLayer(info, i, box.left, box.top, box.width, box.height, argb, null)
                }.getOrNull() ?: continue
                if (result == null) result = ArrayList(2)
                result.add(drawn)
                continue
            }
            val layer = runCatching {
                if (!coordinates.isAttached) return@runCatching null
                val size = coordinates.size
                if (size.width <= 0 || size.height <= 0) return@runCatching null
                val argb = argbOf(element, fields) ?: return@runCatching null
                val shape = fieldReader(fields.shape, element) as? Shape ?: return@runCatching null
                val outline = shape.createOutline(Size(size.width.toFloat(), size.height.toFloat()), info.layoutDirection, info.density)
                val radius = when (outline) {
                    is Outline.Rectangle -> null
                    is Outline.Rounded -> uniformRadius(outline)
                    // A shape that is not a rectangle with round corners would be painted as a wrong box: skip it
                    else -> return@runCatching null
                }
                val box = coordinates.boxInRoot()
                BackgroundLayer(info, i, box.left, box.top, box.width, box.height, argb, radius?.times(box.width / size.width))
            }.getOrNull() ?: continue
            if (result == null) result = ArrayList(2)
            result.add(layer)
        }
        return result ?: emptyList()
    }

    private val painterFields = ConcurrentHashMap<Class<*>, Any>()
    private val shapeFields = ConcurrentHashMap<Class<*>, Any>()

    /** The one instance field of [type] that holds a [kind], or null when there is none or more than one */
    private fun singleField(type: Class<*>, kind: Class<*>, cache: ConcurrentHashMap<Class<*>, Any>): Field? {
        val cached = cache[type]
        if (cached != null) return cached as? Field
        val found = runCatching {
            type.declaredFields.filter { !java.lang.reflect.Modifier.isStatic(it.modifiers) && kind.isAssignableFrom(it.type) }
                .singleOrNull()?.also { it.isAccessible = true }
        }.getOrNull()
        cache[type] = found ?: NOT_A_BACKGROUND
        return found
    }

    /**
     * The colour of a paint modifier whose painter is a [ColorPainter], also inside the painters Wear Compose wraps it in (its
     * button, card and list containers). Any other painter (a picture, a vector) is no background.
     */
    private fun paintedColorOf(element: Any): Int? {
        var holder = element
        repeat(MAX_PAINTER_DEPTH) {
            val field = singleField(holder.javaClass, Painter::class.java, painterFields) ?: return null
            val painter = fieldReader(field, holder) ?: return null
            if (painter is ColorPainter) return painter.color.takeIf { it.isSpecified }?.toArgb()?.takeIf { it ushr 24 != 0 }
            holder = painter
        }
        return null
    }

    /** The shape of a `clip` (a graphics layer) */
    private fun clipShapeOf(element: Any): Shape? =
        singleField(element.javaClass, Shape::class.java, shapeFields)?.let { fieldReader(it, element) as? Shape }

    private const val MAX_PAINTER_DEPTH = 4

    private val drawLambdaFields = ConcurrentHashMap<Class<*>, Any>()

    /** The `onDraw` lambda field of an element that holds nothing else (`DrawBehindElement`, `DrawWithContentElement`), by type */
    private fun drawLambda(element: Any): Any? {
        val type = element.javaClass
        val cached = drawLambdaFields[type]
        val field = if (cached != null) cached as? Field else {
            val found = runCatching {
                val instance = type.declaredFields.filter { !java.lang.reflect.Modifier.isStatic(it.modifiers) }
                instance.singleOrNull()?.takeIf { Function1::class.java.isAssignableFrom(it.type) }?.also { it.isAccessible = true }
            }.getOrNull()
            drawLambdaFields[type] = found ?: NOT_A_BACKGROUND
            found
        }
        return field?.let { fieldReader(it, element) }
    }

    /**
     * The colour a Material 3 `drawBehind` fills its whole bounds with, for the two containers `Modifier.background` does not
     * draw: the top app bar (its animated container colour, a `State<Color>` the lambda captured) and the modal drawer's scrim
     * (a packed colour and an alpha function). Recognised by the lambda's package (`androidx.compose.material3`, which
     * consumer-rules.pro keeps) and by what it captured; any other lambda, and any app's own `drawBehind`, is left alone: it may draw anything.
     */
    private fun materialFillOf(element: Any): Int? {
        val lambda = drawLambda(element) ?: return null
        if (!lambda.javaClass.name.startsWith("androidx.compose.material3.")) return null
        // R8 merges lambdas of one shape into one class and tells them apart by a small number of its own (`$r8$classId`, an
        // int or a byte): only a packed colour (long) and objects count as captured
        val captured = lambda.javaClass.declaredFields.filter {
            !java.lang.reflect.Modifier.isStatic(it.modifiers) && (it.type == java.lang.Long.TYPE || !it.type.isPrimitive)
        }
        captured.forEach { it.isAccessible = true }
        if (captured.size == 1) {
            val value = (fieldReader(captured[0], lambda) as? androidx.compose.runtime.State<*>)?.value as? Color ?: return null
            return value.takeIf { it.isSpecified }?.toArgb()?.takeIf { it ushr 24 != 0 }
        }
        if (captured.size == 2) {
            val packed = captured.firstOrNull { it.type == java.lang.Long.TYPE }?.let { fieldReader(it, lambda) as? Long } ?: return null
            // by the value, not the field's type: in a class R8 merged from two lambdas (the drawer's and the sheet's scrim) it is Object
            val alpha = captured.firstOrNull { it.type != java.lang.Long.TYPE }
                ?.let { (fieldReader(it, lambda) as? Function0<*>)?.invoke() as? Float } ?: return null
            val color = Color(packed.toULong())
            if (!color.isSpecified) return null
            val argb = color.toArgb()
            val a = Math.round((argb ushr 24) * alpha.coerceIn(0f, 1f))
            if (a == 0) return null
            return (a shl 24) or (argb and 0x00FFFFFF)
        }
        return null
    }

    private fun argbOf(element: Any, fields: Fields): Int? {
        val packed = fieldReader(fields.color, element) as? Long ?: return null
        val color = Color(packed.toULong())
        if (color.isSpecified) {
            return color.toArgb().takeIf { it ushr 24 != 0 }
        }
        // Modifier.background(Brush): only a solid colour is a colour
        val brush = fieldReader(fields.brush, element) as? SolidColor ?: return null
        val alpha = (fieldReader(fields.alpha, element) as? Float ?: 1f).coerceIn(0f, 1f)
        val solid = brush.value
        if (!solid.isSpecified) return null
        val argb = solid.toArgb()
        val a = Math.round((argb ushr 24) * alpha)
        if (a == 0) return null
        return (a shl 24) or (argb and 0x00FFFFFF)
    }

    private fun uniformRadius(outline: Outline.Rounded): Float? {
        val r = outline.roundRect
        val corners = listOf(r.topLeftCornerRadius, r.topRightCornerRadius, r.bottomRightCornerRadius, r.bottomLeftCornerRadius)
        val first = corners[0]
        if (first.x != first.y) return null
        if (corners.any { it != first }) return null
        return first.x.takeIf { it > 0f }
    }
}
