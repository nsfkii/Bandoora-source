package com.example.bandoora

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.launch

data class DestinationDataNotice(val title: String, val description: String, val action: String)

object DestinationDataPresentation {
    fun notice(state: DestinationDataState): DestinationDataNotice? = when (state) {
        DestinationDataState.Loading -> null
        is DestinationDataState.Unavailable -> if (state.offline) {
            DestinationDataNotice("Kamu sedang offline", "Belum ada data destinasi tersimpan. Sambungkan ke internet lalu coba lagi.", "Coba lagi")
        } else DestinationDataNotice("Destinasi belum tersedia", "Data destinasi belum dapat dimuat. Silakan coba lagi.", "Coba lagi")
        is DestinationDataState.Ready -> when {
            state.offline -> DestinationDataNotice("Kamu sedang offline", "Menampilkan data terakhir yang tersedia.", "Coba lagi")
            state.refreshProblem != null -> DestinationDataNotice("Data belum diperbarui", "Menampilkan data terakhir yang tersedia.", "Coba lagi")
            else -> null
        }
    }

    fun compactDisclosure(state: DestinationDataState): String = when {
        state is DestinationDataState.Ready && state.offline -> " • data terakhir (offline)"
        state is DestinationDataState.Ready && state.refreshProblem != null -> " • data belum diperbarui"
        else -> ""
    }
}

object DestinationRetryPolicy {
    enum class Start { START, IGNORE_DUPLICATE, NO_VALIDATED_CONNECTION }
    enum class Result { SUCCESS, NEEDS_RETRY }
    fun start(inFlight: Boolean, validatedInternet: Boolean): Start = when {
        inFlight -> Start.IGNORE_DUPLICATE
        !validatedInternet -> Start.NO_VALIDATED_CONNECTION
        else -> Start.START
    }
    fun result(state: DestinationDataState): Result =
        if (state is DestinationDataState.Ready && !state.fromCache && !state.refreshing && !state.offline && state.refreshProblem == null) Result.SUCCESS
        else Result.NEEDS_RETRY
}

fun AppCompatActivity.observeDestinationData(onState: (DestinationDataState) -> Unit) {
    lifecycleScope.launch {
        repeatOnLifecycle(Lifecycle.State.STARTED) { DestinationRepository.state.collect(onState) }
    }
}

/** Inline cache banner; its adjacent real ProgressBar is driven by the same retry lifecycle. */
fun ScrollView.installDestinationDataBanner(activity: AppCompatActivity): TextView? {
    val content = getChildAt(0) as? ViewGroup ?: return null
    val wrapper = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(activity.dpData(12), activity.dpData(9), activity.dpData(12), activity.dpData(9))
        setBackgroundResource(R.drawable.bg_card)
    }
    val banner = TextView(activity).apply {
        visibility = View.GONE
        textSize = 12f
        setTextColor(ContextCompat.getColor(activity, R.color.cocoa_dark))
        isClickable = true
        isFocusable = true
        contentDescription = "Status data destinasi; ketuk untuk mencoba memperbarui"
    }
    val progress = retrySpinner(activity).apply { visibility = View.GONE }
    wrapper.addView(banner, LinearLayout.LayoutParams(0, -2, 1f))
    wrapper.addView(progress, LinearLayout.LayoutParams(activity.dpData(24), activity.dpData(24)).apply { leftMargin = activity.dpData(8) })
    content.addView(wrapper, 0)
    banner.setOnClickListener { activity.requestDestinationRetry(banner, progress, wrapper) }
    return banner
}

fun TextView.renderDestinationDataState(state: DestinationDataState) {
    val wrapper = parent as? ViewGroup
    val progress = wrapper?.let { findRetrySpinner(it) }
    val pending = tag == RETRY_PENDING
    val notice = DestinationDataPresentation.notice(state)
    val refreshing = state is DestinationDataState.Ready && state.refreshing
    if (pending || refreshing) {
        text = "Memperbarui data destinasi..."
        visibility = View.VISIBLE
        isEnabled = false
        progress?.visibility = View.VISIBLE
        wrapper?.visibility = View.VISIBLE
        return
    }
    progress?.visibility = View.GONE
    isEnabled = true
    if (notice == null) {
        text = ""
        visibility = View.GONE
        wrapper?.visibility = View.GONE
    } else {
        text = "${notice.title}\n${notice.description} ${notice.action}"
        visibility = View.VISIBLE
        wrapper?.visibility = View.VISIBLE
    }
}

