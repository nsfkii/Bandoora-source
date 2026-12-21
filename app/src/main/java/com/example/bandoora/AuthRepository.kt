package com.example.bandoora

import io.github.jan.supabase.auth.SignOutScope
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.auth.OtpType
import io.github.jan.supabase.auth.OtpVerifyResult
import io.github.jan.supabase.auth.exception.AuthErrorCode
import io.github.jan.supabase.auth.exception.AuthRestException
import io.github.jan.supabase.auth.providers.builtin.Email
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.query.Columns
import io.ktor.client.plugins.HttpRequestTimeoutException
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.UUID
import java.io.IOException

data class VerifiedIdentity(
    val id: String,
    val displayName: String,
    val email: String,
    val role: String
)

sealed interface LoginResult {
    data class Success(val identity: VerifiedIdentity) : LoginResult
    data object Rejected : LoginResult
    data object EmailNotConfirmed : LoginResult
    data object ProfileUnavailable : LoginResult
    data object NotConfigured : LoginResult
    data object Unavailable : LoginResult
}

sealed interface SignupOtpResult {
    data class Authenticated(val identity: VerifiedIdentity) : SignupOtpResult
    data object VerifiedNoSession : SignupOtpResult
    data object Rejected : SignupOtpResult
    data object RateLimited : SignupOtpResult
    data object ProfileUnavailable : SignupOtpResult
    data object NotConfigured : SignupOtpResult
    data object Unavailable : SignupOtpResult
}

enum class SignupOtpResendResult { SENT, REJECTED, RATE_LIMITED, NOT_CONFIGURED, UNAVAILABLE }

sealed interface RegistrationResult {
    data object ConfirmationRequired : RegistrationResult
    data class SignedIn(val identity: VerifiedIdentity) : RegistrationResult
    data object Rejected : RegistrationResult
    data object ProfileUnavailable : RegistrationResult
    data object NotConfigured : RegistrationResult
    data object Unavailable : RegistrationResult
}

enum class LogoutResult { SERVER_ACKNOWLEDGED, LOCAL_ONLY }

sealed interface AdminAccessVerification {
    data class Verified(val identity: VerifiedIdentity) : AdminAccessVerification
    data object TemporarilyUnavailable : AdminAccessVerification
    data object Denied : AdminAccessVerification
}

@Serializable
private data class ProfileRow(
    @SerialName("user_id") val userId: String,
    @SerialName("display_name") val displayName: String?
)

@Serializable
private data class RoleRow(
    @SerialName("user_id") val userId: String,
    val role: String
)

object AuthRepository {
    private const val REQUEST_TIMEOUT_MS = 20_000L
    private val DEFINITIVE_SESSION_AUTH_ERRORS = setOf(
        AuthErrorCode.BadJwt, AuthErrorCode.SessionNotFound, AuthErrorCode.SessionExpired,
        AuthErrorCode.RefreshTokenNotFound, AuthErrorCode.RefreshTokenAlreadyUsed,
        AuthErrorCode.NoAuthorization, AuthErrorCode.InvalidCredentials,
        AuthErrorCode.UserNotFound, AuthErrorCode.UserBanned
    )

    suspend fun registerUser(name: String, email: String, password: String): RegistrationResult {
        if (PasswordRecoverySessionGuard.blocksNormalAuth(SupabaseClientProvider.applicationContext())) {
            return RegistrationResult.Unavailable
        }
        val cleanName = name.trim()
        val cleanEmail = email.trim()
        if (!isRegistrationInputValid(cleanName, cleanEmail, password)) return RegistrationResult.Rejected
        val client = SupabaseClientProvider.clientOrNull() ?: return RegistrationResult.NotConfigured

        return try {
            withTimeout(REQUEST_TIMEOUT_MS) {
                val signupUser = client.auth.signUpWith(Email) {
                    this.email = cleanEmail
                    this.password = password
                    data = buildJsonObject { put("display_name", cleanName) }
                }

                // With email confirmation enabled, signup succeeds without creating an authenticated session.
                val session = client.auth.currentSessionOrNull()
                val signupSessionUser = session?.user
                val sessionMatchesSignup = signupSessionUser?.email.equals(cleanEmail, ignoreCase = true) &&
                    (signupUser == null || signupUser.id == signupSessionUser?.id)
                if (AuthIdentityPolicy.signupRequiresConfirmation(sessionMatchesSignup)) {
                    return@withTimeout RegistrationResult.ConfirmationRequired
                }
                val currentSession = checkNotNull(session)
                val identity = readVerifiedIdentity(client, cleanEmail, currentSession.user?.id)
                if (identity == null || !AuthOtpPolicy.mayActivatePublicSignupSession(identity.role)) {
                    client.auth.clearSession()
                    RegistrationResult.ProfileUnavailable
                } else {
                    UserSession.saveVerifiedIdentity(SupabaseClientProvider.applicationContext(), identity)
                    RegistrationResult.SignedIn(identity)
                }
            }
        } catch (_: HttpRequestTimeoutException) {
            runCatching { client.auth.clearSession() }
            RegistrationResult.Unavailable
        } catch (_: IOException) {
            runCatching { client.auth.clearSession() }
            RegistrationResult.Unavailable
        } catch (_: Exception) {
            // Keep signup responses non-enumerating and never surface raw Auth/server messages.
            runCatching { client.auth.clearSession() }
            UserSession.clearSession(SupabaseClientProvider.applicationContext())
            RegistrationResult.Rejected
        }
    }

