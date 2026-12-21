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
import androidx.appcompat.app.AppCompatActivity
import kotlinx.coroutines.runBlocking
import java.util.concurrent.Executors

class EmailVerificationActivity : AppCompatActivity() {
    private enum class RequestState { IDLE, VERIFYING, RESENDING }

    private val authExecutor = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private var requestState = RequestState.IDLE
    private var resendDeadline = 0L
    private lateinit var email: String
    private lateinit var codeInput: EditText
    private lateinit var message: TextView
    private lateinit var verifyButton: Button
    private lateinit var resendButton: TextView
    private lateinit var resendLoading: LinearLayout
    private lateinit var loginButton: Button
    private lateinit var loading: LinearLayout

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

        setContentView(R.layout.activity_email_verification)
        ResponsiveUi.applyEdgeToEdge(this, findViewById(R.id.emailVerificationScroll), maxWidthDp = 520)
        codeInput = findViewById(R.id.etEmailOtp)
        codeInput.isSaveEnabled = false
        codeInput.filters = arrayOf(InputFilter.LengthFilter(AuthOtpPolicy.CODE_LENGTH))
        message = findViewById(R.id.tvEmailOtpMessage)
        verifyButton = findViewById(R.id.btnVerifyEmailOtp)
        resendButton = findViewById(R.id.btnResendEmailOtp)
        resendLoading = findViewById(R.id.emailOtpResendLoading)
        loginButton = findViewById(R.id.btnContinueToLogin)
        loading = findViewById(R.id.emailOtpLoadingFeedback)
        findViewById<TextView>(R.id.tvEmailOtpAddress).text = email

        resendDeadline = savedInstanceState?.getLong(STATE_RESEND_DEADLINE)
            ?: (SystemClock.elapsedRealtime() + AuthOtpPolicy.RESEND_INTERVAL_SECONDS * 1_000L)
        renderCountdown()
        handler.post(countdownTick)

        verifyButton.setOnClickListener { verifyCode() }
        resendButton.setOnClickListener { resendCode() }
        findViewById<TextView>(R.id.btnChangeEmail).setOnClickListener {
            // RegisterActivity remains behind this screen; it retains only the name/email form, never the password.
            finish()
            ResponsiveUi.applyPageTransition(this, isClosing = true)
        }
        loginButton.setOnClickListener {
            startActivity(Intent(this, LoginActivity::class.java).putExtra(LoginActivity.EXTRA_PREFILL_EMAIL, email))
            finish()
            ResponsiveUi.applyPageTransition(this)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putLong(STATE_RESEND_DEADLINE, resendDeadline)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        handler.removeCallbacks(countdownTick)
        authExecutor.shutdown()
        super.onDestroy()
    }

