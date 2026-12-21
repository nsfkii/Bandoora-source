package com.example.bandoora

/** Pure input and client-side resend countdown rules; the Auth server remains authoritative. */
object AuthOtpPolicy {
    const val CODE_LENGTH = 6
    const val RESEND_INTERVAL_SECONDS = 60L
    const val INVALID_OR_EXPIRED_CODE_MESSAGE = "Kode salah atau telah kedaluwarsa."

    enum class AuthError { INVALID_CODE, RATE_LIMITED, UNAVAILABLE }

    fun isValidCode(code: String): Boolean =
        code.length == CODE_LENGTH && code.all { it in '0'..'9' }

    fun mayActivatePublicSignupSession(serverRole: String): Boolean = serverRole == "USER"

    fun classifyAuthError(code: String?): AuthError = when (code) {
        "otp_expired", "validation_failed" -> AuthError.INVALID_CODE
        "over_request_rate_limit", "over_email_send_rate_limit" -> AuthError.RATE_LIMITED
        else -> AuthError.UNAVAILABLE
    }

    fun remainingSeconds(nowMillis: Long, deadlineMillis: Long): Long {
        val remainingMillis = (deadlineMillis - nowMillis).coerceAtLeast(0L)
        return (remainingMillis + 999L) / 1000L
    }
}
