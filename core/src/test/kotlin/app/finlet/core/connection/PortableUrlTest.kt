package app.finlet.core.connection

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Test

class PortableUrlTest {
    private val pinned = "http://192.168.1.50:8096".toHttpUrl()
    private val saved = "http://media-server.local:8096".toHttpUrl()
    private val art = "http://192.168.1.50:8096/Items/m1/Images/Primary?fillWidth=500&tag=a"

    /** `testTopShelfSnapshotCarriesTheSavedNameNotThePinnedLiteral`. */
    @Test fun carriesTheSavedNameNotThePinnedLiteral() {
        assertEquals(
            "http://media-server.local:8096/Items/m1/Images/Primary?fillWidth=500&tag=a",
            portableUrl(art, pinned, saved),
        )
    }

    @Test fun leavesEverythingElseAlone() {
        assertEquals(art, portableUrl(art, pinned, pinned))
        assertEquals(art, portableUrl(art, null, saved))
        assertEquals(art, portableUrl(art, pinned, null))
        val elsewhere = "https://images.example/x.jpg"
        assertEquals(elsewhere, portableUrl(elsewhere, pinned, saved))
        val otherPort = "http://192.168.1.50:9000/x.jpg"
        assertEquals(otherPort, portableUrl(otherPort, pinned, saved))
        assertEquals("not a url", portableUrl("not a url", pinned, saved))
    }
}
