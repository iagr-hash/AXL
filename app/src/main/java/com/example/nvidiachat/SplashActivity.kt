package com.example.nvidiachat

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils

class SplashActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())
    private val openChat = Runnable {
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashGuard.install(applicationContext)
        val lastCrash = CrashGuard.takeLastCrash(this)

        try {
            setContentView(R.layout.activity_splash)
        } catch (t: Throwable) {
            CrashGuard.showError(this, t)
            return
        }

        if (!TextUtils.isEmpty(lastCrash)) {
            // Show the error from the last run, then go on when the user taps.
            try {
                AlertDialog.Builder(this)
                    .setTitle("AXL AGL closed with an error")
                    .setMessage(lastCrash)
                    .setCancelable(false)
                    .setPositiveButton("Continue") { _, _ -> openChat.run() }
                    .show()
                return
            } catch (ignored: Throwable) {
            }
        }
        handler.postDelayed(openChat, BANNER_MS)
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacks(openChat)
    }

    companion object {
        private const val BANNER_MS = 1200L
    }
}
