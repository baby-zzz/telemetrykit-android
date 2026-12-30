package app.babyzzz.telemetrykit.replay

import app.babyzzz.telemetrykit.ElementIds
import app.babyzzz.telemetrykit.TelemetryScrub
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RrwebEncoderTest {
    private fun collectNodes(node: JsonObject, out: MutableList<JsonObject>) {
        out += node
        node["childNodes"]?.jsonArray?.forEach { collectNodes(it.jsonObject, out) }
    }

    @Test
    fun `emits Meta on first snapshot and viewport or screen change, FullSnapshot tree has unique ids and css`() {
        val encoder = RrwebEncoder(safeLabels = setOf("Save"), ids = ElementIds.Automatic)
        val snap1 = WireframeSnapshot(
            timestampMs = 1_765_570_000_000L,
            viewportWidth = 412,
            viewportHeight = 915,
            screenName = "HomeScreen",
            roots = listOf(
                WireframeNode(
                    id = 1,
                    role = WireframeRole.CONTAINER,
                    rect = WireframeRect(0f, 0f, 412f, 915f),
                    children = listOf(
                        WireframeNode(
                            id = 2,
                            role = WireframeRole.BUTTON,
                            rect = WireframeRect(16f, 800f, 120f, 48f),
                            identifier = "save-button",
                            label = "Save",
                            state = setOf(NodeState.SELECTED),
                        ),
                    ),
                ),
            ),
        )

        val first = encoder.encodeSnapshot(snap1)
        assertEquals(2, first.size)
        val meta = first[0]
        assertEquals(4, meta["type"]!!.jsonPrimitive.int)
        assertEquals(1_765_570_000_000L, meta["timestamp"]!!.jsonPrimitive.long)
        assertEquals("app://HomeScreen", meta["data"]!!.jsonObject["href"]!!.jsonPrimitive.content)
        assertEquals(412, meta["data"]!!.jsonObject["width"]!!.jsonPrimitive.int)
        assertEquals(915, meta["data"]!!.jsonObject["height"]!!.jsonPrimitive.int)

        val full = first[1]
        assertEquals(2, full["type"]!!.jsonPrimitive.int)
        val doc = full["data"]!!.jsonObject["node"]!!.jsonObject
        assertEquals(0, doc["type"]!!.jsonPrimitive.int)
        val allNodes = mutableListOf<JsonObject>()
        collectNodes(doc, allNodes)
        val ids = allNodes.map { it["id"]!!.jsonPrimitive.int }
        assertEquals(ids.size, ids.toSet().size)
        assertTrue(ids.all { it > 0 })

        // Verify <style> text node carries isStyle=true and wireframe classes
        val styleText = allNodes.first { it["type"]!!.jsonPrimitive.int == 3 && it["isStyle"]?.jsonPrimitive?.content == "true" }
        val css = styleText["textContent"]!!.jsonPrimitive.content
        assertTrue(".tk-node" in css)
        assertTrue(".tk-button" in css)
        assertTrue(".tk-input" in css)
        assertFalse("url(" in css)

        // Second snapshot with same viewport & screenName emits FullSnapshot only
        val second = encoder.encodeSnapshot(snap1.copy(timestampMs = 1_765_570_001_000L))
        assertEquals(1, second.size)
        assertEquals(2, second[0]["type"]!!.jsonPrimitive.int)

        // Viewport rotation emits Meta again
        val rotated = encoder.encodeSnapshot(snap1.copy(timestampMs = 1_765_570_002_000L, viewportWidth = 915, viewportHeight = 412))
        assertEquals(2, rotated.size)
        assertEquals(4, rotated[0]["type"]!!.jsonPrimitive.int)
        assertEquals(915, rotated[0]["data"]!!.jsonObject["width"]!!.jsonPrimitive.int)

        // Screen name change emits Meta again
        val navigated = encoder.encodeSnapshot(snap1.copy(timestampMs = 1_765_570_003_000L, viewportWidth = 915, viewportHeight = 412, screenName = "Settings"))
        assertEquals(2, navigated.size)
        assertEquals("app://Settings", navigated[0]["data"]!!.jsonObject["href"]!!.jsonPrimitive.content)
    }

    @Test
    fun `enforces fail-closed privacy for inputs, masked text buckets, blocked media, and scrubbed identifiers`() {
        val encoder = RrwebEncoder(safeLabels = setOf("Sign in"), scrubber = TelemetryScrub.default, ids = ElementIds.Automatic)
        val snapshot = WireframeSnapshot(
            timestampMs = 1_000L,
            viewportWidth = 400,
            viewportHeight = 800,
            screenName = "login?token=secret123",
            roots = listOf(
                WireframeNode(
                    id = 1,
                    role = WireframeRole.INPUT,
                    rect = WireframeRect(20f, 100f, 360f, 50f),
                    identifier = "user-a@example.com",
                    label = "my-secret-password",
                    maskedTextLength = 16,
                    state = setOf(NodeState.FOCUSED),
                ),
                WireframeNode(
                    id = 2,
                    role = WireframeRole.TEXT,
                    rect = WireframeRect(20f, 160f, 200f, 30f),
                    label = "Alice Nursery", // not in safeLabels!
                ),
                WireframeNode(
                    id = 3,
                    role = WireframeRole.TEXT,
                    rect = WireframeRect(20f, 200f, 100f, 30f),
                    maskedTextLength = 2,
                ),
                WireframeNode(
                    id = 4,
                    role = WireframeRole.BUTTON,
                    rect = WireframeRect(20f, 240f, 150f, 44f),
                    label = "Sign in",
                ),
                WireframeNode(
                    id = 5,
                    role = WireframeRole.VIDEO,
                    rect = WireframeRect(0f, 300f, 400f, 225f),
                    label = "Camera Feed",
                    blocked = false, // VIDEO must still fail closed as blocked
                    children = listOf(
                        WireframeNode(id = 6, role = WireframeRole.TEXT, rect = WireframeRect(10f, 310f, 100f, 20f), label = "Hidden Child"),
                    ),
                ),
                WireframeNode(
                    id = 7,
                    role = WireframeRole.CONTAINER,
                    rect = WireframeRect(0f, 540f, 100f, 100f),
                    blocked = true,
                    label = "Should Not Appear",
                    children = listOf(
                        WireframeNode(id = 8, role = WireframeRole.TEXT, rect = WireframeRect(0f, 540f, 50f, 20f), label = "Sign in"),
                    ),
                ),
            ),
        )

        val events = encoder.encodeSnapshot(snapshot)
        val json = JsonArray(events).toString()

        assertFalse("secret123" in json)
        assertFalse("a@example.com" in json)
        assertFalse("my-secret-password" in json)
        assertFalse("Alice Nursery" in json)
        assertFalse("Camera Feed" in json)
        assertFalse("Hidden Child" in json)
        assertFalse("Should Not Appear" in json)

        val metaHref = events[0]["data"]!!.jsonObject["href"]!!.jsonPrimitive.content
        assertEquals("app://login?token=[REDACTED]", metaHref)

        val allNodes = mutableListOf<JsonObject>()
        collectNodes(events[1]["data"]!!.jsonObject["node"]!!.jsonObject, allNodes)

        // Input always emits fixed 6 asterisks
        val inputNode = allNodes.first { it["attributes"]?.jsonObject?.get("class")?.jsonPrimitive?.content?.contains("tk-input") == true }
        assertEquals("[masked]", inputNode["attributes"]!!.jsonObject["data-tk-id"]!!.jsonPrimitive.content)
        assertEquals("******", inputNode["childNodes"]!!.jsonArray.single().jsonObject["textContent"]!!.jsonPrimitive.content)
        assertTrue(inputNode["attributes"]!!.jsonObject["class"]!!.jsonPrimitive.content.contains("tk-focused"))

        // Non-safe label bucketed to 16 stars ("Alice Nursery" has 13 chars -> bucket 16)
        val textNodes = allNodes.filter { it["attributes"]?.jsonObject?.get("class")?.jsonPrimitive?.content?.contains("tk-text") == true }
        assertEquals("*".repeat(16), textNodes[0]["childNodes"]!!.jsonArray.single().jsonObject["textContent"]!!.jsonPrimitive.content)
        // maskedTextLength=2 bucketed to 4 stars
        assertEquals("****", textNodes[1]["childNodes"]!!.jsonArray.single().jsonObject["textContent"]!!.jsonPrimitive.content)

        // Safe label preserved
        val buttonNode = allNodes.first { it["attributes"]?.jsonObject?.get("class")?.jsonPrimitive?.content?.contains("tk-button") == true }
        assertEquals("Sign in", buttonNode["childNodes"]!!.jsonArray.single().jsonObject["textContent"]!!.jsonPrimitive.content)

        // Blocked nodes have rr_width/rr_height and empty childNodes
        val videoNode = allNodes.first { it["attributes"]?.jsonObject?.get("class")?.jsonPrimitive?.content?.contains("tk-video") == true }
        assertEquals("400px", videoNode["attributes"]!!.jsonObject["rr_width"]!!.jsonPrimitive.content)
        assertEquals("225px", videoNode["attributes"]!!.jsonObject["rr_height"]!!.jsonPrimitive.content)
        assertTrue(videoNode["childNodes"]!!.jsonArray.isEmpty())

        val blockedContainer = allNodes.first { it["attributes"]?.jsonObject?.get("class")?.jsonPrimitive?.content?.contains("tk-container") == true }
        assertEquals("100px", blockedContainer["attributes"]!!.jsonObject["rr_width"]!!.jsonPrimitive.content)
        assertTrue(blockedContainer["childNodes"]!!.jsonArray.isEmpty())
    }

    @Test
    fun `encodeTouch maps actions to rrweb MouseInteraction and resolves hit DOM node id`() {
        val encoder = RrwebEncoder(safeLabels = setOf("Tap"), ids = ElementIds.Automatic)
        val snapshot = WireframeSnapshot(
            timestampMs = 1_000L,
            viewportWidth = 400,
            viewportHeight = 800,
            roots = listOf(
                WireframeNode(
                    id = 10,
                    role = WireframeRole.CONTAINER,
                    rect = WireframeRect(0f, 0f, 400f, 800f),
                    children = listOf(
                        WireframeNode(
                            id = 20,
                            role = WireframeRole.BUTTON,
                            rect = WireframeRect(50f, 100f, 100f, 40f),
                            label = "Tap",
                        ),
                    ),
                ),
            ),
        )
        val full = encoder.encodeSnapshot(snapshot)[1]
        val allNodes = mutableListOf<JsonObject>()
        collectNodes(full["data"]!!.jsonObject["node"]!!.jsonObject, allNodes)
        val buttonDomId = allNodes.first {
            it["attributes"]?.jsonObject?.get("class")?.jsonPrimitive?.content?.contains("tk-button") == true
        }["id"]!!.jsonPrimitive.int
        val bodyDomId = allNodes.first { it["tagName"]?.jsonPrimitive?.content == "body" }["id"]!!.jsonPrimitive.int

        val touchStart = encoder.encodeTouch(WireframeTouch(1_100L, TouchAction.TOUCH_START, 75f, 120f))
        assertEquals(3, touchStart["type"]!!.jsonPrimitive.int)
        val startData = touchStart["data"]!!.jsonObject
        assertEquals(2, startData["source"]!!.jsonPrimitive.int)
        assertEquals(7, startData["type"]!!.jsonPrimitive.int)
        assertEquals(buttonDomId, startData["id"]!!.jsonPrimitive.int)

        val click = encoder.encodeTouch(WireframeTouch(1_150L, TouchAction.CLICK, 75f, 120f))
        assertEquals(2, click["data"]!!.jsonObject["type"]!!.jsonPrimitive.int)
        assertEquals(buttonDomId, click["data"]!!.jsonObject["id"]!!.jsonPrimitive.int)

        // Outside all nodes falls back to body DOM id
        val outside = encoder.encodeTouch(WireframeTouch(1_200L, TouchAction.TOUCH_END, 500f, 900f))
        assertEquals(9, outside["data"]!!.jsonObject["type"]!!.jsonPrimitive.int)
        assertEquals(bodyDomId, outside["data"]!!.jsonObject["id"]!!.jsonPrimitive.int)

        // Cancel maps to 10
        val cancel = encoder.encodeTouch(WireframeTouch(1_250L, TouchAction.TOUCH_CANCEL, 75f, 120f, nodeId = 20))
        assertEquals(10, cancel["data"]!!.jsonObject["type"]!!.jsonPrimitive.int)
        assertEquals(buttonDomId, cancel["data"]!!.jsonObject["id"]!!.jsonPrimitive.int)
    }

    @Test
    fun `encodeTouchPath writes a rrweb TouchMove with the finger's number`() {
        val encoder = RrwebEncoder()
        val move = encoder.encodeTouchPath(
            WireframeTouchPath(1, listOf(WireframeTouchPoint(1_000L, 10.04f, 20f), WireframeTouchPoint(1_050L, 30f, 40f))),
        )!!
        assertEquals("1050", move["timestamp"]!!.jsonPrimitive.content)
        val data = move["data"]!!.jsonObject
        assertEquals(6, data["source"]!!.jsonPrimitive.int)
        assertEquals(1, data["pointer"]!!.jsonPrimitive.int)
        val positions = data["positions"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf(-50, 0), positions.map { it["timeOffset"]!!.jsonPrimitive.int })
        assertEquals(listOf("10.0", "30.0"), positions.map { it["x"]!!.jsonPrimitive.content })
        assertEquals(null, encoder.encodeTouchPath(WireframeTouchPath(0, emptyList())))
    }

    @Test
    fun `isInputAt finds a text field of the last snapshot`() {
        val encoder = RrwebEncoder()
        assertEquals(false, encoder.isInputAt(10f, 10f))
        val field = WireframeNode(id = 1, role = WireframeRole.INPUT, rect = WireframeRect(0f, 0f, 100f, 40f))
        val cover = WireframeNode(id = 2, role = WireframeRole.CONTAINER, rect = WireframeRect(0f, 0f, 400f, 800f), zIndex = 9)
        encoder.encodeSnapshot(WireframeSnapshot(timestampMs = 1L, viewportWidth = 400, viewportHeight = 800, roots = listOf(field, cover)))
        assertEquals(true, encoder.isInputAt(10f, 10f))
        assertEquals(false, encoder.isInputAt(10f, 300f))
    }

    @Test
    fun `snapshotHash ignores timestamp and raw unsafe text but detects layout or state changes`() {
        val safe = setOf("Save")
        val base = WireframeSnapshot(
            timestampMs = 1_000L,
            viewportWidth = 400,
            viewportHeight = 800,
            screenName = "Home",
            roots = listOf(
                WireframeNode(
                    id = 1,
                    role = WireframeRole.TEXT,
                    rect = WireframeRect(10.2f, 20.1f, 100f, 24f),
                    label = "Alice", // 5 chars -> bucket 8
                ),
            ),
        )
        val laterSame = base.copy(timestampMs = 99_999L)
        assertEquals(RrwebEncoder.snapshotHash(base, safe), RrwebEncoder.snapshotHash(laterSame, safe))

        // Different unsafe string in same bucket (5..8) yields identical hash (privacy-preserving deduplication)
        val otherUnsafeSameBucket = base.copy(
            roots = listOf(base.roots[0].copy(label = "Bobcat!")),
        )
        assertEquals(RrwebEncoder.snapshotHash(base, safe), RrwebEncoder.snapshotHash(otherUnsafeSameBucket, safe))

        // State change changes hash
        val disabled = base.copy(roots = listOf(base.roots[0].copy(state = setOf(NodeState.DISABLED))))
        assertNotEquals(RrwebEncoder.snapshotHash(base, safe), RrwebEncoder.snapshotHash(disabled, safe))

        // Layout change changes hash
        val moved = base.copy(roots = listOf(base.roots[0].copy(rect = WireframeRect(40f, 20f, 100f, 24f))))
        assertNotEquals(RrwebEncoder.snapshotHash(base, safe), RrwebEncoder.snapshotHash(moved, safe))

        // Bucket masking constants
        assertEquals(0, RrwebEncoder.bucketMaskedLength(0))
        assertEquals(4, RrwebEncoder.bucketMaskedLength(1))
        assertEquals(4, RrwebEncoder.bucketMaskedLength(4))
        assertEquals(8, RrwebEncoder.bucketMaskedLength(5))
        assertEquals(8, RrwebEncoder.bucketMaskedLength(8))
        assertEquals(16, RrwebEncoder.bucketMaskedLength(9))
        assertEquals(16, RrwebEncoder.bucketMaskedLength(200))
        assertNull(RrwebEncoder.sanitizeIdentifier("   ", TelemetryScrub.default))

        // Style changes change snapshotHash
        val styled = base.copy(
            roots = listOf(base.roots[0].copy(style = WireframeStyle(backgroundColor = "#ffffff", fontSize = 18f, isHeading = true))),
        )
        assertNotEquals(RrwebEncoder.snapshotHash(base, safe), RrwebEncoder.snapshotHash(styled, safe))
    }

    @Test
    fun `emits styled wireframes, sanitizes inline css, and limits tk-id badges to interactive or blocked controls`() {
        val encoder = RrwebEncoder(safeLabels = setOf("Title", "Save"), ids = ElementIds.Automatic)
        val snapshot = WireframeSnapshot(
            timestampMs = 2_000L,
            viewportWidth = 400,
            viewportHeight = 800,
            roots = listOf(
                WireframeNode(
                    id = 1,
                    role = WireframeRole.CONTAINER,
                    rect = WireframeRect(0f, 0f, 400f, 800f),
                    identifier = "root-box",
                    children = listOf(
                        WireframeNode(
                            id = 2,
                            role = WireframeRole.TEXT,
                            rect = WireframeRect(16f, 20f, 300f, 32f),
                            identifier = "page-title",
                            label = "Title",
                            style = WireframeStyle(
                                textColor = "#1e293b",
                                fontSize = 22f,
                                fontWeight = 700,
                                textAlign = "center",
                                isHeading = true,
                            ),
                        ),
                        WireframeNode(
                            id = 3,
                            role = WireframeRole.BUTTON,
                            rect = WireframeRect(16f, 70f, 140f, 44f),
                            identifier = "save-btn",
                            label = "Save",
                            style = WireframeStyle(
                                backgroundColor = "#4f46e5",
                                borderColor = "#3730a3",
                                borderWidth = 2f,
                                cornerRadius = 22f,
                                textColor = "#ffffff",
                            ),
                        ),
                        WireframeNode(
                            id = 4,
                            role = WireframeRole.IMAGE,
                            rect = WireframeRect(16f, 130f, 100f, 100f),
                            identifier = "avatar",
                            style = WireframeStyle(
                                backgroundColor = "url(data:image/png;base64,AAAA)",
                                cornerRadius = 50f,
                                textColor = "#ff0000",
                            ),
                        ),
                        WireframeNode(
                            id = 5,
                            role = WireframeRole.TEXT,
                            rect = WireframeRect(16f, 250f, 120f, 24f),
                            label = "Save",
                            style = WireframeStyle(
                                backgroundColor = "red;background:url(x)",
                                textAlign = "bogus",
                            ),
                        ),
                    ),
                ),
            ),
        )

        val full = encoder.encodeSnapshot(snapshot)[1]
        val allNodes = mutableListOf<JsonObject>()
        collectNodes(full["data"]!!.jsonObject["node"]!!.jsonObject, allNodes)

        val body = allNodes.first { it["tagName"]?.jsonPrimitive?.content == "body" }
        assertTrue(body["attributes"]!!.jsonObject["style"]!!.jsonPrimitive.content.contains("background:#f1f5f9"))

        val css = allNodes.first { it["isStyle"]?.jsonPrimitive?.content == "true" }["textContent"]!!.jsonPrimitive.content
        assertTrue(".tk-container,.tk-scroll{background:transparent;border:none;}" in css)
        assertTrue(".tk-container.tk-card{background:rgba(255,255,255,.06);border:1px solid rgba(255,255,255,.10);border-radius:12px;}" in css)
        assertTrue("line-height:1.2;" in css)
        assertTrue(".tk-icon{" in css)
        assertFalse(".tk-id[data-tk-id]::after" in css)
        assertTrue(".tk-switch:not(.tk-row).tk-checked::before" in css)
        assertTrue(".tk-checkbox:not(.tk-row).tk-checked::before" in css)
        assertTrue(".tk-radio:not(.tk-row).tk-checked::before" in css)
        assertTrue(".tk-tab.tk-selected" in css)
        assertTrue(".tk-row" in css)
        assertTrue(".tk-btn-light" in css)

        // Fullscreen tagged container does not get tk-id or tk-card
        val container = allNodes.first { it["attributes"]?.jsonObject?.get("data-tk-id")?.jsonPrimitive?.content == "root-box" }
        val containerClass = container["attributes"]!!.jsonObject["class"]!!.jsonPrimitive.content
        assertFalse("tk-id" in containerClass)
        assertFalse("tk-card" in containerClass)
        assertEquals("root-box", container["attributes"]!!.jsonObject["title"]!!.jsonPrimitive.content)

        val heading = allNodes.first { it["attributes"]?.jsonObject?.get("data-tk-id")?.jsonPrimitive?.content == "page-title" }
        val headingClass = heading["attributes"]!!.jsonObject["class"]!!.jsonPrimitive.content
        val headingStyle = heading["attributes"]!!.jsonObject["style"]!!.jsonPrimitive.content
        assertTrue("tk-heading" in headingClass)
        assertFalse("tk-id" in headingClass)
        assertTrue("color:#1e293b;" in headingStyle)
        assertTrue("font-size:22px;" in headingStyle)
        assertTrue("font-weight:700;" in headingStyle)
        assertTrue("text-align:center;justify-content:center;" in headingStyle)

        // Interactive button gets tk-id, title, and inline styling
        val button = allNodes.first { it["attributes"]?.jsonObject?.get("data-tk-id")?.jsonPrimitive?.content == "save-btn" }
        val buttonClass = button["attributes"]!!.jsonObject["class"]!!.jsonPrimitive.content
        val buttonStyle = button["attributes"]!!.jsonObject["style"]!!.jsonPrimitive.content
        assertTrue("tk-id" in buttonClass)
        assertEquals("save-btn", button["attributes"]!!.jsonObject["title"]!!.jsonPrimitive.content)
        assertTrue("background:#4f46e5;" in buttonStyle)
        assertTrue("border:2px solid #3730a3;" in buttonStyle)
        assertTrue("border-radius:22px;" in buttonStyle)
        assertTrue("color:#ffffff;" in buttonStyle)

        // Blocked image gets tk-id badge class and cornerRadius, never textColor or background
        val image = allNodes.first { it["attributes"]?.jsonObject?.get("data-tk-id")?.jsonPrimitive?.content == "avatar" }
        val imageClass = image["attributes"]!!.jsonObject["class"]!!.jsonPrimitive.content
        val imageStyle = image["attributes"]!!.jsonObject["style"]!!.jsonPrimitive.content
        assertTrue("tk-id" in imageClass)
        assertTrue("border-radius:50px;" in imageStyle)
        assertFalse("#ff0000" in imageStyle)
        assertFalse("url(" in imageStyle)

        // Invalid CSS values are stripped fail-closed
        val sanitizedText = allNodes.last { it["attributes"]?.jsonObject?.get("class")?.jsonPrimitive?.content?.contains("tk-text") == true }
        val sanitizedStyle = sanitizedText["attributes"]!!.jsonObject["style"]!!.jsonPrimitive.content
        assertFalse("url(" in sanitizedStyle)
        assertFalse("bogus" in sanitizedStyle)

        // Adaptive button contrast & control rows (tk-row)
        val adaptiveSnap = WireframeSnapshot(
            timestampMs = 3_000L,
            viewportWidth = 400,
            viewportHeight = 800,
            roots = listOf(
                WireframeNode(
                    id = 1,
                    role = WireframeRole.BUTTON,
                    rect = WireframeRect(10f, 10f, 180f, 44f),
                    children = listOf(
                        WireframeNode(
                            id = 2,
                            role = WireframeRole.TEXT,
                            rect = WireframeRect(20f, 18f, 100f, 24f),
                            label = "Save",
                            style = WireframeStyle(textColor = "#1a0422"),
                        ),
                    ),
                ),
                WireframeNode(
                    id = 3,
                    role = WireframeRole.BUTTON,
                    rect = WireframeRect(10f, 64f, 180f, 44f),
                    children = listOf(
                        WireframeNode(
                            id = 4,
                            role = WireframeRole.TEXT,
                            rect = WireframeRect(20f, 72f, 100f, 24f),
                            label = "Save",
                            style = WireframeStyle(textColor = "#c9bede"),
                        ),
                    ),
                ),
                WireframeNode(
                    id = 5,
                    role = WireframeRole.RADIO,
                    rect = WireframeRect(10f, 120f, 380f, 48f),
                    state = setOf(NodeState.SELECTED),
                    children = listOf(
                        WireframeNode(id = 6, role = WireframeRole.TEXT, rect = WireframeRect(60f, 130f, 100f, 24f), label = "Save"),
                    ),
                ),
            ),
        )
        val adaptiveNodes = mutableListOf<JsonObject>()
        collectNodes(encoder.encodeSnapshot(adaptiveSnap).last()["data"]!!.jsonObject["node"]!!.jsonObject, adaptiveNodes)
        val buttons = adaptiveNodes.filter { it["attributes"]?.jsonObject?.get("class")?.jsonPrimitive?.content?.contains("tk-button") == true }
        assertTrue("tk-btn-light" in buttons[0]["attributes"]!!.jsonObject["class"]!!.jsonPrimitive.content)
        assertFalse("tk-btn-light" in buttons[1]["attributes"]!!.jsonObject["class"]!!.jsonPrimitive.content)
        val radioRow = adaptiveNodes.first { it["attributes"]?.jsonObject?.get("class")?.jsonPrimitive?.content?.contains("tk-radio") == true }
        assertTrue("tk-row" in radioRow["attributes"]!!.jsonObject["class"]!!.jsonPrimitive.content)
    }

    @Test
    fun `renders ICON role without rr_width or text and adds tk-card only to tagged non-fullscreen containers without background`() {
        val encoder = RrwebEncoder(safeLabels = setOf("Title"), ids = ElementIds.Automatic)
        val snapshot = WireframeSnapshot(
            timestampMs = 4_000L,
            viewportWidth = 400,
            viewportHeight = 800,
            roots = listOf(
                WireframeNode(
                    id = 1,
                    role = WireframeRole.CONTAINER,
                    rect = WireframeRect(0f, 0f, 400f, 800f),
                    identifier = "fullscreen-wrapper",
                    children = listOf(
                        WireframeNode(
                            id = 10,
                            role = WireframeRole.CONTAINER,
                            rect = WireframeRect(16f, 80f, 368f, 360f),
                            identifier = "outer-cards-wrapper",
                            children = listOf(
                                WireframeNode(
                                    id = 2,
                                    role = WireframeRole.CONTAINER,
                                    rect = WireframeRect(16f, 100f, 368f, 180f),
                                    identifier = "setup-card-wifi",
                                    children = listOf(
                                        WireframeNode(
                                            id = 11,
                                            role = WireframeRole.CONTAINER,
                                            rect = WireframeRect(24f, 120f, 200f, 26f),
                                            identifier = "inline-row",
                                        ),
                                    ),
                                ),
                            ),
                        ),
                        WireframeNode(
                            id = 3,
                            role = WireframeRole.CONTAINER,
                            rect = WireframeRect(16f, 300f, 368f, 180f),
                            identifier = "explicit-bg-card",
                            style = WireframeStyle(backgroundColor = "#240530"),
                        ),
                        WireframeNode(
                            id = 4,
                            role = WireframeRole.CONTAINER,
                            rect = WireframeRect(16f, 500f, 368f, 100f),
                            identifier = null,
                        ),
                        WireframeNode(
                            id = 5,
                            role = WireframeRole.ICON,
                            rect = WireframeRect(16f, 20f, 24f, 24f),
                            label = "ShouldBeIgnored",
                            maskedTextLength = 8,
                            children = listOf(
                                WireframeNode(id = 6, role = WireframeRole.TEXT, rect = WireframeRect(16f, 20f, 24f, 24f), label = "Title"),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val nodes = mutableListOf<JsonObject>()
        collectNodes(encoder.encodeSnapshot(snapshot).last()["data"]!!.jsonObject["node"]!!.jsonObject, nodes)

        val fullscreen = nodes.first { it["attributes"]?.jsonObject?.get("data-tk-id")?.jsonPrimitive?.content == "fullscreen-wrapper" }
        assertFalse("tk-card" in fullscreen["attributes"]!!.jsonObject["class"]!!.jsonPrimitive.content)

        val outerWrapper = nodes.first { it["attributes"]?.jsonObject?.get("data-tk-id")?.jsonPrimitive?.content == "outer-cards-wrapper" }
        assertFalse("tk-card" in outerWrapper["attributes"]!!.jsonObject["class"]!!.jsonPrimitive.content)

        val setupCard = nodes.first { it["attributes"]?.jsonObject?.get("data-tk-id")?.jsonPrimitive?.content == "setup-card-wifi" }
        assertTrue("tk-card" in setupCard["attributes"]!!.jsonObject["class"]!!.jsonPrimitive.content)

        val inlineRow = nodes.first { it["attributes"]?.jsonObject?.get("data-tk-id")?.jsonPrimitive?.content == "inline-row" }
        assertFalse("tk-card" in inlineRow["attributes"]!!.jsonObject["class"]!!.jsonPrimitive.content)

        val explicitBg = nodes.first { it["attributes"]?.jsonObject?.get("data-tk-id")?.jsonPrimitive?.content == "explicit-bg-card" }
        assertFalse("tk-card" in explicitBg["attributes"]!!.jsonObject["class"]!!.jsonPrimitive.content)

        val untaggedContainer = nodes.first {
            val attrs = it["attributes"]?.jsonObject
            attrs?.get("class")?.jsonPrimitive?.content?.contains("tk-container") == true &&
                attrs["data-tk-id"] == null
        }
        assertFalse("tk-card" in untaggedContainer["attributes"]!!.jsonObject["class"]!!.jsonPrimitive.content)

        val icon = nodes.first { it["attributes"]?.jsonObject?.get("class")?.jsonPrimitive?.content?.contains("tk-icon") == true }
        val iconAttrs = icon["attributes"]!!.jsonObject
        val iconClass = iconAttrs["class"]!!.jsonPrimitive.content
        assertFalse("tk-blocked" in iconClass)
        assertNull(iconAttrs["rr_width"])
        assertNull(iconAttrs["rr_height"])
        assertTrue(icon["childNodes"]!!.jsonArray.isEmpty())
    }

    @Test
    fun `emits sanitized data-tk-icon and tk-has-icon, hides fallback dot in css, and includes icon in snapshotHash`() {
        val encoder = RrwebEncoder(ids = ElementIds.Automatic)
        val snap = WireframeSnapshot(
            timestampMs = 5_000L,
            viewportWidth = 400,
            viewportHeight = 800,
            roots = listOf(
                WireframeNode(id = 1, role = WireframeRole.ICON, rect = WireframeRect(16f, 16f, 24f, 24f), icon = "chevron-right"),
                WireframeNode(id = 2, role = WireframeRole.BUTTON, rect = WireframeRect(340f, 16f, 40f, 40f), identifier = "profile-button", icon = "profile"),
                WireframeNode(id = 3, role = WireframeRole.ICON, rect = WireframeRect(60f, 16f, 24f, 24f), icon = "Bad Icon!@secret"),
                WireframeNode(id = 4, role = WireframeRole.IMAGE, rect = WireframeRect(16f, 100f, 100f, 100f), icon = "camera"),
                WireframeNode(id = 5, role = WireframeRole.ICON, rect = WireframeRect(100f, 16f, 24f, 24f), icon = "a".repeat(33)),
            ),
        )

        val full = encoder.encodeSnapshot(snap).last()
        val nodes = mutableListOf<JsonObject>()
        collectNodes(full["data"]!!.jsonObject["node"]!!.jsonObject, nodes)

        val css = nodes.first { it["isStyle"]?.jsonPrimitive?.content == "true" }["textContent"]!!.jsonPrimitive.content
        assertTrue(".tk-icon.tk-has-icon::before{display:none;}" in css)

        val icons = nodes.filter { it["attributes"]?.jsonObject?.get("class")?.jsonPrimitive?.content?.contains("tk-icon") == true }
        val validIconAttrs = icons[0]["attributes"]!!.jsonObject
        assertEquals("chevron-right", validIconAttrs["data-tk-icon"]!!.jsonPrimitive.content)
        assertTrue("tk-has-icon" in validIconAttrs["class"]!!.jsonPrimitive.content)

        val badIconAttrs = icons[1]["attributes"]!!.jsonObject
        assertNull(badIconAttrs["data-tk-icon"])
        assertFalse("tk-has-icon" in badIconAttrs["class"]!!.jsonPrimitive.content)

        val tooLongIconAttrs = icons[2]["attributes"]!!.jsonObject
        assertNull(tooLongIconAttrs["data-tk-icon"])

        val profileBtn = nodes.first { it["attributes"]?.jsonObject?.get("data-tk-id")?.jsonPrimitive?.content == "profile-button" }
        assertEquals("profile", profileBtn["attributes"]!!.jsonObject["data-tk-icon"]!!.jsonPrimitive.content)
        assertTrue("tk-has-icon" in profileBtn["attributes"]!!.jsonObject["class"]!!.jsonPrimitive.content)

        val blockedImg = nodes.first { it["attributes"]?.jsonObject?.get("class")?.jsonPrimitive?.content?.contains("tk-image") == true }
        assertNull(blockedImg["attributes"]!!.jsonObject["data-tk-icon"])

        // snapshotHash includes sanitized icon and ignores invalid icons
        val base = WireframeSnapshot(
            timestampMs = 1_000L,
            viewportWidth = 400,
            viewportHeight = 800,
            roots = listOf(WireframeNode(id = 1, role = WireframeRole.ICON, rect = WireframeRect(0f, 0f, 24f, 24f), icon = "back")),
        )
        val changed = base.copy(roots = listOf(base.roots[0].copy(icon = "close")))
        assertNotEquals(RrwebEncoder.snapshotHash(base), RrwebEncoder.snapshotHash(changed))

        val invalidA = base.copy(roots = listOf(base.roots[0].copy(icon = "INVALID")))
        val invalidB = base.copy(roots = listOf(base.roots[0].copy(icon = null)))
        assertEquals(RrwebEncoder.snapshotHash(invalidA), RrwebEncoder.snapshotHash(invalidB))
    }

    @Test
    fun `an occluding container keeps its opaque background inline and a higher z-index than earlier siblings`() {
        val encoder = RrwebEncoder(ids = ElementIds.Automatic)
        val snap = WireframeSnapshot(
            timestampMs = 1L,
            viewportWidth = 400,
            viewportHeight = 800,
            roots = listOf(
                WireframeNode(
                    id = 1,
                    role = WireframeRole.CONTAINER,
                    rect = WireframeRect(0f, 0f, 400f, 800f),
                    children = listOf(
                        WireframeNode(id = 2, role = WireframeRole.TEXT, rect = WireframeRect(0f, 0f, 100f, 20f), zIndex = 0, identifier = "page-title"),
                        WireframeNode(
                            id = 3,
                            role = WireframeRole.CONTAINER,
                            rect = WireframeRect(0f, 0f, 400f, 800f),
                            zIndex = 1,
                            style = WireframeStyle(backgroundColor = "#2e063d"),
                        ),
                    ),
                ),
            ),
        )
        val full = encoder.encodeSnapshot(snap)[1].toString()
        val shield = Regex("position:fixed;left:0px;top:0px;width:400px;height:800px;z-index:1;[^\"]*").find(full)!!.value
        assertTrue(shield, shield.contains("background:#2e063d;"))
    }

    private fun idsOf(encoder: RrwebEncoder, vararg identifiers: String?): List<String?> {
        val nodes = identifiers.mapIndexed { i, id ->
            WireframeNode(id = i + 1, role = WireframeRole.BUTTON, rect = WireframeRect(0f, i * 50f, 100f, 40f), identifier = id)
        }
        val snap = WireframeSnapshot(1L, 400, 800, null, nodes)
        val full = encoder.encodeSnapshot(snap).last()
        val out = mutableListOf<JsonObject>()
        collectNodes(full["data"]!!.jsonObject["node"]!!.jsonObject, out)
        return out.filter { it["attributes"]?.jsonObject?.get("class")?.toString()?.contains("tk-button") == true }
            .map { it["attributes"]!!.jsonObject["data-tk-id"]?.jsonPrimitive?.content }
    }

    @Test
    fun `the default policy sends no identifier, whatever it looks like`() {
        val ids = idsOf(RrwebEncoder(), "monitor-camera-Soak camera", "camera-row-Anna", "nav-monitor", null)
        assertEquals(listOf("[masked]", "[masked]", "[masked]", null), ids)
    }

    @Test
    fun `names, uuids, emails and digits in an identifier never reach the recording under a strict policy`() {
        val strict = ElementIds(setOf("nav-monitor"), listOf("monitor-camera-*", "alert-camera-*", "alert-sound-*"))
        val encoder = RrwebEncoder(ids = strict)
        val out = idsOf(
            encoder,
            "nav-monitor",
            "monitor-camera-Soak camera",
            "alert-camera-14362eaf-3e0b-4a05-a232-7816c72a4682",
            "alert-sound-14362eaf-3e0b-4a05-a232-7816c72a4682-cry",
            "camera-row-Soak camera",
            "swipe-camera-row-Soak camera",
            "stacked-tile-Anna",
            "user-a@example.com",
            "member-1234567",
        )
        assertEquals(
            listOf("nav-monitor", "monitor-camera-*", "alert-camera-*", "alert-sound-*", "[masked]", "[masked]", "[masked]", "[masked]", "[masked]"),
            out,
        )
    }

    @Test
    fun `the automatic policy masks tags with spaces, uuids, emails and digit runs but sends constants`() {
        val out = idsOf(
            RrwebEncoder(ids = ElementIds.Automatic),
            "nav-monitor", "camera-row-Soak camera", "alert-14362eaf-3e0b-4a05-a232-7816c72a4682", "a@b.co", "id-123456",
        )
        assertEquals(listOf("nav-monitor", "[masked]", "[masked]", "[masked]", "[masked]"), out)
    }

    @Test
    fun `a masked identifier has no title tooltip and an identifier is not in the snapshot hash`() {
        val encoder = RrwebEncoder()
        val snap = WireframeSnapshot(1L, 400, 800, null, listOf(WireframeNode(1, WireframeRole.BUTTON, WireframeRect(0f, 0f, 100f, 40f), identifier = "camera-row-Anna")))
        assertTrue("Anna" !in encoder.encodeSnapshot(snap).toString())
        assertTrue("\"title\"" !in encoder.encodeSnapshot(snap).toString())
        val other = snap.copy(roots = listOf(snap.roots[0].copy(identifier = "camera-row-Bob")))
        assertEquals(RrwebEncoder.snapshotHash(snap), RrwebEncoder.snapshotHash(other))
        val ids = ElementIds(emptySet(), listOf("camera-row-*"))
        assertEquals(RrwebEncoder.snapshotHash(snap, ids = ids), RrwebEncoder.snapshotHash(other, ids = ids))
    }
}
