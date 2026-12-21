package app.finlet.core.prefs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LanguageCodesTest {

    @Test
    fun `alpha2 codes normalize to alpha3`() {
        assertEquals("eng", LanguageCodes.alpha3("en"))
        assertEquals("deu", LanguageCodes.alpha3("de"))
        assertEquals("fra", LanguageCodes.alpha3("fr"))
        assertEquals("jpn", LanguageCodes.alpha3("ja"))
    }

    @Test
    fun `bcp47 tags reduce to their base language`() {
        assertEquals("eng", LanguageCodes.alpha3("en-US"))
        assertEquals("por", LanguageCodes.alpha3("pt-BR"))
        assertEquals("eng", LanguageCodes.alpha3("en_GB"))
    }

    @Test
    fun `alpha3 codes pass through lowercased`() {
        assertEquals("eng", LanguageCodes.alpha3("eng"))
        assertEquals("eng", LanguageCodes.alpha3("ENG"))
        assertEquals("spa", LanguageCodes.alpha3("spa"))
    }

    @Test
    fun `case and mixed separators are irrelevant`() {
        assertEquals("eng", LanguageCodes.alpha3("EN_us"))
        assertEquals("deu", LanguageCodes.alpha3("De-DE"))
    }

    @Test
    fun `bibliographic codes normalize to terminological form`() {
        // The full standard set of ISO 639-2 B/T pairs.
        val pairs = mapOf(
            "alb" to "sqi", "arm" to "hye", "baq" to "eus", "bur" to "mya", "chi" to "zho",
            "cze" to "ces", "dut" to "nld", "fre" to "fra", "geo" to "kat", "ger" to "deu",
            "gre" to "ell", "ice" to "isl", "mac" to "mkd", "mao" to "mri", "may" to "msa",
            "per" to "fas", "rum" to "ron", "slo" to "slk", "tib" to "bod", "wel" to "cym",
        )
        assertEquals(20, pairs.size)
        for ((bibliographic, terminological) in pairs) {
            assertEquals(terminological, LanguageCodes.alpha3(bibliographic))
        }
    }

    @Test
    fun `bibliographic media tag matches alpha2 preference`() {
        // A file tagged "ger" must compare equal to a preference stored "de".
        assertEquals(LanguageCodes.alpha3("de"), LanguageCodes.alpha3("ger"))
        assertEquals(LanguageCodes.alpha3("zh"), LanguageCodes.alpha3("chi"))
        assertEquals(LanguageCodes.alpha3("fr-CA"), LanguageCodes.alpha3("fre"))
    }

    @Test
    fun `empty and null input resolve to null`() {
        assertNull(LanguageCodes.alpha3(null))
        assertNull(LanguageCodes.alpha3(""))
    }

    @Test
    fun `unknown codes pass through rather than dropping to null`() {
        // Two tracks with the same unknown tag still match each other.
        assertEquals("qqq", LanguageCodes.alpha3("qqq"))
        assertEquals("zz", LanguageCodes.alpha3("zz"))
    }
}
