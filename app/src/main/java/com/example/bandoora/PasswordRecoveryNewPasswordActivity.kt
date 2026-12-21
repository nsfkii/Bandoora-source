package com.example.bandoora

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import io.github.jan.supabase.auth.auth
import kotlinx.coroutines.runBlocking
import java.util.concurrent.Executors

class PasswordRecoveryNewPasswordActivity : AppCompatActivity() {
    private val executor = Executors.newSingleThreadExecutor()
    private var requestRunning = false
    private lateinit var email: String
    private lateinit var password: EditText
    private lateinit var confirmation: EditText
    private lateinit var message: TextView
    private lateinit var saveButton: Button
    private lateinit var loading: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ResponsiveUi.configurePageTransitions(this)
        email = intent.getStringExtra(EXTRA_EMAIL)?.trim().orEmpty()
        if (!AuthRepository.isEmailInputValid(email)) {
            routeToRestart("Sesi pemulihan tidak tersedia. Minta kode baru untuk memulai kembali.")
            return
        }
        val session = SupabaseClientProvider.clientOrNull()?.auth?.currentSessionOrNull()
        val validSession = PasswordRecoverySessionGuard.hasActiveRecoverySession(this) &&
            session?.user?.email.equals(email, ignoreCase = true) &&
            runCatching { java.util.UUID.fromString(session?.user?.id) }.isSuccess
        if (!validSession) {
            if (PasswordRecoverySessionGuard.isInterrupted(this)) {
                routeToRestart("Proses pemulihan terputus. Minta kode baru untuk melanjutkan.")
            } else {
                routeToRestart("Sesi pemulihan tidak tersedia. Minta kode baru untuk memulai kembali.")
            }
            return
        }

