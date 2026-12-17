package app.babyzzz.telemetrykit

/**
 * Decides which element identifier (a Compose test tag, a View resource entry name) may leave the device, in tap events
 * (`TapIds` of the Android companion wraps this class) and in session replay (`ReplayConfiguration.replayIds`).
 *
 * Apps build tags from data (`camera-row-Anna`, `alert-<uuid>`), so a tag is never sent as it is unless the app said it is
 * a constant:
 * - [Automatic]: a tag is sent when it *looks like* a constant id: letters, digits and `_ . : -`, starting with a letter, at
 *   most 64 characters, no run of four or more digits, no `@`, and unchanged by [TelemetryScrub]. It cannot tell
 *   `nav-monitor` from `camera-row-Anna`, so use it only when no tag of the app embeds a name or an id.
 * - [None]: every tag is [MASKED] (the default of session replay).
 * - The strict form, `ElementIds(literals, templates)`: a tag in [literals] is sent as it is, a tag matching a template
 *   (`monitor-tile-*`, where `*` matches any text) is sent as the template itself, every other tag is [MASKED].
 */
public class ElementIds private constructor(
    private val literals: Set<String>?,
    private val templates: List<Template>,
    @Suppress("UNUSED_PARAMETER") internal: Unit,
) {
    /** The strict form: only [literals] and [templates] are ever sent (see the class documentation) */
    public constructor(literals: Set<String>, templates: List<String> = emptyList()) : this(literals.toSet(), templates.map { Template(it) }, Unit)

    internal class Template(val text: String) {
        val regex: Regex = Regex(text.split('*').joinToString(".*") { Regex.escape(it) })

        fun matches(tag: String): Boolean = regex.matches(tag)
    }

    /** What to send for [tag] (null: the element has no tag): the tag, a template, [MASKED], or "" */
    public fun resolve(tag: String?): String {
        if (tag.isNullOrEmpty()) return ""
        if (literals == null) return if (looksConstant(tag)) tag else MASKED
        if (tag in literals) return tag
        return templates.firstOrNull { it.matches(tag) }?.text ?: MASKED
    }

    public companion object {
        /** Sent for a tag that is not allowed */
        public const val MASKED: String = "[masked]"

        private val CONSTANT = Regex("^[A-Za-z][A-Za-z0-9_.:-]{0,63}$")
        private val DIGIT_RUN = Regex("\\d{4,}")

        /** Tags that look like constant ids are sent; anything else is masked (see the class documentation) */
        @JvmField
        public val Automatic: ElementIds = ElementIds(null, emptyList(), Unit)

        /** No tag is ever sent: every tag is [MASKED] */
        @JvmField
        public val None: ElementIds = ElementIds(emptySet(), emptyList(), Unit)

        internal fun looksConstant(tag: String): Boolean =
            CONSTANT.matches(tag) && !DIGIT_RUN.containsMatchIn(tag) && '@' !in tag && TelemetryScrub.default.text(tag) == tag
    }
}
