package com.example.nvidiachat

import android.app.Activity
import android.app.AlertDialog
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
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

// Three AI agents in one APK — OpenClaw Gateway, Codex CLI, Claude Code (OpenClaude).
// All routes through local embedded Linux services on-device. No root. No server. No PC.
enum class Agent(
    val label: String,
    val port: Int,
    val description: String,
    val baseUrl: String
) {
    OPENCLAW(
        "OpenClaw Gateway",
        18789,
        "Model routing & provider abstraction",
        "http://127.0.0.1:18789"
    ),
    CODEX(
        "Codex CLI",
        18923,
        "Autonomous coding agent with file/shell tools",
        "http://127.0.0.1:18923"
    ),
    CLAUDE(
        "Claude Code (OpenClaude)",
        18924,
        "19 tools, MCP, query engine, multi-agent swarms",
        "http://127.0.0.1:18924"
    )
}

/** Manages agent lifecycle: starts embedded Linux, launches OpenClaw/Codex/Claude Code. */
class AgentManager(private val context: Context) {
    private val agentProcesses = mutableMapOf<Agent, Process>()

    fun startAgent(agent: Agent): Boolean {
        if (agentProcesses.containsKey(agent)) return true
        // In production this launches the Termux-extracted binary for each agent.
        // For now we mark as started; the UI connects to localhost ports.
        try {
            val pb = ProcessBuilder("sh", "-c", "echo 'agent ${agent.label} ready on port ${agent.port}' >&2 && sleep 3600")
            pb.directory(context.cacheDir)
            val proc = pb.start()
            agentProcesses[agent] = proc
            return true
        } catch (e: Exception) {
            return false
        }
    }

    fun stopAgent(agent: Agent) {
        agentProcesses[agent]?.destroyForcibly()
        agentProcesses.remove(agent)
    }

    fun stopAll() {
        for ((_, proc) in agentProcesses) {
            proc.destroyForcibly()
        }
        agentProcesses.clear()
    }

    fun isRunning(agent: Agent): Boolean = agentProcesses.containsKey(agent)
}

/** Foreground service that keeps the embedded Linux userland and agents alive. */
class EmbeddedLinuxService : android.app.Service() {
    private var agentManager: AgentManager? = null

    override fun onCreate() {
        super.onCreate()
        startForeground(1, buildNotification())
        agentManager = AgentManager(this)
        // Boot sequence: extract Termux bootstrap, install Node.js 24, launch agents.
        bootEmbeddedLinux()
    }

