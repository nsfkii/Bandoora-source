package com.example.bandoora

import androidx.appcompat.app.AppCompatActivity
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.TextView

class AccountActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ResponsiveUi.configurePageTransitions(this)

        if (!UserSession.isLoggedIn(this)) {
            startActivity(
                Intent(this, LoginActivity::class.java)
            )
            ResponsiveUi.applyPageTransition(this)
            finish()
            return
        }

        setContentView(R.layout.activity_account)
        ResponsiveUi.applyEdgeToEdge(
            this,
            findViewById(R.id.accountScroll),
            maxWidthDp = 560
        )
        findViewById<View>(R.id.btnBackAccount).setOnClickListener { finish() }

        val name = findViewById<TextView>(
            R.id.tvAccountName
        )

        val email = findViewById<TextView>(
            R.id.tvAccountEmail
        )

        val role = findViewById<TextView>(
            R.id.tvAccountRole
        )

        val info = findViewById<TextView>(
            R.id.tvAccountInfo
        )

        name.text = UserSession.getName(this)
        email.text = UserSession.getEmail(this)

        if (UserSession.isAdmin(this)) {

            role.text = "Administrator"

            info.text =
                "Akun Administrator Bandoora. " +
                "Gunakan akun ini untuk mengakses " +
                "fitur pengelolaan aplikasi."

        } else {

            role.text = "Pengguna"

            info.text =
                "Selamat datang di Bandoora. " +
                "Temukan dan simpan destinasi wisata " +
                "favoritmu."

        }
    }
}
