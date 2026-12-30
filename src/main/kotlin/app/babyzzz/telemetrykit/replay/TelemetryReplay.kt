package app.babyzzz.telemetrykit.replay

import app.babyzzz.telemetrykit.Telemetry
import app.babyzzz.telemetrykit.TelemetryClient
import app.babyzzz.telemetrykit.TelemetryScrub
import app.babyzzz.telemetrykit.TelemetryStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Facade for opt-in native wireframe session replay (`telemetrykit` + `telemetrykit-androidx`).
 *
 * Replay stays off unless [configure] has been called, [isOptedIn] is true (`optInDefault = false`), the user is
 * signed in ([ReplayConfiguration.accessTokenProvider] non-null), [Telemetry] has an active session id, and no pause
 * reasons are active ([pause]/[resume]). Every call is safe and never throws into the host app.
 */
public object TelemetryReplay {
    private val lock = Any()

    @Volatile
    public var client: ReplayClient? = null
        private set

    private var configuredConfig: ReplayConfiguration? = null
    private var configuredStore: TelemetryStore? = null
    private var configuredTransport: ReplayTransport? = null
    private val earlyPauses = HashSet<String>()
    private val captureListeners = CopyOnWriteArraySet<() -> Unit>()

    @OptIn(ExperimentalCoroutinesApi::class)
    private val fallbackScope: CoroutineScope by lazy {
        CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    }

    /** Configures session replay using [OkHttpReplayTransport] for [config] and [store]. */
    public fun configure(config: ReplayConfiguration, store: TelemetryStore) {
        configure(config, store, OkHttpReplayTransport(config.ingestUrl))
    }

    /** Configures session replay with an explicit [transport] (useful in tests). */
    public fun configure(config: ReplayConfiguration, store: TelemetryStore, transport: ReplayTransport) {
        safely {
            val activeTelemetry = Telemetry.client
            val created = synchronized(lock) {
                configuredConfig = config
                configuredStore = store
                configuredTransport = transport
                val pauses = client?.currentPauses().orEmpty() + earlyPauses
                earlyPauses.clear()
                buildClient(config, store, transport, activeTelemetry, pauses)
            }
            attachClient(created, activeTelemetry)
        }
    }

    /** Replaces the replay client directly (for tests; `null` clears replay configuration and state). */
    public fun install(client: ReplayClient?) {
        synchronized(lock) {
            configuredConfig = null
            configuredStore = null
            configuredTransport = null
            earlyPauses.clear()
            this.client = client
            client?.setOnCaptureResumed(::notifyCaptureListeners)
        }
    }

    /** Whether [configure] (or [install]) has enabled session replay support in this build. */
    public fun isAvailable(): Boolean = client != null

    /** Whether the user has opted into session replay (`ReplayConfiguration.optInDefault` when unset). */
    public fun isOptedIn(): Boolean = safelyGet(false) { client?.isOptedIn ?: false }

    /** Stores the user's replay opt-in choice; turning it off immediately stops capture and discards buffered events. */
    public fun setOptIn(enabled: Boolean): Unit = safely { client?.setOptIn(enabled) }

    /** Temporarily suspends capture while [reason] holds (e.g. `"camera"`), flushing prior buffered events. */
    public fun pause(reason: String): Unit = safely {
        val current = synchronized(lock) {
            val c = client
            if (c == null) {
                earlyPauses.add(reason)
            }
            c
        }
        current?.pause(reason)
    }

    /** Resumes capture once all active pause reasons have been cleared. */
    public fun resume(reason: String): Unit = safely {
        val current = synchronized(lock) {
            earlyPauses.remove(reason)
            client
        }
        current?.resume(reason)
    }

    /** Flushes any buffered replay chunks and returns the active Faro `sessionId` if chunks were uploaded, or `null`. */
    public suspend fun activeSessionId(): String? = try {
        client?.activeSessionId()
    } catch (_: Exception) {
        null
    }

    /** Immediately stops capture, drops upload tokens, and discards the unsent buffer when the user signs out. */
    public fun onSignOut(): Unit = safely { client?.onSignOut() }

    /** Fast gate check for platform capture hooks (false when off, paused, signed out, or session declined). */
    public fun shouldCapture(): Boolean = safelyGet(false) { client?.shouldCapture() ?: false }

