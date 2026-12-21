package app.finlet.core.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeepLinkTest {

    @Test fun parsesItem() {
        assertEquals(DeepLink.Item("m1"), DeepLink.parse("finlet://item/m1"))
    }

    @Test fun parsesPlay() {
        assertEquals(DeepLink.Play("ep-9"), DeepLink.parse("finlet://play/ep-9"))
    }

    @Test fun parsesContinue() {
        assertEquals(DeepLink.Continue, DeepLink.parse("finlet://continue"))
    }

    @Test fun rejectsWrongScheme() {
        assertNull(DeepLink.parse("https://example.com/item/m1"))
        assertNull(DeepLink.parse("http://finlet/item/m1"))
    }

    @Test fun rejectsUnknownHost() {
        assertNull(DeepLink.parse("finlet://topshelf/m1"))
        assertNull(DeepLink.parse("finlet://search/m1"))
    }

    @Test fun rejectsItemOrPlayWithoutId() {
        assertNull(DeepLink.parse("finlet://item"))
        assertNull(DeepLink.parse("finlet://item/"))
        assertNull(DeepLink.parse("finlet://play"))
        assertNull(DeepLink.parse("finlet://play/"))
    }

    @Test fun rejectsNullAndBlank() {
        assertNull(DeepLink.parse(null))
        assertNull(DeepLink.parse(""))
        assertNull(DeepLink.parse("   "))
    }

    @Test fun roundTripsToUri() {
        assertEquals("finlet://item/m1", DeepLink.Item("m1").toUri())
        assertEquals("finlet://play/m1", DeepLink.Play("m1").toUri())
        assertEquals("finlet://continue", DeepLink.Continue.toUri())
        assertEquals(DeepLink.Item("m1"), DeepLink.parse(DeepLink.Item("m1").toUri()))
        assertTrue(DeepLink.parse(DeepLink.Continue.toUri()) is DeepLink.Continue)
    }
}
