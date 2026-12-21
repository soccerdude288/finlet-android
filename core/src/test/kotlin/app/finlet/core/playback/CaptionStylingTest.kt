package app.finlet.core.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ported from `MovieTimeTests/AccessibilityDesignTests.swift` caption-size
 * assertions (percentages + only non-default sizes override).
 */
class CaptionStylingTest {
    @Test fun captionSizePercentages() {
        assertEquals(80.0, CaptionSize.SMALL.fontSizePercentage, 0.0)
        assertEquals(100.0, CaptionSize.MEDIUM.fontSizePercentage, 0.0)
        assertEquals(160.0, CaptionSize.LARGE.fontSizePercentage, 0.0)
    }

    @Test fun rulesOnlyOverrideNonDefaultSizes() {
        assertNull(CaptionStyling.fractionalScale(CaptionSize.MEDIUM))
        assertFalse(CaptionStyling.overridesDefault(CaptionSize.MEDIUM))
        assertEquals(0.8f, CaptionStyling.fractionalScale(CaptionSize.SMALL)!!)
        assertEquals(1.6f, CaptionStyling.fractionalScale(CaptionSize.LARGE)!!)
        assertTrue(CaptionStyling.overridesDefault(CaptionSize.SMALL))
        assertTrue(CaptionStyling.overridesDefault(CaptionSize.LARGE))
    }
}
