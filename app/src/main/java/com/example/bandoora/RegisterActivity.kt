package com.example.bandoora

import androidx.appcompat.app.AppCompatActivity
import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.Executors
import kotlinx.coroutines.runBlocking

class RegisterActivity : AppCompatActivity() {

    private val authExecutor = Executors.newSingleThreadExecutor()
    private var authRequestRunning = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ResponsiveUi.configurePageTransitions(this)

        if (UserSession.isLoggedIn(this)) {
            startActivity(
                Intent(this, AccountActivity::class.java)
            )
            ResponsiveUi.applyPageTransition(this)
            finish()
            return
        }

        setContentView(R.layout.activity_register)
        ResponsiveUi.applyEdgeToEdge(
            this,
            findViewById(R.id.registerScroll),
            maxWidthDp = 520
        )

        val name = findViewById<EditText>(
            R.id.etRegisterName
        )

        val email = findViewById<EditText>(
            R.id.etRegisterEmail
        )

        val password = findViewById<EditText>(
            R.id.etRegisterPassword
        )
        password.isSaveEnabled = false
        PasswordVisibilityToggle.bind(password, findViewById(R.id.btnRegisterPasswordVisibility))

        val confirm = findViewById<EditText>(
            R.id.etRegisterConfirm
        )
        confirm.isSaveEnabled = false
        PasswordVisibilityToggle.bind(confirm, findViewById(R.id.btnRegisterConfirmVisibility))

        val message = findViewById<TextView>(
            R.id.tvRegisterMessage
        )

        val btnRegister = findViewById<Button>(R.id.btnRegister)
        val loadingFeedback = findViewById<LinearLayout>(R.id.registerLoadingFeedback)
        btnRegister.setOnClickListener {
            if (authRequestRunning) return@setOnClickListener

            val inputName = name.text.toString().trim()
            val inputEmail = email.text.toString().trim()
            val inputPassword = password.text.toString()
            val inputConfirm = confirm.text.toString()

            if (
                inputName.isEmpty() ||
                inputEmail.isEmpty() ||
                inputPassword.isEmpty() ||
                inputConfirm.isEmpty()
            ) {
                message.text =
                    "Semua kolom harus diisi."
                return@setOnClickListener
            }

            if (inputPassword != inputConfirm) {
                message.text =
                    "Konfirmasi password tidak sesuai."
                return@setOnClickListener
            }

            authRequestRunning = true
            setRegisterLoading(btnRegister, loadingFeedback, true)
            message.text = ""

            authExecutor.execute {
                val result = runCatching {
                    runBlocking { AuthRepository.registerUser(inputName, inputEmail, inputPassword) }
                }.getOrElse { RegistrationResult.Rejected }

                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    authRequestRunning = false
                    setRegisterLoading(btnRegister, loadingFeedback, false)
                    password.text?.clear()
                    confirm.text?.clear()

                    when (result) {
                        RegistrationResult.ConfirmationRequired -> {
                            message.text = "Jika pendaftaran dapat diproses, kode verifikasi akan dikirim ke email tersebut."
                            message.setTextColor(getColor(R.color.text_secondary))
                            startActivity(
                                Intent(this, EmailVerificationActivity::class.java)
                                    .putExtra(EmailVerificationActivity.EXTRA_EMAIL, inputEmail)
                            )
                            ResponsiveUi.applyPageTransition(this)
                        }
                        is RegistrationResult.SignedIn -> {
                            val intent = Intent(this, MainActivity::class.java).apply {
                                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                                putExtra(MainActivity.EXTRA_AUTH_SUCCESS_EVENT, MainActivity.AUTH_SUCCESS_REGISTER)
                            }
                            startActivity(intent)
                            ResponsiveUi.applyMenuTransition(this)
                        }
                        RegistrationResult.Rejected -> message.text =
                            "Pendaftaran belum dapat diproses. Periksa data dan coba lagi nanti."
                        RegistrationResult.ProfileUnavailable -> message.text =
                            "Pendaftaran tercatat, tetapi profil belum dapat diverifikasi. Periksa email dan coba masuk setelah verifikasi."
                        RegistrationResult.NotConfigured -> message.text =
                            "Layanan pendaftaran belum tersedia. Jelajah sebagai Guest tetap dapat digunakan."
                        RegistrationResult.Unavailable -> message.text =
                            "Koneksi ke layanan pendaftaran gagal. Periksa jaringan dan coba lagi."
                    }
                }
            }
        }

        findViewById<TextView>(R.id.btnBackRegister)
            .setOnClickListener {
                finish()
                ResponsiveUi.applyPageTransition(this, isClosing = true)
            }
    }

    override fun onDestroy() {
        authExecutor.shutdown()
        super.onDestroy()
    }

    private fun setRegisterLoading(
        button: Button,
        loadingFeedback: LinearLayout,
        isLoading: Boolean
    ) {
        button.isEnabled = !isLoading
        button.text = if (isLoading) "" else getString(R.string.auth_register_button)
        loadingFeedback.visibility = if (isLoading) android.view.View.VISIBLE else android.view.View.GONE
    }
}