    /** Submits a captured wireframe snapshot for deduplication, encoding, and buffered upload. */
    public fun recordSnapshot(snapshot: WireframeSnapshot): Unit = safely { client?.submitSnapshot(snapshot) }

    /** Submits a captured touch interaction (`TouchStart`, `TouchEnd`, `TouchCancel`, `Click`). */
    public fun recordTouch(touch: WireframeTouch): Unit = safely { client?.submitTouch(touch) }

    /** Submits a piece of a finger's path (a swipe, a drag, one side of a pinch). */
    public fun recordTouchPath(path: WireframeTouchPath): Unit = safely { client?.submitTouchPath(path) }

    /** Whether the latest snapshot has a text field at that point: a finger that comes down there is not followed. */
    public fun isInputAt(x: Float, y: Float): Boolean = safelyGet(false) { client?.isInputAt(x, y) ?: false }

    /** Current configuration, or `null` if session replay has not been configured. */
    public fun configuration(): ReplayConfiguration? = client?.configuration

    /** Registers a callback notified when replay capture should take a fresh snapshot (resume, opt-in, view change). */
    public fun addCaptureListener(listener: () -> Unit) {
        captureListeners.add(listener)
    }

    /** Unregisters a previously registered capture listener. */
    public fun removeCaptureListener(listener: () -> Unit) {
        captureListeners.remove(listener)
    }

    internal fun onTelemetryClientChanged(telemetryClient: TelemetryClient?) {
        val (rebuilt, activeTelemetry) = synchronized(lock) {
            val config = configuredConfig
            val store = configuredStore
            val transport = configuredTransport
            if (config != null && store != null && transport != null && telemetryClient != null) {
                val pauses = client?.currentPauses().orEmpty() + earlyPauses
                earlyPauses.clear()
                buildClient(config, store, transport, telemetryClient, pauses) to telemetryClient
            } else {
                null to telemetryClient
            }
        }
        if (rebuilt != null) {
            attachClient(rebuilt, activeTelemetry)
        }
    }

    internal fun onViewChanged() {
        notifyCaptureListeners()
    }

    internal fun onUserChanged(subject: String?) {
        if (subject.isNullOrEmpty()) {
            onSignOut()
        } else {
            notifyCaptureListeners()
        }
    }

    internal fun onForeground() {
        notifyCaptureListeners()
    }

    internal fun onBackground() {
        val current = client ?: return
        val scope = Telemetry.client?.clientScope ?: fallbackScope
        scope.launch { runCatching { current.flush() } }
    }

    private fun buildClient(
        config: ReplayConfiguration,
        store: TelemetryStore,
        transport: ReplayTransport,
        telemetryClient: TelemetryClient?,
        pauses: Set<String>,
    ): ReplayClient = ReplayClient(
        configuration = config,
        store = store,
        transport = transport,
        scope = telemetryClient?.clientScope ?: fallbackScope,
        sessionIdProvider = { Telemetry.client?.currentSession?.id },
        metadataProvider = {
            val cfg = Telemetry.client?.configuration ?: return@ReplayClient null
            ReplayMetadata(
                app = cfg.app.name,
                version = cfg.app.version,
                platform = cfg.platform,
                environment = cfg.app.environment,
            )
        },
        scrubber = telemetryClient?.configuration?.scrub ?: TelemetryScrub.default,
        onSessionStarted = { sid ->
            Telemetry.event("session_replay", mapOf("replay_session_id" to sid))
        },
        now = telemetryClient?.clock ?: System::currentTimeMillis,
        initialPauses = pauses,
    )

    private fun attachClient(created: ReplayClient, telemetryClient: TelemetryClient?) {
        created.setOnCaptureResumed(::notifyCaptureListeners)
        synchronized(lock) {
            client = created
        }
        telemetryClient?.onSessionChanged = { newSessionId ->
            safely { client?.onSessionChanged(newSessionId) }
        }
    }

    private fun notifyCaptureListeners() {
        for (listener in captureListeners) {
            safely { listener() }
        }
    }

    private inline fun safely(block: () -> Unit) {
        try {
            block()
        } catch (_: Exception) {
            // telemetry replay never throws into the caller
        }
    }

    private inline fun <T> safelyGet(default: T, block: () -> T): T = try {
        block()
    } catch (_: Exception) {
        default
    }
}
