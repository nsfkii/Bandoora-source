package com.example.bandoora

import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import kotlinx.coroutines.runBlocking
import java.util.concurrent.Executors

class AdminAccountActivity : AppCompatActivity() {
    private val executor = Executors.newSingleThreadExecutor()
    private var verificationInFlight = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ResponsiveUi.configureMenuTransitions(this)
        setContentView(R.layout.activity_admin_account)
        ResponsiveUi.applyEdgeToEdgeWithBottomNav(this, findViewById<ScrollView>(R.id.adminAccountScroll), findViewById(R.id.adminBottomNavigation))
        AdminNavigation.bind(this, "ACCOUNT")
        findViewById<View>(R.id.btnAdminLogout).isEnabled = false
        findViewById<View>(R.id.btnAdminLogout).setOnClickListener { confirmLogout() }
        findViewById<View>(R.id.btnAdminAccountRetry).setOnClickListener { verifyIdentity() }
    }

    override fun onResume() {
        super.onResume()
        verifyIdentity()
    }

    fun reverifyFromNavigation() = verifyIdentity()

    override fun onDestroy() {
        executor.shutdownNow()
        super.onDestroy()
    }

    private fun verifyIdentity() {
        if (verificationInFlight || isFinishing || isDestroyed) return
        verificationInFlight = true
        findViewById<View>(R.id.adminAccountVerifyState).visibility = View.VISIBLE
        findViewById<View>(R.id.adminAccountConnectionState).visibility = View.GONE
        findViewById<View>(R.id.adminAccountProfileCard).visibility = View.GONE
        findViewById<View>(R.id.tvAdminAccountDescription).visibility = View.GONE
        findViewById<View>(R.id.btnAdminAccountRetry).isEnabled = false
        findViewById<View>(R.id.pbAdminAccountRetry).visibility = View.VISIBLE
        executor.execute {
            val check = runCatching { runBlocking { AdminAccess.verifyCurrentAdmin() } }
                .getOrElse { AdminAccessVerification.TemporarilyUnavailable }
            runOnUiThread {
                verificationInFlight = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                findViewById<View>(R.id.adminAccountVerifyState).visibility = View.GONE
                findViewById<View>(R.id.btnAdminAccountRetry).isEnabled = true
                findViewById<View>(R.id.pbAdminAccountRetry).visibility = View.GONE
                when (check) {
                    AdminAccessVerification.Denied -> {
                        AdminAccess.returnToPublicHome(this)
                        return@runOnUiThread
                    }
                    AdminAccessVerification.TemporarilyUnavailable -> {
                        findViewById<View>(R.id.adminAccountProfileCard).visibility = View.GONE
                        findViewById<View>(R.id.tvAdminAccountDescription).visibility = View.GONE
                        findViewById<View>(R.id.btnAdminLogout).isEnabled = true
                        findViewById<View>(R.id.adminAccountConnectionState).visibility = View.VISIBLE
                        findViewById<TextView>(R.id.tvAdminAccountConnectionMessage).text = AdminAccess.connectionMessage(this)
                        return@runOnUiThread
                    }
                    is AdminAccessVerification.Verified -> {
                        findViewById<View>(R.id.adminAccountConnectionState).visibility = View.GONE
                        findViewById<View>(R.id.adminAccountProfileCard).visibility = View.VISIBLE
                        findViewById<View>(R.id.tvAdminAccountDescription).visibility = View.VISIBLE
                        val identity = check.identity
                        findViewById<TextView>(R.id.tvAdminAccountName).text =
                            identity.displayName.trim().takeIf(String::isNotEmpty) ?: "Administrator"
                        findViewById<TextView>(R.id.tvAdminAccountEmail).text = identity.email
                        findViewById<View>(R.id.btnAdminLogout).isEnabled = true
                    }
                }
            }
        }
    }

    private fun confirmLogout() {
        AlertDialog.Builder(this)
            .setTitle("Keluar dari akun?")
            .setMessage("Kamu akan kembali ke Beranda sebagai Guest.")
            .setNegativeButton("Batal", null)
            .setPositiveButton("Keluar") { _, _ ->
                findViewById<View>(R.id.btnAdminLogout).isEnabled = false
                executor.execute {
                    val logout = runCatching { runBlocking { AuthRepository.logout() } }
                        .getOrElse { LogoutResult.LOCAL_ONLY }
                    UserSession.clearSession(this)
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        startActivity(Intent(this, MainActivity::class.java).apply {
                            flags = if (AdminDashboardPolicy.clearAdminTaskOnLogout) {
                                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                            } else 0
                            putExtra(
                                MainActivity.EXTRA_AUTH_SUCCESS_EVENT,
                                if (logout == LogoutResult.SERVER_ACKNOWLEDGED) MainActivity.AUTH_SUCCESS_LOGOUT
                                else MainActivity.AUTH_LOGOUT_LOCAL_ONLY
                            )
                        })
                        ResponsiveUi.applyMenuTransition(this)
                    }
                }
            }.show()
    }
}
