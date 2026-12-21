package com.example.bandoora

import android.app.Activity
import android.content.Intent
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

object AdminNavigation {
    private data class Item(val view: Int, val icon: Int, val label: Int, val target: Class<out Activity>, val module: String? = null)

    fun bind(activity: AppCompatActivity, active: String) {
        val items = listOf(
            Item(R.id.navAdminDashboard, R.id.iconAdminDashboard, R.id.labelAdminDashboard, AdminDashboardActivity::class.java),
            Item(R.id.navAdminDestinations, R.id.iconAdminDestinations, R.id.labelAdminDestinations, AdminDestinationsActivity::class.java),
            Item(R.id.navAdminFeatured, R.id.iconAdminFeatured, R.id.labelAdminFeatured, AdminFeaturedActivity::class.java),
            Item(R.id.navAdminAccount, R.id.iconAdminAccount, R.id.labelAdminAccount, AdminAccountActivity::class.java)
        )
        items.forEach { item ->
            val tab = when {
                item.target == AdminDashboardActivity::class.java -> AdminDashboardPolicy.Tab.DASHBOARD
                item.target == AdminDestinationsActivity::class.java -> AdminDashboardPolicy.Tab.DESTINATIONS
                item.target == AdminFeaturedActivity::class.java -> AdminDashboardPolicy.Tab.FEATURED
                else -> AdminDashboardPolicy.Tab.ACCOUNT
            }
            val selected = AdminDashboardPolicy.selectedTab(active, tab)
            activity.findViewById<View>(item.view).apply {
                isSelected = selected
                setOnClickListener {
                    if (activity.javaClass == item.target &&
                        (item.module == null || activity.intent.getStringExtra(AdminPlaceholderActivity.EXTRA_MODULE) == item.module)
                    ) {
                        when (activity) {
                            is AdminDashboardActivity -> activity.reverifyFromNavigation()
                            is AdminDestinationsActivity -> activity.reverifyFromNavigation()
                            is AdminAccountActivity -> activity.reverifyFromNavigation()
                            is AdminFeaturedActivity -> activity.reverifyFromNavigation()
                        }
                        return@setOnClickListener
                    }
                    val navigate = {
                        val next = Intent(activity, item.target)
                            .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_NO_ANIMATION)
                        item.module?.let { next.putExtra(AdminPlaceholderActivity.EXTRA_MODULE, it) }
                        activity.startActivity(next)
                        ResponsiveUi.applyTabTransition(activity)
                    }
                    if (activity is AdminDestinationCreateActivity) activity.confirmAbandon(navigate) else navigate()
                }
            }
            val color = activity.getColor(if (selected) R.color.cocoa else R.color.text_secondary)
            activity.findViewById<ImageView>(item.icon).setColorFilter(color)
            activity.findViewById<TextView>(item.label).setTextColor(color)
        }
    }
}
