package app.babyzzz.telemetrykit

import org.junit.Assert.assertEquals
import org.junit.Test

class ElementIdsTest {
    @Test
    fun `strict policy sends literals, collapses templates and masks the rest`() {
        val ids = ElementIds(setOf("save"), listOf("monitor-camera-*", "a*b*c"))
        assertEquals("save", ids.resolve("save"))
        assertEquals("monitor-camera-*", ids.resolve("monitor-camera-Soak camera"))
        assertEquals("monitor-camera-*", ids.resolve("monitor-camera-14362eaf-3e0b-4a05-a232-7816c72a4682"))
        assertEquals("a*b*c", ids.resolve("aXbYc"))
        assertEquals("[masked]", ids.resolve("monitor"))
        assertEquals("[masked]", ids.resolve("save2"))
        assertEquals("", ids.resolve(null))
        assertEquals("", ids.resolve(""))
    }

    @Test
    fun `none masks every tag and automatic masks tags that do not look constant`() {
        assertEquals("[masked]", ElementIds.None.resolve("save"))
        assertEquals("save-button", ElementIds.Automatic.resolve("save-button"))
        for (tag in listOf("has space", "9start", "user@example.com", "id-12345", "x".repeat(65), "naïve")) {
            assertEquals(tag, "[masked]", ElementIds.Automatic.resolve(tag))
        }
    }
}
