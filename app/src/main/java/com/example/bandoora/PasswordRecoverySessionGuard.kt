package com.example.bandoora

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Keeps SDK recovery sessions out of normal USER/ADMIN restoration and role activation. */
internal object PasswordRecoverySessionGuard {
    enum class ProcessState { IDLE, VERIFYING, PASSWORD_UPDATE_REQUIRED, INTERRUPTED }

    private const val PREFS = "bandoora_password_recovery"
    private const val KEY_PENDING = "recovery_pending"
    private val mutableState = MutableStateFlow(ProcessState.IDLE)
    val state: StateFlow<ProcessState> = mutableState.asStateFlow()

    fun hasPending(context: Context): Boolean = preferences(context).getBoolean(KEY_PENDING, false)

    fun isInterrupted(context: Context): Boolean =
        hasPending(context) && !hasActiveRecoverySession(context)

    fun hasActiveRecoverySession(context: Context): Boolean =
        hasPending(context) && mutableState.value == ProcessState.PASSWORD_UPDATE_REQUIRED

    fun blocksNormalAuth(context: Context): Boolean =
        PasswordRecoveryPolicy.normalAuthenticationBlocked(hasPending(context))

    fun arm(context: Context): Boolean {
        val saved = preferences(context).edit().putBoolean(KEY_PENDING, true).commit()
        if (saved) mutableState.value = ProcessState.VERIFYING
        return saved
    }

    fun markSessionActive(context: Context): Boolean {
        if (!hasPending(context)) return false
        mutableState.value = ProcessState.PASSWORD_UPDATE_REQUIRED
        return true
    }

    fun markInterrupted() {
        mutableState.value = ProcessState.INTERRUPTED
    }

    fun clear(context: Context): Boolean {
        val saved = preferences(context).edit().remove(KEY_PENDING).commit()
        if (saved) mutableState.value = ProcessState.IDLE
        return saved
    }

    private fun preferences(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
