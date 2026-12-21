package com.example.bandoora

import android.content.Context
import io.github.jan.supabase.auth.Auth
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.annotations.SupabaseInternal
import io.github.jan.supabase.createSupabaseClient
import io.github.jan.supabase.postgrest.Postgrest
import io.github.jan.supabase.storage.Storage
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout

/** Process-wide Supabase client. Client authorization remains enforced by the JWT and database RLS. */
object SupabaseClientProvider {
    @Volatile
    private var client: SupabaseClient? = null

    @Volatile
    private var configured = false
    @Volatile
    private var appContext: Context? = null

    @OptIn(SupabaseInternal::class)
    fun initialize(context: Context) {
        if (configured) return
        synchronized(this) {
            if (configured) return
            appContext = context.applicationContext
            val settings = SupabaseConfiguration.validate(
                BuildConfig.SUPABASE_URL,
                BuildConfig.SUPABASE_PUBLISHABLE_KEY
            )
            client = settings?.let { validSettings ->
                runCatching {
                    createSupabaseClient(
                        supabaseUrl = validSettings.projectUrl,
                        supabaseKey = validSettings.publishableKey
                    ) {
                        httpEngine = OkHttp.create()
                        install(Auth) {
                            sessionManager = EncryptedAuthSessionManager(context.applicationContext)
                            alwaysAutoRefresh = true
                            autoLoadFromStorage = true
                            autoSaveToStorage = true
                        }
                        install(Postgrest)
                        install(Storage)
                        httpConfig {
                            install(HttpTimeout) {
                                connectTimeoutMillis = 10_000
                                requestTimeoutMillis = 15_000
                                socketTimeoutMillis = 15_000
                            }
                        }
                    }
                }.getOrNull()
            }
            configured = true
        }
    }

    fun clientOrNull(): SupabaseClient? {
        return client
    }

    fun isConfigured(): Boolean = clientOrNull() != null

    fun applicationContext(): Context = checkNotNull(appContext) {
        "SupabaseClientProvider has not been initialized by BandooraApplication"
    }
}