fun View.renderHomeDestinationDataState(state: DestinationDataState) {
    val notice = DestinationDataPresentation.notice(state)
    val button = findViewById<TextView>(R.id.btnDestinationDataRetry)
    val progress = findViewById<ProgressBar>(R.id.pbDestinationDataRetry)
    val pending = button?.tag == RETRY_PENDING
    val refreshing = state is DestinationDataState.Ready && state.refreshing
    if (pending || refreshing) {
        visibility = View.VISIBLE
        findViewById<TextView>(R.id.tvDestinationDataTitle).text = "Memperbarui data destinasi..."
        findViewById<TextView>(R.id.tvDestinationDataDescription).text = ""
        button?.isEnabled = false
        progress?.visibility = View.VISIBLE
        return
    }
    progress?.visibility = View.GONE
    button?.isEnabled = true
    if (notice == null) {
        visibility = View.GONE
        return
    }
    visibility = View.VISIBLE
    findViewById<TextView>(R.id.tvDestinationDataTitle).text = notice.title
    findViewById<TextView>(R.id.tvDestinationDataDescription).text = "${notice.description} ${notice.action}"
    button?.text = notice.action
}

fun AppCompatActivity.bindDestinationRetry(button: TextView, progress: ProgressBar, anchor: View = button) {
    button.setOnClickListener { requestDestinationRetry(button, progress, anchor) }
}

private fun AppCompatActivity.requestDestinationRetry(button: TextView, progress: ProgressBar, anchor: View) {
    val start = DestinationRetryPolicy.start(button.tag == RETRY_PENDING, DestinationRepository.hasValidatedInternet(this))
    when (start) {
        DestinationRetryPolicy.Start.IGNORE_DUPLICATE -> return
        DestinationRetryPolicy.Start.NO_VALIDATED_CONNECTION -> {
            Snackbar.make(anchor, "Koneksi internet tidak tersedia.", Snackbar.LENGTH_SHORT).show()
            return
        }
        DestinationRetryPolicy.Start.START -> Unit
    }
    button.tag = RETRY_PENDING
    button.isEnabled = false
    button.text = "Memperbarui..."
    progress.visibility = View.VISIBLE
    val job = refreshPublicDestinations(force = true)
    job.invokeOnCompletion {
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            button.tag = null
            progress.visibility = View.GONE
            val state = DestinationRepository.state.value
            if (anchor.id == R.id.homeDestinationDataIndicator) anchor.renderHomeDestinationDataState(state)
            else button.renderDestinationDataState(state)
            if (DestinationRetryPolicy.result(state) == DestinationRetryPolicy.Result.NEEDS_RETRY) {
                val message = if (!DestinationRepository.hasValidatedInternet(this)) "Koneksi internet tidak tersedia." else "Data belum berhasil diperbarui. Coba lagi."
                Snackbar.make(anchor, message, Snackbar.LENGTH_SHORT).show()
            }
        }
    }
}

private fun findRetrySpinner(group: ViewGroup): ProgressBar? {
    for (i in 0 until group.childCount) {
        val child = group.getChildAt(i)
        if (child is ProgressBar) return child
    }
    return null
}

fun retrySpinner(activity: AppCompatActivity): ProgressBar = ProgressBar(activity).apply {
    isIndeterminate = true
    indeterminateTintList = ContextCompat.getColorStateList(activity, R.color.cocoa)
    contentDescription = "Memperbarui data destinasi"
}

private const val RETRY_PENDING = "bandoora_destination_retry_pending"
private fun AppCompatActivity.dpData(value: Int): Int = (value * resources.displayMetrics.density).toInt()
