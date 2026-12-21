package com.example.bandoora

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationPermissionPolicyTest {
    @Test fun firstHomePromptIsOnceForGuestAndUserOnly() {
        assertTrue(NotificationPermissionPolicy.shouldRequestOnFirstHome(null, false, false, false))
        assertTrue(NotificationPermissionPolicy.shouldRequestOnFirstHome("USER", false, false, false))
        assertFalse(NotificationPermissionPolicy.shouldRequestOnFirstHome("ADMIN", false, false, false))
        assertFalse(NotificationPermissionPolicy.shouldRequestOnFirstHome("ADMIN", true, false, false))
        assertFalse(NotificationPermissionPolicy.shouldRequestOnFirstHome("USER", false, true, false))
        assertFalse(NotificationPermissionPolicy.shouldRequestOnFirstHome("USER", false, false, true))
    }

    @Test fun accountOptInUsesSystemSettingsWhenAnotherRequestIsUnavailable() {
        assertEquals(
            NotificationPermissionPolicy.AccountAction.REQUEST_PERMISSION,
            NotificationPermissionPolicy.accountAction(false, false, false)
        )
        assertEquals(
            NotificationPermissionPolicy.AccountAction.REQUEST_PERMISSION,
            NotificationPermissionPolicy.accountAction(false, true, true)
        )
        assertEquals(
            NotificationPermissionPolicy.AccountAction.OPEN_APP_SETTINGS,
            NotificationPermissionPolicy.accountAction(false, true, false)
        )
        assertEquals(
            NotificationPermissionPolicy.AccountAction.NO_ACTION,
            NotificationPermissionPolicy.accountAction(true, true, false)
        )
    }
}
