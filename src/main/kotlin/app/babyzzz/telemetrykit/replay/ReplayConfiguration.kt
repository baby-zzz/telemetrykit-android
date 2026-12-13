package app.babyzzz.telemetrykit.replay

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
) {
    init {
        require(ingestUrl.isNotBlank()) { "ingestUrl is blank" }
        require(optInKey.isNotBlank()) { "optInKey is blank" }
        require(captureIntervalMillis > 0 && flushDelayMillis > 0 && flushBytes > 0 && maxBufferBytes > 0) {
            "limits must be positive"
        }
    }
}
