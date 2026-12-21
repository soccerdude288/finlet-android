package app.finlet.android.ui

import app.finlet.core.jellyfin.JellyfinUser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileAndGateLogicTest {

    private val grownUp = JellyfinUser(id = "u-parent", name = "Alex", hasPassword = true)
    private val kid = JellyfinUser(id = "u-kid", name = "Mia", hasPassword = false)
    private val lockedKid = JellyfinUser(id = "u-locked-kid", name = "Leo", hasPassword = false)

    @Test
    fun `lock badge shows for grown-ups and opt-in locked kids, never for active profile`() {
        val lockedIds = setOf(lockedKid.id)

        assertTrue(ProfilePickerLogic.isLockedBadgeShown(grownUp, lockedIds, currentProfileId = kid.id))
        assertTrue(ProfilePickerLogic.isLockedBadgeShown(lockedKid, lockedIds, currentProfileId = kid.id))
        assertFalse(ProfilePickerLogic.isLockedBadgeShown(kid, lockedIds, currentProfileId = null))

        // Re-entering the profile you are already in asks nothing: no lock badge.
        assertFalse(ProfilePickerLogic.isLockedBadgeShown(grownUp, lockedIds, currentProfileId = grownUp.id))
        assertFalse(ProfilePickerLogic.isLockedBadgeShown(lockedKid, lockedIds, currentProfileId = lockedKid.id))
    }

    @Test
    fun `profile tile accessibility labels distinguish watching now, locked, and open`() {
        assertEquals("Alex, watching now", ProfilePickerLogic.tileAccessibilityLabel("Alex", locked = false, isActive = true))
        assertEquals("Alex, watching now", ProfilePickerLogic.tileAccessibilityLabel("Alex", locked = true, isActive = true))
        assertEquals("Alex, locked", ProfilePickerLogic.tileAccessibilityLabel("Alex", locked = true, isActive = false))
        assertEquals("Mia", ProfilePickerLogic.tileAccessibilityLabel("Mia", locked = false, isActive = false))
    }

    @Test
    fun `displayedAuthError hides behind overlays and replaces raw error when offline`() {
        assertNull(ProfilePickerLogic.displayedAuthError("Wrong password", offline = false, overlayUp = true))
        assertNull(ProfilePickerLogic.displayedAuthError(null, offline = true, overlayUp = false))
        assertNull(ProfilePickerLogic.displayedAuthError("   ", offline = true, overlayUp = false))
        assertEquals(
            "Couldn't reach the server. Check the address and try again.",
            ProfilePickerLogic.displayedAuthError("Wrong password", offline = true, overlayUp = false),
        )
        assertEquals(
            "Wrong password",
            ProfilePickerLogic.displayedAuthError("Wrong password", offline = false, overlayUp = false),
        )
    }

    @Test
    fun `empty users copy distinguishes offline from hidden accounts`() {
        assertEquals("Can't reach the server", ProfilePickerLogic.emptyUsersTitle(offline = true))
        assertTrue(ProfilePickerLogic.emptyUsersHint(offline = true).contains("Change server"))
        assertEquals("No profiles to show", ProfilePickerLogic.emptyUsersTitle(offline = false))
        assertTrue(ProfilePickerLogic.emptyUsersHint(offline = false).contains("hides its accounts"))
    }

    @Test
    fun `quick connect code accessibility label spaces digits clearly`() {
        assertEquals(
            "Your Quick Connect code is 1 2 3 4 5 6",
            ProfilePickerLogic.quickConnectCodeAccessibilityLabel("123456"),
        )
    }

    @Test
    fun `lockoutText rounds up milliseconds and formats m ss`() {
        assertEquals("0:00", ParentGateLogic.lockoutText(0L))
        assertEquals("0:00", ParentGateLogic.lockoutText(-500L))
        assertEquals("0:01", ParentGateLogic.lockoutText(1L))
        assertEquals("0:06", ParentGateLogic.lockoutText(5_100L))
        assertEquals("1:00", ParentGateLogic.lockoutText(60_000L))
        assertEquals("5:00", ParentGateLogic.lockoutText(300_000L))
        assertEquals("15:00", ParentGateLogic.lockoutText(900_000L))
    }

    @Test
    fun `spokenMath and mathAccessibilityLabel replace symbols with spoken words`() {
        assertEquals("8 times 7", ParentGateLogic.spokenMath("8 × 7"))
        assertEquals("14 minus 6", ParentGateLogic.spokenMath("14 − 6"))
        assertEquals("9 plus 4", ParentGateLogic.spokenMath("9 + 4"))
        assertEquals("8 times 7 equals nothing typed yet", ParentGateLogic.mathAccessibilityLabel("8 × 7", ""))
        assertEquals("8 times 7 equals 56", ParentGateLogic.mathAccessibilityLabel("8 × 7", "56"))
    }

    @Test
    fun `PIN dots labels, progress announcements, and completeness check`() {
        assertEquals("New PIN, 0 of 4 digits", ParentGateLogic.pinSetupDotsLabel(confirming = false, count = 0))
        assertEquals("Confirm PIN, 2 of 4 digits", ParentGateLogic.pinSetupDotsLabel(confirming = true, count = 2))
        assertEquals("Parent PIN, 3 of 4 digits", ParentGateLogic.dotsAccessibilityLabel("Parent PIN", 3))

        assertNull(ParentGateLogic.progressAnnouncement("", maxLength = 4, masked = true))
        assertEquals("2 of 4 digits", ParentGateLogic.progressAnnouncement("12", maxLength = 4, masked = true))
        assertEquals("56", ParentGateLogic.progressAnnouncement("56", maxLength = 3, masked = false))

        assertTrue(ParentGateLogic.isCompletePin("1234"))
        assertFalse(ParentGateLogic.isCompletePin("123"))
        assertFalse(ParentGateLogic.isCompletePin("12a4"))
    }
}