    private fun verifyCode() {
        if (requestState != RequestState.IDLE) return
        val code = codeInput.text.toString()
        if (!AuthOtpPolicy.isValidCode(code)) {
            showMessage("Masukkan kode 6 digit yang dikirim ke email.", isError = true)
            return
        }
        setRequestState(RequestState.VERIFYING)
        message.text = ""
        authExecutor.execute {
            val result = runCatching {
                runBlocking { AuthRepository.verifySignupOtp(email, code) }
            }.getOrElse { SignupOtpResult.Unavailable }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                setRequestState(RequestState.IDLE)
                codeInput.text?.clear()
                when (result) {
                    is SignupOtpResult.Authenticated -> {
                        if (result.identity.role != "USER") {
                            showMessage("Akses akun belum dapat diverifikasi. Masuk kembali setelah status akun diperiksa.", true)
                            return@runOnUiThread
                        }
                        val home = Intent(this, MainActivity::class.java).apply {
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                            putExtra(MainActivity.EXTRA_AUTH_SUCCESS_EVENT, MainActivity.AUTH_SUCCESS_REGISTER)
                        }
                        startActivity(home)
                        ResponsiveUi.applyMenuTransition(this)
                    }
                    SignupOtpResult.VerifiedNoSession -> {
                        showMessage("Email berhasil diverifikasi. Masuk untuk membuka akun.", false)
                        loginButton.visibility = View.VISIBLE
                    }
                    SignupOtpResult.Rejected -> showMessage(AuthOtpPolicy.INVALID_OR_EXPIRED_CODE_MESSAGE, true)
                    SignupOtpResult.RateLimited -> showMessage("Terlalu banyak percobaan. Tunggu sebentar sebelum mencoba lagi.", true)
                    SignupOtpResult.ProfileUnavailable -> showMessage("Email terverifikasi, tetapi profil dan role USER belum dapat dipastikan. Coba masuk kembali saat koneksi tersedia.", true)
                    SignupOtpResult.NotConfigured -> showMessage("Layanan akun belum tersedia. Kamu tetap dapat menjelajah sebagai Guest.", true)
                    SignupOtpResult.Unavailable -> showMessage("Verifikasi belum dapat dihubungi. Periksa koneksi lalu coba lagi.", true)
                }
            }
        }
    }

    private fun resendCode() {
        if (requestState != RequestState.IDLE || AuthOtpPolicy.remainingSeconds(SystemClock.elapsedRealtime(), resendDeadline) > 0) return
        setRequestState(RequestState.RESENDING)
        // Start the local cooldown before dispatch so ambiguous outcomes cannot trigger rapid retries.
        startResendCooldown()
        authExecutor.execute {
            val result = runCatching {
                runBlocking { AuthRepository.resendSignupOtp(email) }
            }.getOrElse { SignupOtpResendResult.UNAVAILABLE }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                setRequestState(RequestState.IDLE)
                when (result) {
                    SignupOtpResendResult.SENT -> showMessage(
                        "Permintaan kode baru berhasil diproses. Silakan periksa email kamu.", false
                    )
                    SignupOtpResendResult.RATE_LIMITED -> showMessage(
                        "Terlalu banyak permintaan. Tunggu sebentar sebelum mencoba lagi.", true
                    )
                    SignupOtpResendResult.UNAVAILABLE -> showMessage(
                        "Kode belum dapat dikirim karena koneksi bermasalah. Periksa email sebelum mencoba lagi.", true
                    )
                    SignupOtpResendResult.REJECTED, SignupOtpResendResult.NOT_CONFIGURED -> showMessage(
                        "Kode belum dapat dikirim. Tunggu sebentar dan coba lagi.", true
                    )
                }
            }
        }
    }

    private fun startResendCooldown() {
        resendDeadline = SystemClock.elapsedRealtime() + AuthOtpPolicy.RESEND_INTERVAL_SECONDS * 1_000L
        handler.removeCallbacks(countdownTick)
        handler.post(countdownTick)
    }

    private fun renderCountdown() {
        val remaining = AuthOtpPolicy.remainingSeconds(SystemClock.elapsedRealtime(), resendDeadline)
        if (remaining == 0L) {
            resendButton.isEnabled = requestState == RequestState.IDLE
            resendButton.text = "Kirim ulang kode"
        } else {
            resendButton.isEnabled = false
            resendButton.text = "Kirim ulang dalam ${remaining} dtk"
        }
    }

    private fun setRequestState(state: RequestState) {
        requestState = state
        val idle = state == RequestState.IDLE
        verifyButton.isEnabled = idle
        verifyButton.text = if (state == RequestState.VERIFYING) "" else "Verifikasi Akun"
        codeInput.isEnabled = idle
        loading.visibility = if (state == RequestState.VERIFYING) View.VISIBLE else View.GONE
        resendButton.visibility = if (state == RequestState.RESENDING) View.INVISIBLE else View.VISIBLE
        resendLoading.visibility = if (state == RequestState.RESENDING) View.VISIBLE else View.GONE
        resendButton.isEnabled = idle &&
            AuthOtpPolicy.remainingSeconds(SystemClock.elapsedRealtime(), resendDeadline) == 0L
        if (idle) renderCountdown()
    }

    private fun showMessage(text: String, isError: Boolean) {
        message.text = text
        message.setTextColor(getColor(if (isError) R.color.status_closed else R.color.text_secondary))
    }

    companion object {
        const val EXTRA_EMAIL = "extra_signup_email"
        private const val STATE_RESEND_DEADLINE = "state_resend_deadline_elapsed"
    }
}
