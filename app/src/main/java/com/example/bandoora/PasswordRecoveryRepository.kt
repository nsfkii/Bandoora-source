package com.example.bandoora

import android.content.Context
import io.github.jan.supabase.auth.OtpType
import io.github.jan.supabase.auth.SignOutScope
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.auth.exception.AuthRestException
import io.ktor.client.plugins.HttpRequestTimeoutException
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.util.UUID

enum class PasswordRecoveryRequestResult { ACCEPTED, INVALID_EMAIL, RATE_LIMITED, NOT_CONFIGURED, UNAVAILABLE }
enum class PasswordRecoveryVerifyResult { VERIFIED, INVALID_CODE, EXPIRED, RATE_LIMITED, NO_SESSION, INTERRUPTED, NOT_CONFIGURED, UNAVAILABLE }
enum class PasswordRecoveryUpdateResult { UPDATED, INVALID_PASSWORD, MISMATCH, SESSION_MISSING, WEAK_PASSWORD, INTERRUPTED, NOT_CONFIGURED, UNAVAILABLE, OUTCOME_UNKNOWN }

object PasswordRecoveryPolicy {
    const val MIN_PASSWORD_LENGTH = 8
    const val OTP_LENGTH = AuthOtpPolicy.CODE_LENGTH
    const val RESEND_INTERVAL_SECONDS = AuthOtpPolicy.RESEND_INTERVAL_SECONDS

    enum class FlowState { EMAIL, OTP, VERIFYING, NEW_PASSWORD, UPDATING, COMPLETE, INTERRUPTED }
    enum class Event { REQUEST_ACCEPTED, VERIFY_STARTED, VERIFY_FAILED, VERIFY_SUCCEEDED, UPDATE_STARTED, UPDATE_FAILED, UPDATE_SUCCEEDED, CANCELLED }

    fun isValidNewPassword(password: String): Boolean = password.length >= MIN_PASSWORD_LENGTH

    fun passwordsMatch(password: String, confirmation: String): Boolean =
        password.isNotEmpty() && password == confirmation

    fun normalAuthenticationBlocked(recoveryPending: Boolean): Boolean = recoveryPending

    fun transition(state: FlowState, event: Event): FlowState = when (event) {
        Event.REQUEST_ACCEPTED -> if (state == FlowState.EMAIL) FlowState.OTP else state
        Event.VERIFY_STARTED -> if (state == FlowState.OTP) FlowState.VERIFYING else state
        Event.VERIFY_FAILED -> if (state == FlowState.VERIFYING) FlowState.OTP else state
        Event.VERIFY_SUCCEEDED -> if (state == FlowState.VERIFYING) FlowState.NEW_PASSWORD else state
        Event.UPDATE_STARTED -> if (state == FlowState.NEW_PASSWORD) FlowState.UPDATING else state
        Event.UPDATE_FAILED -> if (state == FlowState.UPDATING) FlowState.NEW_PASSWORD else state
        Event.UPDATE_SUCCEEDED -> if (state == FlowState.UPDATING) FlowState.COMPLETE else state
        Event.CANCELLED -> if (state == FlowState.COMPLETE) state else FlowState.EMAIL
    }

    fun shouldDiscardInterruptedSession(pending: Boolean, activeInCurrentProcess: Boolean): Boolean =
        pending && !activeInCurrentProcess

    fun classifyAuthError(code: String?): Error = when (code) {
        "otp_expired", "flow_state_expired" -> Error.EXPIRED
        "validation_failed", "bad_code", "otp_invalid" -> Error.INVALID_CODE
        "over_request_rate_limit", "over_email_send_rate_limit" -> Error.RATE_LIMITED
        "weak_password" -> Error.WEAK_PASSWORD
        else -> Error.UNAVAILABLE
    }

    enum class Error { INVALID_CODE, EXPIRED, RATE_LIMITED, WEAK_PASSWORD, UNAVAILABLE }
}

/** Recovery API operations use the public client; no role/profile is activated from the recovery session. */
object PasswordRecoveryRepository {
    private const val REQUEST_TIMEOUT_MS = 20_000L

