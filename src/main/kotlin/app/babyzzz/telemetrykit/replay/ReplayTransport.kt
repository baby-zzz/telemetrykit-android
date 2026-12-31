package app.babyzzz.telemetrykit.replay

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPOutputStream

/** Request body for `POST <ingestUrl>/session`. */
@Serializable
public data class ReplaySessionRequest(
    @SerialName("sessionId") val sessionId: String,
    @SerialName("app") val app: String,
    @SerialName("version") val version: String,
    @SerialName("platform") val platform: String,
    @SerialName("environment") val environment: String,
    /** [ReplayDevice.formFactor]; left out of the request when unknown */
    @SerialName("formFactor") val formFactor: String? = null,
    /** [ReplayDevice.screenShape]; left out of the request when unknown */
    @SerialName("screenShape") val screenShape: String? = null,
    /** Name of the library that records; left out of the request when unknown */
    @SerialName("sdkName") val sdkName: String? = null,
    /** Version of the library that records; left out of the request when unknown */
    @SerialName("sdkVersion") val sdkVersion: String? = null,
) {
    /** Constructor of versions before [formFactor]. */
    @Deprecated("Kept for binary compatibility.", level = DeprecationLevel.HIDDEN)
    public constructor(sessionId: String, app: String, version: String, platform: String, environment: String) :
        this(sessionId, app, version, platform, environment, null, null)

    /** Constructor of versions before [sdkName]. */
    @Deprecated("Kept for binary compatibility.", level = DeprecationLevel.HIDDEN)
    public constructor(
        sessionId: String,
        app: String,
        version: String,
        platform: String,
        environment: String,
        formFactor: String?,
        screenShape: String?,
    ) : this(sessionId, app, version, platform, environment, formFactor, screenShape, null, null)
}

/** Response body from `POST <ingestUrl>/session`. */
@Serializable
public data class ReplaySessionResponse(
    @SerialName("record") val record: Boolean,
    @SerialName("reason") val reason: String? = null,
    @SerialName("token") val token: String? = null,
    @SerialName("expiresAt") val expiresAt: Long = 0L,
    @SerialName("maxSessionBytes") val maxSessionBytes: Long = 0L,
    @SerialName("maxChunkBytes") val maxChunkBytes: Int = DEFAULT_MAX_CHUNK_BYTES,
    @SerialName("bytesUsed") val bytesUsed: Long = 0L,
    @SerialName("nextSeq") val nextSeq: Int = 0,
) {
    public companion object {
        public const val DEFAULT_MAX_CHUNK_BYTES: Int = 256 * 1024
    }
}

/** HTTP status and optional body from a replay ingest endpoint. */
public data class ReplayHttpResponse(
    public val status: Int,
    public val body: String? = null,
)

/** Transport abstraction for replay session negotiation and gzipped chunk uploads (replaced in tests). */
public interface ReplayTransport {
    public suspend fun startSession(accessToken: String, request: ReplaySessionRequest): ReplayHttpResponse

    public suspend fun uploadChunk(uploadToken: String, seq: Int, gzippedBody: ByteArray): ReplayHttpResponse
}

/**
 * Default OkHttp transport for session replay. Builds its own isolated [OkHttpClient] with no interceptors,
 * cookies, cache, redirects, or certificate pinning so host app pins/interceptors never interfere.
 */
public class OkHttpReplayTransport(ingestUrl: String) : ReplayTransport {
    private val baseUrl: String = ingestUrl.trimEnd('/')

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(10, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    override suspend fun startSession(accessToken: String, request: ReplaySessionRequest): ReplayHttpResponse =
        withContext(Dispatchers.IO) {
            val payload = ReplayJson.codec.encodeToString(ReplaySessionRequest.serializer(), request)
            val httpRequest = Request.Builder()
                .url("$baseUrl/session")
                .header("Authorization", "Bearer $accessToken")
                .post(payload.toRequestBody(JSON))
                .build()
            client.newCall(httpRequest).execute().use { response ->
                ReplayHttpResponse(response.code, response.body?.string())
            }
        }

    override suspend fun uploadChunk(uploadToken: String, seq: Int, gzippedBody: ByteArray): ReplayHttpResponse =
        withContext(Dispatchers.IO) {
            val httpRequest = Request.Builder()
                .url("$baseUrl/chunk?seq=$seq")
                .header("Authorization", "Replay $uploadToken")
                .post(gzippedBody.toRequestBody(OCTET_STREAM))
                .build()
            client.newCall(httpRequest).execute().use { response ->
                ReplayHttpResponse(response.code, response.body?.string())
            }
        }

    private companion object {
        val JSON = "application/json; charset=utf-8".toMediaType()
        val OCTET_STREAM = "application/octet-stream".toMediaType()
    }
}

internal object ReplayJson {
    val codec: Json = Json {
        explicitNulls = false
        ignoreUnknownKeys = true
    }

    fun gzip(data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(data.size.coerceAtLeast(64))
        GZIPOutputStream(out).use { it.write(data) }
        return out.toByteArray()
    }
}

/**
 * Client-side tripwire matching the server's `checkChunk` defenses: refuses to send any chunk containing a JWT,
 * inline raster image data URI, inline video/audio data URI, or invalid/custom/plugin event count.
 */
internal object ReplayTripwire {
    private val JWT_PATTERN = Regex("eyJ[A-Za-z0-9_-]{8,}\\.eyJ[A-Za-z0-9_-]{8,}")
    private val IMAGE_DATA_PATTERN = Regex("data:image/(?!svg\\+xml)", RegexOption.IGNORE_CASE)
    private val MEDIA_DATA_PATTERN = Regex("data:(?:video|audio)/", RegexOption.IGNORE_CASE)
    private const val MAX_EVENTS_PER_CHUNK = 20_000

    fun isSafe(jsonText: String, eventCount: Int): Boolean {
        if (eventCount !in 1..MAX_EVENTS_PER_CHUNK) return false
        if (JWT_PATTERN.containsMatchIn(jsonText)) return false
        if (IMAGE_DATA_PATTERN.containsMatchIn(jsonText)) return false
        if (MEDIA_DATA_PATTERN.containsMatchIn(jsonText)) return false
        return true
    }

    fun isSafeEvent(event: kotlinx.serialization.json.JsonObject): Boolean {
        val type = (event["type"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull() ?: return false
        return type != 5 && type != 6
    }
}
