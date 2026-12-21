package app.finlet.android.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OnboardingFocusTest {
    @Test fun savedKeyRoundTripsAllTargets() {
        val targets = listOf(
            PickerFocusTarget.Profile("u-123"),
            PickerFocusTarget.AddAccount,
            PickerFocusTarget.QuickConnect,
        )
        for (target in targets) {
            assertEquals(target, PickerFocusTarget.fromSavedKey(target.toSavedKey()))
        }
        assertNull(PickerFocusTarget.fromSavedKey(null))
        assertNull(PickerFocusTarget.fromSavedKey("profile:"))
        assertNull(PickerFocusTarget.fromSavedKey("unknown"))
    }

    @Test fun resolveRestoresProfileTileOverCurrentProfile() {
        val resolved = PickerFocusTarget.resolve(
            saved = PickerFocusTarget.Profile("parent"),
            userIds = listOf("kid", "parent"),
            currentProfileId = "kid",
            quickConnectAvailable = true,
        )
        assertEquals(PickerFocusTarget.Profile("parent"), resolved)
    }

    @Test fun resolveRestoresAddAccountTile() {
        val resolved = PickerFocusTarget.resolve(
            saved = PickerFocusTarget.AddAccount,
            userIds = listOf("kid", "parent"),
            currentProfileId = "kid",
            quickConnectAvailable = true,
        )
        assertEquals(PickerFocusTarget.AddAccount, resolved)
    }

    @Test fun resolveRestoresQuickConnectWhenAvailable() {
        val resolved = PickerFocusTarget.resolve(
            saved = PickerFocusTarget.QuickConnect,
            userIds = listOf("kid", "parent"),
            currentProfileId = "kid",
            quickConnectAvailable = true,
        )
        assertEquals(PickerFocusTarget.QuickConnect, resolved)
    }

    @Test fun resolveFallsBackWhenQuickConnectUnavailable() {
        val resolved = PickerFocusTarget.resolve(
            saved = PickerFocusTarget.QuickConnect,
            userIds = listOf("kid", "parent"),
            currentProfileId = "parent",
            quickConnectAvailable = false,
        )
        assertEquals(PickerFocusTarget.Profile("parent"), resolved)
    }

    @Test fun resolveFallsBackWhenSavedProfileWasRemoved() {
        val resolved = PickerFocusTarget.resolve(
            saved = PickerFocusTarget.Profile("deleted"),
            userIds = listOf("kid", "parent"),
            currentProfileId = null,
            quickConnectAvailable = true,
        )
        assertEquals(PickerFocusTarget.Profile("kid"), resolved)
    }

    @Test fun resolveDefaultsToCurrentProfileThenFirstThenAddAccount() {
        assertEquals(
            PickerFocusTarget.Profile("parent"),
            PickerFocusTarget.resolve(null, listOf("kid", "parent"), "parent", true),
        )
        assertEquals(
            PickerFocusTarget.Profile("kid"),
            PickerFocusTarget.resolve(null, listOf("kid", "parent"), null, true),
        )
        assertEquals(
            PickerFocusTarget.AddAccount,
            PickerFocusTarget.resolve(null, emptyList(), null, true),
        )
    }
}
