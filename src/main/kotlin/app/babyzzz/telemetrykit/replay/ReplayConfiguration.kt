package app.babyzzz.telemetrykit.replay

import app.babyzzz.telemetrykit.ElementIds

/**
 * Configuration for opt-in native wireframe session replay (`TelemetryReplay`).
 *
 * Nothing is app-specific: the ingest endpoint, opt-in preference key, token provider, allow-listed static UI labels,
 * and capture/upload limits are provided by the host app.
 */
public class ReplayConfiguration(
    /** Base URL of the replay ingest service (without trailing `/session` or `/chunk`), e.g. `https://monitoring.example.com/replay/ingest`. */
    public val ingestUrl: String,
    /** Store key holding the user's replay opt-in flag (`Boolean`). */
    public val optInKey: String = "session_replay_opt_in",
    /** Default replay opt-in when never chosen by the user (`false`, fail-closed opt-in). */
    public val optInDefault: Boolean = false,
    /** Returns the current user's Bearer access token, or `null` when signed out. */
    public val accessTokenProvider: () -> String?,
    /** Exact static UI strings allowed to appear unmasked in wireframes (every other string is masked). */
    public val safeLabels: Set<String> = emptySet(),
    /** Element identifiers (View resource entry names or Compose TestTags) that must always be emitted as blocked boxes. */
    public val blockedIdentifiers: Set<String> = emptySet(),
    /** Minimum interval in milliseconds between layout-triggered wireframe captures while active. */
    public val captureIntervalMillis: Long = 500L,
    /** Delay in milliseconds after the first buffered event before flushing a chunk. */
    public val flushDelayMillis: Long = 10_000L,
    /** Buffered JSON byte threshold that triggers an immediate chunk upload. */
    public val flushBytes: Int = 64 * 1024,
    /** Maximum in-memory JSON buffer size in bytes before stopping recording for the current session. */
    public val maxBufferBytes: Int = 1024 * 1024,
    /**
     * Theme recorded when [themeProvider] gives none: [ReplayThemeMode.LIGHT] / [ReplayThemeMode.DARK] force it,
     * [ReplayThemeMode.SYSTEM] (default) uses the theme the platform companion detected from the captured window.
     */
    public val defaultTheme: ReplayThemeMode = ReplayThemeMode.SYSTEM,
    /** Optional direct mapping from the app's own light/dark theme, asked per snapshot; `null` result falls through to [defaultTheme]. */
    public val themeProvider: (() -> ReplayTheme?)? = null,
    /**
     * A change (layout, screen change) is captured once nothing changed for this many milliseconds, so a snapshot is not
     * taken in the middle of an animation such as a crossfade. Taps are not delayed.
     */
    public val settleMillis: Long = 250L,
    /** A screen that keeps changing is still captured at the latest this many milliseconds after its first unsettled change. */
    public val maxSettleDelayMillis: Long = 1000L,
    /**
     * Which element identifiers (Compose test tags, View resource names) may appear in a recording (`data-tk-id`).
     * Tags are often built from data (`camera-row-Anna`), so the default [ElementIds.None] sends none of them
     * (`[masked]`); list the constant ids and the templates of the app (`ElementIds(setOf("nav-monitor"), listOf("camera-row-*"))`),
     * or reuse the tap policy (`tapIds.asElementIds()`). A tag matching a template is recorded as the template.
     */
    public val replayIds: ElementIds = ElementIds.None,
    /**
     * Fields whose text is safe to record unmasked, by identifier (Compose test tag or View resource entry name), with the
     * same constant ids and `prefix-*` templates as [replayIds] (`ElementIds(emptySet(), listOf("language-*"))`). The text of an
     * element whose identifier matches, and of its descendants, is recorded as it is, even when it is not in [safeLabels]
     * (a row `Modifier.selectable(..).testTag("language-de")` with a `Text("Deutsch")` inside). A match never overrides
     * [blockedIdentifiers] or a blocked element (images, video, web views), and the text of an input field (`EditText`,
     * Compose text fields, passwords) is never recorded. List only fields whose text can never be user data. Default: none.
     */
    public val unmaskedIdentifiers: ElementIds = ElementIds.None,
    /**
     * What the recording device is, for the player's frame around the replay (a watch, round or square). `null`: not said.
     * The Android companion reads it from the device (`ReplayDevices.of(context)`).
     */
    public val device: ReplayDevice? = null,
) {
    /** Source- and binary-compatible constructor of versions before [device]. */
    @Deprecated("Kept for binary compatibility.", level = DeprecationLevel.HIDDEN)
    public constructor(
        ingestUrl: String,
        optInKey: String,
        optInDefault: Boolean,
        accessTokenProvider: () -> String?,
        safeLabels: Set<String>,
        blockedIdentifiers: Set<String>,
        captureIntervalMillis: Long,
        flushDelayMillis: Long,
        flushBytes: Int,
        maxBufferBytes: Int,
        defaultTheme: ReplayThemeMode,
        themeProvider: (() -> ReplayTheme?)?,
        settleMillis: Long,
        maxSettleDelayMillis: Long,
        replayIds: ElementIds,
        unmaskedIdentifiers: ElementIds,
    ) : this(
        ingestUrl, optInKey, optInDefault, accessTokenProvider, safeLabels, blockedIdentifiers, captureIntervalMillis,
        flushDelayMillis, flushBytes, maxBufferBytes, defaultTheme, themeProvider, settleMillis, maxSettleDelayMillis, replayIds,
        unmaskedIdentifiers, null,
    )

    /** Source- and binary-compatible constructor of versions before [unmaskedIdentifiers]. */
    @Deprecated("Kept for binary compatibility.", level = DeprecationLevel.HIDDEN)
    public constructor(
        ingestUrl: String,
        optInKey: String,
        optInDefault: Boolean,
        accessTokenProvider: () -> String?,
        safeLabels: Set<String>,
        blockedIdentifiers: Set<String>,
        captureIntervalMillis: Long,
        flushDelayMillis: Long,
        flushBytes: Int,
        maxBufferBytes: Int,
        defaultTheme: ReplayThemeMode,
        themeProvider: (() -> ReplayTheme?)?,
        settleMillis: Long,
        maxSettleDelayMillis: Long,
        replayIds: ElementIds,
    ) : this(
        ingestUrl, optInKey, optInDefault, accessTokenProvider, safeLabels, blockedIdentifiers, captureIntervalMillis,
        flushDelayMillis, flushBytes, maxBufferBytes, defaultTheme, themeProvider, settleMillis, maxSettleDelayMillis, replayIds, ElementIds.None,
    )

    /** Source- and binary-compatible constructor of versions before [replayIds]. */
    @Deprecated("Kept for binary compatibility.", level = DeprecationLevel.HIDDEN)
    public constructor(
        ingestUrl: String,
        optInKey: String,
        optInDefault: Boolean,
        accessTokenProvider: () -> String?,
        safeLabels: Set<String>,
        blockedIdentifiers: Set<String>,
        captureIntervalMillis: Long,
        flushDelayMillis: Long,
        flushBytes: Int,
        maxBufferBytes: Int,
        defaultTheme: ReplayThemeMode,
        themeProvider: (() -> ReplayTheme?)?,
        settleMillis: Long,
        maxSettleDelayMillis: Long,
    ) : this(
        ingestUrl, optInKey, optInDefault, accessTokenProvider, safeLabels, blockedIdentifiers, captureIntervalMillis,
        flushDelayMillis, flushBytes, maxBufferBytes, defaultTheme, themeProvider, settleMillis, maxSettleDelayMillis, ElementIds.None,
    )

    /** Source- and binary-compatible constructor of versions before the settle settings. */
    @Deprecated("Kept for binary compatibility.", level = DeprecationLevel.HIDDEN)
    public constructor(
        ingestUrl: String,
        optInKey: String,
        optInDefault: Boolean,
        accessTokenProvider: () -> String?,
        safeLabels: Set<String>,
        blockedIdentifiers: Set<String>,
        captureIntervalMillis: Long,
        flushDelayMillis: Long,
        flushBytes: Int,
        maxBufferBytes: Int,
        defaultTheme: ReplayThemeMode,
        themeProvider: (() -> ReplayTheme?)?,
    ) : this(
        ingestUrl, optInKey, optInDefault, accessTokenProvider, safeLabels, blockedIdentifiers, captureIntervalMillis,
        flushDelayMillis, flushBytes, maxBufferBytes, defaultTheme, themeProvider, 250L, 1000L, ElementIds.None,
    )

    /** Source- and binary-compatible constructor of versions before the theme settings. */
    @Deprecated("Kept for binary compatibility.", level = DeprecationLevel.HIDDEN)
    public constructor(
        ingestUrl: String,
        optInKey: String,
        optInDefault: Boolean,
        accessTokenProvider: () -> String?,
        safeLabels: Set<String>,
        blockedIdentifiers: Set<String>,
        captureIntervalMillis: Long,
        flushDelayMillis: Long,
        flushBytes: Int,
        maxBufferBytes: Int,
    ) : this(
        ingestUrl, optInKey, optInDefault, accessTokenProvider, safeLabels, blockedIdentifiers, captureIntervalMillis,
        flushDelayMillis, flushBytes, maxBufferBytes, ReplayThemeMode.SYSTEM, null, 250L, 1000L, ElementIds.None,
    )

    /**
     * Theme to record for a snapshot: [themeProvider] (when it returns a value), else [defaultTheme] when not
     * [ReplayThemeMode.SYSTEM], else [detected] (the platform's theme), else [ReplayTheme.LIGHT]. A throwing provider is ignored.
     */
    public fun resolveTheme(detected: ReplayTheme?): ReplayTheme {
        val fromApp = themeProvider?.let { provider -> runCatching { provider() }.getOrNull() }
        if (fromApp != null) return fromApp
        return when (defaultTheme) {
            ReplayThemeMode.LIGHT -> ReplayTheme.LIGHT
            ReplayThemeMode.DARK -> ReplayTheme.DARK
            ReplayThemeMode.SYSTEM -> detected ?: ReplayTheme.LIGHT
        }
    }

    init {
        require(ingestUrl.isNotBlank()) { "ingestUrl is blank" }
        require(optInKey.isNotBlank()) { "optInKey is blank" }
        require(captureIntervalMillis > 0 && flushDelayMillis > 0 && flushBytes > 0 && maxBufferBytes > 0) {
            "limits must be positive"
        }
        require(settleMillis > 0 && maxSettleDelayMillis >= settleMillis) { "settleMillis must be positive and at most maxSettleDelayMillis" }
    }
}

/** The recording device's [formFactor] (`FORM_*`) and [screenShape] (`SHAPE_*`), sent when a replay session starts. */
public data class ReplayDevice(
    public val formFactor: String,
    public val screenShape: String? = null,
) {
    public companion object {
        public const val FORM_PHONE: String = "phone"
        public const val FORM_TABLET: String = "tablet"
        public const val FORM_WATCH: String = "watch"
        public const val FORM_DESKTOP: String = "desktop"
        public const val SHAPE_ROUND: String = "round"
        public const val SHAPE_SQUARE: String = "square"
    }
}

/** Light or dark appearance of the recorded app, written to every replay snapshot (`data-tk-theme`). */
public enum class ReplayTheme { LIGHT, DARK }

/** How [ReplayConfiguration.defaultTheme] picks the recorded theme. */
public enum class ReplayThemeMode { SYSTEM, LIGHT, DARK }
