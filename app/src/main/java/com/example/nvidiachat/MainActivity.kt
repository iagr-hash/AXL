package com.example.nvidiachat

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.axl.sdk.AxlClient
import com.axl.sdk.AxlMessage
import com.axl.sdk.AxlResult
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : Activity() {

    private lateinit var modelChip: TextView
    private lateinit var messageInput: EditText
    private lateinit var sendButton: TextView
    private lateinit var stopButton: TextView
    private lateinit var chatContainer: LinearLayout
    private lateinit var chatScroll: ScrollView
    private lateinit var welcomeView: LinearLayout
    private var streamBubble: TextView? = null
    private var errorView: View? = null

    private lateinit var prefs: SharedPreferences
    private var apiKey = ""
    private var model = DEFAULT_MODEL
    private val history = JSONArray()
    private val executor: ExecutorService = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var busy = false

    @Volatile
    private var activeClient: AxlClient? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashGuard.install(applicationContext)
        try {
            setContentView(R.layout.activity_main)
            prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
            apiKey = prefs.getString(KEY_API, "") ?: ""
            model = prefs.getString(KEY_MODEL, DEFAULT_MODEL) ?: DEFAULT_MODEL
            if (TextUtils.isEmpty(model)) {
                model = DEFAULT_MODEL
            }
            buildUi()
            updateChip()
        } catch (t: Throwable) {
            CrashGuard.showError(this, t)
            return
        }

        try {
            val system = JSONObject()
            system.put("role", "system")
            system.put("content", "You are a helpful assistant. Give short, clear answers.")
            history.put(system)
        } catch (ignored: Exception) {
        }
        loadSavedChat()

        if (TextUtils.isEmpty(apiKey)) {
            mainHandler.post { showSettings() }
        }
    }

    // ---------- Layout ----------

    private fun buildUi() {
        val root = findViewById<FrameLayout>(R.id.root)
        val column = LinearLayout(this)
        column.orientation = LinearLayout.VERTICAL
        column.layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )

        // Top bar: brand, model chip, new chat, settings.
        val bar = LinearLayout(this)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.gravity = Gravity.CENTER_VERTICAL
        bar.setPadding(dp(20), dp(10), dp(8), dp(6))

        val brand = TextView(this)
        brand.text = "AXL"
        brand.textSize = 20f
        brand.setTypeface(brand.typeface, Typeface.BOLD)
        brand.setTextColor(INK)
        brand.setShadowLayer(14f, 0f, 0f, 0x6600E5CC)
        bar.addView(brand)

        val spacer = View(this)
        bar.addView(spacer, LinearLayout.LayoutParams(0, 1, 1f))

        modelChip = TextView(this)
        modelChip.textSize = 12f
        modelChip.setTextColor(0xFFBFE3DD.toInt())
        modelChip.maxLines = 1
        modelChip.ellipsize = TextUtils.TruncateAt.END
        modelChip.maxWidth = dp(150)
        modelChip.setPadding(dp(12), dp(7), dp(12), dp(7))
        modelChip.background = roundRect(SOFT, 20, LINE)
        modelChip.setOnClickListener { showModelPicker() }
        bar.addView(modelChip)

        val newChat = iconButton("\uFF0B", 22f)
        newChat.contentDescription = "New chat"
        newChat.setOnClickListener { startNewChat() }
        bar.addView(newChat)

        val settings = iconButton("\u2699", 18f)
        settings.contentDescription = "Settings"
        settings.setOnClickListener { showSettings() }
        bar.addView(settings)

        column.addView(bar)

        val line = View(this)
        line.setBackgroundColor(LINE)
        column.addView(line, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)))

        // Chat area.
        chatScroll = ScrollView(this)
        chatScroll.isFillViewport = true
        chatScroll.isVerticalScrollBarEnabled = false
        chatContainer = LinearLayout(this)
        chatContainer.orientation = LinearLayout.VERTICAL
        chatContainer.setPadding(dp(18), dp(4), dp(18), dp(16))
        chatScroll.addView(
            chatContainer,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        column.addView(chatScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        welcomeView = buildWelcome()

        // Input area.
        val inputWrap = LinearLayout(this)
        inputWrap.orientation = LinearLayout.VERTICAL
        inputWrap.setPadding(dp(14), dp(8), dp(14), dp(10))

        val card = LinearLayout(this)
        card.orientation = LinearLayout.HORIZONTAL
        card.gravity = Gravity.BOTTOM
        card.background = roundRect(SOFT, 26, LINE)
        card.setPadding(dp(16), dp(4), dp(6), dp(4))

        messageInput = EditText(this)
        messageInput.background = null
        messageInput.hint = "Message AXL"
        messageInput.setHintTextColor(0xFF5F8E8A.toInt())
        messageInput.setTextColor(0xFFE8FFFB.toInt())
        messageInput.textSize = 16f
        messageInput.maxLines = 5
        messageInput.minHeight = dp(44)
        messageInput.gravity = Gravity.TOP or Gravity.START
        messageInput.inputType = InputType.TYPE_CLASS_TEXT or
            InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        messageInput.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        messageInput.setPadding(0, dp(10), 0, dp(10))
        card.addView(messageInput, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        sendButton = TextView(this)
        sendButton.text = "\u2191"
        sendButton.textSize = 20f
        sendButton.setTextColor(0xFF04110F.toInt())
        sendButton.setTypeface(sendButton.typeface, Typeface.BOLD)
        sendButton.gravity = Gravity.CENTER
        sendButton.background = oval(0xFF22D3C5.toInt())
        sendButton.contentDescription = "Send"
        sendButton.setOnClickListener { sendMessage() }
        val sendLp = LinearLayout.LayoutParams(dp(40), dp(40))
        sendLp.bottomMargin = dp(4)
        card.addView(sendButton, sendLp)

        stopButton = TextView(this)
        stopButton.text = "\u25A0"
        stopButton.textSize = 13f
        stopButton.setTextColor(0xFF12041F.toInt())
        stopButton.gravity = Gravity.CENTER
        stopButton.background = oval(0xFFB36BFF.toInt())
        stopButton.contentDescription = "Stop"
        stopButton.visibility = View.GONE
        stopButton.setOnClickListener { stopReply() }
        val stopLp = LinearLayout.LayoutParams(dp(40), dp(40))
        stopLp.bottomMargin = dp(4)
        card.addView(stopButton, stopLp)

        inputWrap.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val foot = TextView(this)
        foot.text = "AXL can make mistakes. Check important info."
        foot.textSize = 11f
        foot.setTextColor(0xFF5F8E8A.toInt())
        foot.gravity = Gravity.CENTER
        val footLp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        footLp.topMargin = dp(8)
        inputWrap.addView(foot, footLp)

        column.addView(inputWrap)
        root.addView(column)
    }

    private fun buildWelcome(): LinearLayout {
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(4), dp(44), dp(4), dp(8))

        val hi = TextView(this)
        hi.text = "Hi, I'm AXL."
        hi.textSize = 26f
        hi.setTypeface(hi.typeface, Typeface.BOLD)
        hi.setTextColor(INK)
        hi.setShadowLayer(16f, 0f, 0f, 0x6600E5CC)
        box.addView(hi)

        val sub = TextView(this)
        sub.text = "Ask anything, or start with an idea."
        sub.textSize = 15f
        sub.setTextColor(MUTED)
        val subLp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        subLp.topMargin = dp(6)
        box.addView(sub, subLp)

        if (TextUtils.isEmpty(apiKey)) {
            val hint = TextView(this)
            hint.text = "Tap to set your NVIDIA API key"
            hint.textSize = 13f
            hint.setTextColor(VIOLET)
            hint.setShadowLayer(6f, 0f, 0f, 0x66B36BFF)
            hint.background = roundRect(VIOLET_SOFT, 12, VIOLET_LINE)
            hint.setPadding(dp(14), dp(10), dp(14), dp(10))
            hint.setOnClickListener { showSettings() }
            val hintLp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            hintLp.topMargin = dp(18)
            box.addView(hint, hintLp)
        }

        val gap = View(this)
        val gapLp = LinearLayout.LayoutParams(1, dp(22))
        box.addView(gap, gapLp)

        box.addView(suggestion("Explain a topic", "Explain how neural networks learn, in simple words."))
        box.addView(suggestion("Fix my code", "Find the bug in this code and show the fix:\n"))
        box.addView(suggestion("Write a message", "Draft a short, friendly email to reschedule a meeting."))
        box.addView(suggestion("Plan a task", "Break a weekly study plan into clear daily steps."))
        return box
    }

    private fun suggestion(title: String, prompt: String): View {
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.background = roundRect(SOFT, 16, LINE)
        box.setPadding(dp(16), dp(14), dp(16), dp(14))
        box.isClickable = true

        val t = TextView(this)
        t.text = title
        t.textSize = 15f
        t.setTypeface(t.typeface, Typeface.BOLD)
        t.setTextColor(0xFFBFE3DD.toInt())
        box.addView(t)

        val p = TextView(this)
        p.text = prompt
        p.textSize = 13f
        p.setTextColor(MUTED)
        p.maxLines = 2
        p.ellipsize = TextUtils.TruncateAt.END
        val pLp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        pLp.topMargin = dp(3)
        box.addView(p, pLp)

        box.setOnClickListener {
            messageInput.setText(prompt)
            messageInput.setSelection(prompt.length)
            messageInput.requestFocus()
            showKeyboard()
        }
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.topMargin = dp(10)
        box.layoutParams = lp
        return box
    }

    private fun iconButton(symbol: String, size: Float): TextView {
        val v = TextView(this)
        v.text = symbol
        v.textSize = size
        v.setTextColor(0xFF9FE6DC.toInt())
        v.gravity = Gravity.CENTER
        v.background = oval(SOFT)
        v.layoutParams = LinearLayout.LayoutParams(dp(38), dp(38)).apply {
            leftMargin = dp(6)
        }
        return v
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun roundRect(color: Int, radiusDp: Int, strokeColor: Int? = null): GradientDrawable {
        val g = GradientDrawable()
        g.shape = GradientDrawable.RECTANGLE
        g.cornerRadius = dp(radiusDp).toFloat()
        g.setColor(color)
        if (strokeColor != null) {
            g.setStroke(dp(1), strokeColor)
        }
        return g
    }

    private fun bubbleShape(color: Int): GradientDrawable {
        val g = GradientDrawable()
        g.shape = GradientDrawable.RECTANGLE
        g.cornerRadii = floatArrayOf(
            dp(20).toFloat(), dp(20).toFloat(),
            dp(20).toFloat(), dp(20).toFloat(),
            dp(20).toFloat(), dp(20).toFloat(),
            dp(6).toFloat(), dp(6).toFloat()
        )
        g.setColor(color)
        if (color == VIOLET_SOFT) {
            g.setStroke(dp(1), VIOLET_LINE)
        }
        return g
    }

    private fun oval(color: Int): GradientDrawable {
        val g = GradientDrawable()
        g.shape = GradientDrawable.OVAL
        g.setColor(color)
        return g
    }

    // ---------- Dialogs ----------

    private fun showModelPicker() {
        var checked = -1
        for (i in MODELS.indices) {
            if (MODELS[i] == model) {
                checked = i
                break
            }
        }
        AlertDialog.Builder(this)
            .setTitle("Model")
            .setSingleChoiceItems(MODELS, checked) { dialog, which ->
                model = MODELS[which]
                prefs.edit().putString(KEY_MODEL, model).apply()
                updateChip()
                dialog.dismiss()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun updateChip() {
        modelChip.text = model.substringAfterLast('/') + " \u25BE"
    }

    private fun showSettings() {
        if (isFinishing || isDestroyed) {
            return
        }
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(22), dp(18), dp(22), dp(4))

        val title = TextView(this)
        title.text = "Settings"
        title.textSize = 19f
        title.setTypeface(title.typeface, Typeface.BOLD)
        title.setTextColor(INK)
        title.setShadowLayer(12f, 0f, 0f, 0x6600E5CC)
        box.addView(title)

        val label = TextView(this)
        label.text = "NVIDIA API key"
        label.textSize = 13f
        label.setTextColor(MUTED)
        val labelLp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        labelLp.topMargin = dp(16)
        box.addView(label, labelLp)

        val keyEdit = EditText(this)
        keyEdit.hint = "nvapi-..."
        keyEdit.setHintTextColor(0xFF5F8E8A.toInt())
        keyEdit.setTextColor(0xFFE8FFFB.toInt())
        keyEdit.textSize = 15f
        keyEdit.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        keyEdit.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        keyEdit.setBackground(roundRect(SOFT, 14, LINE))
        keyEdit.setPadding(dp(14), dp(12), dp(14), dp(12))
        keyEdit.setText(apiKey)
        val keyLp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        keyLp.topMargin = dp(6)
        box.addView(keyEdit, keyLp)

        val status = TextView(this)
        status.text = "Model: " + model.substringAfterLast('/')
        status.textSize = 12f
        status.setTextColor(MUTED)
        val statusLp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        statusLp.topMargin = dp(12)
        box.addView(status, statusLp)

        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        val rowLp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        rowLp.topMargin = dp(16)
        box.addView(row, rowLp)

        val testBtn = TextView(this)
        testBtn.text = "Test key"
        testBtn.textSize = 14f
        testBtn.setTypeface(testBtn.typeface, Typeface.BOLD)
        testBtn.setTextColor(0xFFBFE3DD.toInt())
        testBtn.gravity = Gravity.CENTER
        testBtn.background = roundRect(SOFT, 14, LINE)
        testBtn.setPadding(dp(16), dp(12), dp(16), dp(12))
        row.addView(testBtn)

        val sp = View(this)
        row.addView(sp, LinearLayout.LayoutParams(0, 1, 1f))

        val saveBtn = TextView(this)
        saveBtn.text = "Save"
        saveBtn.textSize = 14f
        saveBtn.setTypeface(saveBtn.typeface, Typeface.BOLD)
        saveBtn.setTextColor(0xFF04110F.toInt())
        saveBtn.gravity = Gravity.CENTER
        saveBtn.background = roundRect(0xFF137E76.toInt(), 14, 0xFF57E0CF.toInt())
        saveBtn.setPadding(dp(22), dp(12), dp(22), dp(12))
        row.addView(saveBtn)

        val dialog = AlertDialog.Builder(this)
            .setView(box)
            .create()

        testBtn.setOnClickListener {
            val key = keyEdit.text.toString().trim()
            if (TextUtils.isEmpty(key)) {
                status.text = "Enter your NVIDIA API key first."
                status.setTextColor(0xFFD996A2.toInt())
                return@setOnClickListener
            }
            status.text = "Testing..."
            status.setTextColor(MUTED)
            testBtn.isEnabled = false
            executor.execute {
                val result = AxlClient(key).testKey(model)
                mainHandler.post {
                    if (isFinishing || isDestroyed || !dialog.isShowing) {
                        return@post
                    }
                    testBtn.isEnabled = true
                    status.text = result.text
                    status.setTextColor(if (result.ok) 0xFF9FE6DC.toInt() else 0xFFD996A2.toInt())
                }
            }
        }

        saveBtn.setOnClickListener {
            apiKey = keyEdit.text.toString().trim()
            prefs.edit()
                .putString(KEY_API, apiKey)
                .putString(KEY_MODEL, model)
                .apply()
            hideKeyboard()
            dialog.dismiss()
            Toast.makeText(this, "Settings saved on this phone.", Toast.LENGTH_SHORT).show()
        }

        dialog.show()
    }

    // ---------- Chat logic ----------

    private fun loadSavedChat() {
        var saved: JSONArray? = null
        val raw = prefs.getString(KEY_SAVED, "")
        if (!TextUtils.isEmpty(raw)) {
            try {
                saved = JSONArray(raw)
            } catch (ignored: Exception) {
            }
        }
        if (saved == null || saved.length() == 0) {
            showWelcome()
            return
        }
        val start = Math.max(0, saved.length() - MAX_HISTORY)
        for (i in start until saved.length()) {
            val item = saved.optJSONObject(i) ?: continue
            val role = item.optString("role", "")
            val content = item.optString("content", "")
            if (content.isEmpty()) {
                continue
            }
            val isUser = "user" == role
            addBubble(content, isUser)
            try {
                val msg = JSONObject()
                msg.put("role", if (isUser) "user" else "assistant")
                msg.put("content", content)
                history.put(msg)
            } catch (ignored: Exception) {
            }
        }
        if (history.length() == 1) {
            showWelcome()
        }
        trimHistory()
    }

    private fun persistHistory() {
        val saved = JSONArray()
        for (i in 1 until history.length()) {
            val item = history.optJSONObject(i)
            if (item != null) {
                saved.put(item)
            }
        }
        prefs.edit().putString(KEY_SAVED, saved.toString()).apply()
    }

    private fun showWelcome() {
        if (welcomeView.parent == null) {
            chatContainer.addView(welcomeView, 0)
        }
        welcomeView.visibility = View.VISIBLE
    }

    private fun hideWelcome() {
        welcomeView.visibility = View.GONE
    }

    private fun startNewChat() {
        if (busy) {
            return
        }
        while (history.length() > 1) {
            history.remove(1)
        }
        errorView = null
        streamBubble = null
        chatContainer.removeAllViews()
        persistHistory()
        showWelcome()
    }

    private fun sendMessage() {
        if (busy) {
            return
        }
        if (TextUtils.isEmpty(apiKey)) {
            Toast.makeText(this, "Enter your NVIDIA API key first.", Toast.LENGTH_SHORT).show()
            showSettings()
            return
        }
        val text = messageInput.text.toString().trim()
        if (TextUtils.isEmpty(text)) {
            return
        }
        clearError()
        messageInput.setText("")
        hideKeyboard()
        streamBubble = null
        addBubble(text, true)

        try {
            val user = JSONObject()
            user.put("role", "user")
            user.put("content", text)
            history.put(user)
            trimHistory()
            persistHistory()
        } catch (e: Exception) {
            Toast.makeText(this, "Could not build the request.", Toast.LENGTH_SHORT).show()
            return
        }
        startRequest()
    }

    // Sends the same request again after a network error. The user message is still in history.
    private fun retry() {
        if (busy) {
            return
        }
        if (TextUtils.isEmpty(apiKey)) {
            Toast.makeText(this, "Enter your NVIDIA API key first.", Toast.LENGTH_SHORT).show()
            showSettings()
            return
        }
        clearError()
        startRequest()
    }

    private fun startRequest() {
        val messages = historyMessages()
        if (messages.isEmpty()) {
            return
        }
        val client = AxlClient(apiKey)
        activeClient = client
        streamBubble = null
        busy = true
        sendButton.visibility = View.GONE
        stopButton.isEnabled = true
        stopButton.visibility = View.VISIBLE

        executor.execute {
            val result = client.chat(model, messages, onDelta = { postStream(it) })
            mainHandler.post {
                if (!isFinishing && !isDestroyed) {
                    onReply(result)
                }
            }
        }
    }

    // List of chat messages for the SDK call.
    private fun historyMessages(): List<AxlMessage> {
        val list = ArrayList<AxlMessage>()
        for (i in 0 until history.length()) {
            val item = history.optJSONObject(i) ?: continue
            list.add(AxlMessage(item.optString("role", "user"), item.optString("content", "")))
        }
        return list
    }

    // Stops the reply in progress. The text received so far is kept.
    private fun stopReply() {
        if (!busy) {
            return
        }
        stopButton.isEnabled = false
        activeClient?.cancel()
    }

    private fun onReply(result: AxlResult) {
        val wasStopped = result.cancelled
        activeClient = null
        busy = false
        sendButton.visibility = View.VISIBLE
        stopButton.visibility = View.GONE

        if (result.ok) {
            val bubble = streamBubble
            if (bubble != null) {
                bubble.text = result.text
                scrollToBottom()
            } else {
                addBubble(result.text, false)
            }
            streamBubble = null
            try {
                val assistant = JSONObject()
                assistant.put("role", "assistant")
                assistant.put("content", result.text)
                history.put(assistant)
                trimHistory()
            } catch (ignored: Exception) {
            }
            persistHistory()
        } else {
            val bubble = streamBubble
            if (bubble != null) {
                chatContainer.removeView(bubble)
                streamBubble = null
            }
            if (!result.cancelled && !result.retryable && history.length() > 1) {
                history.remove(history.length() - 1)
            }
            persistHistory()
            if (!result.cancelled) {
                addErrorBubble("Error: " + result.text, result.retryable)
            }
        }
    }

    // Shows a partial reply in the streaming bubble. Runs on the UI thread.
    private fun postStream(text: String) {
        mainHandler.post {
            if (isFinishing || isDestroyed) {
                return@post
            }
            val bubble = streamBubble
            if (bubble == null) {
                streamBubble = addBubble(text, false)
            } else {
                bubble.text = text
                scrollToBottom()
            }
        }
    }

    private fun trimHistory() {
        while (history.length() > MAX_HISTORY + 1) {
            history.remove(1)
        }
    }

    // Shows an error. If the user can retry, the box gets a Retry button.
    private fun addErrorBubble(text: String, retryable: Boolean) {
        hideWelcome()
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL

        val tv = TextView(this)
        tv.textSize = 14f
        tv.text = text
        tv.setTextColor(0xFFFF9AA6.toInt())
        tv.setBackground(roundRect(0xFF2A1216.toInt(), 16, 0xFF5E2A33.toInt()))
        tv.setPadding(dp(14), dp(12), dp(14), dp(12))
        box.addView(tv)

        if (retryable) {
            val btn = TextView(this)
            btn.text = "Retry"
            btn.textSize = 13f
            btn.setTypeface(btn.typeface, Typeface.BOLD)
            btn.setTextColor(0xFF12041F.toInt())
            btn.gravity = Gravity.CENTER
            btn.background = roundRect(0xFFB36BFF.toInt(), 18)
            btn.setPadding(dp(18), dp(8), dp(18), dp(8))
            btn.setOnClickListener { retry() }
            val blp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            blp.topMargin = dp(8)
            box.addView(btn, blp)
        }

        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        lp.topMargin = dp(10)
        lp.bottomMargin = dp(4)
        lp.gravity = Gravity.START
        chatContainer.addView(box, lp)
        scrollToBottom()
        errorView = box
    }

    private fun clearError() {
        val v = errorView ?: return
        chatContainer.removeView(v)
        errorView = null
    }

    private fun addBubble(text: String, isUser: Boolean): TextView {
        if (isUser) {
            hideWelcome()
        }
        val tv = TextView(this)
        tv.text = text
        if (isUser) {
            tv.textSize = 15f
            tv.setTextColor(VIOLET)
            tv.setShadowLayer(6f, 0f, 0f, 0x66B36BFF)
            tv.setBackground(bubbleShape(VIOLET_SOFT))
            tv.setPadding(dp(14), dp(10), dp(14), dp(10))
            tv.maxWidth = (resources.displayMetrics.widthPixels * 0.82f).toInt()
        } else {
            tv.textSize = 16f
            tv.setTextColor(INK)
            tv.setShadowLayer(8f, 0f, 0f, 0x6600E5CC)
            tv.setLineSpacing(dp(3).toFloat(), 1f)
            tv.setTextIsSelectable(true)
            // Long-press a reply to copy the whole text.
            tv.setOnLongClickListener { v ->
                copyText((v as TextView).text.toString())
                true
            }
        }

        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        lp.gravity = if (isUser) Gravity.END else Gravity.START
        lp.topMargin = dp(if (isUser) 6 else 12)
        lp.bottomMargin = dp(if (isUser) 2 else 6)
        tv.layoutParams = lp

        chatContainer.addView(tv)
        scrollToBottom()
        return tv
    }

    private fun copyText(text: String) {
        if (TextUtils.isEmpty(text)) {
            return
        }
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        clipboard.setPrimaryClip(ClipData.newPlainText("AXL reply", text))
        Toast.makeText(this, "Reply copied.", Toast.LENGTH_SHORT).show()
    }

    private fun scrollToBottom() {
        chatScroll.post { chatScroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun showKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager ?: return
        imm.showSoftInput(messageInput, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun hideKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager ?: return
        imm.hideSoftInputFromWindow(messageInput.windowToken, 0)
    }

    override fun onDestroy() {
        super.onDestroy()
        activeClient?.cancel()
        executor.shutdownNow()
    }

    companion object {
        private const val DEFAULT_MODEL = "nvidia/nemotron-3.5-lightning-30b-a3b"
        private const val PREFS = "chat_prefs"
        private const val KEY_API = "api_key"
        private const val KEY_MODEL = "model"
        private const val KEY_SAVED = "saved_history"
        private const val MAX_HISTORY = 20

        private val INK = 0xFF2BFFE6.toInt()
        private val MUTED = 0xFF7FB6AF.toInt()
        private val SOFT = 0xFF0C141C.toInt()
        private val LINE = 0xFF1E4C49.toInt()
        private val VIOLET = 0xFFE9D8FF.toInt()
        private val VIOLET_SOFT = 0xFF151024.toInt()
        private val VIOLET_LINE = 0xFF8F6BC9.toInt()

        // Chat models that answered as active on 21 Dec 2026.
        private val MODELS = arrayOf(
            "nvidia/nemotron-3.5-lightning-30b-a3b",
            "nvidia/nemotron-3-ultra-550b-a55b",
            "nvidia/nemotron-3.5-super-vl-120b-a12b",
            "nvidia/nemotron-3-nano-omni-30b-a3b-reasoning",
            "nvidia/nemotron-3.5-bolt-e4b",
            "z-ai/glm-5.3-flash",
            "minimaxai/minimax-m3.1-flash",
            "stepfun-ai/step-5-preview",
            "moonshotai/kimi-k3.1-pro",
            "poolside/laguna-xs-2.1",
            "thinkingmachines/inkling-2-small",
            "thinkingmachines/inkling-2-mini",
            "qwen/qwen4-35b-a3b",
            "google/gemma-3-12b-it",
            "google/gemma-3-4b-it",
            "nvidia/cosmos-reason2-8b",
            "nvidia/ising-calibration-1.5-31b",
            "nvidia/llama-3.1-nemoguard-8b-topic-control",
            "nvidia/llama-3.1-nemotron-safety-guard-8b-v3",
            "nvidia/riva-translate-4b-instruct-v2",
            "fastino/gliner2-pii",
            "nvidia/ai-synthetic-video-detector"
        )
    }
}
