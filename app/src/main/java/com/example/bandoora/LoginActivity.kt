package com.example.bandoora

import androidx.appcompat.app.AppCompatActivity
import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.view.View
import java.util.concurrent.Executors
import kotlinx.coroutines.runBlocking

class LoginActivity : AppCompatActivity() {

    private val authExecutor = Executors.newSingleThreadExecutor()
    private var authRequestRunning = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ResponsiveUi.configurePageTransitions(this)

        // Never route using the cached presentation role; Splash re-verifies the SDK session via RLS.
        if (UserSession.isLoggedIn(this)) {
            startActivity(Intent(this, SplashActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            })
            ResponsiveUi.applyMenuTransition(this)
            return
        }

        setContentView(R.layout.activity_login)
        ResponsiveUi.applyEdgeToEdge(
            this,
            findViewById(R.id.loginScroll),
            maxWidthDp = 520
        )

        val email = findViewById<EditText>(
            R.id.etLoginEmail
        )
        email.setText(intent.getStringExtra(EXTRA_PREFILL_EMAIL).orEmpty())

        val password = findViewById<EditText>(
            R.id.etLoginPassword
        )
        password.isSaveEnabled = false
        PasswordVisibilityToggle.bind(password, findViewById(R.id.btnLoginPasswordVisibility))

        val message = findViewById<TextView>(
            R.id.tvLoginMessage
        )
        intent.getStringExtra(EXTRA_INFO_MESSAGE)?.takeIf(String::isNotBlank)?.let {
            message.text = it
            message.setTextColor(getColor(R.color.text_secondary))
        }
        findViewById<TextView>(R.id.btnForgotPassword).setOnClickListener {
            startActivity(
                Intent(this, PasswordRecoveryRequestActivity::class.java)
                    .putExtra(PasswordRecoveryRequestActivity.EXTRA_EMAIL, email.text.toString().trim())
            )
            ResponsiveUi.applyPageTransition(this)
        }
        val btnLogin = findViewById<Button>(R.id.btnLogin)
        val loadingFeedback = findViewById<LinearLayout>(R.id.loginLoadingFeedback)
        val resendOtp = findViewById<TextView>(R.id.btnResendLoginOtp)
        resendOtp.setOnClickListener {
            if (authRequestRunning) return@setOnClickListener
            val targetEmail = email.text.toString().trim()
            if (!AuthRepository.isEmailInputValid(targetEmail)) {
                message.text = "Masukkan alamat email yang valid terlebih dahulu."
                message.setTextColor(getColor(R.color.status_closed))
                return@setOnClickListener
            }
            authRequestRunning = true
            setLoginLoading(btnLogin, loadingFeedback, true)
            authExecutor.execute {
                val resendResult = runCatching {
                    runBlocking { AuthRepository.resendSignupOtp(targetEmail) }
                }.getOrElse { SignupOtpResendResult.UNAVAILABLE }
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    authRequestRunning = false
                    setLoginLoading(btnLogin, loadingFeedback, false)
                    if (resendResult == SignupOtpResendResult.SENT) {
                        startActivity(Intent(this, EmailVerificationActivity::class.java).putExtra(EmailVerificationActivity.EXTRA_EMAIL, targetEmail))
                        ResponsiveUi.applyPageTransition(this)
                    } else {
                        message.text = "Kode belum dapat dikirim. Tunggu sebentar lalu coba lagi."
                        message.setTextColor(getColor(R.color.status_closed))
                    }
                }
            }
        }

        btnLogin.setOnClickListener {
            if (authRequestRunning) return@setOnClickListener

            val inputEmail = email.text.toString().trim()
            val inputPassword = password.text.toString()

            if (
                inputEmail.isEmpty() ||
                inputPassword.isEmpty()
            ) {
                message.text =
                    "Email dan password harus diisi."
                return@setOnClickListener
            }

            authRequestRunning = true
            setLoginLoading(btnLogin, loadingFeedback, true)
            message.text = ""

            authExecutor.execute {
                val result = runCatching { runBlocking { AuthRepository.login(inputEmail, inputPassword) } }
                    .getOrElse { LoginResult.Rejected }

                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    authRequestRunning = false
                    setLoginLoading(btnLogin, loadingFeedback, false)
                    password.text?.clear()

                    when (result) {
                        is LoginResult.Success -> continueAfterLogin(result.identity)
                        LoginResult.Rejected -> {
                            message.text = "Email atau password tidak sesuai."
                            message.setTextColor(getColor(R.color.status_closed))
                            resendOtp.visibility = View.GONE
                        }
                        LoginResult.EmailNotConfirmed -> {
                            message.text = "Email belum diverifikasi. Kamu dapat meminta kode baru untuk melanjutkan verifikasi."
                            message.setTextColor(getColor(R.color.text_secondary))
                            resendOtp.visibility = View.VISIBLE
                        }
                        LoginResult.ProfileUnavailable -> message.text =
                            "Profil dan akses akun belum dapat diverifikasi. Coba lagi saat koneksi tersedia."
                        LoginResult.NotConfigured -> message.text = "Layanan akun belum tersedia. Kamu tetap dapat menjelajah sebagai Guest."
                        LoginResult.Unavailable -> message.text = "Koneksi ke layanan akun gagal. Periksa jaringan dan coba lagi."
                    }
                }
            }
        }

        findViewById<TextView>(R.id.btnGoRegister)
            .setOnClickListener {

                startActivity(
                    Intent(this, RegisterActivity::class.java)
                )
                ResponsiveUi.applyPageTransition(this)
            }
    }

    override fun onDestroy() {
        authExecutor.shutdown()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_PREFILL_EMAIL = "extra_prefill_email"
        const val EXTRA_INFO_MESSAGE = "extra_info_message"
    }

    private fun setLoginLoading(
        button: Button,
        loadingFeedback: LinearLayout,
        isLoading: Boolean
    ) {
        button.isEnabled = !isLoading
        button.text = if (isLoading) "" else getString(R.string.auth_login_button)
        loadingFeedback.visibility = if (isLoading) android.view.View.VISIBLE else android.view.View.GONE
    }

    private fun continueAfterLogin(identity: VerifiedIdentity) {
        val target = if (identity.role == "ADMIN") AdminDashboardActivity::class.java else MainActivity::class.java
        val intent = Intent(this, target).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TASK
            putExtra(MainActivity.EXTRA_AUTH_SUCCESS_EVENT, MainActivity.AUTH_SUCCESS_LOGIN)
        }

        startActivity(intent)
        ResponsiveUi.applyMenuTransition(this)
    }
}
