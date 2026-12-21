package com.example.bandoora

import io.github.jan.supabase.auth.status.SessionStatus

/** A cached identity is only a local ownership hint; clear it only after definitive SDK sign-out. */
object AuthSessionHintPolicy {
    fun shouldClearIdentityHint(status: SessionStatus): Boolean =
        status is SessionStatus.NotAuthenticated
}
