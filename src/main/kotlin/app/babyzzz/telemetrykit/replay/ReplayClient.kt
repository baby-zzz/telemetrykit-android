package app.babyzzz.telemetrykit.replay

import app.babyzzz.telemetrykit.TelemetryKitInfo
import app.babyzzz.telemetrykit.TelemetryScrub
import app.babyzzz.telemetrykit.TelemetryStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject

/** Host app metadata sent on `POST <ingestUrl>/session`. */
public data class ReplayMetadata(
    public val app: String,
    public val version: String,
    public val platform: String,
    public val environment: String,
)

/**
 * Coordinates opt-in session replay: gates, session handshake (`/session`), HMAC upload token lifecycle,
 * snapshot deduplication, JSON buffering, client-side tripwires, gzip compression, and chunk upload (`/chunk`).
 *
 * All mutable state is guarded by one lock with no I/O inside. At most one handshake and one upload drain run at a
 * time. Zero timers exist while the buffer is empty or the screen is idle.
 */
public class ReplayClient(
    public val configuration: ReplayConfiguration,
    private val store: TelemetryStore,
    private val transport: ReplayTransport,
    private val scope: CoroutineScope,
    private val sessionIdProvider: () -> String?,
    private val metadataProvider: () -> ReplayMetadata?,
    private val scrubber: TelemetryScrub = TelemetryScrub.default,
    private val onSessionStarted: (String) -> Unit = {},
    private val now: () -> Long = System::currentTimeMillis,
    initialPauses: Set<String> = emptySet(),
) {
    private val lock = Any()

    private var optedIn: Boolean = runCatching {
        store.getBoolean(configuration.optInKey)
    }.getOrNull() ?: configuration.optInDefault

    private val pauses = HashSet<String>(initialPauses)
    private val declined = HashSet<String>()

    private var activeSession: String? = null
    private var handshaken: Boolean = false
    private var uploadToken: String? = null
    private var uploadTokenExpMs: Long = 0L
    private var maxSessionBytes: Long = 0L
    private var maxChunkBytes: Int = ReplaySessionResponse.DEFAULT_MAX_CHUNK_BYTES
    private var bytesSent: Long = 0L
    private var seq: Int = 0

    private var lastSnapshotHash: String? = null
    private val encoder = RrwebEncoder(configuration.safeLabels, scrubber, configuration.replayIds)

    private val buffer = ArrayList<String>()
    private var bufferBytes: Int = 0
    private var flushJob: Job? = null
    private var handshakeTask: Deferred<Boolean>? = null
    private var drainTask: Deferred<Boolean>? = null

    private var onCaptureResumed: (() -> Unit)? = null

    private class PendingBatch(
        val sessionId: String,
        val uploadToken: String,
        val seq: Int,
        val maxChunkBytes: Int,
        val maxSessionBytes: Long,
        val bytesSent: Long,
        val events: List<String>,
    )

    public val isOptedIn: Boolean
        get() = synchronized(lock) { optedIn }

    public val isPaused: Boolean
        get() = synchronized(lock) { pauses.isNotEmpty() }

    public val bufferedEventCount: Int
        get() = synchronized(lock) { buffer.size }

    internal fun setOnCaptureResumed(listener: (() -> Unit)?) {
        synchronized(lock) { onCaptureResumed = listener }
    }

    /** Fast gate check so UI capture walks zero nodes when replay is off, paused, signed out, or declined. */
    public fun shouldCapture(): Boolean {
        synchronized(lock) {
            if (!optedIn || pauses.isNotEmpty()) return false
            val sid = sessionIdProvider()?.takeIf { it.isNotBlank() } ?: return false
            if (sid in declined) return false
            if (sid == activeSession && maxSessionBytes > 0L && bytesSent >= maxSessionBytes) return false
        }
        return !configuration.accessTokenProvider().isNullOrBlank()
    }

    /** Persists the user's opt-in choice; turning it off discards any unsent buffer at once. */
    public fun setOptIn(enabled: Boolean) {
        runCatching { store.putBoolean(configuration.optInKey, enabled) }
        val listener = synchronized(lock) {
            optedIn = enabled
            if (!enabled) {
                resetSessionLocked()
                null
            } else if (pauses.isEmpty()) {
                onCaptureResumed
            } else {
                null
            }
        }
        listener?.invoke()
    }

    /** Stops new capture while [reason] holds (e.g. `"camera"`), flushing any events recorded prior to pausing. */
    public fun pause(reason: String) {
        val shouldFlush = synchronized(lock) {
            val added = pauses.add(reason)
            if (added) lastSnapshotHash = null
            added && optedIn && buffer.isNotEmpty()
        }
        if (shouldFlush) {
            scope.launch { flush() }
        }
    }

    /** Releases [reason]; notifies capture listeners if no pause reasons remain and replay is opted in. */
    public fun resume(reason: String) {
        val listener = synchronized(lock) {
            val removed = pauses.remove(reason)
            if (removed && pauses.isEmpty() && optedIn) onCaptureResumed else null
        }
        listener?.invoke()
    }

    /** Immediately stops capture, clears upload credentials, and discards any unsent buffer. */
    public fun onSignOut() {
        synchronized(lock) {
            resetSessionLocked()
        }
    }

    /** Called when the Faro session id changes (e.g. inactivity timeout) to flush the previous session and reset. */
    public fun onSessionChanged(newSessionId: String?) {
        val rotated = synchronized(lock) {
            val current = activeSession
            if (current != null && current != newSessionId) {
                extractBatchForRotationLocked()
            } else {
                null
            }
        }
        if (rotated != null) {
            scope.launch { uploadBatch(rotated) }
        }
    }

    /** Records a captured [WireframeSnapshot], deduplicating identical frames and buffering encoded rrweb events. */
    public fun submitSnapshot(rawSnapshot: WireframeSnapshot) {
        val snapshot = rawSnapshot.copy(theme = configuration.resolveTheme(rawSnapshot.theme))
        val accessToken = configuration.accessTokenProvider()?.takeIf { it.isNotBlank() } ?: return
        val sid = sessionIdProvider()?.takeIf { it.isNotBlank() } ?: return

        var rotatedBatch: PendingBatch? = null
        var needHandshake = false
        var needImmediateFlush = false
        var needDelayedFlush = false

        synchronized(lock) {
            if (!optedIn || pauses.isNotEmpty() || sid in declined) return
            if (activeSession != null && activeSession != sid) {
                rotatedBatch = extractBatchForRotationLocked()
            }
            if (activeSession == null) {
                activeSession = sid
            }
            if (maxSessionBytes > 0L && bytesSent >= maxSessionBytes) {
                declined += sid
                resetSessionLocked()
                return
            }

            val hash = RrwebEncoder.snapshotHash(snapshot, configuration.safeLabels, scrubber, configuration.replayIds)
            if (hash == lastSnapshotHash) return
            lastSnapshotHash = hash

            val encoded = encoder.encodeSnapshot(snapshot)
            if (!appendEncodedEventsLocked(encoded, sid)) return

            needHandshake = !handshaken && handshakeTask?.isActive != true
            needImmediateFlush = bufferBytes >= configuration.flushBytes
            needDelayedFlush = !needImmediateFlush && flushJob?.isActive != true
            if (needImmediateFlush) {
                flushJob?.cancel()
                flushJob = null
            } else if (needDelayedFlush) {
                flushJob = scheduleDelayedFlushLocked()
            }
        }

        // Keep reference non-unused for clarity (checked at top of method; re-read during handshake)
        if (accessToken.isEmpty()) return

        rotatedBatch?.let { old -> scope.launch { uploadBatch(old) } }
        if (needImmediateFlush) {
            scope.launch { flush() }
        } else if (needHandshake) {
            scope.launch { ensureSession(sid) }
        }
    }

    /** Records a touch/tap interaction if a snapshot has already been captured for the current session. */
    public fun submitTouch(touch: WireframeTouch): Unit = submitInteraction { encoder.encodeTouch(touch) }

    /** Records a piece of a finger's path, under the same conditions as [submitTouch]. */
    public fun submitTouchPath(path: WireframeTouchPath): Unit = submitInteraction { encoder.encodeTouchPath(path) }

    /** Whether the latest snapshot has a text field at that point. */
    public fun isInputAt(x: Float, y: Float): Boolean = encoder.isInputAt(x, y)

    private fun submitInteraction(encode: () -> JsonObject?) {
        if (configuration.accessTokenProvider().isNullOrBlank()) return
        val sid = sessionIdProvider()?.takeIf { it.isNotBlank() } ?: return

        var needImmediateFlush = false
        var needDelayedFlush = false

        synchronized(lock) {
            if (!optedIn || pauses.isNotEmpty() || sid in declined) return
            if (activeSession != sid || lastSnapshotHash == null) return

            val encoded = encode() ?: return
            if (!appendEncodedEventsLocked(listOf(encoded), sid)) return

            needImmediateFlush = bufferBytes >= configuration.flushBytes
            needDelayedFlush = !needImmediateFlush && flushJob?.isActive != true
            if (needImmediateFlush) {
                flushJob?.cancel()
                flushJob = null
            } else if (needDelayedFlush) {
                flushJob = scheduleDelayedFlushLocked()
            }
        }

        if (needImmediateFlush) {
            scope.launch { flush() }
        }
    }

    /** Flushes any buffered events and returns the Faro `sessionId` if at least one chunk was uploaded, or `null`. */
    public suspend fun activeSessionId(): String? {
        val sid = synchronized(lock) {
            if (!optedIn) return null
            val current = activeSession ?: sessionIdProvider()?.takeIf { it.isNotBlank() }
            if (current == null || current in declined) return null
            current
        }
        flush()
        return synchronized(lock) {
            if (optedIn && activeSession == sid && seq > 0 && sid !in declined) sid else null
        }
    }

    /** Sends all buffered events in gzipped chunks. Returns `true` when drained or nothing to send, `false` on error/refusal. */
    public suspend fun flush(): Boolean {
        while (true) {
            var mine = false
            val task = synchronized(lock) {
                flushJob?.cancel()
                flushJob = null
                if (!optedIn) {
                    clearBufferLocked()
                    return true
                }
                if (buffer.isEmpty()) return true
                drainTask?.takeUnless { it.isCompleted } ?: scope.async { drain() }.also {
                    drainTask = it
                    mine = true
                }
            }
            val result = task.await()
            if (mine) return result
        }
    }

    internal fun currentPauses(): Set<String> = synchronized(lock) { pauses.toSet() }

    private fun scheduleDelayedFlushLocked(): Job {
        val delayMs = configuration.flushDelayMillis
        return scope.launch {
            delay(delayMs)
            flush()
        }
    }

    private fun appendEncodedEventsLocked(events: List<kotlinx.serialization.json.JsonObject>, sid: String): Boolean {
        for (event in events) {
            if (!ReplayTripwire.isSafeEvent(event)) {
                declined += sid
                resetSessionLocked()
                return false
            }
            val serialized = event.toString()
            val eventBytes = serialized.toByteArray(Charsets.UTF_8).size
            val separatorBytes = if (buffer.isEmpty()) 2 else 1 // "[]" vs ","
            buffer.add(serialized)
            bufferBytes += eventBytes + separatorBytes
        }
        if (bufferBytes > configuration.maxBufferBytes) {
            declined += sid
            resetSessionLocked()
            return false
        }
        return true
    }

    private fun recomputeBufferBytesLocked(): Int {
        if (buffer.isEmpty()) return 0
        var total = 2 // '[' and ']'
        for ((index, item) in buffer.withIndex()) {
            if (index > 0) total += 1
            total += item.toByteArray(Charsets.UTF_8).size
        }
        return total
    }

    private fun clearBufferLocked() {
        buffer.clear()
        bufferBytes = 0
        flushJob?.cancel()
        flushJob = null
    }

    private fun resetSessionLocked() {
        clearBufferLocked()
        activeSession = null
        handshaken = false
        uploadToken = null
        uploadTokenExpMs = 0L
        maxSessionBytes = 0L
        maxChunkBytes = ReplaySessionResponse.DEFAULT_MAX_CHUNK_BYTES
        bytesSent = 0L
        seq = 0
        lastSnapshotHash = null
        encoder.reset()
    }

    private fun extractBatchForRotationLocked(): PendingBatch? {
        val sid = activeSession
        val tok = uploadToken
        val pending = if (sid != null && handshaken && tok != null && buffer.isNotEmpty()) {
            PendingBatch(
                sessionId = sid,
                uploadToken = tok,
                seq = seq,
                maxChunkBytes = maxChunkBytes,
                maxSessionBytes = maxSessionBytes,
                bytesSent = bytesSent,
                events = buffer.toList(),
            )
        } else {
            null
        }
        resetSessionLocked()
        return pending
    }

    private suspend fun drain(): Boolean {
        while (true) {
            val sid = synchronized(lock) {
                if (!optedIn) {
                    clearBufferLocked()
                    drainTask = null
                    return true
                }
                val current = activeSession
                if (current == null || current in declined) {
                    clearBufferLocked()
                    drainTask = null
                    return false
                }
                if (buffer.isEmpty()) {
                    drainTask = null
                    return true
                }
                current
            }

            if (!ensureSession(sid)) {
                synchronized(lock) { drainTask = null }
                return false
            }

            val batch = synchronized(lock) {
                if (!optedIn || activeSession != sid || sid in declined || buffer.isEmpty()) {
                    drainTask = null
                    return true
                }
                val token = uploadToken ?: run {
                    drainTask = null
                    return false
                }
                val count = minOf(MAX_EVENTS_PER_CHUNK, buffer.size)
                val taken = buffer.subList(0, count).toList()
                buffer.subList(0, count).clear()
                bufferBytes = recomputeBufferBytesLocked()
                PendingBatch(
                    sessionId = sid,
                    uploadToken = token,
                    seq = seq,
                    maxChunkBytes = maxChunkBytes,
                    maxSessionBytes = maxSessionBytes,
                    bytesSent = bytesSent,
                    events = taken,
                )
            }

            val jsonText = batch.events.joinToString(prefix = "[", postfix = "]", separator = ",")
            if (!ReplayTripwire.isSafe(jsonText, batch.events.size)) {
                stopForSession(sid)
                return false
            }
            val gz = ReplayJson.gzip(jsonText.toByteArray(Charsets.UTF_8))
            if ((batch.maxChunkBytes > 0 && gz.size > batch.maxChunkBytes) ||
                (batch.maxSessionBytes > 0L && batch.bytesSent + gz.size > batch.maxSessionBytes)
            ) {
                stopForSession(sid)
                return false
            }

            val response = try {
                var res = transport.uploadChunk(batch.uploadToken, batch.seq, gz)
                if (res.status == 401) {
                    synchronized(lock) {
                        if (activeSession == sid) uploadToken = null
                    }
                    if (ensureSession(sid, forceRefresh = true)) {
                        val refreshedToken = synchronized(lock) {
                            if (activeSession == sid) uploadToken else null
                        }
                        if (refreshedToken != null) {
                            res = transport.uploadChunk(refreshedToken, batch.seq, gz)
                        }
                    }
                }
                res
            } catch (e: CancellationException) {
                requeueOnTransientFailure(sid, batch.events)
                synchronized(lock) { drainTask = null }
                throw e
            } catch (_: Exception) {
                requeueOnTransientFailure(sid, batch.events)
                synchronized(lock) { drainTask = null }
                return false
            }

            when (response.status) {
                in 200..299 -> {
                    val capped = synchronized(lock) {
                        if (activeSession == sid) {
                            seq = maxOf(seq, batch.seq + 1)
                            bytesSent += gz.size
                            if (maxSessionBytes > 0L && bytesSent >= maxSessionBytes) {
                                declined += sid
                                resetSessionLocked()
                                drainTask = null
                                true
                            } else {
                                false
                            }
                        } else {
                            false
                        }
                    }
                    if (capped) return true
                }
                401, 403, 413, 422, 429 -> {
                    stopForSession(sid)
                    return false
                }
                else -> {
                    requeueOnTransientFailure(sid, batch.events)
                    synchronized(lock) { drainTask = null }
                    return false
                }
            }
        }
    }

    private suspend fun uploadBatch(batch: PendingBatch) {
        val jsonText = batch.events.joinToString(prefix = "[", postfix = "]", separator = ",")
        if (!ReplayTripwire.isSafe(jsonText, batch.events.size)) return
        val gz = ReplayJson.gzip(jsonText.toByteArray(Charsets.UTF_8))
        if ((batch.maxChunkBytes > 0 && gz.size > batch.maxChunkBytes) ||
            (batch.maxSessionBytes > 0L && batch.bytesSent + gz.size > batch.maxSessionBytes)
        ) {
            return
        }
        runCatching { transport.uploadChunk(batch.uploadToken, batch.seq, gz) }
    }

    private fun requeueOnTransientFailure(sid: String, events: List<String>) {
        synchronized(lock) {
            if (!optedIn || activeSession != sid || sid in declined) return
            buffer.addAll(0, events)
            bufferBytes = recomputeBufferBytesLocked()
            if (bufferBytes > configuration.maxBufferBytes) {
                declined += sid
                resetSessionLocked()
            }
        }
    }

    private fun stopForSession(sid: String) {
        synchronized(lock) {
            declined += sid
            if (activeSession == sid) {
                resetSessionLocked()
            }
            drainTask = null
        }
    }

    private suspend fun ensureSession(expectedSessionId: String, forceRefresh: Boolean = false): Boolean {
        while (true) {
            var mine = false
            val task = synchronized(lock) {
                if (!optedIn || activeSession != expectedSessionId || expectedSessionId in declined) return false
                if (!forceRefresh && handshaken && uploadToken != null && now() <= uploadTokenExpMs - TOKEN_REFRESH_MARGIN_MS) {
                    return true
                }
                handshakeTask?.takeUnless { it.isCompleted } ?: scope.async { performHandshake(expectedSessionId) }.also {
                    handshakeTask = it
                    mine = true
                }
            }
            val ok = task.await()
            if (mine) return ok
            if (!ok) return false
            val validNow = synchronized(lock) {
                activeSession == expectedSessionId &&
                    handshaken &&
                    uploadToken != null &&
                    now() <= uploadTokenExpMs - TOKEN_REFRESH_MARGIN_MS
            }
            if (validNow || !forceRefresh) return ok
        }
    }

    private suspend fun performHandshake(expectedSessionId: String): Boolean {
        val accessToken = synchronized(lock) {
            if (!optedIn || activeSession != expectedSessionId || expectedSessionId in declined) {
                handshakeTask = null
                return false
            }
            configuration.accessTokenProvider()?.takeIf { it.isNotBlank() }
        } ?: run {
            synchronized(lock) { handshakeTask = null }
            return false
        }

        val metadata = metadataProvider() ?: run {
            synchronized(lock) { handshakeTask = null }
            return false
        }

        val response = try {
            transport.startSession(
                accessToken,
                ReplaySessionRequest(
                    sessionId = expectedSessionId,
                    app = metadata.app,
                    version = metadata.version,
                    platform = metadata.platform,
                    environment = metadata.environment,
                    formFactor = configuration.device?.formFactor,
                    screenShape = configuration.device?.screenShape,
                    // this library, also when the app set its own Configuration.sdk
                    sdkName = TelemetryKitInfo.NAME,
                    sdkVersion = TelemetryKitInfo.VERSION,
                ),
            )
        } catch (e: CancellationException) {
            synchronized(lock) { handshakeTask = null }
            throw e
        } catch (_: Exception) {
            synchronized(lock) { handshakeTask = null }
            return false
        }

        if (response.status == 400 || response.status == 403) {
            synchronized(lock) {
                declined += expectedSessionId
                if (activeSession == expectedSessionId) resetSessionLocked()
                handshakeTask = null
            }
            return false
        }
        if (response.status !in 200..299) {
            synchronized(lock) { handshakeTask = null }
            return false
        }

        val parsed = runCatching {
            response.body?.let { ReplayJson.codec.decodeFromString(ReplaySessionResponse.serializer(), it) }
        }.getOrNull() ?: run {
            synchronized(lock) { handshakeTask = null }
            return false
        }

        if (!parsed.record) {
            synchronized(lock) {
                declined += expectedSessionId
                if (activeSession == expectedSessionId) resetSessionLocked()
                handshakeTask = null
            }
            return false
        }

        val token = parsed.token?.takeIf { it.isNotBlank() } ?: run {
            synchronized(lock) { handshakeTask = null }
            return false
        }

        if (parsed.maxSessionBytes > 0L && parsed.bytesUsed >= parsed.maxSessionBytes) {
            synchronized(lock) {
                declined += expectedSessionId
                if (activeSession == expectedSessionId) resetSessionLocked()
                handshakeTask = null
            }
            return false
        }

        var firstStart = false
        synchronized(lock) {
            if (!optedIn || activeSession != expectedSessionId || expectedSessionId in declined) {
                handshakeTask = null
                return false
            }
            firstStart = !handshaken
            handshaken = true
            uploadToken = token
            uploadTokenExpMs = parsed.expiresAt * 1000L
            maxSessionBytes = parsed.maxSessionBytes
            maxChunkBytes = parsed.maxChunkBytes
            bytesSent = parsed.bytesUsed
            seq = maxOf(seq, parsed.nextSeq)
            handshakeTask = null
        }
        if (firstStart) {
            runCatching { onSessionStarted(expectedSessionId) }
        }
        return true
    }

    private companion object {
        const val TOKEN_REFRESH_MARGIN_MS = 60_000L
        const val MAX_EVENTS_PER_CHUNK = 20_000
    }
}
