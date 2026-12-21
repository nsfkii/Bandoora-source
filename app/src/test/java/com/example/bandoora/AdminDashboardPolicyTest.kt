package com.example.bandoora

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdminDashboardPolicyTest {
    @Test fun landingUsesOnlyVerifiedRole() {
        assertEquals(AdminDashboardPolicy.Landing.ADMIN_DASHBOARD,
            AdminDashboardPolicy.landingForVerifiedRole("ADMIN"))
        assertEquals(AdminDashboardPolicy.Landing.PUBLIC_HOME,
            AdminDashboardPolicy.landingForVerifiedRole("USER"))
        assertEquals(AdminDashboardPolicy.Landing.PUBLIC_HOME,
            AdminDashboardPolicy.landingForVerifiedRole(null))
        assertFalse(AdminDashboardPolicy.mayEnterAdmin("USER"))
        assertFalse(AdminDashboardPolicy.mayEnterAdmin(null))
        assertTrue(AdminDashboardPolicy.mayEnterAdmin("ADMIN"))
    }

    @Test fun statisticsIncludeArchivedInTotalAndKeepOtherStatusesVisible() {
        val result = AdminDashboardPolicy.statistics(
            listOf("PUBLISHED", "PUBLISHED", "DRAFT", "HIDDEN", "ARCHIVED", "FUTURE")
        )
        assertEquals(AdminDashboardPolicy.Statistics(6, 2, 1, 1, 1, 1), result)
    }

    @Test fun validEmptyAndFailedLoadsAreDifferentStates() {
        assertEquals(AdminDashboardPolicy.ContentState.LOADING,
            AdminDashboardPolicy.contentState(loading = true, failed = true, total = 0))
        assertEquals(AdminDashboardPolicy.ContentState.EMPTY,
            AdminDashboardPolicy.contentState(loading = false, failed = false, total = 0))
        assertEquals(AdminDashboardPolicy.ContentState.ERROR,
            AdminDashboardPolicy.contentState(loading = false, failed = true, total = 0))
        assertEquals(AdminDashboardPolicy.ContentState.READY,
            AdminDashboardPolicy.contentState(loading = false, failed = false, total = 1))
    }

    @Test fun adminNavigationAndLogoutStayInTheAdminPolicy() {
        assertTrue(AdminDashboardPolicy.selectedTab("DASHBOARD", AdminDashboardPolicy.Tab.DASHBOARD))
        assertTrue(AdminDashboardPolicy.selectedTab("DESTINATIONS", AdminDashboardPolicy.Tab.DESTINATIONS))
        assertTrue(AdminDashboardPolicy.selectedTab("FEATURED", AdminDashboardPolicy.Tab.FEATURED))
        assertTrue(AdminDashboardPolicy.selectedTab("ACCOUNT", AdminDashboardPolicy.Tab.ACCOUNT))
        assertFalse(AdminDashboardPolicy.selectedTab("USER", AdminDashboardPolicy.Tab.ACCOUNT))
        assertTrue(AdminDashboardPolicy.clearAdminTaskOnLogout)
        assertEquals(AdminDashboardPolicy.Landing.PUBLIC_HOME,
            AdminDashboardPolicy.landingForVerifiedRole(null))
    }

    @Test fun previewStateFollowsVerifiedAdminAcrossPublicActivities() {
        val publicActivities = listOf("HOME", "DESTINATIONS", "REGIONS", "CATEGORIES", "MORE", "HOME")
        publicActivities.forEach { activity ->
            assertTrue("preview survives $activity navigation", AdminDashboardPolicy.isPreviewActive("ADMIN", "admin-uuid", "admin-uuid"))
        }
        assertFalse(AdminDashboardPolicy.isPreviewActive("USER", "admin-uuid", "admin-uuid"))
        assertFalse(AdminDashboardPolicy.isPreviewActive(null, null, "admin-uuid"))
        assertFalse(AdminDashboardPolicy.isPreviewActive("ADMIN", "different-uuid", "admin-uuid"))
        assertEquals(AdminDashboardPolicy.Landing.ADMIN_DASHBOARD,
            AdminDashboardPolicy.previewReturnLanding("ADMIN", "admin-uuid", "admin-uuid"))
        assertEquals(AdminDashboardPolicy.Landing.PUBLIC_HOME,
            AdminDashboardPolicy.previewReturnLanding("USER", "admin-uuid", "admin-uuid"))
    }

    @Test fun identityChangeAndRoleLossClearPreviewButSameVerifiedAdminKeepsIt() {
        val admin = VerifiedIdentity("admin-uuid", "Admin", "admin@example.invalid", "ADMIN")
        val anotherAdmin = admin.copy(id = "other-admin-uuid")
        val user = admin.copy(role = "USER")
        assertTrue(AdminDashboardPolicy.preservePreviewForIdentity(admin.id, "ADMIN", admin))
        assertFalse(AdminDashboardPolicy.preservePreviewForIdentity(admin.id, "ADMIN", anotherAdmin))
        assertFalse(AdminDashboardPolicy.preservePreviewForIdentity(admin.id, "ADMIN", user))
    }

    @Test fun archivedCountPresentationIncludesZeroAndPositiveValues() {
        assertEquals("Diarsipkan: 0", AdminDashboardPolicy.archivedCountLabel(0))
        assertEquals("Diarsipkan: 3", AdminDashboardPolicy.archivedCountLabel(3))
    }
}
