package com.example.bandoora

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import kotlinx.coroutines.runBlocking
import java.util.concurrent.Executors

class PasswordRecoveryRequestActivity : AppCompatActivity() {
    private val executor = Executors.newSingleThreadExecutor()
    private var requestRunning = false
    private lateinit var emailInput: EditText
    private lateinit var message: TextView
    private lateinit var sendButton: Button
    private lateinit var loading: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ResponsiveUi.configurePageTransitions(this)
        setContentView(R.layout.activity_password_recovery_request)
        ResponsiveUi.applyEdgeToEdge(this, findViewById(R.id.recoveryRequestScroll), maxWidthDp = 520)

        emailInput = findViewById(R.id.etRecoveryEmail)
        emailInput.setText(savedInstanceState?.getString(STATE_EMAIL)
            ?: intent.getStringExtra(EXTRA_EMAIL).orEmpty())
        message = findViewById(R.id.tvRecoveryRequestMessage)
        sendButton = findViewById(R.id.btnSendRecoveryCode)
        loading = findViewById(R.id.recoveryRequestLoading)
        intent.getStringExtra(EXTRA_MESSAGE)?.takeIf(String::isNotBlank)?.let { showMessage(it, false) }

        findViewById<TextView>(R.id.btnRecoveryRequestBack).setOnClickListener { finishWithTransition() }
        sendButton.setOnClickListener { sendCode() }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(STATE_EMAIL, emailInput.text.toString())
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        executor.shutdown()
        super.onDestroy()
    }

    private fun sendCode() {
        if (requestRunning) return
        val email = emailInput.text.toString().trim()
        if (!AuthRepository.isEmailInputValid(email)) {
            showMessage("Masukkan alamat email yang valid.", true)
            return
        }
        requestRunning = true
        sendButton.isEnabled = false
        sendButton.text = ""
        loading.visibility = View.VISIBLE
        message.text = ""
        executor.execute {
            val result = runCatching { runBlocking { PasswordRecoveryRepository.requestCode(this@PasswordRecoveryRequestActivity, email) } }
                .getOrElse { PasswordRecoveryRequestResult.UNAVAILABLE }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                requestRunning = false
                sendButton.isEnabled = true
                sendButton.text = "Kirim Kode Verifikasi"
                loading.visibility = View.GONE
                when (result) {
                    PasswordRecoveryRequestResult.ACCEPTED -> {
                        startActivity(Intent(this, PasswordRecoveryOtpActivity::class.java)
                            .putExtra(PasswordRecoveryOtpActivity.EXTRA_EMAIL, email))
                        ResponsiveUi.applyPageTransition(this)
                    }
                    PasswordRecoveryRequestResult.INVALID_EMAIL -> showMessage("Masukkan alamat email yang valid.", true)
                    PasswordRecoveryRequestResult.RATE_LIMITED -> showMessage(
                        "Permintaan belum dapat diproses. Tunggu sebentar sebelum mencoba lagi.", true
                    )
                    PasswordRecoveryRequestResult.NOT_CONFIGURED -> showMessage(
                        "Layanan pemulihan akun belum tersedia. Coba lagi nanti.", true
                    )
                    PasswordRecoveryRequestResult.UNAVAILABLE -> showMessage(
                        "Permintaan belum dapat diproses karena koneksi bermasalah. Coba lagi nanti.", true
                    )
                }
            }
        }
    }

    private fun showMessage(value: String, isError: Boolean) {
        message.text = value
        message.setTextColor(getColor(if (isError) R.color.status_closed else R.color.text_secondary))
    }

    private fun finishWithTransition() {
        finish()
        ResponsiveUi.applyPageTransition(this, isClosing = true)
    }

    companion object {
        const val EXTRA_EMAIL = "extra_recovery_email"
        const val EXTRA_MESSAGE = "extra_recovery_message"
        private const val STATE_EMAIL = "state_recovery_email"
    }
}