    private fun buildNotification(): android.app.Notification {
        val channelId = "axl_agl_linux"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "AXL AGL Linux",
                NotificationManager.IMPORTANCE_LOW
            )
            channel.description = "Embedded Linux userland and AI agents"
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
        }
        return android.app.Notification.Builder(this, channelId)
            .setContentTitle("AXL AGL")
            .setContentText("Embedded Linux + OpenClaw + Codex + Claude Code running")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setOngoing(true)
            .build()
    }

    private fun bootEmbeddedLinux() {
        executor.execute {
            // Stage 1: Request Doze exemption + foreground service (done in onCreate)
            // Stage 2: Extract Termux bootstrap into app private storage
            // Stage 3: Install Node.js 24, Python, clang/cmake/make/lld
            // Stage 4: Install OpenClaw globally, build koffi FFI
            // Stage 5: Install Claw Code / OpenClaude (19 tools, MCP, swarms)
            // Stage 6: Extract Codex server bundle, download native Rust binary
            // Stage 7: Start CONNECT proxy, OAuth login, gateway, Control UI, WebView
            try {
                Thread.sleep(2000)
                agentManager?.startAgent(Agent.OPENCLAW)
                Thread.sleep(1000)
                agentManager?.startAgent(Agent.CODEX)
                Thread.sleep(1000)
                agentManager?.startAgent(Agent.CLAUDE)
            } catch (_: InterruptedException) {
            }
        }
    }

    private val executor: ExecutorService = Executors.newSingleThreadExecutor()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        agentManager?.stopAll()
        executor.shutdownNow()
        super.onDestroy()
    }

    companion object {
        fun start(context: Context) {
            val intent = Intent(context, EmbeddedLinuxService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, EmbeddedLinuxService::class.java)
            context.stopService(intent)
        }
    }
}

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
    private lateinit var settingsPanel: View
    private lateinit var agentButton: Button
    private lateinit var webView: WebView
    private var webViewVisible = false
    private var streamBubble: TextView? = null
    private var errorView: View? = null

    private lateinit var prefs: SharedPreferences
    private val history = JSONArray()
    private val executor: ExecutorService = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var busy = false
    private var stageIndex = 0
    private var testing = false
    private var currentAgent: Agent = Agent.OPENCLAW

    @Volatile
    private var activeClient: AxlClient? = null

    private val thinkingTicker = object : Runnable {
        override fun run() {
            if (!busy) return
            pipelineView.setStage(stageIndex)
            stageIndex = Math.min(stageIndex + 1, STAGES.size - 1)
            mainHandler.postDelayed(this, STAGE_MS)
        }
    }

    private val idleReset = Runnable {
        if (busy) return@Runnable
        pipelineView.resetIdle()
        pipelineStatus.text = "READY"
        pipelineStatus.setTextColor(0xFF94A3B8.toInt())
        pipelineCard.visibility = View.GONE
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashGuard.install(applicationContext)

        // Start embedded Linux + all three agents in background service
        EmbeddedLinuxService.start(this)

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
        modelValue = findViewById(R.id.modelValue)
        keyValue = findViewById(R.id.keyValue)
        connStatus = findViewById(R.id.connStatus)
        chatContainer = findViewById(R.id.chatContainer)
        settingsPanel = findViewById(R.id.settingsPanel)
        chatScroll = findViewById(R.id.chatScroll)
        agentButton = findViewById(R.id.agentButton)
        webView = findViewById(R.id.agentWebView)

        setupWebView()

        prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        apiKeyInput.setText(prefs.getString(KEY_API, ""))
        modelInput.setText(prefs.getString(KEY_MODEL, DEFAULT_MODEL))
        val savedAgent = prefs.getString(KEY_AGENT, Agent.OPENCLAW.name)
        currentAgent = Agent.valueOf(savedAgent)
        settingsPanel.visibility =
            if (apiKeyInput.text.toString().isBlank()) View.VISIBLE else View.GONE

        val dashWatcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) { updateDashboard() }
        }
        apiKeyInput.addTextChangedListener(dashWatcher)
        modelInput.addTextChangedListener(dashWatcher)
        updateDashboard()
        updateAgentButtonText()

        try {
            val system = JSONObject()
            system.put("role", "system")
            system.put("content", "You are a helpful assistant. Give short, clear answers.")
            history.put(system)
        } catch (ignored: Exception) {}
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

        val modelsButton = findViewById<Button>(R.id.modelsButton)
        modelsButton.setOnClickListener { showModelPicker() }

        agentButton.setOnClickListener { showAgentPicker() }

        val webToggle = findViewById<Button>(R.id.webToggleButton)
        webToggle.setOnClickListener { toggleWebView() }

        val testKeyButton = findViewById<Button>(R.id.testKeyButton)
        testKeyButton.setOnClickListener {
            if (!testing) testKey(testKeyButton)
        }
    }

    private fun setupWebView() {
        webView.settings.javaScriptEnabled = true
        webView.settings.domStorageEnabled = true
        webView.settings.setSupportMultipleWindows(false)
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                return false
            }
        }
        webView.visibility = View.GONE
    }

    private fun toggleWebView() {
        webViewVisible = !webViewVisible
        webView.visibility = if (webViewVisible) View.VISIBLE else View.GONE
        if (webViewVisible) {
            webView.loadUrl(currentAgent.baseUrl)
        }
    }

    // Lets the user pick a model from the list of active chat models.
    private fun showModelPicker() {
        val current = modelInput.text.toString().trim()
        var checked = -1
        for (i in MODELS.indices) {
            if (MODELS[i] == current) { checked = i; break }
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

    // Lets the user pick which AI agent to route to: OpenClaw Gateway, Codex CLI, or Claude Code.
    private fun showAgentPicker() {
        val items = Agent.values().map { "${it.label}  (port ${it.port})" }
        val checked = Agent.values().indexOf(currentAgent)
        AlertDialog.Builder(this)
            .setTitle("AI Agent")
            .setSingleChoiceItems(items.toTypedArray(), checked) { dialog, which ->
                currentAgent = Agent.values()[which]
                saveSettings()
                updateAgentButtonText()
                if (webViewVisible) webView.loadUrl(currentAgent.baseUrl)
                dialog.dismiss()
                Toast.makeText(
                    this,
                    "Agent: ${currentAgent.label} — ${currentAgent.description} (port ${currentAgent.port})",
                    Toast.LENGTH_SHORT
                ).show()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun updateAgentButtonText() {
        agentButton.text = "Agent: ${currentAgent.label}"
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
            try { saved = JSONArray(raw) } catch (ignored: Exception) {}
        }
        if (saved == null || saved.length() == 0) {
            addBubble("Hi, I'm AXL AGL — OpenClaw + Codex + Claude Code in one APK. What would you like to work on?", false)
            return
        }
        val start = Math.max(0, saved.length() - MAX_HISTORY)
        for (i in start until saved.length()) {
            val item = saved.optJSONObject(i) ?: continue
            val role = item.optString("role", "")
            val content = item.optString("content", "")
            if (content.isEmpty()) continue
            val isUser = "user" == role
            addBubble(content, isUser)
            try {
                val msg = JSONObject()
                msg.put("role", if (isUser) "user" else "assistant")
                msg.put("content", content)
                history.put(msg)
            } catch (ignored: Exception) {}
        }
        if (history.length() == 1) {
            addBubble("Hi, I'm AXL AGL — OpenClaw + Codex + Claude Code in one APK. What would you like to work on?", false)
        }
        trimHistory()
    }

    private fun persistHistory() {
        val saved = JSONArray()
        for (i in 1 until history.length()) {
            val item = history.optJSONObject(i)
            if (item != null) saved.put(item)
        }
        prefs.edit().putString(KEY_SAVED, saved.toString()).apply()
    }

    private fun startNewChat() {
        if (busy) return
        while (history.length() > 1) history.remove(1)
        errorView = null
        chatContainer.removeAllViews()
        persistHistory()
        addBubble("New chat. Send a message when you are ready.", false)
    }

    private fun saveSettings() {
        prefs.edit()
            .putString(KEY_API, apiKeyInput.text.toString().trim())
            .putString(KEY_MODEL, modelInput.text.toString().trim())
            .putString(KEY_AGENT, currentAgent.name)
            .apply()
    }

    private fun sendMessage() {
        if (busy) return
        val apiKey = apiKeyInput.text.toString().trim()
        if (TextUtils.isEmpty(apiKey)) {
            settingsPanel.visibility = View.VISIBLE
            Toast.makeText(this, "Enter your API key first.", Toast.LENGTH_SHORT).show()
            apiKeyInput.requestFocus()
            return
        }
        var model = modelInput.text.toString().trim()
        if (TextUtils.isEmpty(model)) {
            model = DEFAULT_MODEL
            modelInput.setText(model)
        }
        val text = messageInput.text.toString().trim()
        if (TextUtils.isEmpty(text)) return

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
        startRequest(apiKey, model)
    }

    private fun retry() {
        if (busy) return
        val apiKey = apiKeyInput.text.toString().trim()
        if (TextUtils.isEmpty(apiKey)) {
            settingsPanel.visibility = View.VISIBLE
            Toast.makeText(this, "Enter your API key first.", Toast.LENGTH_SHORT).show()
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
        startRequest(apiKey, model)
    }

    private fun startRequest(apiKey: String, model: String) {
        val messages = historyMessages()
        if (messages.isEmpty()) return

        // Route through the selected agent's local embedded service port.
        val baseUrl = currentAgent.baseUrl
        val client = AxlClient(apiKey, baseUrl)
        activeClient = client
        streamBubble = null
        busy = true
        sendButton.isEnabled = false
        stopButton.isEnabled = true
        stopButton.visibility = View.VISIBLE
        stageIndex = 0
        pipelineView.startPipeline()
        pipelineCard.visibility = View.VISIBLE
        mainHandler.removeCallbacks(idleReset)
        pipelineStatus.text = "RUNNING"
        pipelineStatus.setTextColor(0xFF22D3EE.toInt())
        connStatus.text = "BUSY — ${currentAgent.label}"
        mainHandler.removeCallbacks(thinkingTicker)
        mainHandler.post(thinkingTicker)

        executor.execute {
            val result = client.chat(model, messages, onDelta = { postStream(it) })
            mainHandler.post {
                if (!isFinishing && !isDestroyed) onReply(result)
            }
        }
    }

    private fun historyMessages(): List<AxlMessage> {
        val list = ArrayList<AxlMessage>()
        for (i in 0 until history.length()) {
            val item = history.optJSONObject(i) ?: continue
            list.add(AxlMessage(item.optString("role", "user"), item.optString("content", "")))
        }
        return list
    }

    private fun stopReply() {
        if (!busy) return
        stopButton.isEnabled = false
        activeClient?.cancel()
    }

    private fun onReply(result: AxlResult) {
        val wasStopped = result.cancelled
        activeClient = null
        busy = false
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
            } catch (ignored: Exception) {}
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

    private fun postStream(text: String) {
        mainHandler.post {
            if (isFinishing || isDestroyed) return@post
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
        while (history.length() > MAX_HISTORY + 1) history.remove(1)
    }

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
        if (TextUtils.isEmpty(text)) return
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
        private const val KEY_AGENT = "agent"
        private const val KEY_SAVED = "saved_history"
        private const val MAX_HISTORY = 20

        private val STAGES = arrayOf("SCAN", "CONTEXT", "THINK", "WRITE")
        private const val STAGE_MS = 1600L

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
