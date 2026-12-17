package app.babyzzz.telemetrykit.androidx

import androidx.compose.ui.layout.LayoutInfo
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap

/**
 * The child layouts of a Compose layout node. [LayoutInfo] has no public way down the tree, and the semantics tree skips
 * layouts without semantics (a decorative `Icon(contentDescription = null)`), so the children are found the way the other
 * reflective readers here work: by type, never by name (R8 renames Compose's internals). A no-argument method that returns a
 * list of [LayoutInfo] whose parents are the node itself is the children list. Cached per class, failing soft (no children).
 */
internal object ComposeLayoutChildren {
    private val NONE = Any()
    private val methods = ConcurrentHashMap<Class<*>, Any>()

    internal var reader: (Method, Any) -> Any? = { method, target -> method.invoke(target) }

    private fun childrenOf(info: LayoutInfo, method: Method): List<LayoutInfo>? {
        val list = runCatching { reader(method, info) as? List<*> }.getOrNull() ?: return null
        val children = list.filterIsInstance<LayoutInfo>()
        if (children.size != list.size) return null
        if (children.any { it.parentInfo !== info }) return null
        return children
    }

    fun of(info: LayoutInfo): List<LayoutInfo> {
        val type = info.javaClass
        val cached = methods[type]
        if (cached === NONE) return emptyList()
        if (cached is Method) return childrenOf(info, cached) ?: emptyList()
        // the first candidate that returns a verified, non-empty list is the one; a leaf proves nothing, so it is not cached
        for (candidate in type.methods) {
            if (candidate.parameterCount != 0 || !List::class.java.isAssignableFrom(candidate.returnType)) continue
            runCatching { candidate.isAccessible = true }
            val found = childrenOf(info, candidate) ?: continue
            if (found.isNotEmpty()) {
                methods[type] = candidate
                return found
            }
        }
        return emptyList()
    }
}
