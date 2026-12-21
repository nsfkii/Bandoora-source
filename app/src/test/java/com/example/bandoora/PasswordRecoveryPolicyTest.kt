package com.example.bandoora

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PasswordRecoveryPolicyTest {
    @Test
    fun emailAndNewPasswordValidation() {
        assertTrue(AuthRepository.isEmailInputValid("user@example.com"))
        assertFalse(AuthRepository.isEmailInputValid("not-an-email"))
        assertTrue(PasswordRecoveryPolicy.isValidNewPassword("12345678"))
        assertFalse(PasswordRecoveryPolicy.isValidNewPassword("1234567"))
        assertTrue(PasswordRecoveryPolicy.passwordsMatch("new-password", "new-password"))
        assertFalse(PasswordRecoveryPolicy.passwordsMatch("new-password", "different"))
    }

    @Test
    fun recoveryOtpRequiresSixAsciiDigits() {
        assertTrue(AuthOtpPolicy.isValidCode("012345"))
        assertFalse(AuthOtpPolicy.isValidCode("12345"))
        assertFalse(AuthOtpPolicy.isValidCode("１２３４５６"))
        assertEquals(60L, PasswordRecoveryPolicy.RESEND_INTERVAL_SECONDS)
    }

    @Test
    fun flowTransitionsDoNotSkipRecoveryVerificationOrPasswordUpdate() {
        val otp = PasswordRecoveryPolicy.transition(
            PasswordRecoveryPolicy.FlowState.EMAIL,
            PasswordRecoveryPolicy.Event.REQUEST_ACCEPTED
        )
        val verifying = PasswordRecoveryPolicy.transition(otp, PasswordRecoveryPolicy.Event.VERIFY_STARTED)
        assertEquals(PasswordRecoveryPolicy.FlowState.VERIFYING, verifying)
        assertEquals(
            PasswordRecoveryPolicy.FlowState.OTP,
            PasswordRecoveryPolicy.transition(verifying, PasswordRecoveryPolicy.Event.VERIFY_FAILED)
        )
        val newPassword = PasswordRecoveryPolicy.transition(verifying, PasswordRecoveryPolicy.Event.VERIFY_SUCCEEDED)
        assertEquals(PasswordRecoveryPolicy.FlowState.NEW_PASSWORD, newPassword)
        assertEquals(
            PasswordRecoveryPolicy.FlowState.COMPLETE,
            PasswordRecoveryPolicy.transition(
                PasswordRecoveryPolicy.transition(newPassword, PasswordRecoveryPolicy.Event.UPDATE_STARTED),
                PasswordRecoveryPolicy.Event.UPDATE_SUCCEEDED
            )
        )
        assertEquals(
            PasswordRecoveryPolicy.FlowState.EMAIL,
            PasswordRecoveryPolicy.transition(otp, PasswordRecoveryPolicy.Event.CANCELLED)
        )
    }

    @Test
    fun interruptedRecoveryIsDiscardedAndCannotActivateNormalAuth() {
        assertTrue(PasswordRecoveryPolicy.shouldDiscardInterruptedSession(pending = true, activeInCurrentProcess = false))
        assertFalse(PasswordRecoveryPolicy.shouldDiscardInterruptedSession(pending = true, activeInCurrentProcess = true))
        assertFalse(PasswordRecoveryPolicy.shouldDiscardInterruptedSession(pending = false, activeInCurrentProcess = false))
        assertTrue(PasswordRecoveryPolicy.normalAuthenticationBlocked(recoveryPending = true))
        assertFalse(PasswordRecoveryPolicy.normalAuthenticationBlocked(recoveryPending = false))
    }

    @Test
    fun recoveryErrorsAreClassifiedWithoutTreatingUnknownErrorsAsSuccess() {
        assertEquals(PasswordRecoveryPolicy.Error.EXPIRED, PasswordRecoveryPolicy.classifyAuthError("otp_expired"))
        assertEquals(PasswordRecoveryPolicy.Error.INVALID_CODE, PasswordRecoveryPolicy.classifyAuthError("validation_failed"))
        assertEquals(PasswordRecoveryPolicy.Error.RATE_LIMITED, PasswordRecoveryPolicy.classifyAuthError("over_request_rate_limit"))
        assertEquals(PasswordRecoveryPolicy.Error.UNAVAILABLE, PasswordRecoveryPolicy.classifyAuthError("unexpected_failure"))
        assertEquals(PasswordRecoveryPolicy.Error.UNAVAILABLE, PasswordRecoveryPolicy.classifyAuthError(null))
    }
}
