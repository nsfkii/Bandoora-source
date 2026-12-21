package com.example.bandoora

import androidx.appcompat.app.AppCompatActivity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.TypedValue
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat

class InformasiActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_PAGE = "extra_information_page"
        const val PAGE_ABOUT = "about"
        const val PAGE_HELP = "help"
        const val PAGE_PRIVACY = "privacy"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ResponsiveUi.configurePageTransitions(this)

        val content = InformationPages.get(intent.getStringExtra(EXTRA_PAGE))
        if (content == null) {
            finish()
            return
        }

        setContentView(R.layout.activity_informasi)
        ResponsiveUi.applyEdgeToEdge(
            this,
            findViewById<ScrollView>(R.id.informationScroll),
            maxWidthDp = 720
        )

        findViewById<TextView>(R.id.tvInformationTitle).text = content.title
        findViewById<View>(R.id.informationBranding).visibility = if (content.showBranding) View.VISIBLE else View.GONE
        val sectionHost = findViewById<LinearLayout>(R.id.informationSections)
        content.sections.forEach { section ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(14), dp(16), dp(14))
                background = ContextCompat.getDrawable(this@InformasiActivity, R.drawable.bg_card)
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) }
            }
            card.addView(TextView(this).apply {
                text = section.title
                setTextColor(ContextCompat.getColor(this@InformasiActivity, R.color.cocoa_dark))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            })
            card.addView(TextView(this).apply {
                text = section.body
                setTextColor(ContextCompat.getColor(this@InformasiActivity, R.color.text_primary))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setLineSpacing(dp(3).toFloat(), 1f)
                setPadding(0, dp(7), 0, 0)
            })
            sectionHost.addView(card)
        }
        content.contacts.forEach { group ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(14), dp(16), dp(12))
                background = ContextCompat.getDrawable(this@InformasiActivity, R.drawable.bg_card)
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) }
            }
            card.addView(TextView(this).apply {
                text = group.title
                setTextColor(ContextCompat.getColor(this@InformasiActivity, R.color.cocoa_dark))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            })
            group.emailResourceIds.forEach { emailRes ->
                val address = getString(emailRes)
                card.addView(TextView(this).apply {
                    text = address
                    contentDescription = "Kirim email ke $address"
                    isClickable = true
                    isFocusable = true
                    foreground = ContextCompat.getDrawable(this@InformasiActivity, android.R.drawable.list_selector_background)
                    minHeight = dp(48)
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    setTextColor(ContextCompat.getColor(this@InformasiActivity, R.color.cocoa))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    setOnClickListener { openEmail(address) }
                })
            }
            sectionHost.addView(card)
        }
        if (content.showBranding) {
            @Suppress("DEPRECATION")
            val version = packageManager.getPackageInfo(packageName, 0).versionName
            if (!version.isNullOrBlank()) findViewById<TextView>(R.id.tvInformationVersion).apply {
                text = getString(R.string.app_version_label, version)
                visibility = View.VISIBLE
            }
        }
        findViewById<TextView>(R.id.btnBackInformation)
            .setOnClickListener {
                finish()
                ResponsiveUi.applyPageTransition(this, isClosing = true)
            }
    }

    private fun openEmail(address: String) {
        val intent = Intent(Intent.ACTION_SENDTO, Uri.fromParts("mailto", address, null)).apply {
            putExtra(Intent.EXTRA_EMAIL, arrayOf(address))
        }
        if (intent.resolveActivity(packageManager) == null) {
            Toast.makeText(this, R.string.email_app_unavailable, Toast.LENGTH_SHORT).show()
            return
        }
        runCatching { startActivity(Intent.createChooser(intent, getString(R.string.email_chooser_title))) }
            .onFailure { Toast.makeText(this, R.string.email_app_unavailable, Toast.LENGTH_SHORT).show() }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
