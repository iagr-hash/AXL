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
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.axl.sdk.AxlClient
import com.axl.sdk.AxlMessage
import com.axl.sdk.AxlResult
import com.axl.sdk.AxlToolCall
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

    private lateinit var drawerPanel: LinearLayout
    private lateinit var scrim: View
    private lateinit var keyEditDrawer: EditText
    private lateinit var drawerStatus: TextView
    private lateinit var modelRow: TextView
    private var agentSwitch: Switch? = null
    private lateinit var mcpList: LinearLayout
    private lateinit var mcpNameInput: EditText
    private lateinit var mcpUrlInput: EditText
    private var drawerOpen = false
    private var drawerWidth = 0
    private var agentMode = false
    private var mcpServers: MutableList<McpServer> = ArrayList()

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
            agentMode = prefs.getBoolean(KEY_AGENT, false)
            mcpServers = Mcp.parseServers(prefs.getString(KEY_MCP, ""))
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
            mainHandler.post { openDrawer() }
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

        val menu = iconButton("\u2630", 18f)
        menu.contentDescription = "Menu"
        menu.setOnClickListener { toggleDrawer() }
        bar.addView(menu)

        val brand = TextView(this)
        brand.text = "AXL"
        brand.textSize = 20f
        brand.setTypeface(brand.typeface, Typeface.BOLD)
        brand.setTextColor(INK)
        brand.setShadowLayer(14f, 0f, 0f, 0x6600E5CC)
        val brandLp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        brandLp.leftMargin = dp(8)
        bar.addView(brand, brandLp)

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
        buildDrawer(root)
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
            hint.setOnClickListener { openDrawer() }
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
        if (::modelRow.isInitialized) {
            modelRow.text = "Model: " + model.substringAfterLast('/') + "  \u203A"
        }
    }

    // ---------- Sidebar ----------

    private fun buildDrawer(root: FrameLayout) {
        drawerWidth = Math.min(dp(310), (resources.displayMetrics.widthPixels * 0.86f).toInt())

        scrim = View(this)
        scrim.setBackgroundColor(0x99000000.toInt())
        scrim.visibility = View.GONE
        scrim.setOnClickListener { closeDrawer() }
        root.addView(
            scrim,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )

        drawerPanel = LinearLayout(this)
        drawerPanel.orientation = LinearLayout.VERTICAL
        drawerPanel.setBackgroundColor(0xFF070B11.toInt())
        drawerPanel.visibility = View.INVISIBLE
        drawerPanel.translationX = -drawerWidth.toFloat()
        val panelLp = FrameLayout.LayoutParams(drawerWidth, ViewGroup.LayoutParams.MATCH_PARENT)
        panelLp.gravity = Gravity.START
        root.addView(drawerPanel, panelLp)

        val scroll = ScrollView(this)
        scroll.isVerticalScrollBarEnabled = false
        val content = LinearLayout(this)
        content.orientation = LinearLayout.VERTICAL
        content.setPadding(dp(20), dp(20), dp(20), dp(24))
        scroll.addView(
            content,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        drawerPanel.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        val head = TextView(this)
        head.text = "AXL"
        head.textSize = 24f
        head.setTypeface(head.typeface, Typeface.BOLD)
        head.setTextColor(INK)
        head.setShadowLayer(14f, 0f, 0f, 0x6600E5CC)
        content.addView(head)

        val hint = TextView(this)
        hint.text = "Tap \u2630 again to close."
        hint.textSize = 11f
        hint.setTextColor(MUTED)
        content.addView(hint)

        // API key.
        content.addView(sectionTitle("API KEY"))
        keyEditDrawer = EditText(this)
        keyEditDrawer.hint = "nvapi-..."
        keyEditDrawer.setHintTextColor(0xFF5F8E8A.toInt())
        keyEditDrawer.setTextColor(0xFFE8FFFB.toInt())
        keyEditDrawer.textSize = 15f
        keyEditDrawer.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        keyEditDrawer.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        keyEditDrawer.setBackground(roundRect(SOFT, 14, LINE))
        keyEditDrawer.setPadding(dp(14), dp(12), dp(14), dp(12))
        keyEditDrawer.setText(apiKey)
        content.addView(keyEditDrawer, topLp(6))

        val keyRow = LinearLayout(this)
        keyRow.orientation = LinearLayout.HORIZONTAL
        keyRow.gravity = Gravity.CENTER_VERTICAL
        val testBtn = pill("Test key", false)
        keyRow.addView(testBtn)
        val keySpacer = View(this)
        keyRow.addView(keySpacer, LinearLayout.LayoutParams(0, 1, 1f))
        val saveBtn = pill("Save key", true)
        keyRow.addView(saveBtn)
        content.addView(keyRow, topLp(10))

        drawerStatus = TextView(this)
        drawerStatus.text = "Model: " + model.substringAfterLast('/')
        drawerStatus.textSize = 12f
        drawerStatus.setTextColor(MUTED)
        content.addView(drawerStatus, topLp(10))

        saveBtn.setOnClickListener {
            apiKey = keyEditDrawer.text.toString().trim()
            prefs.edit().putString(KEY_API, apiKey).putString(KEY_MODEL, model).apply()
            hideKeyboard()
            drawerStatus.text = if (apiKey.isEmpty()) "Key removed." else "Key saved on this phone."
            drawerStatus.setTextColor(0xFF9FE6DC.toInt())
            Toast.makeText(this, "Settings saved on this phone.", Toast.LENGTH_SHORT).show()
            // Refresh the welcome card so the key hint goes away.
            if (history.length() <= 1) {
                chatContainer.removeAllViews()
                welcomeView = buildWelcome()
                showWelcome()
            }
        }

        testBtn.setOnClickListener {
            val key = keyEditDrawer.text.toString().trim()
            if (TextUtils.isEmpty(key)) {
                drawerStatus.text = "Enter your NVIDIA API key first."
                drawerStatus.setTextColor(0xFFD996A2.toInt())
                return@setOnClickListener
            }
            drawerStatus.text = "Testing..."
            drawerStatus.setTextColor(MUTED)
            testBtn.isEnabled = false
            executor.execute {
                val result = AxlClient(key).testKey(model)
                mainHandler.post {
                    if (isFinishing || isDestroyed) {
                        return@post
                    }
                    testBtn.isEnabled = true
                    drawerStatus.text = result.text
                    drawerStatus.setTextColor(if (result.ok) 0xFF9FE6DC.toInt() else 0xFFD996A2.toInt())
                }
            }
        }

        // Model.
        content.addView(sectionTitle("MODEL"))
        modelRow = TextView(this)
        modelRow.text = "Model: " + model.substringAfterLast('/') + "  \u203A"
        modelRow.textSize = 14f
        modelRow.setTextColor(0xFFBFE3DD.toInt())
        modelRow.background = roundRect(SOFT, 14, LINE)
        modelRow.setPadding(dp(14), dp(12), dp(14), dp(12))
        modelRow.isClickable = true
        modelRow.setOnClickListener { showModelPicker() }
        content.addView(modelRow, topLp(6))

        // Agent mode.
        content.addView(sectionTitle("AGENT MODE"))
        val agentRow = LinearLayout(this)
        agentRow.orientation = LinearLayout.HORIZONTAL
        agentRow.gravity = Gravity.CENTER_VERTICAL
        val agentCol = LinearLayout(this)
        agentCol.orientation = LinearLayout.VERTICAL
        val agentTitle = TextView(this)
        agentTitle.text = "Agentic mode"
        agentTitle.textSize = 14f
        agentTitle.setTypeface(agentTitle.typeface, Typeface.BOLD)
        agentTitle.setTextColor(0xFFBFE3DD.toInt())
        agentCol.addView(agentTitle)
        val agentSub = TextView(this)
        agentSub.text = "AXL plans steps and uses tools before it answers."
        agentSub.textSize = 11f
        agentSub.setTextColor(MUTED)
        agentCol.addView(agentSub)
        agentRow.addView(agentCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val sw = Switch(this)
        sw.isChecked = agentMode
        sw.setOnCheckedChangeListener { _, checked ->
            agentMode = checked
            prefs.edit().putBoolean(KEY_AGENT, checked).apply()
        }
        agentRow.addView(sw)
        agentSwitch = sw
        content.addView(agentRow, topLp(8))

        // MCP servers.
        content.addView(sectionTitle("MCP SERVERS"))
        mcpList = LinearLayout(this)
        mcpList.orientation = LinearLayout.VERTICAL
        content.addView(mcpList, topLp(6))

        mcpNameInput = EditText(this)
        mcpNameInput.hint = "Name (optional)"
        mcpNameInput.setHintTextColor(0xFF5F8E8A.toInt())
        mcpNameInput.setTextColor(0xFFE8FFFB.toInt())
        mcpNameInput.textSize = 14f
        mcpNameInput.inputType = InputType.TYPE_CLASS_TEXT
        mcpNameInput.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        mcpNameInput.setBackground(roundRect(SOFT, 14, LINE))
        mcpNameInput.setPadding(dp(14), dp(10), dp(14), dp(10))
        mcpNameInput.setSingleLine(true)
        content.addView(mcpNameInput, topLp(10))

        mcpUrlInput = EditText(this)
        mcpUrlInput.hint = "https://example.com/mcp"
        mcpUrlInput.setHintTextColor(0xFF5F8E8A.toInt())
        mcpUrlInput.setTextColor(0xFFE8FFFB.toInt())
        mcpUrlInput.textSize = 14f
        mcpUrlInput.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        mcpUrlInput.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        mcpUrlInput.setBackground(roundRect(SOFT, 14, LINE))
        mcpUrlInput.setPadding(dp(14), dp(10), dp(14), dp(10))
        mcpUrlInput.setSingleLine(true)
        content.addView(mcpUrlInput, topLp(8))

        val addMcpBtn = pill("Add MCP server", false)
        addMcpBtn.setOnClickListener { addMcpServer() }
        content.addView(addMcpBtn, topLp(10))

        val mcpNote = TextView(this)
        mcpNote.text = "AXL calls your MCP servers over HTTP (streamable). Their tools are used in agent mode."
        mcpNote.textSize = 11f
        mcpNote.setTextColor(MUTED)
        content.addView(mcpNote, topLp(8))

        // Chat.
        content.addView(sectionTitle("CHAT"))
        val newChatBtn = pill("New chat", false)
        newChatBtn.setOnClickListener {
            closeDrawer()
            startNewChat()
        }
        content.addView(newChatBtn, topLp(6))

        val version = TextView(this)
        version.text = "AXL 1.10 \u00B7 NVIDIA API"
        version.textSize = 11f
        version.setTextColor(MUTED)
        content.addView(version, topLp(24))

        rebuildMcpList()
    }

    private fun sectionTitle(text: String): TextView {
        val tv = TextView(this)
        tv.text = text
        tv.textSize = 11f
        tv.setTypeface(tv.typeface, Typeface.BOLD)
        tv.letterSpacing = 0.12f
        tv.setTextColor(0xFF7FB6AF.toInt())
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.topMargin = dp(20)
        tv.layoutParams = lp
        return tv
    }

    private fun topLp(topDp: Int): LinearLayout.LayoutParams {
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.topMargin = dp(topDp)
        return lp
    }

    private fun pill(text: String, primary: Boolean): TextView {
        val v = TextView(this)
        v.text = text
        v.textSize = 13f
        v.setTypeface(v.typeface, Typeface.BOLD)
        v.gravity = Gravity.CENTER
        if (primary) {
            v.setTextColor(0xFF04110F.toInt())
            v.background = roundRect(0xFF137E76.toInt(), 14, 0xFF57E0CF.toInt())
        } else {
            v.setTextColor(0xFFBFE3DD.toInt())
            v.background = roundRect(SOFT, 14, LINE)
        }
        v.setPadding(dp(16), dp(10), dp(16), dp(10))
        v.isClickable = true
        return v
    }

    private fun rebuildMcpList() {
        mcpList.removeAllViews()
        if (mcpServers.isEmpty()) {
            val empty = TextView(this)
            empty.text = "No servers yet."
            empty.textSize = 12f
            empty.setTextColor(MUTED)
            mcpList.addView(empty)
            return
        }
        for ((index, server) in mcpServers.withIndex()) {
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.CENTER_VERTICAL
            row.background = roundRect(SOFT, 12, LINE)
            row.setPadding(dp(12), dp(8), dp(6), dp(8))

            val col = LinearLayout(this)
            col.orientation = LinearLayout.VERTICAL
            val name = TextView(this)
            name.text = server.name
            name.textSize = 13f
            name.setTypeface(name.typeface, Typeface.BOLD)
            name.setTextColor(0xFFBFE3DD.toInt())
            col.addView(name)
            val url = TextView(this)
            url.text = server.url
            url.textSize = 11f
            url.setTextColor(MUTED)
            url.maxLines = 1
            url.ellipsize = TextUtils.TruncateAt.END
            col.addView(url)
            row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

            val remove = TextView(this)
            remove.text = "\u2715"
            remove.textSize = 14f
            remove.setTextColor(0xFFD996A2.toInt())
            remove.setPadding(dp(10), dp(8), dp(10), dp(8))
            remove.isClickable = true
            remove.setOnClickListener {
                if (index < mcpServers.size) {
                    mcpServers.removeAt(index)
                    prefs.edit().putString(KEY_MCP, Mcp.serversJson(mcpServers)).apply()
                    rebuildMcpList()
                }
            }
            row.addView(remove)
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.topMargin = dp(6)
            mcpList.addView(row, lp)
        }
    }

    private fun addMcpServer() {
        val name = mcpNameInput.text.toString().trim()
        val url = mcpUrlInput.text.toString().trim()
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            Toast.makeText(this, "Enter a full http(s) URL.", Toast.LENGTH_SHORT).show()
            return
        }
        mcpServers.add(McpServer(name.ifEmpty { Mcp.hostOf(url) }, url))
        prefs.edit().putString(KEY_MCP, Mcp.serversJson(mcpServers)).apply()
        mcpNameInput.setText("")
        mcpUrlInput.setText("")
        hideKeyboard()
        rebuildMcpList()
        Toast.makeText(this, "MCP server added.", Toast.LENGTH_SHORT).show()
    }

    private fun openDrawer() {
        if (drawerOpen || !::drawerPanel.isInitialized) {
            return
        }
        drawerOpen = true
        keyEditDrawer.setText(apiKey)
        agentSwitch?.isChecked = agentMode
        drawerStatus.text = "Model: " + model.substringAfterLast('/')
        drawerStatus.setTextColor(MUTED)
        rebuildMcpList()
        hideKeyboard()
        scrim.visibility = View.VISIBLE
        scrim.alpha = 0f
        scrim.animate().alpha(1f).setDuration(200).start()
        drawerPanel.visibility = View.VISIBLE
        drawerPanel.animate().translationX(0f).setDuration(220).start()
    }

    private fun closeDrawer() {
        if (!drawerOpen) {
            return
        }
        drawerOpen = false
        hideKeyboard()
        scrim.animate().alpha(0f).setDuration(180).withEndAction { scrim.visibility = View.GONE }.start()
        drawerPanel.animate().translationX(-drawerWidth.toFloat()).setDuration(200)
            .withEndAction { drawerPanel.visibility = View.INVISIBLE }.start()
    }

    private fun toggleDrawer() {
        if (drawerOpen) {
            closeDrawer()
        } else {
            openDrawer()
        }
    }

    // ---------- Agent mode ----------

    private inner class AgentRun(
        val box: LinearLayout,
        val title: TextView,
        val bar: ProgressBar,
        val status: TextView,
        val steps: LinearLayout
    ) {
        fun addStep(n: Int, name: String, args: String, result: String) {
            val card = LinearLayout(this@MainActivity)
            card.orientation = LinearLayout.VERTICAL
            card.background = roundRect(0xFF0A1117.toInt(), 12, LINE)
            card.setPadding(dp(10), dp(8), dp(10), dp(8))

            val t = TextView(this@MainActivity)
            t.text = "Step " + n + " \u00B7 " + name
            t.textSize = 12f
            t.setTypeface(t.typeface, Typeface.BOLD)
            t.setTextColor(0xFF9FE6DC.toInt())
            card.addView(t)

            val a = TextView(this@MainActivity)
            a.text = args
            a.textSize = 11f
            a.setTextColor(MUTED)
            a.maxLines = 2
            a.ellipsize = TextUtils.TruncateAt.END
            card.addView(a)

            val r = TextView(this@MainActivity)
            r.text = "\u2192 " + result
            r.textSize = 12f
            r.setTextColor(0xFFBFE3DD.toInt())
            r.maxLines = 6
            r.ellipsize = TextUtils.TruncateAt.END
            val rlp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            rlp.topMargin = dp(4)
            card.addView(r, rlp)

            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.topMargin = dp(8)
            steps.addView(card, lp)
            scrollToBottom()
        }

        fun setStatus(text: String) {
            status.text = text
        }

        fun finish(label: String, isError: Boolean) {
            title.text = "AXL \u00B7 " + label
            title.setTextColor(if (isError) 0xFFD996A2.toInt() else 0xFF9FE6DC.toInt())
            bar.visibility = View.GONE
            status.text = if (isError) "The run stopped with an error." else "Steps: " + steps.childCount
            status.setTextColor(if (isError) 0xFFD996A2.toInt() else MUTED)
        }
    }

    private fun addAgentRunBox(): AgentRun {
        hideWelcome()
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.background = roundRect(SOFT, 18, LINE)
        box.setPadding(dp(14), dp(12), dp(14), dp(12))

        val header = LinearLayout(this)
        header.orientation = LinearLayout.HORIZONTAL
        header.gravity = Gravity.CENTER_VERTICAL
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleSmall)
        bar.isIndeterminate = true
        val barLp = LinearLayout.LayoutParams(dp(16), dp(16))
        barLp.rightMargin = dp(8)
        header.addView(bar, barLp)

        val title = TextView(this)
        title.text = "AXL \u00B7 working"
        title.textSize = 13f
        title.setTypeface(title.typeface, Typeface.BOLD)
        title.setTextColor(0xFF9FE6DC.toInt())
        header.addView(title)
        box.addView(header)

        val status = TextView(this)
        status.text = "Thinking..."
        status.textSize = 12f
        status.setTextColor(MUTED)
        val slp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        slp.topMargin = dp(4)
        box.addView(status, slp)

        val steps = LinearLayout(this)
        steps.orientation = LinearLayout.VERTICAL
        box.addView(steps, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.topMargin = dp(10)
        lp.bottomMargin = dp(4)
        lp.gravity = Gravity.START
        chatContainer.addView(box, lp)
        scrollToBottom()
        return AgentRun(box, title, bar, status, steps)
    }

    private fun agentTools(mcpTools: List<McpToolDef>): JSONArray {
        val arr = JSONArray()
        arr.put(
            JSONObject().put("type", "function").put(
                "function",
                JSONObject().put("name", "get_time")
                    .put("description", "Get the current local date and time on this phone.")
                    .put("parameters", JSONObject().put("type", "object").put("properties", JSONObject()))
            )
        )
        val calcParams = JSONObject()
            .put("type", "object")
            .put(
                "properties",
                JSONObject().put(
                    "expression",
                    JSONObject().put("type", "string").put("description", "Math expression, for example (2+3)*4")
                )
            )
            .put("required", JSONArray().put("expression"))
        arr.put(
            JSONObject().put("type", "function").put(
                "function",
                JSONObject().put("name", "calculate")
                    .put("description", "Calculate a simple math expression with + - * / and parentheses.")
                    .put("parameters", calcParams)
            )
        )
        for (t in mcpTools) {
            val fn = JSONObject()
                .put("name", t.exposedName)
                .put("description", t.description.ifEmpty { "MCP tool " + t.toolName })
                .put("parameters", t.inputSchema)
            arr.put(JSONObject().put("type", "function").put("function", fn))
        }
        return arr
    }

    private fun executeAgentTool(call: AxlToolCall, mcpTools: List<McpToolDef>): String {
        return try {
            when (call.name) {
                "get_time" -> java.text.SimpleDateFormat("EEEE, d MMMM yyyy, HH:mm z", java.util.Locale.getDefault())
                    .format(java.util.Date())
                "calculate" -> {
                    val args = try {
                        JSONObject(call.arguments.ifBlank { "{}" })
                    } catch (_: Exception) {
                        JSONObject()
                    }
                    val expr = args.optString("expression", "")
                    val v = Calc.eval(expr)
                    if (v == null) "Error: could not calculate " + expr else v.toString()
                }
                else -> {
                    val def = mcpTools.firstOrNull { it.exposedName == call.name }
                    if (def == null) {
                        "Error: unknown tool " + call.name
                    } else {
                        Mcp.callTool(def.server, def.toolName, call.arguments)
                    }
                }
            }
        } catch (e: Exception) {
            "Error: " + (e.message ?: e.javaClass.simpleName)
        }
    }

    private fun shortText(text: String, max: Int): String {
        val one = text.replace(Regex("\\s+"), " ").trim()
        return if (one.length <= max) one else one.substring(0, max) + "..."
    }

    private fun startAgentRequest() {
        val client = AxlClient(apiKey)
        activeClient = client
        busy = true
        sendButton.visibility = View.GONE
        stopButton.isEnabled = true
        stopButton.visibility = View.VISIBLE
        val run = addAgentRunBox()

        // Copy of the chat with the agent system prompt.
        val msgs = JSONArray()
        msgs.put(JSONObject().put("role", "system").put("content", AGENT_PROMPT))
        for (i in 1 until history.length()) {
            val item = history.optJSONObject(i) ?: continue
            msgs.put(
                JSONObject()
                    .put("role", item.optString("role", "user"))
                    .put("content", item.optString("content", ""))
            )
        }

        executor.execute {
            var steps = 0
            var finalText = ""
            var error: String? = null
            var cancelled = false
            try {
                val fetched = Mcp.fetchTools(mcpServers)
                val mcpTools = fetched.first
                for (errText in fetched.second) {
                    steps++
                    val no = steps
                    mainHandler.post { run.addStep(no, "MCP", "connect", errText) }
                }
                val tools = agentTools(mcpTools)
                while (steps < MAX_AGENT_STEPS) {
                    mainHandler.post { run.setStatus("Thinking...") }
                    val turn = client.complete(model, msgs, tools)
                    if (turn.cancelled) {
                        cancelled = true
                        break
                    }
                    if (!turn.ok) {
                        error = turn.text
                        break
                    }
                    if (turn.toolCalls.isEmpty()) {
                        finalText = turn.text
                        break
                    }

                    // Keep the assistant message, then add one result message per tool call.
                    val assistant = JSONObject()
                    assistant.put("role", "assistant")
                    assistant.put("content", turn.text)
                    val callsJson = JSONArray()
                    for (call in turn.toolCalls) {
                        callsJson.put(
                            JSONObject()
                                .put("id", call.id)
                                .put("type", "function")
                                .put(
                                    "function",
                                    JSONObject().put("name", call.name).put("arguments", call.arguments)
                                )
                        )
                    }
                    assistant.put("tool_calls", callsJson)
                    msgs.put(assistant)

                    for (call in turn.toolCalls) {
                        steps++
                        val no = steps
                        val cname = call.name
                        mainHandler.post { run.setStatus("Running " + cname + "...") }
                        val result = executeAgentTool(call, mcpTools)
                        val argsShort = shortText(call.arguments.ifBlank { "{}" }, 140)
                        val resShort = shortText(result, 500)
                        mainHandler.post { run.addStep(no, cname, argsShort, resShort) }
                        msgs.put(
                            JSONObject()
                                .put("role", "tool")
                                .put("tool_call_id", call.id)
                                .put("content", result)
                        )
                    }
                }
                if (!cancelled && error == null && finalText.isEmpty()) {
                    error = "Stopped after " + MAX_AGENT_STEPS + " steps without a final reply."
                }
            } catch (e: Exception) {
                error = "Request failed: " + (e.message ?: e.javaClass.simpleName)
            }
            mainHandler.post {
                if (isFinishing || isDestroyed) {
                    return@post
                }
                activeClient = null
                busy = false
                sendButton.visibility = View.VISIBLE
                stopButton.visibility = View.GONE
                val err = error
                if (cancelled) {
                    run.finish("stopped", false)
                } else if (err != null) {
                    run.finish("error", true)
                    addErrorBubble("Error: " + err, true)
                } else {
                    run.finish("done", false)
                    if (finalText.isNotEmpty()) {
                        addBubble(finalText, false)
                        try {
                            history.put(JSONObject().put("role", "assistant").put("content", finalText))
                            trimHistory()
                        } catch (_: Exception) {
                        }
                        persistHistory()
                    }
                }
            }
        }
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
            openDrawer()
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
        if (agentMode) {
            startAgentRequest()
        } else {
            startRequest()
        }
    }

    // Sends the same request again after a network error. The user message is still in history.
    private fun retry() {
        if (busy) {
            return
        }
        if (TextUtils.isEmpty(apiKey)) {
            Toast.makeText(this, "Enter your NVIDIA API key first.", Toast.LENGTH_SHORT).show()
            openDrawer()
            return
        }
        clearError()
        if (agentMode) {
            startAgentRequest()
        } else {
            startRequest()
        }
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

    override fun onBackPressed() {
        if (drawerOpen) {
            closeDrawer()
            return
        }
        super.onBackPressed()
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
        private const val KEY_AGENT = "agent_mode"
        private const val KEY_MCP = "mcp_servers"
        private const val MAX_AGENT_STEPS = 8

        private const val AGENT_PROMPT =
            "You are AXL, an autonomous agent. Work on the user's request step by step. " +
                "Use the available tools when they help, such as get_time, calculate and any MCP tools. " +
                "Do not invent tool results. If a tool fails, say so. " +
                "When you have enough information, give one short, clear final answer in the user's language."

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
