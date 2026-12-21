package com.example.bandoora

import androidx.appcompat.app.AppCompatActivity
import android.content.Intent
import android.os.Bundle
import java.util.concurrent.Executors
import kotlinx.coroutines.runBlocking

class SplashActivity : AppCompatActivity() {
    private val sessionExecutor = Executors.newSingleThreadExecutor()
    private var navigationStarted = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_splash)
        ResponsiveUi.applyEdgeToEdge(this, findViewById(R.id.splashContent), maxWidthDp = 600)

        sessionExecutor.execute {
            // Restore and verify off the main thread. Failure leaves the public Guest experience available.
            val identity = runCatching { runBlocking { AuthRepository.restoreSession() } }.getOrNull()
            runOnUiThread {
                if (isFinishing || isDestroyed || navigationStarted) return@runOnUiThread
                navigationStarted = true
                val landing = if (identity?.role == "ADMIN") {
                    AdminDashboardActivity::class.java
                } else MainActivity::class.java
                startActivity(Intent(this, landing))
                ResponsiveUi.applyMenuTransition(this)
                finish()
            }
        }
    }

    override fun onDestroy() {
        sessionExecutor.shutdownNow()
        super.onDestroy()
    }
}