    suspend fun login(email: String, password: String): LoginResult {
        val cleanEmail = email.trim()
        if (!isLoginInputValid(cleanEmail, password)) return LoginResult.Rejected
        if (PasswordRecoverySessionGuard.blocksNormalAuth(SupabaseClientProvider.applicationContext())) {
            return LoginResult.Unavailable
        }
        val client = SupabaseClientProvider.clientOrNull() ?: return LoginResult.NotConfigured

        return try {
            withTimeout(REQUEST_TIMEOUT_MS) {
                client.auth.signInWith(Email) {
                    this.email = cleanEmail
                    this.password = password
                }
                val session = client.auth.currentSessionOrNull() ?: return@withTimeout LoginResult.Rejected
                val identity = readVerifiedIdentity(client, cleanEmail, session.user?.id)
                if (identity == null) {
                    client.auth.clearSession()
                    UserSession.clearSession(SupabaseClientProvider.applicationContext())
                    LoginResult.ProfileUnavailable
                } else {
                    UserSession.saveVerifiedIdentity(SupabaseClientProvider.applicationContext(), identity)
                    LoginResult.Success(identity)
                }
            }
        } catch (error: AuthRestException) {
            runCatching { client.auth.clearSession() }
            UserSession.clearSession(SupabaseClientProvider.applicationContext())
            if (error.errorCode == AuthErrorCode.EmailNotConfirmed) LoginResult.EmailNotConfirmed
            else LoginResult.Rejected
        } catch (_: HttpRequestTimeoutException) {
            runCatching { client.auth.clearSession() }
            UserSession.clearSession(SupabaseClientProvider.applicationContext())
            LoginResult.Unavailable
        } catch (_: IOException) {
            runCatching { client.auth.clearSession() }
            UserSession.clearSession(SupabaseClientProvider.applicationContext())
            LoginResult.Unavailable
        } catch (_: Exception) {
            // A failed login/profile read must not leave a locally authenticated UI state.
            runCatching { client.auth.clearSession() }
            UserSession.clearSession(SupabaseClientProvider.applicationContext())
            LoginResult.Rejected
        }
    }

    suspend fun verifySignupOtp(email: String, token: String): SignupOtpResult {
        if (PasswordRecoverySessionGuard.blocksNormalAuth(SupabaseClientProvider.applicationContext())) {
            return SignupOtpResult.Unavailable
        }
        val cleanEmail = email.trim()
        if (!isEmailInputValid(cleanEmail) || !AuthOtpPolicy.isValidCode(token)) {
            return SignupOtpResult.Rejected
        }
        val client = SupabaseClientProvider.clientOrNull() ?: return SignupOtpResult.NotConfigured
        return try {
            withTimeout(REQUEST_TIMEOUT_MS) {
                when (client.auth.verifyEmailOtp(OtpType.Email.SIGNUP, cleanEmail, token)) {
                    is OtpVerifyResult.Authenticated -> {
                        val session = client.auth.currentSessionOrNull()
                            ?: return@withTimeout SignupOtpResult.ProfileUnavailable
                        val identity = readVerifiedIdentity(client, cleanEmail, session.user?.id)
                        if (identity == null || !AuthOtpPolicy.mayActivatePublicSignupSession(identity.role)) {
                            client.auth.clearSession()
                            UserSession.clearSession(SupabaseClientProvider.applicationContext())
                            SignupOtpResult.ProfileUnavailable
                        } else {
                            UserSession.saveVerifiedIdentity(SupabaseClientProvider.applicationContext(), identity)
                            SignupOtpResult.Authenticated(identity)
                        }
                    }
                    OtpVerifyResult.VerifiedNoSession -> {
                        clearUnverifiedSignupSession(client, cleanEmail)
                        SignupOtpResult.VerifiedNoSession
                    }
                }
            }
        } catch (error: AuthRestException) {
            clearUnverifiedSignupSession(client, cleanEmail)
            when (AuthOtpPolicy.classifyAuthError(error.errorCode?.value ?: error.error)) {
                AuthOtpPolicy.AuthError.INVALID_CODE -> SignupOtpResult.Rejected
                AuthOtpPolicy.AuthError.RATE_LIMITED -> SignupOtpResult.RateLimited
                AuthOtpPolicy.AuthError.UNAVAILABLE -> SignupOtpResult.Unavailable
            }
        } catch (_: HttpRequestTimeoutException) {
            clearUnverifiedSignupSession(client, cleanEmail)
            SignupOtpResult.Unavailable
        } catch (_: IOException) {
            clearUnverifiedSignupSession(client, cleanEmail)
            SignupOtpResult.Unavailable
        } catch (_: Exception) {
            clearUnverifiedSignupSession(client, cleanEmail)
            SignupOtpResult.Unavailable
        }
    }

