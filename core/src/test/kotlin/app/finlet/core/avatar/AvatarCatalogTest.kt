package app.finlet.core.avatar

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ports Swift `AvatarCatalogTests` and validates the bundled `avatars.json`. */
class AvatarCatalogTest {
    private val catalog: AvatarCatalog by lazy {
        val candidates = listOf(
            File("../app/src/main/assets/avatars.json"),
            File("app/src/main/assets/avatars.json"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error("avatars.json not found from ${File(".").absolutePath}")
        AvatarCatalog.decode(file.readText())
    }
    private val noImages: (String) -> Boolean = { false }
    private val allImages: (String) -> Boolean = { true }

    @Test
    fun `bundled manifest loads and validates cleanly`() {
        assertFalse("avatars.json must not be empty", catalog.collections.isEmpty())
        assertEquals(emptyList<String>(), catalog.validationErrors())
    }

    @Test
    fun `every legacy picker emoji maps to a catalog icon`() {
        val legacy = listOf(
            "🦊", "🐙", "🦉", "🐸", "🐼", "🦁", "🐰", "🐢",
            "🐶", "🐱", "🦄", "🐉", "🦖", "🐳", "🦋", "🐞",
            "🐝", "🦕", "🚀", "🤖", "👾", "⭐️", "🌈", "🍉",
            "⚽️", "🎸", "🧁", "🛸", "🦩", "🐧",
        )
        for (emoji in legacy) {
            assertNotNull("no icon for legacy $emoji", catalog.emojiIcon(emoji))
        }
    }

    @Test
    fun `validation catches bad ids, missing fields, and incomplete image metadata`() {
        val bad = AvatarCatalog(
            collections = listOf(
                AvatarCollection(
                    id = "pets",
                    name = "Pets",
                    art = AvatarCollectionArt.EMOJI,
                    icons = listOf(
                        AvatarIcon(id = "pets.Dog", name = "Dog", emoji = "🐶"),
                        AvatarIcon(id = "other.cat", name = "Cat", emoji = "🐱"),
                        AvatarIcon(id = "pets.fish", name = "", emoji = ""),
                    ),
                ),
                AvatarCollection(
                    id = "art",
                    name = "Art",
                    art = AvatarCollectionArt.IMAGE,
                    icons = listOf(
                        AvatarIcon(id = "art.owl", name = "Owl", emoji = "🦉"),
                    ),
                ),
            ),
        )
        val errors = bad.validationErrors()
        assertTrue(errors.contains("bad icon id pets.Dog in pets"))
        assertTrue(errors.contains("bad icon id other.cat in pets"))
        assertTrue(errors.contains("pets.fish: no name"))
        assertTrue(errors.contains("pets.fish: no emoji"))
        assertTrue(errors.contains("art: image collection without style"))
        assertTrue(errors.contains("art.owl: image icon without subject"))
    }

    @Test
    fun `legacy emoji only maps onto catalog`() {
        assertEquals(
            AvatarSelection(iconId = "animals.fox", emoji = "🦊"),
            catalog.resolve(iconId = null, emoji = "🦊"),
        )
    }

    @Test
    fun `emoji outside catalog still resolves with null iconId`() {
        assertEquals(
            AvatarSelection(iconId = null, emoji = "🐯"),
            catalog.resolve(iconId = null, emoji = "🐯"),
        )
    }

    @Test
    fun `matching iconId wins`() {
        assertEquals(
            AvatarSelection(iconId = "storybook.fox", emoji = "🦊"),
            catalog.resolve(iconId = "storybook.fox", emoji = "🦊"),
        )
    }

    @Test
    fun `stale iconId loses to emoji changed by older app`() {
        assertEquals(
            AvatarSelection(iconId = "animals.panda", emoji = "🐼"),
            catalog.resolve(iconId = "storybook.fox", emoji = "🐼"),
        )
    }

    @Test
    fun `unknown future iconId is kept and renders emoji fallback`() {
        val selection = catalog.resolve(iconId = "future.robot", emoji = "🤖")
        assertEquals(AvatarSelection(iconId = "future.robot", emoji = "🤖"), selection)
        assertEquals(AvatarArt.Emoji("🤖"), catalog.art(selection!!, allImages))
    }

    @Test
    fun `no emoji means no pick`() {
        assertNull(catalog.resolve(iconId = "animals.fox", emoji = null))
        assertNull(catalog.resolve(iconId = "animals.fox", emoji = ""))
    }

    @Test
    fun `variation selector does not matter`() {
        assertEquals("space.star", catalog.emojiIcon("⭐")?.id)
        assertEquals("space.star", catalog.emojiIcon("⭐️")?.id)
    }

    @Test
    fun `image icon draws image only when bundled`() {
        val pick = AvatarSelection(iconId = "storybook.fox", emoji = "🦊")
        assertEquals(AvatarArt.Emoji("🦊"), catalog.art(pick, noImages))
        assertEquals(
            AvatarArt.Image(assetName = "storybook.fox", name = "Fox"),
            catalog.art(pick, allImages),
        )
    }

    @Test
    fun `emoji icon never draws image`() {
        val pick = AvatarSelection(iconId = "animals.fox", emoji = "🦊")
        assertEquals(AvatarArt.Emoji("🦊"), catalog.art(pick, allImages))
    }

    @Test
    fun `picker hides image icons without art`() {
        val ids = catalog.pickerCollections(noImages).map { it.id }
        assertFalse("storybook must be hidden without bundled art", "storybook" in ids)
        assertEquals(listOf("animals", "fantasy", "space", "fun"), ids.take(4))

        val withFox = catalog.pickerCollections { it == "storybook.fox" }
        assertEquals(
            listOf("storybook.fox"),
            withFox.firstOrNull { it.id == "storybook" }?.icons?.map { it.id },
        )
    }

    @Test
    fun `picker skips hidden icons but they still resolve`() {
        val c = AvatarCatalog(
            collections = listOf(
                AvatarCollection(
                    id = "pets",
                    name = "Pets",
                    art = AvatarCollectionArt.EMOJI,
                    icons = listOf(
                        AvatarIcon(id = "pets.cat", name = "Cat", emoji = "🐱", hidden = true),
                        AvatarIcon(id = "pets.dog", name = "Dog", emoji = "🐶"),
                    ),
                ),
            ),
        )
        assertEquals(listOf("pets.dog"), c.pickerCollections(noImages).first().icons.map { it.id })
        assertEquals("pets.cat", c.resolve(iconId = "pets.cat", emoji = "🐱")?.iconId)
    }

    @Test
    fun `picker skips hidden collections but they still resolve`() {
        val c = AvatarCatalog(
            collections = listOf(
                AvatarCollection(
                    id = "old",
                    name = "Old",
                    art = AvatarCollectionArt.EMOJI,
                    hidden = true,
                    icons = listOf(AvatarIcon(id = "old.cat", name = "Cat", emoji = "🐱")),
                ),
            ),
        )
        assertEquals(0, c.pickerCollections(noImages).size)
        assertEquals("old.cat", c.resolve(iconId = "old.cat", emoji = "🐱")?.iconId)
    }
}
