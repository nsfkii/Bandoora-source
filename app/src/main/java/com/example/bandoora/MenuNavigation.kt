package com.example.bandoora

import android.app.Activity
import android.content.Intent

/** Keeps one reusable instance of each primary menu Activity in the current task. */
object MenuNavigation {

    fun open(
        activity: Activity,
        destination: Class<out Activity>,
        configureIntent: Intent.() -> Unit = {}
    ) {
        val intent = Intent(activity, destination).apply {
            addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
            configureIntent()
        }
        activity.startActivity(intent)
        ResponsiveUi.applyTabTransition(activity)
    }
}
