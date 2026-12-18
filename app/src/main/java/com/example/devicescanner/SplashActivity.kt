package com.example.devicescanner

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.appcompat.app.AppCompatActivity

class SplashActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_splash)

        // Заставка показывается 1,5 секунды, затем открывается стартовый экран
        Handler(Looper.getMainLooper()).postDelayed({
            startActivity(Intent(this, HubActivity::class.java))
            finish()
        }, 1500)
    }
}