    suspend fun resendSignupOtp(email: String): SignupOtpResendResult {
        if (PasswordRecoverySessionGuard.blocksNormalAuth(SupabaseClientProvider.applicationContext())) {
            return SignupOtpResendResult.UNAVAILABLE
        }
        val cleanEmail = email.trim()
        if (!isEmailInputValid(cleanEmail)) return SignupOtpResendResult.REJECTED
        val client = SupabaseClientProvider.clientOrNull() ?: return SignupOtpResendResult.NOT_CONFIGURED
        return try {
            withTimeout(REQUEST_TIMEOUT_MS) {
                client.auth.resendEmail(OtpType.Email.SIGNUP, cleanEmail)
                SignupOtpResendResult.SENT
            }
        } catch (error: AuthRestException) {
            when (AuthOtpPolicy.classifyAuthError(error.errorCode?.value ?: error.error)) {
                AuthOtpPolicy.AuthError.RATE_LIMITED -> SignupOtpResendResult.RATE_LIMITED
                else -> SignupOtpResendResult.REJECTED
            }
        } catch (_: HttpRequestTimeoutException) {
            SignupOtpResendResult.UNAVAILABLE
        } catch (_: IOException) {
            SignupOtpResendResult.UNAVAILABLE
        } catch (_: Exception) {
            SignupOtpResendResult.REJECTED
        }
    }

