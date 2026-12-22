package com.example.nvidiachat

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.SharedPreferences
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.axl.sdk.AxlClient
import com.axl.sdk.AxlMessage
import com.axl.sdk.AxlResult
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : Activity() {

    private lateinit var apiKeyInput: EditText
    private lateinit var modelInput: EditText
    private lateinit var messageInput: EditText
    private lateinit var sendButton: Button
    private lateinit var stopButton: Button
    private lateinit var pipelineView: PipelineView
    private lateinit var pipelineStatus: TextView
    private lateinit var pipelineCard: View
    private lateinit var modelValue: TextView
    private lateinit var keyValue: TextView
    private lateinit var connStatus: TextView
    private lateinit var chatContainer: LinearLayout
    private lateinit var chatScroll: ScrollView
    private lateinit var scifiBackground: SciFiBackgroundView
    private lateinit var settingsPanel: View
    private var streamBubble: TextView? = null
    private var errorView: View? = null

    private lateinit var prefs: SharedPreferences
    private val history = JSONArray()
    private val executor: ExecutorService = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var busy = false
    private var stageIndex = 0
    private var testing = false
    private var agentMode = true
    private val agentSteps = ArrayList<String>()

    @Volatile
    private var activeClient: AxlClient? = null

    private val thinkingTicker = object : Runnable {
        override fun run() {
            if (!busy) {
                return
            }
            pipelineView.setStage(stageIndex)
            scifiBackground.setActiveTask(STAGES[stageIndex])
            stageIndex = Math.min(stageIndex + 1, STAGES.size - 1)
            mainHandler.postDelayed(this, STAGE_MS)
        }
    }

    // Returns the pipeline to its calm standby look after a finished task.
    private val idleReset = Runnable {
        if (busy) {
            return@Runnable
        }
        pipelineView.resetIdle()
        pipelineStatus.text = "READY"
        pipelineStatus.setTextColor(0xFF94A3B8.toInt())
        pipelineCard.visibility = View.GONE
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashGuard.install(applicationContext)
        try {
            setContentView(R.layout.activity_main)
        } catch (t: Throwable) {
            CrashGuard.showError(this, t)
            return
        }

        apiKeyInput = findViewById(R.id.apiKeyInput)
        modelInput = findViewById(R.id.modelInput)
        messageInput = findViewById(R.id.messageInput)
        sendButton = findViewById(R.id.sendButton)
        stopButton = findViewById(R.id.stopButton)
        pipelineView = findViewById(R.id.pipelineView)
        pipelineView.setStages(STAGES)
        pipelineStatus = findViewById(R.id.pipelineStatus)
        pipelineCard = findViewById(R.id.pipelineCard)
        scifiBackground = findViewById(R.id.scifiBackground)
        modelValue = findViewById(R.id.modelValue)
        keyValue = findViewById(R.id.keyValue)
        connStatus = findViewById(R.id.connStatus)
        chatContainer = findViewById(R.id.chatContainer)
        settingsPanel = findViewById(R.id.settingsPanel)
        chatScroll = findViewById(R.id.chatScroll)

        prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        apiKeyInput.setText(prefs.getString(KEY_API, ""))
        modelInput.setText(prefs.getString(KEY_MODEL, DEFAULT_MODEL))
        settingsPanel.visibility =
            if (apiKeyInput.text.toString().isBlank()) View.VISIBLE else View.GONE

        val dashWatcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {
            }

            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
            }

            override fun afterTextChanged(s: Editable?) {
                updateDashboard()
            }
        }
        apiKeyInput.addTextChangedListener(dashWatcher)
        modelInput.addTextChangedListener(dashWatcher)
        updateDashboard()

        try {
            val system = JSONObject()
            system.put("role", "system")
            system.put("content", "You are a helpful assistant. Give short, clear answers.")
            history.put(system)
        } catch (ignored: Exception) {
        }
        loadSavedChat()

        val saveButton = findViewById<Button>(R.id.saveButton)
        saveButton.setOnClickListener {
            saveSettings()
            settingsPanel.visibility = View.GONE
            Toast.makeText(this, "Settings saved on this phone.", Toast.LENGTH_SHORT).show()
        }

        sendButton.setOnClickListener { sendMessage() }
        stopButton.setOnClickListener { stopReply() }

        val newChatButton = findViewById<Button>(R.id.newChatButton)
        newChatButton.setOnClickListener { startNewChat() }

        val settingsButton = findViewById<Button>(R.id.settingsButton)
        settingsButton.setOnClickListener {
            settingsPanel.visibility = if (settingsPanel.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }

        val agentButton = findViewById<Button>(R.id.agentButton)
        agentMode = prefs.getBoolean(KEY_AGENT, true)
        updateAgentButton(agentButton)
        agentButton.setOnClickListener {
            agentMode = !agentMode
            prefs.edit().putBoolean(KEY_AGENT, agentMode).apply()
            updateAgentButton(agentButton)
            Toast.makeText(
                this,
                if (agentMode) "Agent ON: real file and shell tools." else "Agent OFF: chat only.",
                Toast.LENGTH_SHORT
            ).show()
        }

        val modelsButton = findViewById<Button>(R.id.modelsButton)
        modelsButton.setOnClickListener { showModelPicker() }

        val testKeyButton = findViewById<Button>(R.id.testKeyButton)
        testKeyButton.setOnClickListener {
            if (!testing) {
                testKey(testKeyButton)
            }
        }
    }

    // Lets the user pick a model from the list of active chat models.
    private fun showModelPicker() {
        val current = modelInput.text.toString().trim()
        var checked = -1
        for (i in MODELS.indices) {
            if (MODELS[i] == current) {
                checked = i
                break
            }
        }
        AlertDialog.Builder(this)
            .setTitle("Model")
            .setSingleChoiceItems(MODELS, checked) { dialog, which ->
                modelInput.setText(MODELS[which])
                saveSettings()
                dialog.dismiss()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    // Sends one tiny request to check the key and the selected model.
    private fun testKey(button: Button) {
        val apiKey = apiKeyInput.text.toString().trim()
        if (TextUtils.isEmpty(apiKey)) {
            settingsPanel.visibility = View.VISIBLE
            Toast.makeText(this, "Enter your NVIDIA API key first.", Toast.LENGTH_SHORT).show()
            apiKeyInput.requestFocus()
            return
        }
        var model = modelInput.text.toString().trim()
        if (TextUtils.isEmpty(model)) {
            model = DEFAULT_MODEL
            modelInput.setText(model)
        }
        saveSettings()
        testing = true
        scifiBackground.setWorking(true)
        scifiBackground.setActiveTask("CHECK")
        button.isEnabled = false
        connStatus.text = "TESTING"
        connStatus.setTextColor(0xFF22D3EE.toInt())
        val key = apiKey
        val modelId = model
        executor.execute {
            val result = AxlClient(key).testKey(modelId)
            mainHandler.post {
                if (isFinishing || isDestroyed) {
                    return@post
                }
                testing = false
                scifiBackground.setWorking(false)
                scifiBackground.setActiveTask("")
                button.isEnabled = true
                if (result.ok) {
                    connStatus.text = "KEY OK"
                    connStatus.setTextColor(0xFF22D3EE.toInt())
                } else if (result.text.startsWith("Bad API key")) {
                    connStatus.text = "KEY BAD"
                    connStatus.setTextColor(0xFFEF4444.toInt())
                } else {
                    connStatus.text = "CHECK"
                    connStatus.setTextColor(0xFFEF4444.toInt())
                }
                Toast.makeText(this@MainActivity, result.text, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun updateDashboard() {
        val model = modelInput.text.toString().trim()
        modelValue.text = if (TextUtils.isEmpty(model)) "\u2014" else model
        val hasKey = !TextUtils.isEmpty(apiKeyInput.text.toString().trim())
        keyValue.text = if (hasKey) "API key saved on this device" else "API key not set"
        keyValue.setTextColor(if (hasKey) 0xFF22D3EE.toInt() else 0xFF94A3B8.toInt())
    }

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
            addBubble("Hi, I'm AXL AGL. What would you like to work on?", false)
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
            addBubble("Hi, I'm AXL AGL. What would you like to work on?", false)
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

    private fun startNewChat() {
        if (busy) {
            return
        }
        while (history.length() > 1) {
            history.remove(1)
        }
        errorView = null
        chatContainer.removeAllViews()
        persistHistory()
        addBubble("New chat. Send a message when you are ready.", false)
    }

    private fun saveSettings() {
        prefs.edit()
            .putString(KEY_API, apiKeyInput.text.toString().trim())
            .putString(KEY_MODEL, modelInput.text.toString().trim())
            .apply()
    }

    private fun sendMessage() {
        if (busy) {
            return
        }
        val apiKey = apiKeyInput.text.toString().trim()
        if (TextUtils.isEmpty(apiKey)) {
            settingsPanel.visibility = View.VISIBLE
            Toast.makeText(this, "Enter your NVIDIA API key first.", Toast.LENGTH_SHORT).show()
            apiKeyInput.requestFocus()
            return
        }
        var model = modelInput.text.toString().trim()
        if (TextUtils.isEmpty(model)) {
            model = DEFAULT_MODEL
            modelInput.setText(model)
        }
        val text = messageInput.text.toString().trim()
        if (TextUtils.isEmpty(text)) {
            return
        }

        saveSettings()
        clearError()
        messageInput.setText("")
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
        startRequest(apiKey, model, text)
    }

    // Sends the same request again after a network error. The user message is still in history.
    private fun retry() {
        if (busy) {
            return
        }
        val apiKey = apiKeyInput.text.toString().trim()
        if (TextUtils.isEmpty(apiKey)) {
            settingsPanel.visibility = View.VISIBLE
            Toast.makeText(this, "Enter your NVIDIA API key first.", Toast.LENGTH_SHORT).show()
            apiKeyInput.requestFocus()
            return
        }
        var model = modelInput.text.toString().trim()
        if (TextUtils.isEmpty(model)) {
            model = DEFAULT_MODEL
            modelInput.setText(model)
        }
        saveSettings()
        clearError()
        var lastUser = ""
        for (i in history.length() - 1 downTo 1) {
            val item = history.optJSONObject(i) ?: continue
            if (item.optString("role", "") == "user") {
                lastUser = item.optString("content", "")
                break
            }
        }
        startRequest(apiKey, model, lastUser)
    }

    private fun updateAgentButton(button: Button) {
        button.text = if (agentMode) "Agent ON" else "Agent OFF"
        button.setTextColor(if (agentMode) 0xFF22D3EE.toInt() else 0xFF94A3B8.toInt())
    }

    // Past chat lines for the agent context. Leaves out the current user line.
    private fun historyPairs(): List<Pair<String, String>> {
        val list = ArrayList<Pair<String, String>>()
        val end = history.length() - 1
        val start = Math.max(1, end - 8)
        for (i in start until end) {
            val item = history.optJSONObject(i) ?: continue
            val role = item.optString("role", "user")
            val content = item.optString("content", "")
            if (content.isNotEmpty()) {
                list.add(role to content)
            }
        }
        return list
    }

    // Shows the real tool step in the pipeline card and in the background.
    private fun onAgentEvent(event: AgentEvent) {
        if (!busy) {
            return
        }
        scifiBackground.setActiveTask(event.label)
        pipelineStatus.text = event.label
        if (event.kind == "tool") {
            val detail = event.detail.trim().ifEmpty { event.label }
            var block = detail
            if (block.length > 18) {
                block = block.substring(0, 17) + "\u2026"
            }
            agentSteps.add(block)
            val shown = agentSteps.takeLast(5)
            pipelineView.setStages(shown.toTypedArray())
            pipelineView.setStage(shown.size - 1)
        }
    }

    private fun startRequest(apiKey: String, model: String, task: String) {
        val messages = historyMessages()
        if (messages.isEmpty()) {
            return
        }
        val client = AxlClient(apiKey)
        activeClient = client
        streamBubble = null
        busy = true
        sendButton.isEnabled = false
        stopButton.isEnabled = true
        stopButton.visibility = View.VISIBLE
        stageIndex = 0
        agentSteps.clear()
        scifiBackground.setWorking(true)
        mainHandler.removeCallbacks(idleReset)
        pipelineView.setStages(if (agentMode) arrayOf("THINK") else STAGES)
        scifiBackground.setActiveTask(if (agentMode) "THINK" else STAGES[0])
        pipelineView.startPipeline()
        pipelineCard.visibility = View.VISIBLE
        pipelineStatus.text = if (agentMode) "THINK" else "RUNNING"
        pipelineStatus.setTextColor(0xFF366F5D.toInt())
        connStatus.text = "BUSY"
        mainHandler.removeCallbacks(thinkingTicker)

        if (agentMode) {
            // Real agent run: file edits and shell commands in the app workspace.
            val workDir = File(filesDir, "workspace")
            workDir.mkdirs()
            val past = historyPairs()
            val userTask = task.ifEmpty { lastUserText() }
            executor.execute {
                val outcome = AgentRunner(client, model, workDir).run(
                    past, userTask,
                    onEvent = { event ->
                        mainHandler.post {
                            if (!isFinishing && !isDestroyed) {
                                onAgentEvent(event)
                            }
                        }
                    }
                )
                val result = AxlResult(outcome.ok, outcome.text, outcome.cancelled, outcome.retryable)
                mainHandler.post {
                    if (!isFinishing && !isDestroyed) {
                        onReply(result)
                    }
                }
            }
        } else {
            mainHandler.post(thinkingTicker)
            executor.execute {
                val result = client.chat(model, messages, onDelta = { postStream(it) })
                mainHandler.post {
                    if (!isFinishing && !isDestroyed) {
                        onReply(result)
                    }
                }
            }
        }
    }

    private fun lastUserText(): String {
        for (i in history.length() - 1 downTo 1) {
            val item = history.optJSONObject(i) ?: continue
            if (item.optString("role", "") == "user") {
                return item.optString("content", "")
            }
        }
        return ""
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
        scifiBackground.setWorking(false)
        scifiBackground.setActiveTask("")
        sendButton.isEnabled = true
        stopButton.visibility = View.GONE
        mainHandler.removeCallbacks(thinkingTicker)
        connStatus.text = "READY"
        if (wasStopped) {
            pipelineView.resetIdle()
            pipelineStatus.text = "STOPPED"
            pipelineStatus.setTextColor(0xFF818CF8.toInt())
        } else if (result.ok) {
            pipelineView.finishPipeline()
            pipelineStatus.text = "COMPLETE"
            pipelineStatus.setTextColor(0xFF22D3EE.toInt())
        } else {
            pipelineView.failPipeline()
            pipelineStatus.text = "ERROR"
            pipelineStatus.setTextColor(0xFFEF4444.toInt())
        }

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
        mainHandler.removeCallbacks(idleReset)
        mainHandler.postDelayed(idleReset, 2400L)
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
        val density = resources.displayMetrics.density
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL

        val tv = TextView(this)
        tv.setTextSize(15f)
        tv.text = text
        tv.setTextColor(0xFFEF4444.toInt())
        tv.setPadding(28, 20, 28, 20)
        tv.setBackgroundResource(R.drawable.assistant_bubble)
        tv.maxWidth = (resources.displayMetrics.widthPixels * 0.82f).toInt()
        box.addView(tv)

        if (retryable) {
            val btn = Button(this)
            btn.text = "Retry"
            btn.textSize = 13f
            btn.setTextColor(0xFF0F172A.toInt())
            btn.setBackgroundResource(R.drawable.btn_violet)
            btn.setPadding((density * 14).toInt(), (density * 6).toInt(), (density * 14).toInt(), (density * 6).toInt())
            btn.minWidth = 0
            btn.stateListAnimator = null
            btn.setOnClickListener { retry() }
            val blp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            blp.topMargin = (density * 8).toInt()
            box.addView(btn, blp)
        }

        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        lp.setMargins(6, 6, 6, 6)
        lp.gravity = Gravity.START
        box.layoutParams = lp

        chatContainer.addView(box)
        scrollToBottom()
        errorView = box
    }

    private fun clearError() {
        val v = errorView ?: return
        chatContainer.removeView(v)
        errorView = null
    }

    private fun addBubble(text: String, isUser: Boolean): TextView {
        val tv = TextView(this)
        tv.setTextSize(16f)
        tv.text = text
        tv.setTextColor(0xFF0F172A.toInt())
        tv.setPadding(28, 20, 28, 20)
        tv.setBackgroundResource(if (isUser) R.drawable.user_bubble else R.drawable.assistant_bubble)
        if (isUser) {
            tv.setTextIsSelectable(true)
        } else {
            // Long-press an AI bubble to copy the whole reply.
            tv.setOnLongClickListener { v ->
                copyText((v as TextView).text.toString())
                true
            }
        }
        tv.maxWidth = (resources.displayMetrics.widthPixels * 0.82f).toInt()

        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        lp.setMargins(6, 6, 6, 6)
        lp.gravity = if (isUser) Gravity.END else Gravity.START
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

    override fun onDestroy() {
        super.onDestroy()
        activeClient?.cancel()
        mainHandler.removeCallbacks(thinkingTicker)
        mainHandler.removeCallbacks(idleReset)
        executor.shutdownNow()
    }

    companion object {
        private const val DEFAULT_MODEL = "nvidia/nemotron-3.5-lightning-30b-a3b"
        private const val PREFS = "chat_prefs"
        private const val KEY_API = "api_key"
        private const val KEY_MODEL = "model"
        private const val KEY_SAVED = "saved_history"
        private const val KEY_AGENT = "agent_mode"
        private const val MAX_HISTORY = 20

        // Small task blocks shown while the reply loads.
        private val STAGES = arrayOf("SCAN", "CONTEXT", "THINK", "WRITE")
        private const val STAGE_MS = 1600L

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