    suspend fun requestCode(context: Context, email: String): PasswordRecoveryRequestResult {
        val cleanEmail = email.trim()
        if (!AuthRepository.isEmailInputValid(cleanEmail)) return PasswordRecoveryRequestResult.INVALID_EMAIL
        val client = SupabaseClientProvider.clientOrNull() ?: return PasswordRecoveryRequestResult.NOT_CONFIGURED
        return try {
            withTimeout(REQUEST_TIMEOUT_MS) {
                // Login/Forgot is only exposed from the unauthenticated flow. Clear any stale local SDK session
                // so the recovery operation can never inherit an account's normal application presentation state.
                if (PasswordRecoverySessionGuard.hasPending(context)) {
                    client.auth.signOut(SignOutScope.LOCAL)
                    UserSession.clearSession(context)
                    if (!PasswordRecoverySessionGuard.clear(context)) {
                        PasswordRecoverySessionGuard.markInterrupted()
                        return@withTimeout PasswordRecoveryRequestResult.UNAVAILABLE
                    }
                } else {
                    client.auth.signOut(SignOutScope.LOCAL)
                }
                UserSession.clearSession(context)
                client.auth.resetPasswordForEmail(cleanEmail, redirectUrl = null)
                PasswordRecoveryRequestResult.ACCEPTED
            }
        } catch (error: AuthRestException) {
            when (PasswordRecoveryPolicy.classifyAuthError(error.errorCode?.value ?: error.error)) {
                PasswordRecoveryPolicy.Error.RATE_LIMITED -> PasswordRecoveryRequestResult.RATE_LIMITED
                else -> PasswordRecoveryRequestResult.UNAVAILABLE
            }
        } catch (_: HttpRequestTimeoutException) {
            PasswordRecoveryRequestResult.UNAVAILABLE
        } catch (_: IOException) {
            PasswordRecoveryRequestResult.UNAVAILABLE
        } catch (_: Exception) {
            PasswordRecoveryRequestResult.UNAVAILABLE
        }
    }

    suspend fun verifyCode(context: Context, email: String, code: String): PasswordRecoveryVerifyResult {
        val cleanEmail = email.trim()
        if (!AuthRepository.isEmailInputValid(cleanEmail) || !AuthOtpPolicy.isValidCode(code)) {
            return PasswordRecoveryVerifyResult.INVALID_CODE
        }
        val client = SupabaseClientProvider.clientOrNull() ?: return PasswordRecoveryVerifyResult.NOT_CONFIGURED
        if (PasswordRecoverySessionGuard.hasPending(context)) return PasswordRecoveryVerifyResult.INTERRUPTED

        return try {
            withTimeout(REQUEST_TIMEOUT_MS) {
                // The marker is durable before the SDK can import/save the recovery session.
                client.auth.signOut(SignOutScope.LOCAL)
                UserSession.clearSession(context)
                if (!PasswordRecoverySessionGuard.arm(context)) return@withTimeout PasswordRecoveryVerifyResult.UNAVAILABLE
                when (val result = client.auth.verifyEmailOtp(OtpType.Email.RECOVERY, cleanEmail, code)) {
                    is io.github.jan.supabase.auth.OtpVerifyResult.Authenticated -> {
                        val user = result.session.user
                        val id = user?.id
                        val sessionEmail = user?.email
                        val current = client.auth.currentSessionOrNull()
                        val validIdentity = id != null && runCatching { UUID.fromString(id) }.isSuccess &&
                            sessionEmail.equals(cleanEmail, ignoreCase = true) &&
                            current?.user?.id == id && current.user?.email.equals(cleanEmail, ignoreCase = true)
                        if (!validIdentity || !PasswordRecoverySessionGuard.markSessionActive(context)) {
                            clearRecoverySession(context)
                            PasswordRecoveryVerifyResult.UNAVAILABLE
                        } else {
                            PasswordRecoveryVerifyResult.VERIFIED
                        }
                    }
                    io.github.jan.supabase.auth.OtpVerifyResult.VerifiedNoSession -> {
                        clearRecoverySession(context)
                        PasswordRecoveryVerifyResult.NO_SESSION
                    }
                }
            }
        } catch (error: AuthRestException) {
            clearRecoverySession(context)
            when (PasswordRecoveryPolicy.classifyAuthError(error.errorCode?.value ?: error.error)) {
                PasswordRecoveryPolicy.Error.INVALID_CODE -> PasswordRecoveryVerifyResult.INVALID_CODE
                PasswordRecoveryPolicy.Error.EXPIRED -> PasswordRecoveryVerifyResult.EXPIRED
                PasswordRecoveryPolicy.Error.RATE_LIMITED -> PasswordRecoveryVerifyResult.RATE_LIMITED
                else -> PasswordRecoveryVerifyResult.UNAVAILABLE
            }
        } catch (_: HttpRequestTimeoutException) {
            clearRecoverySession(context)
            PasswordRecoveryVerifyResult.UNAVAILABLE
        } catch (_: IOException) {
            clearRecoverySession(context)
            PasswordRecoveryVerifyResult.UNAVAILABLE
        } catch (_: Exception) {
            clearRecoverySession(context)
            PasswordRecoveryVerifyResult.UNAVAILABLE
        }
    }

