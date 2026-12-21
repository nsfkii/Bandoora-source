package com.example.bandoora

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Test

class AdminAccessPolicyTest {
    @Test fun transientNetworkFailureRetainsSdkSessionButNeverAuthorizesCachedAdminData() {
        val decision = AdminAccessPolicy.decide(sessionPresent = true, verifiedRole = null, transientFailure = true)
        assertEquals(AdminAccessPolicy.Decision.RETRY, decision)
        assertTrue(AdminAccessPolicy.retainEncryptedSession(decision))
        assertFalse(AdminAccessPolicy.mayExposePrivilegedData(decision))
    }

    @Test fun missingSessionOrVerifiedRoleRevocationDeniesAdminAccess() {
        val missingSession = AdminAccessPolicy.decide(sessionPresent = false, verifiedRole = null, transientFailure = false)
        val demotedRole = AdminAccessPolicy.decide(sessionPresent = true, verifiedRole = "USER", transientFailure = false)
        assertEquals(AdminAccessPolicy.Decision.DENY, missingSession)
        assertEquals(AdminAccessPolicy.Decision.DENY, demotedRole)
        assertFalse(AdminAccessPolicy.mayExposePrivilegedData(missingSession))
        assertFalse(AdminAccessPolicy.mayExposePrivilegedData(demotedRole))
        assertFalse(AdminAccessPolicy.retainEncryptedSession(demotedRole))
    }

    @Test fun onlyFreshlyVerifiedAdminMayExposePrivilegedContent() {
        val decision = AdminAccessPolicy.decide(sessionPresent = true, verifiedRole = "ADMIN", transientFailure = false)
        assertEquals(AdminAccessPolicy.Decision.ALLOW, decision)
        assertTrue(AdminAccessPolicy.mayExposePrivilegedData(decision))
        assertFalse(AdminAccessPolicy.retainEncryptedSession(decision))
    }

    @Test fun successfulRetryAfterConnectivityReturnsMustReverifyRoleBeforeAccess() {
        val offline = AdminAccessPolicy.decide(sessionPresent = true, verifiedRole = null, transientFailure = true)
        val afterRetry = AdminAccessPolicy.decide(sessionPresent = true, verifiedRole = "ADMIN", transientFailure = false)
        assertEquals(AdminAccessPolicy.Decision.RETRY, offline)
        assertFalse(AdminAccessPolicy.mayExposePrivilegedData(offline))
        assertEquals(AdminAccessPolicy.Decision.ALLOW, afterRetry)
        assertTrue(AdminAccessPolicy.mayExposePrivilegedData(afterRetry))
    }
}
