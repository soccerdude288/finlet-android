package app.finlet.core.playback

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrickplayFetchGateTest {
    @Test fun fetchesBeginOnlyAfterFirstFrame() {
        assertFalse(TrickplayFetchGate.mayFetch(firstFrameSeen = false))
        assertTrue(TrickplayFetchGate.mayFetch(firstFrameSeen = true))
    }
}
