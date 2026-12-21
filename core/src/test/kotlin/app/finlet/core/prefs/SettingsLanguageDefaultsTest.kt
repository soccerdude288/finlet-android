package app.finlet.core.prefs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SettingsLanguageDefaultsTest {

    @Test
    fun unknownCodeNormalizesToLastUsed() {
        assertNull(SettingsLanguageDefaults.normalized("xyz", keepingOff = false))
        assertNull(SettingsLanguageDefaults.normalized("tlh", keepingOff = true))
        assertEquals("eng", SettingsLanguageDefaults.normalized("en", keepingOff = false))
        assertEquals(
            TrackPreferences.SUBTITLES_OFF,
            SettingsLanguageDefaults.normalized("off", keepingOff = true),
        )
        assertNull(SettingsLanguageDefaults.normalized("off", keepingOff = false))
    }
}
