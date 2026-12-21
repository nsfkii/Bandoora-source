package com.example.bandoora

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AuthOtpPolicyTest {
    @Test
    fun acceptsExactlySixAsciiDigits() {
        assertTrue(AuthOtpPolicy.isValidCode("012345"))
        assertFalse(AuthOtpPolicy.isValidCode("12345"))
        assertFalse(AuthOtpPolicy.isValidCode("1234567"))
        assertFalse(AuthOtpPolicy.isValidCode("12 456"))
        assertFalse(AuthOtpPolicy.isValidCode("１２３４５６"))
        assertFalse(AuthOtpPolicy.isValidCode("12a456"))
    }

    @Test
    fun ambiguousInvalidAndExpiredOtpUsesNeutralExactMessage() {
        assertEquals("Kode salah atau telah kedaluwarsa.", AuthOtpPolicy.INVALID_OR_EXPIRED_CODE_MESSAGE)
    }

    @Test
    fun countdownRoundsUpAndNeverGoesBelowZero() {
        assertEquals(60L, AuthOtpPolicy.remainingSeconds(1_000L, 61_000L))
        assertEquals(1L, AuthOtpPolicy.remainingSeconds(1_000L, 1_001L))
        assertEquals(0L, AuthOtpPolicy.remainingSeconds(2_000L, 1_000L))
    }

    @Test
    fun publicSignupSessionRequiresVerifiedServerUserRole() {
        assertTrue(AuthOtpPolicy.mayActivatePublicSignupSession("USER"))
        assertFalse(AuthOtpPolicy.mayActivatePublicSignupSession("ADMIN"))
        assertFalse(AuthOtpPolicy.mayActivatePublicSignupSession("user"))
        assertFalse(AuthOtpPolicy.mayActivatePublicSignupSession(""))
    }

    @Test
    fun authErrorsAreClassifiedWithoutTreatingUnknownFailuresAsInvalidCodes() {
        assertEquals(AuthOtpPolicy.AuthError.INVALID_CODE, AuthOtpPolicy.classifyAuthError("otp_expired"))
        assertEquals(AuthOtpPolicy.AuthError.INVALID_CODE, AuthOtpPolicy.classifyAuthError("validation_failed"))
        assertEquals(AuthOtpPolicy.AuthError.RATE_LIMITED, AuthOtpPolicy.classifyAuthError("over_email_send_rate_limit"))
        assertEquals(AuthOtpPolicy.AuthError.RATE_LIMITED, AuthOtpPolicy.classifyAuthError("over_request_rate_limit"))
        assertEquals(AuthOtpPolicy.AuthError.UNAVAILABLE, AuthOtpPolicy.classifyAuthError("unexpected_failure"))
        assertEquals(AuthOtpPolicy.AuthError.UNAVAILABLE, AuthOtpPolicy.classifyAuthError(null))
    }
}
