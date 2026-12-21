package com.example.nvidiachat

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.PrintWriter
import java.io.StringWriter

// Saves the last app crash on the phone and shows it as plain text on the
// next start, so the error can be read without a computer.
object CrashGuard {

    private const val PREFS = "crash_prefs"
    private const val KEY = "last_crash"
    private var installed = false
    private var lastShown = ""

    fun install(appContext: Context) {
        if (installed) {
            return
        }
        installed = true
        val ctx = appContext.applicationContext
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                var text = stackOf(e)
                if (text.length > 3000) {
                    text = text.substring(0, 3000)
                }
                ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putString(KEY, text).commit()
            } catch (ignored: Throwable) {
            }
            prev?.uncaughtException(t, e)
        }
    }

    // Returns the last crash text and clears it.
    fun takeLastCrash(context: Context): String {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val text = p.getString(KEY, "")
        if (text != null && text.isNotEmpty()) {
            p.edit().remove(KEY).commit()
        }
        return text ?: ""
    }

    private fun stackOf(e: Throwable): String {
        val sw = StringWriter()
        e.printStackTrace(PrintWriter(sw))
        return sw.toString()
    }

    // Plain screen built in code, so it works even if the normal layout fails.
    fun showError(activity: Activity, e: Throwable) {
        val root = LinearLayout(activity)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(0xFF05080D.toInt())
        root.setPadding(32, 32, 32, 32)

        val title = TextView(activity)
        title.text = "AXL AGL error"
        title.setTextColor(0xFF9FE6DC.toInt())
        title.textSize = 20f
        root.addView(title)

        val hint = TextView(activity)
        hint.text = "Copy this text and send it to fix the app."
        hint.setTextColor(0xFF9DBDB8.toInt())
        hint.textSize = 12f
        hint.setPadding(0, 8, 0, 8)
        root.addView(hint)

        val full = fullText(e)
        val scroll = ScrollView(activity)
        val body = TextView(activity)
        body.text = full
        body.setTextColor(0xFFFFC9D1.toInt())
        body.textSize = 12f
        body.setTextIsSelectable(true)
        scroll.addView(body)
        root.addView(
            scroll,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        )

        lastShown = full
        val copy = Button(activity)
        copy.text = "Copy error"
        copy.setTextColor(0xFF04110F.toInt())
        copy.setBackgroundColor(0xFF2BB9AA.toInt())
        copy.setOnClickListener {
            val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("AXL AGL error", lastShown))
                Toast.makeText(activity, "Error copied.", Toast.LENGTH_SHORT).show()
            }
        }
        root.addView(copy)
        activity.setContentView(root)
    }

    private fun fullText(e: Throwable): String = "AXL AGL error\n\n" + stackOf(e)
}
