package com.example.bandoora

import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.launch

class NotificationActivity : AppCompatActivity() {
    companion object {
        const val EXTRA_EVENT_ID = "notification_event_id"
        const val EXTRA_DESTINATION_ID = "notification_destination_id"
    }
    private val repository = NotificationRepository()
    private lateinit var list: LinearLayout
    private lateinit var state: TextView
    private lateinit var progress: ProgressBar
    private lateinit var retry: Button
    private var feed: List<NotificationEvent> = emptyList()
    private var hasError = false
    private val adminPreview: Boolean get() = UserSession.isAdminPublicPreviewActive(this)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (UserSession.isAdmin(this) && !adminPreview) { finish(); return }
        setContentView(R.layout.activity_notifications)
        // The toolbar is a sibling of the list ScrollView. Insets belong on the
        // full screen root so the toolbar moves below the status bar and the
        // content viewport still ends above the navigation bar exactly once.
        ResponsiveUi.applyEdgeToEdge(this, findViewById(R.id.notificationRoot), maxWidthDp = 840)
        list = findViewById(R.id.notificationList)
        state = findViewById(R.id.tvNotificationState)
        progress = findViewById(R.id.pbNotifications)
        retry = findViewById(R.id.btnNotificationRetry)
        findViewById<View>(R.id.btnNotificationBack).setOnClickListener { finish() }
        findViewById<View>(R.id.btnNotificationMarkAll).apply {
            visibility = if (adminPreview || UserSession.isAdmin(this@NotificationActivity)) View.GONE else View.VISIBLE
            setOnClickListener {
                NotificationReadStateStore.markAllRead(this@NotificationActivity, feed)
                renderFeed()
            }
        }
        retry.setOnClickListener { loadFeed() }
        val tappedEventId = intent.getStringExtra(EXTRA_EVENT_ID)
        val tappedDestinationId = intent.getStringExtra(EXTRA_DESTINATION_ID)
        if (!tappedEventId.isNullOrBlank() && !tappedDestinationId.isNullOrBlank()) {
            if (!UserSession.isAdmin(this)) NotificationReadStateStore.markRead(this, tappedEventId)
            openDestination(tappedDestinationId)
        }
        loadFeed()
    }

    override fun onResume() {
        super.onResume()
        if (::list.isInitialized) renderFeed()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val destinationId = intent.getStringExtra(EXTRA_DESTINATION_ID)
        val eventId = intent.getStringExtra(EXTRA_EVENT_ID)
        if (!destinationId.isNullOrBlank() && !eventId.isNullOrBlank()) {
            if (!UserSession.isAdmin(this)) NotificationReadStateStore.markRead(this, eventId)
            openDestination(destinationId)
        }
    }

    private fun loadFeed() {
        hasError = false
        progress.visibility = View.VISIBLE
        retry.visibility = View.GONE
        state.setText(R.string.notification_loading)
        state.visibility = View.VISIBLE
        lifecycleScope.launch {
            when (val result = repository.fetch(this@NotificationActivity)) {
                is NotificationFeedRead.Ready -> {
                    feed = result.events
                    progress.visibility = View.GONE
                    retry.visibility = View.GONE
                    val stateMessage = when {
                        result.offline -> getString(R.string.notification_offline_cached)
                        result.fromCache -> getString(R.string.notification_cached)
                        else -> ""
                    }
                    state.text = stateMessage
                    state.visibility = if (stateMessage.isEmpty()) View.GONE else View.VISIBLE
                    renderFeed()
                }
                NotificationFeedRead.NotConfigured -> showFailure(getString(R.string.notification_not_configured))
                NotificationFeedRead.Failed -> showFailure(getString(R.string.notification_load_failed))
            }
        }
    }

    private fun showFailure(message: String) {
        hasError = true
        progress.visibility = View.GONE
        state.text = message
        state.visibility = View.VISIBLE
        retry.visibility = View.VISIBLE
        feed = emptyList()
        renderFeed()
    }

    private fun renderFeed() {
        if (!::list.isInitialized) return
        list.removeAllViews()
        val empty = TextView(this).apply {
            text = getString(R.string.notification_empty)
            textSize = 14f
            setTextColor(getColor(R.color.text_secondary))
            gravity = Gravity.CENTER
            setPadding(20, 36, 20, 36)
        }
        if (feed.isEmpty()) { if (!hasError) list.addView(empty); return }
        val readOnly = adminPreview || UserSession.isAdmin(this)
        NotificationCenterPolicy.rows(feed, NotificationReadStateStore.readIds(this), readOnly)
            .forEach { row -> list.addView(createRow(row.event, row.isRead)) }
        findViewById<View>(R.id.btnNotificationMarkAll).visibility =
            if (adminPreview || UserSession.isAdmin(this)) View.GONE else View.VISIBLE
    }

    private fun createRow(event: NotificationEvent, isRead: Boolean): View {
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(14, 14, 14, 14)
            background = getDrawable(
                if (isRead) R.drawable.bg_card else R.drawable.bg_notification_unread
            )
            val params = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = 10 }
            layoutParams = params
            val icon = ImageView(this@NotificationActivity).apply {
                val kind = NotificationCenterPolicy.iconForEventType(event.eventType)
                val (iconRes, descriptionRes) = when (kind) {
                    NotificationCenterPolicy.IconKind.DESTINATION ->
                        R.drawable.ic_notification_destination to R.string.notification_type_published
                    NotificationCenterPolicy.IconKind.FEATURED ->
                        R.drawable.ic_admin_featured to R.string.notification_type_featured
                    NotificationCenterPolicy.IconKind.GENERIC ->
                        R.drawable.ic_notification_info to R.string.notification_type_description
                }
                setImageResource(iconRes)
                contentDescription = getString(descriptionRes)
                layoutParams = LinearLayout.LayoutParams(dp(28), dp(28)).apply {
                    marginEnd = dp(12)
                    gravity = Gravity.TOP
                }
            }
            addView(icon)
            val textColumn = LinearLayout(this@NotificationActivity).apply { orientation = LinearLayout.VERTICAL }
            val title = TextView(this@NotificationActivity).apply {
                text = event.title
                textSize = 14f
                setTextColor(getColor(R.color.cocoa_dark))
                setTypeface(typeface, if (isRead) android.graphics.Typeface.NORMAL else android.graphics.Typeface.BOLD)
            }
            val message = TextView(this@NotificationActivity).apply {
                text = event.message
                textSize = 12f
                setTextColor(getColor(R.color.text_primary))
                setPadding(0, dp(3), 0, dp(4))
            }
            val timestamp = TextView(this@NotificationActivity).apply {
                text = NotificationTimestampFormatter.format(event.createdAt)
                    ?: getString(R.string.notification_timestamp_unavailable)
                textSize = 10f
                setTextColor(getColor(R.color.text_secondary))
            }
            textColumn.addView(title); textColumn.addView(message); textColumn.addView(timestamp)
            addView(textColumn, LinearLayout.LayoutParams(0, -2, 1f))
            isClickable = true
            isFocusable = true
            ResponsiveUi.applyCardTouchFeedback(this)
            setOnClickListener { openEvent(event) }
        }
    }

    private fun openEvent(event: NotificationEvent) {
        if (!adminPreview && !UserSession.isAdmin(this)) {
            NotificationReadStateStore.markRead(this, event.id)
            renderFeed()
        }
        openDestination(event.destinationId)
    }

    private fun openDestination(destinationId: String) {
        lifecycleScope.launch {
            DestinationRepository.refreshIfStale(this@NotificationActivity, force = true)
            val current = DestinationRepository.state.value as? DestinationDataState.Ready
            val destination = if (current != null && !current.fromCache &&
                NotificationCenterPolicy.canNavigateTo(destinationId, current.snapshot.destinations.map { it.id }.toSet())
            ) DestinationRepository.findPublicById(destinationId) else null
            if (destination == null) {
                Snackbar.make(findViewById(R.id.notificationRoot), R.string.notification_destination_unavailable, Snackbar.LENGTH_LONG).show()
            } else {
                startActivity(Intent(this@NotificationActivity, DetailWisataActivity::class.java)
                    .putExtra(DetailWisataActivity.EXTRA_DESTINATION_ID, destination.id))
                ResponsiveUi.applyPageTransition(this@NotificationActivity)
            }
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
