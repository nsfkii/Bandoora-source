package com.example.bandoora

import android.app.Application
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.auth.status.SessionStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

class BandooraApplication : Application() {
    private val authStateScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()
        // Keep the non-authoritative identity hint until SDK restoration distinguishes a true sign-out
        // from a temporary refresh/network failure. Privileged UI still requires a fresh server check.
        // Client construction is local-only; missing configuration leaves local app features usable.
        SupabaseClientProvider.initialize(this)
        FavoriteCloudSyncCoordinator.initialize(this)
        authStateScope.launch(Dispatchers.IO) {
            DestinationRepository.initialize(this@BandooraApplication)
        }
        SupabaseClientProvider.clientOrNull()?.let { client ->
            authStateScope.launch {
                client.auth.sessionStatus.collect { status ->
                    // RefreshFailure can be caused by a transient network outage. Keep only the
                    // non-authoritative UI hint; every Admin screen still requires fresh RLS verification.
                    if (AuthSessionHintPolicy.shouldClearIdentityHint(status)) {
                        UserSession.clearSession(this@BandooraApplication)
                    }
                }
            }
        }
    }
}