    /** Restores SDK session asynchronously, then revalidates identity, profile and role through RLS. */
    suspend fun restoreSession(): VerifiedIdentity? {
        val context = SupabaseClientProvider.applicationContext()
        val client = SupabaseClientProvider.clientOrNull() ?: return null
        return try {
            withTimeout(REQUEST_TIMEOUT_MS) {
                client.auth.awaitInitialization()
                if (PasswordRecoverySessionGuard.hasPending(context)) {
                    // Restart recovery after any app-level restoration attempt; never promote its SDK session.
                    PasswordRecoveryRepository.discardInterruptedSession(context)
                    return@withTimeout null
                }
                val session = client.auth.currentSessionOrNull() ?: run {
                    UserSession.clearSession(context)
                    return@withTimeout null
                }
                val authUser = session.user
                val email = authUser?.email ?: run {
                    client.auth.clearSession()
                    UserSession.clearSession(context)
                    return@withTimeout null
                }
                val identity = readVerifiedIdentity(client, email, authUser.id)
                if (identity == null) {
                    // Do not keep an authenticated application snapshot without a valid server role.
                    client.auth.clearSession()
                    UserSession.clearSession(context)
                    null
                } else {
                    UserSession.saveVerifiedIdentity(context, identity)
                    identity
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: HttpRequestTimeoutException) {
            // Keep both the encrypted SDK session and non-authoritative identity hint for retry.
            null
        } catch (_: IOException) {
            null
        } catch (error: AuthRestException) {
            if (error.errorCode in DEFINITIVE_SESSION_AUTH_ERRORS) {
                runCatching { client.auth.clearSession() }
                UserSession.clearSession(context)
            }
            null
        } catch (_: Exception) {
            // Unknown verification failures stay fail-closed at Admin gates but remain retryable.
            null
        }
    }

    /** Admin-only verification that preserves the encrypted SDK session on transient failures. */
    suspend fun verifyAdminAccess(): AdminAccessVerification {
        val context = SupabaseClientProvider.applicationContext()
        val client = SupabaseClientProvider.clientOrNull() ?: return AdminAccessVerification.TemporarilyUnavailable
        return try {
            withTimeout(REQUEST_TIMEOUT_MS) {
                client.auth.awaitInitialization()
                if (PasswordRecoverySessionGuard.hasPending(context)) {
                    PasswordRecoveryRepository.discardInterruptedSession(context)
                    UserSession.clearSession(context)
                    return@withTimeout AdminAccessVerification.Denied
                }
                val session = client.auth.currentSessionOrNull() ?: run {
                    UserSession.clearSession(context)
                    return@withTimeout AdminAccessVerification.Denied
                }
                val user = session.user
                val email = user?.email
                if (email.isNullOrBlank() || user.id.isNullOrBlank()) {
                    client.auth.clearSession()
                    UserSession.clearSession(context)
                    return@withTimeout AdminAccessVerification.Denied
                }
                val identity = readVerifiedIdentity(client, email, user.id)
                if (identity == null) {
                    client.auth.clearSession()
                    UserSession.clearSession(context)
                    return@withTimeout AdminAccessVerification.Denied
                }
                UserSession.saveVerifiedIdentity(context, identity)
                when (AdminAccessPolicy.decide(sessionPresent = true, verifiedRole = identity.role, transientFailure = false)) {
                    AdminAccessPolicy.Decision.ALLOW -> AdminAccessVerification.Verified(identity)
                    AdminAccessPolicy.Decision.RETRY -> AdminAccessVerification.TemporarilyUnavailable
                    AdminAccessPolicy.Decision.DENY -> AdminAccessVerification.Denied
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: HttpRequestTimeoutException) {
            adminAccessUnavailable()
        } catch (_: IOException) {
            adminAccessUnavailable()
        } catch (error: AuthRestException) {
            when (error.errorCode) {
                in DEFINITIVE_SESSION_AUTH_ERRORS -> {
                    runCatching { client.auth.clearSession() }
                    UserSession.clearSession(context)
                    AdminAccessVerification.Denied
                }
                else -> adminAccessUnavailable()
            }
        } catch (_: Exception) {
            // Unknown backend/auth failures remain fail-closed but retryable; do not clear SDK storage.
            adminAccessUnavailable()
        }
    }

    private fun adminAccessUnavailable(): AdminAccessVerification =
        if (AdminAccessPolicy.retainEncryptedSession(
                AdminAccessPolicy.decide(sessionPresent = true, verifiedRole = null, transientFailure = true)
            )) AdminAccessVerification.TemporarilyUnavailable else AdminAccessVerification.Denied

    suspend fun logout(): LogoutResult {
        val context = SupabaseClientProvider.applicationContext()
        val client = SupabaseClientProvider.clientOrNull()
        val result = if (client == null) {
            LogoutResult.LOCAL_ONLY
        } else {
            try {
                withTimeout(REQUEST_TIMEOUT_MS) { client.auth.signOut(SignOutScope.LOCAL) }
                LogoutResult.SERVER_ACKNOWLEDGED
            } catch (_: Exception) {
                // Clear SDK and UI state locally even if server revocation could not be confirmed.
                runCatching { client.auth.clearSession() }
                LogoutResult.LOCAL_ONLY
            }
        }
        AdminDraftRecoveryStore.clear()
        UserSession.clearSession(context)
        return result
    }

    private suspend fun readVerifiedIdentity(
        client: io.github.jan.supabase.SupabaseClient,
        expectedEmail: String,
        expectedUserId: String?
    ): VerifiedIdentity? {
        if (expectedUserId == null || runCatching { UUID.fromString(expectedUserId) }.isFailure) return null
        val authUser = client.auth.retrieveUserForCurrentSession()

        val profiles = client.from("profiles").select(columns = Columns.list("user_id", "display_name")) {
            filter { eq("user_id", expectedUserId) }
        }.decodeList<ProfileRow>()
        val roles = client.from("user_roles").select(columns = Columns.list("user_id", "role")) {
            filter { eq("user_id", expectedUserId) }
        }.decodeList<RoleRow>()

        return AuthIdentityPolicy.verify(
            authUserId = authUser.id,
            authEmail = authUser.email,
            expectedEmail = expectedEmail,
            profiles = profiles.map { ServerProfileIdentity(it.userId, it.displayName) },
            roles = roles.map { ServerRoleIdentity(it.userId, it.role) }
        )
    }

    private suspend fun clearUnverifiedSignupSession(
        client: io.github.jan.supabase.SupabaseClient,
        expectedEmail: String
    ) {
        val sessionEmail = runCatching { client.auth.currentSessionOrNull()?.user?.email }.getOrNull()
        if (sessionEmail.equals(expectedEmail, ignoreCase = true)) {
            runCatching { client.auth.clearSession() }
            val context = SupabaseClientProvider.applicationContext()
            if (UserSession.getEmail(context).equals(expectedEmail, ignoreCase = true)) {
                UserSession.clearSession(context)
            }
        }
    }

    fun isRegistrationInputValid(name: String, email: String, password: String): Boolean =
        name.isNotBlank() && name.length <= 120 && isLoginInputValid(email, password) && password.length >= 8

    fun isLoginInputValid(email: String, password: String): Boolean =
        isEmailInputValid(email) && password.isNotEmpty()

    fun isEmailInputValid(email: String): Boolean = email.isNotBlank() && EMAIL_PATTERN.matches(email)

    private val EMAIL_PATTERN = Regex(
        "^[A-Za-z0-9.!#$%&'*+/=?^_`{|}~-]+@[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?(?:\\.[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?)+$"
    )
}
