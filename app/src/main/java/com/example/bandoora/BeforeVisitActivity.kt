package com.example.bandoora

import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

class BeforeVisitActivity : AppCompatActivity() {
    companion object {
        const val EXTRA_DESTINATION_ID = "extra_before_visit_destination_id"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getStringExtra(EXTRA_DESTINATION_ID)?.trim().orEmpty()
        val destination = DestinationRepository.findPublicById(id) ?: run { finish(); return }
        ResponsiveUi.configurePageTransitions(this)
        setContentView(R.layout.activity_before_visit)
        val scroll = findViewById<View>(R.id.beforeVisitScroll)
        ResponsiveUi.applyEdgeToEdge(this, scroll, maxWidthDp = 720)
        findViewById<TextView>(R.id.btnBackBeforeVisit).setOnClickListener {
            finish()
            ResponsiveUi.applyPageTransition(this, isClosing = true)
        }
        findViewById<TextView>(R.id.tvBeforeVisitDestination).text = destination.nama

        val summary = BeforeVisitSummaryPolicy.from(destination)
        bindValue(R.id.tvBeforeVisitLocation, summary.location)
        bindValue(R.id.tvBeforeVisitPrice, summary.admissionPrice)
        bindValue(R.id.tvBeforeVisitStatus, summary.operatingStatus)
        bindValue(R.id.tvBeforeVisitHours, summary.openingHours)
        val facilities = findViewById<LinearLayout>(R.id.beforeVisitFacilities)
        facilities.removeAllViews()
        if (summary.facilities.isEmpty()) {
            addFacility(facilities, "Informasi fasilitas belum dikonfirmasi oleh Admin.")
        } else {
            summary.facilities.forEach { addFacility(facilities, it) }
        }
    }

    private fun bindValue(id: Int, value: String) {
        findViewById<TextView>(id).text = value
    }

    private fun addFacility(container: LinearLayout, value: String) {
        container.addView(TextView(this).apply {
            text = "• $value"
            textSize = 13f
            setTextColor(getColor(R.color.text_primary))
            setPadding(0, dp(3), 0, dp(3))
        })
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
