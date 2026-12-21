package com.example.bandoora

import android.app.Activity
import android.content.Intent
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.widget.Toast

/** Must be called off-main; only a fresh Auth/profile/role read through RLS can return Verified. */
object AdminAccess {
    suspend fun verifyCurrentAdmin(): AdminAccessVerification {
        val context = SupabaseClientProvider.applicationContext()
        // Connectivity is only a fast-fail hint; it never grants Admin authorization.
        if (!hasValidatedInternet(context)) return AdminAccessVerification.TemporarilyUnavailable
        return AuthRepository.verifyAdminAccess()
    }

    fun connectionMessage(context: Context): String = if (hasValidatedInternet(context)) {
        "Panel Admin sementara tidak dapat dijangkau. Periksa koneksi lalu coba lagi."
    } else "Koneksi internet diperlukan untuk mengakses panel Admin."

    private fun hasValidatedInternet(context: Context): Boolean = runCatching {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val network = manager.activeNetwork ?: return false
        val capabilities = manager.getNetworkCapabilities(network) ?: return false
        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }.getOrDefault(false)

    fun returnToPublicHome(activity: Activity, showNotice: Boolean = true) {
        AdminDraftRecoveryStore.clear()
        if (showNotice && !activity.isFinishing) {
            Toast.makeText(activity, "Akses Administrator tidak dapat diverifikasi.", Toast.LENGTH_SHORT).show()
        }
        activity.startActivity(Intent(activity, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        })
        activity.finish()
    }
}
