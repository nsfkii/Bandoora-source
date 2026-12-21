package com.example.bandoora

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputFilter
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.util.concurrent.Executors

class PasswordRecoveryOtpActivity : AppCompatActivity() {
    private enum class RequestState { IDLE, VERIFYING, RESENDING }

    private val executor = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private var requestState = RequestState.IDLE
    private var resendDeadline = 0L
    private var openingPasswordScreen = false
    private lateinit var email: String
    private lateinit var codeInput: EditText
    private lateinit var message: TextView
    private lateinit var verifyButton: Button
    private lateinit var resendButton: TextView
    private lateinit var verifyLoading: LinearLayout
    private lateinit var resendLoading: LinearLayout

    private val countdownTick = object : Runnable {
        override fun run() {
            renderCountdown()
            if (AuthOtpPolicy.remainingSeconds(SystemClock.elapsedRealtime(), resendDeadline) > 0) {
                handler.postDelayed(this, 1_000L)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ResponsiveUi.configurePageTransitions(this)
        email = intent.getStringExtra(EXTRA_EMAIL)?.trim().orEmpty()
        if (!AuthRepository.isEmailInputValid(email)) {
            finish()
            return
        }
        setContentView(R.layout.activity_password_recovery_otp)
        ResponsiveUi.applyEdgeToEdge(this, findViewById(R.id.recoveryOtpScroll), maxWidthDp = 520)
        findViewById<TextView>(R.id.tvRecoveryOtpEmail).text = email
        codeInput = findViewById(R.id.etRecoveryOtp)
        codeInput.isSaveEnabled = false
        codeInput.filters = arrayOf(InputFilter.LengthFilter(PasswordRecoveryPolicy.OTP_LENGTH))
        message = findViewById(R.id.tvRecoveryOtpMessage)
        verifyButton = findViewById(R.id.btnVerifyRecoveryOtp)
        resendButton = findViewById(R.id.btnResendRecoveryOtp)
        verifyLoading = findViewById(R.id.recoveryVerifyLoading)
        resendLoading = findViewById(R.id.recoveryResendLoading)
        resendDeadline = savedInstanceState?.getLong(STATE_RESEND_DEADLINE)
            ?: (SystemClock.elapsedRealtime() + PasswordRecoveryPolicy.RESEND_INTERVAL_SECONDS * 1_000L)
        renderCountdown()
        handler.post(countdownTick)

        verifyButton.setOnClickListener { verifyCode() }
        resendButton.setOnClickListener { resendCode() }
        findViewById<TextView>(R.id.btnChangeRecoveryEmail).setOnClickListener { changeEmail() }
        findViewById<TextView>(R.id.btnRecoveryOtpBack).setOnClickListener { onBackPressedDispatcher.onBackPressed() }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (requestState == RequestState.IDLE) finishWithTransition()
            }
        })

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                PasswordRecoverySessionGuard.state.collect { state ->
                    if (state == PasswordRecoverySessionGuard.ProcessState.PASSWORD_UPDATE_REQUIRED) {
                        openPasswordScreen()
                    }
                    if (state == PasswordRecoverySessionGuard.ProcessState.INTERRUPTED) {
                        restartRecovery("Proses pemulihan terputus. Minta kode baru untuk melanjutkan.")
                    }
                }
            }
        }
        if (PasswordRecoverySessionGuard.isInterrupted(this)) {
            restartRecovery("Proses pemulihan terputus. Minta kode baru untuk melanjutkan.")
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putLong(STATE_RESEND_DEADLINE, resendDeadline)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        handler.removeCallbacks(countdownTick)
        executor.shutdown()
        super.onDestroy()
    }

    private fun verifyCode() {
        if (requestState != RequestState.IDLE) return
        val code = codeInput.text.toString()
        if (!AuthOtpPolicy.isValidCode(code)) {
            showMessage("Masukkan kode pemulihan 6 digit.", true)
            return
        }
        setRequestState(RequestState.VERIFYING)
        message.text = ""
        executor.execute {
            val result = runCatching {
                runBlocking { PasswordRecoveryRepository.verifyCode(this@PasswordRecoveryOtpActivity, email, code) }
            }.getOrElse { PasswordRecoveryVerifyResult.UNAVAILABLE }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                setRequestState(RequestState.IDLE)
                codeInput.text?.clear()
                when (result) {
                    PasswordRecoveryVerifyResult.VERIFIED -> openPasswordScreen()
                    PasswordRecoveryVerifyResult.INVALID_CODE,
                    PasswordRecoveryVerifyResult.EXPIRED -> showMessage(AuthOtpPolicy.INVALID_OR_EXPIRED_CODE_MESSAGE, true)
                    PasswordRecoveryVerifyResult.RATE_LIMITED -> showMessage("Terlalu banyak percobaan. Tunggu sebelum mencoba lagi.", true)
                    PasswordRecoveryVerifyResult.NO_SESSION -> showMessage("Sesi pemulihan tidak dapat diverifikasi. Minta kode baru.", true)
                    PasswordRecoveryVerifyResult.INTERRUPTED -> restartRecovery("Proses pemulihan perlu dimulai ulang. Minta kode baru.")
                    PasswordRecoveryVerifyResult.NOT_CONFIGURED -> showMessage("Layanan pemulihan belum tersedia. Coba lagi nanti.", true)
                    PasswordRecoveryVerifyResult.UNAVAILABLE -> showMessage("Kode belum dapat diverifikasi. Periksa koneksi lalu coba lagi.", true)
                }
            }
        }
    }

    private fun resendCode() {
        if (requestState != RequestState.IDLE ||
            AuthOtpPolicy.remainingSeconds(SystemClock.elapsedRealtime(), resendDeadline) > 0
        ) return
        setRequestState(RequestState.RESENDING)
        resendDeadline = SystemClock.elapsedRealtime() + PasswordRecoveryPolicy.RESEND_INTERVAL_SECONDS * 1_000L
        handler.removeCallbacks(countdownTick)
        handler.post(countdownTick)
        executor.execute {
            val result = runCatching {
                runBlocking { PasswordRecoveryRepository.requestCode(this@PasswordRecoveryOtpActivity, email) }
            }.getOrElse { PasswordRecoveryRequestResult.UNAVAILABLE }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                setRequestState(RequestState.IDLE)
                when (result) {
                    PasswordRecoveryRequestResult.ACCEPTED -> showMessage(
                        "Permintaan kode baru diproses. Jika akun tersedia, periksa email kamu.", false
                    )
                    PasswordRecoveryRequestResult.RATE_LIMITED -> showMessage("Terlalu banyak permintaan. Tunggu sebelum mencoba lagi.", true)
                    else -> showMessage("Kode belum dapat diminta. Periksa koneksi dan coba lagi nanti.", true)
                }
            }
        }
    }

    private fun changeEmail() {
        if (requestState != RequestState.IDLE) return
        startActivity(Intent(this, PasswordRecoveryRequestActivity::class.java)
            .putExtra(PasswordRecoveryRequestActivity.EXTRA_EMAIL, email))
        finish()
        ResponsiveUi.applyPageTransition(this)
    }

    private fun openPasswordScreen() {
        if (openingPasswordScreen || isFinishing || isDestroyed) return
        openingPasswordScreen = true
        startActivity(Intent(this, PasswordRecoveryNewPasswordActivity::class.java)
            .putExtra(PasswordRecoveryNewPasswordActivity.EXTRA_EMAIL, email))
        finish()
        ResponsiveUi.applyPageTransition(this)
    }

    private fun restartRecovery(info: String) {
        if (openingPasswordScreen || isFinishing || isDestroyed) return
        openingPasswordScreen = true
        executor.execute {
            runCatching { runBlocking { PasswordRecoveryRepository.discardInterruptedSession(this@PasswordRecoveryOtpActivity) } }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                startActivity(Intent(this, PasswordRecoveryRequestActivity::class.java)
                    .putExtra(PasswordRecoveryRequestActivity.EXTRA_EMAIL, email)
                    .putExtra(PasswordRecoveryRequestActivity.EXTRA_MESSAGE, info))
                finish()
                ResponsiveUi.applyPageTransition(this)
            }
        }
    }

    private fun setRequestState(state: RequestState) {
        requestState = state
        val idle = state == RequestState.IDLE
        codeInput.isEnabled = idle
        verifyButton.isEnabled = idle
        verifyButton.text = if (state == RequestState.VERIFYING) "" else "Verifikasi Kode"
        verifyLoading.visibility = if (state == RequestState.VERIFYING) View.VISIBLE else View.GONE
        resendButton.visibility = if (state == RequestState.RESENDING) View.INVISIBLE else View.VISIBLE
        resendLoading.visibility = if (state == RequestState.RESENDING) View.VISIBLE else View.GONE
        findViewById<TextView>(R.id.btnChangeRecoveryEmail).isEnabled = idle
        if (idle) renderCountdown()
    }

    private fun renderCountdown() {
        val remaining = AuthOtpPolicy.remainingSeconds(SystemClock.elapsedRealtime(), resendDeadline)
        resendButton.isEnabled = requestState == RequestState.IDLE && remaining == 0L
        resendButton.text = if (remaining == 0L) "Kirim ulang kode" else "Kirim ulang dalam ${remaining} dtk"
        if (remaining == 0L) {
            handler.removeCallbacks(countdownTick)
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
        const val EXTRA_EMAIL = "extra_password_recovery_email"
        private const val STATE_RESEND_DEADLINE = "state_recovery_resend_deadline"
    }
}
