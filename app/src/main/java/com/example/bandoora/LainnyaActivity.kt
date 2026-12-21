package com.example.bandoora

import androidx.appcompat.app.AppCompatActivity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.os.Build
import android.Manifest
import android.content.pm.PackageManager
import android.provider.Settings
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlinx.coroutines.runBlocking
import java.util.concurrent.Executors
import kotlinx.coroutines.runBlocking
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.appcompat.widget.SwitchCompat
import com.google.android.material.snackbar.Snackbar

class LainnyaActivity : AppCompatActivity() {

    private lateinit var scrollView: ScrollView
    private val previewExecutor = Executors.newSingleThreadExecutor()
    private val logoutExecutor = Executors.newSingleThreadExecutor()
    private var previewCheckInFlight = false
    private var verifiedPreviewAdminId: String? = null
    private val pushPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        PushNotificationManager.markFirstHomePermissionHandled(this)
        val control = findViewById<SwitchCompat>(R.id.switchPushNotifications)
        if (granted) {
            PushNotificationManager.setEnabled(this, true)
            PushNotificationManager.requestTokenAndSync(this)
            control.isChecked = true
        } else {
            PushNotificationManager.setEnabled(this, false)
            control.isChecked = false
            android.widget.Toast.makeText(this, R.string.notification_push_permission_denied, android.widget.Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ResponsiveUi.configureMenuTransitions(this)
        setContentView(R.layout.activity_lainnya)

        scrollView = findViewById(R.id.lainnyaScroll)
        ResponsiveUi.applyEdgeToEdgeWithBottomNav(
            this,
            scrollView,
            findViewById(R.id.bottomNav)
        )

        setupAccountActions()
        setupInformationActions()
        setupNavigation()
        setupPushPreference()
    }

    override fun onResume() {
        super.onResume()
        if (::scrollView.isInitialized) {
            renderAccountCard()
            findViewById<View>(R.id.pushSettingsCard).visibility = if (UserSession.isAdmin(this)) View.GONE else View.VISIBLE
            verifyPreviewNavigation()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
    }

    override fun onDestroy() {
        previewExecutor.shutdownNow()
        logoutExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun verifyPreviewNavigation() {
        val action = findViewById<View>(R.id.btnReturnAdminDashboard)
        if (!UserSession.isAdminPublicPreviewActive(this)) {
            verifiedPreviewAdminId = null
            action.visibility = View.GONE
            return
        }
        if (previewCheckInFlight) return
        previewCheckInFlight = true
        val expectedId = UserSession.getUserId(this)
        previewExecutor.execute {
            val check = runCatching { runBlocking { AdminAccess.verifyCurrentAdmin() } }
                .getOrElse { AdminAccessVerification.TemporarilyUnavailable }
            runOnUiThread {
                previewCheckInFlight = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                when (check) {
                    is AdminAccessVerification.Verified -> {
                        val valid = check.identity.id == expectedId && UserSession.isAdminPublicPreviewActive(this)
                        verifiedPreviewAdminId = check.identity.id.takeIf { valid }
                        action.visibility = if (valid) View.VISIBLE else View.GONE
                        if (!valid) UserSession.clearAdminPublicPreview(this)
                        renderAccountCard()
                    }
                    AdminAccessVerification.Denied -> {
                        verifiedPreviewAdminId = null
                        action.visibility = View.GONE
                        UserSession.clearAdminPublicPreview(this)
                        renderAccountCard()
                    }
                    AdminAccessVerification.TemporarilyUnavailable -> {
                        verifiedPreviewAdminId = null
                        action.visibility = View.GONE
                        android.widget.Toast.makeText(this, AdminAccess.connectionMessage(this), android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    private fun returnToAdminDashboard() {
        val expectedId = verifiedPreviewAdminId ?: return
        if (UserSession.adminPreviewReturnLanding(this) != AdminDashboardPolicy.Landing.ADMIN_DASHBOARD ||
            UserSession.getUserId(this) != expectedId
        ) return
        UserSession.clearAdminPublicPreview(this)
        startActivity(Intent(this, AdminDashboardActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        })
        finish()
        ResponsiveUi.applyTabTransition(this)
    }

    private fun setupAccountActions() {
        findViewById<TextView>(R.id.btnAccountAction)
            .setOnClickListener {
                val target = if (UserSession.isAdmin(this)) {
                    AdminAccountActivity::class.java
                } else if (UserSession.isLoggedIn(this)) {
                    AccountActivity::class.java
                } else {
                    LoginActivity::class.java
                }
                startActivity(Intent(this, target))
                ResponsiveUi.applyPageTransition(this)
            }
        findViewById<View>(R.id.btnAccountSettings).setOnClickListener {
            if (!UserSession.isUser(this)) return@setOnClickListener
            startActivity(Intent(this, AccountActivity::class.java))
            ResponsiveUi.applyPageTransition(this)
        }
        findViewById<View>(R.id.btnLogoutMore).setOnClickListener { confirmLogout() }

        findViewById<View>(R.id.btnMyFavorites)
            .setOnClickListener {
                startActivity(Intent(this, FavoritActivity::class.java))
                ResponsiveUi.applyPageTransition(this)
            }

        findViewById<View>(R.id.btnReturnAdminDashboard).setOnClickListener { returnToAdminDashboard() }

        renderAccountCard()
    }

    private fun setupPushPreference() {
        val card = findViewById<View>(R.id.pushSettingsCard)
        val toggle = findViewById<SwitchCompat>(R.id.switchPushNotifications)
        card.visibility = if (UserSession.isAdmin(this)) View.GONE else View.VISIBLE
        toggle.isChecked = PushNotificationManager.enabled(this)
        toggle.setOnCheckedChangeListener { _, checked ->
            if (!checked) {
                PushNotificationManager.setEnabled(this, false)
                PushNotificationManager.requestTokenAndSync(this) { synced ->
                    if (!synced) android.widget.Toast.makeText(this, R.string.notification_push_sync_pending, android.widget.Toast.LENGTH_LONG).show()
                    else android.widget.Toast.makeText(this, R.string.notification_push_disabled, android.widget.Toast.LENGTH_SHORT).show()
                }
            } else if (Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                toggle.isChecked = false
                when (NotificationPermissionPolicy.accountAction(
                    permissionGranted = false,
                    alreadyAttempted = PushNotificationManager.firstHomePermissionAttempted(this),
                    shouldShowRationale = shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)
                )) {
                    NotificationPermissionPolicy.AccountAction.REQUEST_PERMISSION ->
                        pushPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    NotificationPermissionPolicy.AccountAction.OPEN_APP_SETTINGS -> showPushPermissionSettings(toggle)
                    NotificationPermissionPolicy.AccountAction.NO_ACTION -> Unit
                }
            } else {
                PushNotificationManager.setEnabled(this, true)
                PushNotificationManager.requestTokenAndSync(this) { synced ->
                    if (!synced) android.widget.Toast.makeText(this, R.string.notification_push_sync_pending, android.widget.Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun showPushPermissionSettings(anchor: View) {
        Snackbar.make(anchor, R.string.notification_push_permission_settings, Snackbar.LENGTH_LONG)
            .setAction(R.string.notification_push_open_settings) {
                startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                    putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                })
            }
            .show()
    }

    private fun renderAccountCard() {
        val greeting = findViewById<TextView>(R.id.tvAccountGreeting)
        val status = findViewById<TextView>(R.id.tvAccountStatus)
        val action = findViewById<TextView>(R.id.btnAccountAction)
        val settings = findViewById<View>(R.id.btnAccountSettings)
        val favoritesSection = findViewById<View>(R.id.favoritesSection)
        val logout = findViewById<View>(R.id.btnLogoutMore)

        when {
            UserSession.isUser(this) -> {
                val name = UserSession.getName(this)
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?: "Pengguna Bandoora"
                greeting.text = "Halo, $name"
                status.text = "Akun pengguna Bandoora"
                action.visibility = View.GONE
                settings.visibility = View.VISIBLE
                favoritesSection.visibility = View.VISIBLE
                logout.visibility = View.VISIBLE
            }

            UserSession.isAdmin(this) -> {
                val name = UserSession.getName(this)
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?: "Administrator"
                greeting.text = "Halo, $name"
                status.text = "Akun Administrator"
                action.text = "Lihat Akun"
                action.visibility = View.VISIBLE
                settings.visibility = View.GONE
                favoritesSection.visibility = View.GONE
                logout.visibility = View.GONE
            }

            else -> {
                greeting.text = "Jelajahi sebagai Guest"
                status.text = "Kamu sedang menggunakan mode Guest."
                action.text = "Masuk / Daftar"
                action.visibility = View.VISIBLE
                settings.visibility = View.GONE
                favoritesSection.visibility = View.VISIBLE
                logout.visibility = View.GONE
            }
        }
    }

    private fun confirmLogout() {
        if (!UserSession.isUser(this)) return
        AlertDialog.Builder(this)
            .setTitle("Keluar dari akun?")
            .setMessage("Apakah kamu yakin ingin keluar?")
            .setNegativeButton("Batal", null)
            .setPositiveButton("Keluar") { _, _ ->
                val action = findViewById<View>(R.id.btnLogoutMore)
                action.isEnabled = false
                logoutExecutor.execute {
                    val result = runCatching { runBlocking { AuthRepository.logout() } }
                        .getOrElse { LogoutResult.LOCAL_ONLY }
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        startActivity(Intent(this, MainActivity::class.java).apply {
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                            putExtra(
                                MainActivity.EXTRA_AUTH_SUCCESS_EVENT,
                                if (result == LogoutResult.SERVER_ACKNOWLEDGED) MainActivity.AUTH_SUCCESS_LOGOUT
                                else MainActivity.AUTH_LOGOUT_LOCAL_ONLY
                            )
                        })
                        ResponsiveUi.applyMenuTransition(this)
                    }
                }
            }
            .show()
    }

    private fun setupInformationActions() {
        findViewById<View>(R.id.btnAbout)
            .setOnClickListener { openInformation(InformasiActivity.PAGE_ABOUT) }
        findViewById<View>(R.id.btnHelp)
            .setOnClickListener { openInformation(InformasiActivity.PAGE_HELP) }
        findViewById<View>(R.id.btnPrivacy)
            .setOnClickListener { openInformation(InformasiActivity.PAGE_PRIVACY) }
    }

    private fun openInformation(page: String) {
        startActivity(
            Intent(this, InformasiActivity::class.java)
                .putExtra(InformasiActivity.EXTRA_PAGE, page)
        )
        ResponsiveUi.applyPageTransition(this)
    }

    private fun setupNavigation() {
        findViewById<LinearLayout>(R.id.navHome)
            .setOnClickListener {
                MenuNavigation.open(this, MainActivity::class.java)
            }

        findViewById<LinearLayout>(R.id.navDestination)
            .setOnClickListener { openMenu(DestinasiActivity::class.java) }

        findViewById<LinearLayout>(R.id.navRegion)
            .setOnClickListener { openMenu(WilayahActivity::class.java) }

        findViewById<LinearLayout>(R.id.navCategory)
            .setOnClickListener { openMenu(KategoriActivity::class.java) }

        findViewById<LinearLayout>(R.id.navMore)
            .setOnClickListener { scrollView.smoothScrollTo(0, 0) }
    }

    private fun openMenu(target: Class<out AppCompatActivity>) {
        MenuNavigation.open(this, target)
    }
}
