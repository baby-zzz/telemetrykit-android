package app.babyzzz.telemetrykit.replay

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class ReplayThemeTest {
    private fun config(
        mode: ReplayThemeMode = ReplayThemeMode.SYSTEM,
        provider: (() -> ReplayTheme?)? = null,
    ) = ReplayConfiguration(
        ingestUrl = "https://replay.example/ingest",
        accessTokenProvider = { "t" },
        defaultTheme = mode,
        themeProvider = provider,
    )

    private fun snapshot(theme: ReplayTheme?) = WireframeSnapshot(
        timestampMs = 1L,
        viewportWidth = 100,
        viewportHeight = 200,
        roots = listOf(WireframeNode(id = 1, role = WireframeRole.CONTAINER, rect = WireframeRect(0f, 0f, 100f, 200f))),
        theme = theme,
    )

    private fun body(event: JsonObject): JsonObject {
        val html = event["data"]!!.jsonObject["node"]!!.jsonObject["childNodes"]!!.jsonArray
            .map { it.jsonObject }.first { it["tagName"]?.jsonPrimitive?.content == "html" }
        return html["childNodes"]!!.jsonArray.map { it.jsonObject }.first { it["tagName"]?.jsonPrimitive?.content == "body" }
    }

    @Test
    fun `provider beats default and system`() {
        val c = config(ReplayThemeMode.LIGHT) { ReplayTheme.DARK }
        assertEquals(ReplayTheme.DARK, c.resolveTheme(ReplayTheme.LIGHT))
    }

    @Test
    fun `null or throwing provider falls through to the default mode`() {
        assertEquals(ReplayTheme.DARK, config(ReplayThemeMode.DARK) { null }.resolveTheme(ReplayTheme.LIGHT))
        assertEquals(ReplayTheme.LIGHT, config(ReplayThemeMode.LIGHT) { error("boom") }.resolveTheme(ReplayTheme.DARK))
    }

    @Test
    fun `system mode uses the detected theme, then light`() {
        assertEquals(ReplayTheme.DARK, config().resolveTheme(ReplayTheme.DARK))
        assertEquals(ReplayTheme.LIGHT, config().resolveTheme(null))
        assertEquals(ReplayTheme.LIGHT, config(provider = { null }).resolveTheme(null))
    }

    @Test
    fun `encoder writes data-tk-theme and a theme-following canvas on the body`() {
        val encoder = RrwebEncoder()
        val light = body(encoder.encodeFullSnapshot(snapshot(ReplayTheme.LIGHT)))
        assertEquals("light", light["attributes"]!!.jsonObject["data-tk-theme"]!!.jsonPrimitive.content)
        assert(light["attributes"]!!.jsonObject["style"]!!.jsonPrimitive.content.contains("background:#f1f5f9;"))
        val unknown = body(encoder.encodeFullSnapshot(snapshot(null)))
        assertEquals("light", unknown["attributes"]!!.jsonObject["data-tk-theme"]!!.jsonPrimitive.content)
        val dark = body(encoder.encodeFullSnapshot(snapshot(ReplayTheme.DARK)))
        assertEquals("dark", dark["attributes"]!!.jsonObject["data-tk-theme"]!!.jsonPrimitive.content)
        assert(dark["attributes"]!!.jsonObject["style"]!!.jsonPrimitive.content.contains("background:#111217;"))
    }

    @Test
    fun `theme change changes the dedupe hash`() {
        assertNotEquals(
            RrwebEncoder.snapshotHash(snapshot(ReplayTheme.LIGHT)),
            RrwebEncoder.snapshotHash(snapshot(ReplayTheme.DARK)),
        )
    }
}
