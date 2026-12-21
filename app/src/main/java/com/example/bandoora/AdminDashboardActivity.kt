package com.example.bandoora

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.runBlocking
import java.util.concurrent.Executors

class AdminDashboardActivity : AppCompatActivity() {
    private val executor = Executors.newSingleThreadExecutor()
    private val repository = AdminDashboardRepository()
    private var requestInFlight = false
    private var scroll: ScrollView? = null
    private var verifiedDashboardIdentity: VerifiedIdentity? = null
    private val mediaRepository by lazy { AdminDestinationMediaRepository() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ResponsiveUi.configureMenuTransitions(this)
        setContentView(R.layout.activity_admin_dashboard)
        scroll = findViewById(R.id.adminDashboardScroll)
        ResponsiveUi.applyEdgeToEdgeWithBottomNav(this, scroll!!, findViewById(R.id.adminBottomNavigation))
        AdminNavigation.bind(this, "DASHBOARD")
        findViewById<View>(R.id.btnAdminRetry).setOnClickListener { loadDashboard() }
        findViewById<View>(R.id.btnAdminAddDestination).setOnClickListener { openAddWizard() }
        findViewById<View>(R.id.btnAdminManageDestinations).setOnClickListener { openDestinations(AdminDestinationPolicy.Status.ALL) }
        findViewById<View>(R.id.btnAdminManageFeatured).setOnClickListener { openFeatured() }
        findViewById<View>(R.id.btnAdminManageMedia).setOnClickListener { openMedia() }
        findViewById<View>(R.id.btnAdminPublicPreview).setOnClickListener { openPublicPreview() }
        bindStatisticCard(R.id.cardAdminTotal, "Semua wisata", AdminDestinationPolicy.Status.ALL)
        bindStatisticCard(R.id.cardAdminPublished, "Wisata dipublikasikan", AdminDestinationPolicy.Status.PUBLISHED)
        bindStatisticCard(R.id.cardAdminDraft, "Wisata draft", AdminDestinationPolicy.Status.DRAFT)
        bindStatisticCard(R.id.cardAdminHidden, "Wisata disembunyikan", AdminDestinationPolicy.Status.HIDDEN)
        bindStatisticCard(R.id.cardAdminArchived, "Wisata diarsipkan", AdminDestinationPolicy.Status.ARCHIVED)
    }

    override fun onResume() {
        super.onResume()
        loadDashboard()
    }

    fun reverifyFromNavigation() = loadDashboard()

    override fun onDestroy() {
        executor.shutdownNow()
        super.onDestroy()
    }

