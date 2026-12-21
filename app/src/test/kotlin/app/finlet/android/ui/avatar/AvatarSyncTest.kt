package app.finlet.android.ui.avatar

import app.finlet.android.FakeJellyfinApi
import app.finlet.android.FakeSecureStore
import app.finlet.core.avatar.AvatarArt
import app.finlet.core.avatar.AvatarCatalog
import app.finlet.core.avatar.AvatarCollectionArt
import app.finlet.core.avatar.AvatarSelection
import app.finlet.core.jellyfin.JellyfinUser
import app.finlet.core.persistence.PersistenceStore
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AvatarSyncTest {
    private val catalog: AvatarCatalog by lazy {
        val candidates = listOf(
            File("src/main/assets/avatars.json"),
            File("app/src/main/assets/avatars.json"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error("avatars.json not found from ${File(".").absolutePath}")
        AvatarCatalog.decode(file.readText())
    }

    private fun tempPersistence(): PersistenceStore =
        PersistenceStore(Files.createTempDirectory("finlet-avatar-test").toFile())

    private fun user(id: String, name: String, hasPassword: Boolean = false, admin: Boolean = false) =
        JellyfinUser(
            id = id,
            name = name,
            hasPassword = hasPassword,
            policy = JellyfinUser.Policy(isAdministrator = admin),
        )

    @Test
    fun `every image icon in bundled manifest has a static drawable mapping`() {
        val imageIcons = catalog.collections
            .filter { it.art == AvatarCollectionArt.IMAGE }
            .flatMap { it.icons }
        assertTrue("expected bundled image icons", imageIcons.isNotEmpty())
        for (icon in imageIcons) {
            assertTrue("missing drawable for ${icon.id}", AvatarAssets.isAvailable(icon.id))
            assertNotNull("drawableFor null for ${icon.id}", AvatarAssets.drawableFor(icon.id))
        }
        assertFalse(AvatarAssets.isAvailable("future.unknown"))
    }

    private val parent = user("parent-1", "Parent", hasPassword = true)
    private val kid = user("kid-1", "Kid")
    private fun signedInApi() = FakeJellyfinApi().apply {
        userId = parent.id
        accessToken = "parent-tok"
    }
    private fun repo(
        api: FakeJellyfinApi,
        tokens: FakeSecureStore = FakeSecureStore(),
        persistence: PersistenceStore = tempPersistence(),
    ) = AvatarRepository(api, persistence, { catalog }, AvatarAssets::isAvailable, tokens::token)
    private val fox get() = catalog.icon("storybook.fox")!!
    private val panda get() = catalog.icon("animals.panda")!!

    @Test
    fun `resolveAvatarCredentials names the active token, a stored one, an admin's, or nothing`() {
        val tokens = FakeSecureStore().apply { setToken("kid-tok", "srv-1", "kid-1") }
        val admin = user("admin-1", "Admin", hasPassword = true, admin = true)
        fun resolve(target: String, active: JellyfinUser?, token: String? = "active-tok") =
            resolveAvatarCredentials(target, active, token, "srv-1", tokens::token)

        assertEquals(AvatarCredentials("parent-1", "active-tok"), resolve("parent-1", parent))
        assertNull(resolve("parent-1", parent, token = null))
        assertEquals(AvatarCredentials("kid-1", "kid-tok"), resolve("kid-1", parent))
        // A kid's token is never aimed at anyone else's bag.
        assertNull(resolve("kid-2", parent))
        assertNull(resolve("parent-1", kid))
        assertEquals(AvatarCredentials("kid-2", "active-tok"), resolve("kid-2", admin))
        assertNull(resolve("kid-2", admin, token = null))
    }

    @Test
    fun `pickIcon updates local persistence and mirrors avatarId and avatarEmoji in one call`() = runTest {
        val api = signedInApi()
        val persistence = tempPersistence()
        val repo = repo(api, persistence = persistence)

        repo.pickIcon(fox, userId = parent.id, activeProfile = parent, activeServerId = "srv-1", scope = this)
        advanceUntilIdle()

        assertEquals(AvatarSelection("storybook.fox", "🦊"), repo.selectionFor(parent.id))
        assertEquals(AvatarArt.Image("storybook.fox", "Fox"), repo.artFor(parent.id))
        assertEquals(
            listOf(
                FakeJellyfinApi.CustomPrefsWrite(
                    mapOf("avatarId" to "storybook.fox", "avatarEmoji" to "🦊"), parent.id, "parent-tok",
                ),
            ),
            api.setCustomPrefsCalls,
        )
        // Fresh instance reads the same pick back from disk.
        assertEquals(AvatarSelection("storybook.fox", "🦊"), repo(api, persistence = persistence).selectionFor(parent.id))
    }

    @Test
    fun `a pick for a kid goes out with the kid's own token, whoever is in by then`() = runTest {
        val api = signedInApi()
        val repo = repo(api, FakeSecureStore().apply { setToken("kid-tok", "srv-1", "kid-1") })
        repo.pickIcon(panda, kid.id, parent, "srv-1", this)
        // Switched away before anything else ran.
        api.userId = "other"
        api.accessToken = "other-tok"
        advanceUntilIdle()
        val write = api.setCustomPrefsCalls.single()
        assertEquals("kid-1" to "kid-tok", write.userId to write.token)
    }

    @Test
    fun `applyServerAvatar ignores blank emoji and respects staleness rule`() {
        val repo = repo(signedInApi())
        repo.applyServerAvatar(mapOf("avatarId" to "storybook.fox", "avatarEmoji" to "🦊"), "u1")
        assertEquals(AvatarSelection("storybook.fox", "🦊"), repo.selectionFor("u1"))

        // Missing or blank avatarEmoji does not clobber local pick.
        repo.applyServerAvatar(mapOf("avatarId" to "storybook.owl", "avatarEmoji" to ""), "u1")
        assertEquals(AvatarSelection("storybook.fox", "🦊"), repo.selectionFor("u1"))

        // Older device changed avatarEmoji to 🐼 while leaving stale avatarId behind.
        repo.applyServerAvatar(mapOf("avatarId" to "storybook.fox", "avatarEmoji" to "🐼"), "u1")
        assertEquals(AvatarSelection("animals.panda", "🐼"), repo.selectionFor("u1"))
    }

    @Test
    fun `syncAllFromServer pulls active and stored-token profiles and skips offline`() = runTest {
        val api = signedInApi().apply {
            customPrefs["avatarId"] = "storybook.fox"
            customPrefs["avatarEmoji"] = "🦊"
            customPrefsByUser["kid-1"] = mutableMapOf("avatarId" to "december.yeti", "avatarEmoji" to "🐻‍❄️")
        }
        val repo = repo(api, FakeSecureStore().apply { setToken("kid-tok", "srv-1", "kid-1") })
        val kid2 = user("kid-2", "Kid 2")

        repo.syncAllFromServer(parent, listOf(parent, kid, kid2), "srv-1", offline = true)
        assertTrue(api.customPrefsReadCalls.isEmpty())

        repo.syncAllFromServer(parent, listOf(parent, kid, kid2), "srv-1", offline = false)
        assertEquals(setOf("parent-1" to "parent-tok", "kid-1" to "kid-tok"), api.customPrefsReadCalls.toSet())
        assertEquals(AvatarSelection("storybook.fox", "🦊"), repo.selectionFor(parent.id))
        assertEquals(AvatarSelection("december.yeti", "🐻‍❄️"), repo.selectionFor(kid.id))
        assertNull(repo.selectionFor(kid2.id))
    }

    @Test
    fun `an answer asked for before a pick does not undo it`() = runTest {
        val api = signedInApi().apply { customPrefs["avatarEmoji"] = "🐯" }
        val repo = repo(api)
        val gate = CompletableDeferred<Unit>().also { api.customPrefsGate = it }
        val sync = launch { repo.syncAllFromServer(parent, listOf(parent), "srv-1", offline = false) }
        advanceUntilIdle()
        api.customPrefsGate = null
        repo.pickIcon(fox, parent.id, parent, "srv-1", this)
        advanceUntilIdle() // the pick is on the server; the old answer is still out
        gate.complete(Unit)
        sync.join()
        assertEquals(AvatarSelection("storybook.fox", "🦊"), repo.selectionFor(parent.id))
    }

    @Test
    fun `a pick the server never took is sent again, not overwritten`() = runTest {
        val api = signedInApi().apply { customPrefs["avatarEmoji"] = "🐯" }
        val persistence = tempPersistence()
        var unsent = 0
        api.customPrefFailure = java.io.IOException("offline")
        repo(api, persistence = persistence).pickIcon(fox, parent.id, parent, "srv-1", this) { unsent++ }
        advanceUntilIdle()
        assertEquals(1, unsent)
        assertEquals("🐯", api.customPrefs["avatarEmoji"])

        // The next run of the app, with the server back.
        api.customPrefFailure = null
        val later = repo(api, persistence = persistence)
        later.syncAllFromServer(parent, listOf(parent), "srv-1", offline = false)
        assertEquals("🦊", api.customPrefs["avatarEmoji"])
        assertEquals("storybook.fox", api.customPrefs["avatarId"])
        assertEquals(AvatarSelection("storybook.fox", "🦊"), later.selectionFor(parent.id))

        // Taken: another device's pick comes down again.
        api.customPrefs["avatarEmoji"] = "🐼"
        later.syncAllFromServer(parent, listOf(parent), "srv-1", offline = false)
        assertEquals("🐼", later.selectionFor(parent.id)?.emoji)
    }

    @Test
    fun `a pick nobody here may send says so and stays`() = runTest {
        val api = signedInApi()
        val repo = repo(api)
        var unsent = 0
        repo.pickIcon(panda, "kid-2", parent, "srv-1", this) { unsent++ }
        advanceUntilIdle()
        assertEquals(1, unsent)
        assertTrue(api.setCustomPrefsCalls.isEmpty())
        assertEquals("🐼", repo.selectionFor("kid-2")?.emoji)
    }

    @Test
    fun `AvatarPickerRows chunks rows, formats titles, and resolves tile art`() {
        val storybook = catalog.collections.first { it.id == "storybook" }
        val rows = AvatarPickerRows.rows(storybook.icons)
        assertEquals(3, rows.size) // 12 icons / 4 per row
        assertEquals(12, rows.flatten().size)

        val alex = user("u-alex", "Alex")
        val mia = user("u-mia", "Mia")
        assertEquals("Choose your picture", AvatarPickerRows.title(alex, currentProfileId = "u-alex"))
        assertEquals("Mia's picture", AvatarPickerRows.title(mia, currentProfileId = "u-alex"))

        val fox = storybook.icons.first { it.id == "storybook.fox" }
        assertEquals(AvatarArt.Image("storybook.fox", "Fox"), AvatarPickerRows.tileArt(fox, storybook.art))

        val animals = catalog.collections.first { it.id == "animals" }
        val emojiFox = animals.icons.first { it.id == "animals.fox" }
        assertEquals(AvatarArt.Emoji("🦊"), AvatarPickerRows.tileArt(emojiFox, animals.art))
    }
}
