package app.babyzzz.telemetrykit.androidx

import androidx.compose.ui.graphics.BlendModeColorFilter
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.VectorPainter
import androidx.compose.ui.layout.LayoutInfo
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap

/** What a Compose layout paints with `Modifier.paint` (`Icon`, `Image`): a vector (an icon of the app, never user data), another painter (a bitmap, a loaded photo) or nothing */
internal enum class PainterKind { NONE, VECTOR, OTHER }

/** [kind] and, for a vector, the [vectorName] its `ImageVector` was built with (`Filled.PlayCircle`); only ever mapped to a fixed icon key, never sent */
internal class PainterInfo(val kind: PainterKind, val vectorName: String?, val tintArgb: Int? = null) {
    companion object {
        val NONE = PainterInfo(PainterKind.NONE, null)
    }
}

/**
 * Finds the painter of a Compose layout node (the `PainterElement` of `Modifier.paint`, which `Icon`, `Image` and Coil's
 * `AsyncImage` use). The element's field is not public API, so it is read reflectively and recognised by its type
 * ([Painter]), cached per class and failing soft: anything unexpected means [PainterInfo.NONE], never an exception. A
 * painter that is not a [VectorPainter] is [PainterKind.OTHER], so a bitmap, a photo or an unknown painter stays blocked.
 */
internal object ComposePainters {
    private val NOT_A_PAINTER = Any()
    private val fields = ConcurrentHashMap<Class<*>, Any>()
    private val filterFields = ConcurrentHashMap<Class<*>, Any>()
    private val nameGetters = ConcurrentHashMap<Class<*>, Any>()

    private fun painterField(type: Class<*>): Field? {
        val cached = fields[type]
        if (cached != null) return cached as? Field
        val found = runCatching {
            type.declaredFields.firstOrNull { !java.lang.reflect.Modifier.isStatic(it.modifiers) && Painter::class.java.isAssignableFrom(it.type) }
                ?.also { it.isAccessible = true }
        }.getOrNull()
        fields[type] = found ?: NOT_A_PAINTER
        return found
    }

    private fun filterField(type: Class<*>): Field? {
        val cached = filterFields[type]
        if (cached != null) return cached as? Field
        val found = runCatching {
            type.declaredFields.firstOrNull { !java.lang.reflect.Modifier.isStatic(it.modifiers) && ColorFilter::class.java.isAssignableFrom(it.type) }
                ?.also { it.isAccessible = true }
        }.getOrNull()
        filterFields[type] = found ?: NOT_A_PAINTER
        return found
    }

    /** The colour of the tint (`Icon(tint = ...)` paints with `ColorFilter.tint`), or null when there is none or it is not a plain tint */
    private fun tintOf(element: Any): Int? = runCatching {
        val filter = filterField(element.javaClass)?.get(element) as? BlendModeColorFilter ?: return@runCatching null
        filter.color.takeIf { it.isSpecified }?.toArgb()?.takeIf { it ushr 24 != 0 }
    }.getOrNull()

    private fun nameGetter(type: Class<*>): Method? {
        val cached = nameGetters[type]
        if (cached != null) return cached as? Method
        val found = runCatching {
            type.methods.firstOrNull { it.name.startsWith("getName") && it.parameterCount == 0 && it.returnType == String::class.java }
        }.getOrNull()
        nameGetters[type] = found ?: NOT_A_PAINTER
        return found
    }

    fun of(info: LayoutInfo): PainterInfo {
        val modifiers = runCatching { info.getModifierInfo() }.getOrNull() ?: return PainterInfo.NONE
        for (mi in modifiers) {
            val element: Any = mi.modifier
            val field = painterField(element.javaClass) ?: continue
            val painter = runCatching { field.get(element) }.getOrNull() ?: continue
            if (painter is VectorPainter) {
                val name = runCatching { nameGetter(painter.javaClass)?.invoke(painter) as? String }.getOrNull()
                return PainterInfo(PainterKind.VECTOR, name, tintOf(element))
            }
            return PainterInfo(PainterKind.OTHER, null)
        }
        return PainterInfo.NONE
    }
}