    private fun loadDashboard() {
        if (requestInFlight || isFinishing || isDestroyed) return
        requestInFlight = true
        renderLoading()
        executor.execute {
            val result = runCatching {
                runBlocking {
                    when (val access = AdminAccess.verifyCurrentAdmin()) {
                        is AdminAccessVerification.Verified -> {
                            if (CleanupWorkerAttemptPolicy.mayAttempt(System.currentTimeMillis())) {
                                mediaRepository.invokeCleanupWorker(5)
                            }
                            DashboardLoad.Loaded(access.identity, repository.load())
                        }
                        AdminAccessVerification.TemporarilyUnavailable -> DashboardLoad.Retry
                        AdminAccessVerification.Denied -> DashboardLoad.Denied
                    }
                }
            }.getOrElse { DashboardLoad.Retry }
            runOnUiThread {
                requestInFlight = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                when (result) {
                    DashboardLoad.Denied -> { verifiedDashboardIdentity = null; AdminAccess.returnToPublicHome(this) }
                    DashboardLoad.Retry -> renderError()
                    is DashboardLoad.Loaded -> {
                        verifiedDashboardIdentity = result.identity
                        findViewById<TextView>(R.id.tvAdminGreeting).text =
                            "Halo, ${result.identity.displayName.trim().takeIf(String::isNotEmpty) ?: "Administrator"}"
                        when (val read = result.read) {
                            is AdminDashboardRead.Success -> renderData(read.data)
                            AdminDashboardRead.Unavailable -> renderError()
                        }
                    }
                }
                if (intent.getStringExtra(MainActivity.EXTRA_AUTH_SUCCESS_EVENT) == MainActivity.AUTH_SUCCESS_LOGIN) {
                    intent.removeExtra(MainActivity.EXTRA_AUTH_SUCCESS_EVENT)
                    Snackbar.make(scroll!!, getString(R.string.auth_login_success), Snackbar.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun renderLoading() {
        findViewById<View>(R.id.adminLoadingState).visibility = View.VISIBLE
        findViewById<View>(R.id.adminDashboardContent).visibility = View.GONE
        findViewById<View>(R.id.adminErrorState).visibility = View.GONE
    }

    private fun renderError() {
        verifiedDashboardIdentity = null
        findViewById<View>(R.id.adminLoadingState).visibility = View.GONE
        findViewById<View>(R.id.adminDashboardContent).visibility = View.GONE
        findViewById<View>(R.id.adminErrorState).visibility = View.VISIBLE
        findViewById<TextView>(R.id.tvAdminErrorDescription).text = AdminAccess.connectionMessage(this)
    }

    private fun renderData(data: AdminDashboardData) {
        findViewById<View>(R.id.adminLoadingState).visibility = View.GONE
        findViewById<View>(R.id.adminErrorState).visibility = View.GONE
        findViewById<View>(R.id.adminDashboardContent).visibility = View.VISIBLE
        val stats = data.statistics
        findViewById<View>(R.id.tvAdminDestinationsEmpty).visibility = if (stats.total == 0) View.VISIBLE else View.GONE
        findViewById<TextView>(R.id.tvAdminTotal).text = stats.total.toString()
        findViewById<TextView>(R.id.tvAdminPublished).text = stats.published.toString()
        findViewById<TextView>(R.id.tvAdminDraft).text = stats.draft.toString()
        findViewById<TextView>(R.id.tvAdminHidden).text = stats.hidden.toString()
        findViewById<TextView>(R.id.tvAdminArchived).text = stats.archived.toString()
        val details = buildList {
            if (stats.other > 0) add("${stats.other} status lainnya")
        }
        findViewById<TextView>(R.id.tvAdminSupplementaryStats).apply {
            text = details.joinToString(" · ")
            visibility = if (details.isEmpty()) View.GONE else View.VISIBLE
        }
        val list = findViewById<LinearLayout>(R.id.adminActivityList)
        list.removeAllViews()
        findViewById<View>(R.id.tvAdminActivityEmpty).visibility = if (data.recentActivity.isEmpty()) View.VISIBLE else View.GONE
        data.recentActivity.forEach { item ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(12), dp(14), dp(12))
                background = getDrawable(R.drawable.bg_card)
            }
            card.addView(TextView(this).apply {
                text = "${item.action} · ${item.entity}"
                setTextColor(getColor(R.color.cocoa_dark))
                textSize = 13f
                setTypeface(null, android.graphics.Typeface.BOLD)
            })
            card.addView(TextView(this).apply {
                text = item.occurredAt
                setTextColor(getColor(R.color.text_secondary))
                textSize = 11f
                setPadding(0, dp(5), 0, 0)
            })
            list.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        }
    }

    private fun openPublicPreview() {
        val identity = verifiedDashboardIdentity ?: return
        if (!UserSession.beginAdminPublicPreview(this, identity)) return
        startActivity(Intent(this, MainActivity::class.java))
        ResponsiveUi.applyPageTransition(this)
    }

    private fun openModule(module: String) {
        startActivity(Intent(this, AdminPlaceholderActivity::class.java)
            .putExtra(AdminPlaceholderActivity.EXTRA_MODULE, module)
            .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        ResponsiveUi.applyPageTransition(this)
    }

    private fun openFeatured() {
        startActivity(Intent(this, AdminFeaturedActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_NO_ANIMATION))
        ResponsiveUi.applyTabTransition(this)
    }

    private fun openMedia() {
        startActivity(Intent(this, AdminReferenceMediaActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_NO_ANIMATION))
        ResponsiveUi.applyTabTransition(this)
    }

    private fun openAddWizard() {
        // A discarded wizard must never be reordered back into view with stale form state.
        startActivity(Intent(this, AdminDestinationCreateActivity::class.java))
        ResponsiveUi.applyPageTransition(this)
    }

    private fun bindStatisticCard(viewId: Int, label: String, status: AdminDestinationPolicy.Status) {
        findViewById<View>(viewId).apply {
            isClickable = true
            isFocusable = true
            foreground = getDrawable(android.R.drawable.list_selector_background)
            contentDescription = "$label, ketuk untuk membuka daftar"
            setOnClickListener { openDestinations(AdminDestinationPolicy.dashboardStatus(status)) }
        }
    }

    private fun openDestinations(status: AdminDestinationPolicy.Status) {
        startActivity(Intent(this, AdminDestinationsActivity::class.java)
            .putExtra(AdminDestinationsActivity.EXTRA_RESET_FILTERS, true)
            .putExtra(AdminDestinationsActivity.EXTRA_STATUS, status.wire)
            .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_NO_ANIMATION))
        ResponsiveUi.applyTabTransition(this)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}

/** Avoid worker invocation loops when Dashboard is revisited repeatedly in one process. */
object CleanupWorkerAttemptPolicy {
    @Volatile private var lastAttemptAt = 0L
    @Synchronized fun mayAttempt(nowMs: Long, minimumIntervalMs: Long = 5 * 60 * 1000L): Boolean {
        if (nowMs < 0 || nowMs - lastAttemptAt < minimumIntervalMs) return false
        lastAttemptAt = nowMs
        return true
    }
}

class AdminPlaceholderActivity : AppCompatActivity() {
    private val executor = Executors.newSingleThreadExecutor()
    private var verificationInFlight = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent.getStringExtra(EXTRA_MODULE) == MODULE_ADD) {
            startActivity(Intent(this, AdminDestinationCreateActivity::class.java))
            finish()
            return
        }
        ResponsiveUi.configureMenuTransitions(this)
        setContentView(R.layout.activity_admin_placeholder)
        ResponsiveUi.applyEdgeToEdgeWithBottomNav(this, findViewById(R.id.adminPlaceholderScroll), findViewById(R.id.adminBottomNavigation))
        renderModule()
        AdminNavigation.bind(this, activeTabForModule(intent.getStringExtra(EXTRA_MODULE)))
        findViewById<View>(R.id.btnAdminPlaceholderHome).setOnClickListener { openDashboard() }
    }

    override fun onResume() {
        super.onResume()
        if (verificationInFlight || isFinishing || isDestroyed) return
        verificationInFlight = true
        executor.execute {
            val check = runCatching { runBlocking { AdminAccess.verifyCurrentAdmin() } }
                .getOrElse { AdminAccessVerification.TemporarilyUnavailable }
            runOnUiThread {
                verificationInFlight = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                when (check) {
                    is AdminAccessVerification.Verified -> Unit
                    AdminAccessVerification.Denied -> AdminAccess.returnToPublicHome(this)
                    AdminAccessVerification.TemporarilyUnavailable -> Snackbar.make(
                        findViewById(R.id.adminPlaceholderScroll),
                        AdminAccess.connectionMessage(this), Snackbar.LENGTH_LONG
                    ).setAction("Coba lagi") { verifyPlaceholderAccess() }.show()
                }
            }
        }
    }

    private fun verifyPlaceholderAccess() {
        if (verificationInFlight || isFinishing || isDestroyed) return
        verificationInFlight = true
        executor.execute {
            val check = runCatching { runBlocking { AdminAccess.verifyCurrentAdmin() } }
                .getOrElse { AdminAccessVerification.TemporarilyUnavailable }
            runOnUiThread {
                verificationInFlight = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                when (check) {
                    is AdminAccessVerification.Verified -> Unit
                    AdminAccessVerification.Denied -> AdminAccess.returnToPublicHome(this)
                    AdminAccessVerification.TemporarilyUnavailable -> Snackbar.make(
                        findViewById(R.id.adminPlaceholderScroll),
                        AdminAccess.connectionMessage(this), Snackbar.LENGTH_LONG
                    ).setAction("Coba lagi") { verifyPlaceholderAccess() }.show()
                }
            }
        }
    }

    override fun onDestroy() {
        executor.shutdownNow()
        super.onDestroy()
    }

    private fun renderModule() {
        val module = intent.getStringExtra(EXTRA_MODULE)
        val (title, message) = when (module) {
            MODULE_ADD -> "Tambah Wisata" to "Gunakan wizard untuk menambahkan draft wisata."
            MODULE_DESTINATIONS -> "Kelola Wisata" to "Daftar dan detail wisata tersedia melalui menu Wisata."
            MODULE_MEDIA -> "Kelola Media" to "Pengelolaan media belum tersedia. Belum ada perubahan data."
            else -> "Panel Administrator" to "Pilih bagian pengelolaan dari navigasi administrator."
        }
        findViewById<TextView>(R.id.tvAdminPlaceholderTitle).text = title
        findViewById<TextView>(R.id.tvAdminPlaceholderMessage).text = message
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        renderModule()
        AdminNavigation.bind(this, activeTabForModule(intent.getStringExtra(EXTRA_MODULE)))
    }

    private fun activeTabForModule(module: String?): String = when (module) {
        MODULE_DESTINATIONS, MODULE_ADD -> "DESTINATIONS"
        else -> "DASHBOARD"
    }

    private fun openDashboard() {
        startActivity(Intent(this, AdminDashboardActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        finish()
    }

    companion object {
        const val EXTRA_MODULE = "admin_module"
        const val MODULE_ADD = "ADD"
        const val MODULE_DESTINATIONS = "DESTINATIONS"
        const val MODULE_MEDIA = "MEDIA"
    }
}

private sealed interface DashboardLoad {
    data class Loaded(val identity: VerifiedIdentity, val read: AdminDashboardRead) : DashboardLoad
    data object Retry : DashboardLoad
    data object Denied : DashboardLoad
}