        setContentView(R.layout.activity_password_recovery_new_password)
        ResponsiveUi.applyEdgeToEdge(this, findViewById(R.id.recoveryPasswordScroll), maxWidthDp = 520)
        password = findViewById(R.id.etRecoveryNewPassword)
        confirmation = findViewById(R.id.etRecoveryConfirmPassword)
        password.isSaveEnabled = false
        confirmation.isSaveEnabled = false
        PasswordVisibilityToggle.bind(password, findViewById(R.id.btnRecoveryNewPasswordVisibility))
        PasswordVisibilityToggle.bind(confirmation, findViewById(R.id.btnRecoveryConfirmPasswordVisibility))
        message = findViewById(R.id.tvRecoveryPasswordMessage)
        saveButton = findViewById(R.id.btnSaveRecoveryPassword)
        loading = findViewById(R.id.recoveryPasswordLoading)
        saveButton.setOnClickListener { saveNewPassword() }
        findViewById<TextView>(R.id.btnRecoveryPasswordCancel).setOnClickListener { cancelToLogin() }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (!requestRunning) cancelToLogin()
            }
        })
    }

    override fun onDestroy() {
        executor.shutdown()
        super.onDestroy()
    }

    private fun saveNewPassword() {
        if (requestRunning) return
        val newPassword = password.text.toString()
        val confirm = confirmation.text.toString()
        if (!PasswordRecoveryPolicy.isValidNewPassword(newPassword)) {
            showMessage("Password baru minimal 8 karakter.", true)
            return
        }
        if (!PasswordRecoveryPolicy.passwordsMatch(newPassword, confirm)) {
            showMessage("Konfirmasi password belum sama.", true)
            return
        }
        requestRunning = true
        setLoading(true)
        message.text = ""
        executor.execute {
            val result = runCatching {
                runBlocking { PasswordRecoveryRepository.updatePassword(this@PasswordRecoveryNewPasswordActivity, email, newPassword, confirm) }
            }.getOrElse { PasswordRecoveryUpdateResult.OUTCOME_UNKNOWN }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                requestRunning = false
                setLoading(false)
                password.text?.clear()
                confirmation.text?.clear()
                when (result) {
                    PasswordRecoveryUpdateResult.UPDATED -> finishToLogin(
                        "Password berhasil diubah. Silakan masuk kembali."
                    )
                    PasswordRecoveryUpdateResult.INVALID_PASSWORD -> showMessage("Password baru minimal 8 karakter.", true)
                    PasswordRecoveryUpdateResult.MISMATCH -> showMessage("Konfirmasi password belum sama.", true)
                    PasswordRecoveryUpdateResult.WEAK_PASSWORD -> showMessage("Password belum memenuhi aturan keamanan. Gunakan kombinasi yang lebih kuat.", true)
                    PasswordRecoveryUpdateResult.SESSION_MISSING -> routeToRestart("Sesi pemulihan tidak tersedia. Minta kode baru untuk memulai kembali.")
                    PasswordRecoveryUpdateResult.INTERRUPTED -> showMessage("Password mungkin telah diperbarui, tetapi sesi pemulihan belum dapat ditutup. Tutup dan buka kembali aplikasi untuk keamanan.", true)
                    PasswordRecoveryUpdateResult.NOT_CONFIGURED -> showMessage("Layanan akun belum tersedia. Coba lagi nanti.", true)
                    PasswordRecoveryUpdateResult.UNAVAILABLE -> showMessage("Password belum dapat disimpan. Periksa koneksi dan coba lagi.", true)
                    PasswordRecoveryUpdateResult.OUTCOME_UNKNOWN -> {
                        saveButton.isEnabled = false
                        showMessage("Hasil perubahan belum dapat dipastikan. Jangan kirim ulang sekarang. Batalkan lalu coba masuk dengan password baru; jika gagal, mulai pemulihan kembali.", true)
                    }
                }
            }
        }
    }

    private fun setLoading(isLoading: Boolean) {
        saveButton.isEnabled = !isLoading
        saveButton.text = if (isLoading) "" else "Simpan Password Baru"
        password.isEnabled = !isLoading
        confirmation.isEnabled = !isLoading
        loading.visibility = if (isLoading) View.VISIBLE else View.GONE
        findViewById<TextView>(R.id.btnRecoveryPasswordCancel).isEnabled = !isLoading
    }

    private fun cancelToLogin() {
        if (requestRunning) return
        executor.execute {
            val cleared = runCatching {
                runBlocking { PasswordRecoveryRepository.cancel(this@PasswordRecoveryNewPasswordActivity) }
            }.getOrDefault(false)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (cleared) {
                    finishToLogin("Pemulihan password dibatalkan. Kamu dapat memulai kembali kapan saja.")
                } else {
                    showMessage("Sesi pemulihan belum dapat ditutup dengan aman. Coba batalkan kembali setelah koneksi pulih.", true)
                }
            }
        }
    }

    private fun routeToRestart(info: String) {
        executor.execute {
            runCatching { runBlocking { PasswordRecoveryRepository.discardInterruptedSession(this@PasswordRecoveryNewPasswordActivity) } }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                startActivity(Intent(this, PasswordRecoveryRequestActivity::class.java)
                    .putExtra(PasswordRecoveryRequestActivity.EXTRA_EMAIL, email)
                    .putExtra(PasswordRecoveryRequestActivity.EXTRA_MESSAGE, info)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
                finish()
            }
        }
    }

    private fun finishToLogin(info: String) {
        password.text?.clear()
        confirmation.text?.clear()
        startActivity(Intent(this, LoginActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            putExtra(LoginActivity.EXTRA_PREFILL_EMAIL, email)
            putExtra(LoginActivity.EXTRA_INFO_MESSAGE, info)
        })
        ResponsiveUi.applyMenuTransition(this)
    }

    private fun showMessage(value: String, isError: Boolean) {
        message.text = value
        message.setTextColor(getColor(if (isError) R.color.status_closed else R.color.text_secondary))
    }

    companion object {
        const val EXTRA_EMAIL = "extra_password_recovery_new_password_email"
    }
}