    suspend fun updatePassword(
        context: Context,
        expectedEmail: String,
        password: String,
        confirmation: String
    ): PasswordRecoveryUpdateResult {
        if (!PasswordRecoveryPolicy.isValidNewPassword(password)) return PasswordRecoveryUpdateResult.INVALID_PASSWORD
        if (!PasswordRecoveryPolicy.passwordsMatch(password, confirmation)) return PasswordRecoveryUpdateResult.MISMATCH
        val client = SupabaseClientProvider.clientOrNull() ?: return PasswordRecoveryUpdateResult.NOT_CONFIGURED
        if (!PasswordRecoverySessionGuard.hasActiveRecoverySession(context)) return PasswordRecoveryUpdateResult.SESSION_MISSING
        val session = client.auth.currentSessionOrNull() ?: return PasswordRecoveryUpdateResult.SESSION_MISSING
        val sessionUser = session.user
        if (sessionUser?.email.equals(expectedEmail, ignoreCase = true).not() ||
            runCatching { UUID.fromString(sessionUser?.id) }.isFailure
        ) return PasswordRecoveryUpdateResult.SESSION_MISSING

        return try {
            withTimeout(REQUEST_TIMEOUT_MS) {
                client.auth.updateUser { this.password = password }
                UserSession.clearSession(context)
                client.auth.signOut(SignOutScope.LOCAL)
                if (!PasswordRecoverySessionGuard.clear(context)) {
                    PasswordRecoverySessionGuard.markInterrupted()
                    PasswordRecoveryUpdateResult.INTERRUPTED
                } else {
                    PasswordRecoveryUpdateResult.UPDATED
                }
            }
        } catch (error: AuthRestException) {
            when (PasswordRecoveryPolicy.classifyAuthError(error.errorCode?.value ?: error.error)) {
                PasswordRecoveryPolicy.Error.WEAK_PASSWORD -> PasswordRecoveryUpdateResult.WEAK_PASSWORD
                else -> PasswordRecoveryUpdateResult.UNAVAILABLE
            }
        } catch (_: HttpRequestTimeoutException) {
            PasswordRecoveryUpdateResult.OUTCOME_UNKNOWN
        } catch (_: IOException) {
            PasswordRecoveryUpdateResult.OUTCOME_UNKNOWN
        } catch (_: Exception) {
            PasswordRecoveryUpdateResult.OUTCOME_UNKNOWN
        }
    }

    suspend fun cancel(context: Context): Boolean {
        val client = SupabaseClientProvider.clientOrNull()
        val localSessionCleared = if (PasswordRecoverySessionGuard.hasPending(context)) {
            client != null && runCatching { client.auth.signOut(SignOutScope.LOCAL) }.isSuccess
        } else true
        UserSession.clearSession(context)
        if (!localSessionCleared) {
            PasswordRecoverySessionGuard.markInterrupted()
            return false
        }
        return PasswordRecoverySessionGuard.clear(context)
    }

    internal suspend fun discardInterruptedSession(context: Context) {
        val client = SupabaseClientProvider.clientOrNull()
        val localSessionCleared = !PasswordRecoverySessionGuard.hasPending(context) ||
            (client != null && runCatching { client.auth.signOut(SignOutScope.LOCAL) }.isSuccess)
        UserSession.clearSession(context)
        if (localSessionCleared) PasswordRecoverySessionGuard.clear(context)
        else PasswordRecoverySessionGuard.markInterrupted()
    }

    private suspend fun clearRecoverySession(context: Context) {
        val client = SupabaseClientProvider.clientOrNull()
        val cleared = client != null && runCatching { client.auth.signOut(SignOutScope.LOCAL) }.isSuccess
        UserSession.clearSession(context)
        if (cleared) PasswordRecoverySessionGuard.clear(context)
        else PasswordRecoverySessionGuard.markInterrupted()
    }
}
